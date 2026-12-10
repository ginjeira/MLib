package app.spotygram

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DuplicateMergeSelectionTest {
    private fun track(
        id: String,
        title: String = "Song",
        artist: String = "Artist",
        duration: Int = 180,
        size: Long = 1_000,
        path: String = "",
        available: Boolean = true,
        temporary: Boolean = false,
        profileUserId: Long = 0,
    ) = Track(
        id = id,
        chatId = 1,
        messageId = id.hashCode().toLong(),
        fileId = 0,
        title = title,
        artist = artist,
        duration = duration,
        size = size,
        source = "Source",
        date = 1,
        path = path,
        available = available,
        temporary = temporary,
        profileUserId = profileUserId,
    )

    private fun duplicates() =
        TrackDuplicates(
            listOf(
                track("a"),
                track("b"),
                track("c", size = 500),
            )
        )

    @Test
    fun groupsReturnStrongFirstThenPossibleWithDistinctKeys() {
        val duplicates = duplicates()
        val groups = DuplicateMergeSelection.groups(duplicates)

        assertEquals(2, groups.size)
        assertTrue(groups[0].strong)
        assertFalse(groups[1].strong)
        assertEquals(setOf("a", "b"), groups[0].tracks.map { it.id }.toSet())
        assertEquals(setOf("a", "b", "c"), groups[1].tracks.map { it.id }.toSet())
        assertEquals(groups.map { it.key }.distinct().size, groups.size)
    }

    @Test
    fun keeperRanksLocalNonTemporaryThenLocalThenAvailable() {
        val available = track("available", available = true)
        val localTemporary = track("temporary", path = "/tmp/t.mp3", temporary = true)
        val local = track("local", path = "/music/l.mp3")

        assertEquals("local", DuplicateMergeSelection.keeper(listOf(localTemporary, local)).id)
        assertEquals(
            "local",
            DuplicateMergeSelection.keeper(listOf(available, local)).id,
        )
        assertEquals(
            "temporary",
            DuplicateMergeSelection.keeper(listOf(available, localTemporary)).id,
        )
    }

    @Test
    fun keeperUsesSizeThenIdAsDeterministicTieBreak() {
        val smaller = track("smaller", size = 1_000)
        val larger = track("larger", size = 5_000)
        val first = track("first", path = "/music/f.mp3", size = 2_000)
        val second = track("second", path = "/music/s.mp3", size = 2_000)

        assertEquals("larger", DuplicateMergeSelection.keeper(listOf(smaller, larger)).id)
        assertEquals("first", DuplicateMergeSelection.keeper(listOf(second, first)).id)
    }

    @Test
    fun planOnlyIncludesSelectedGroupsAndRespectsOverride() {
        val groups = DuplicateMergeSelection.groups(duplicates())
        val strongKey = groups[0].key
        val possibleKey = groups[1].key

        val selected = DuplicateMergeSelection.plan(groups, setOf(strongKey))
        assertEquals(1, selected.size)
        assertEquals(strongKey, selected.single().key)
        assertEquals("a", selected.single().keeperId)
        assertEquals(listOf("b"), selected.single().duplicateIds)
        assertTrue(selected.single().strong)

        val all = DuplicateMergeSelection.plan(groups, setOf(strongKey, possibleKey))
        assertEquals(2, all.size)
        val possible = all.single { it.key == possibleKey }
        assertEquals("a", possible.keeperId)
        assertEquals(listOf("c"), possible.duplicateIds)
        assertFalse(possible.strong)

        val overridden =
            DuplicateMergeSelection.plan(
                groups,
                setOf(possibleKey),
                mapOf(possibleKey to "c"),
            )
        assertEquals("c", overridden.single().keeperId)
        assertEquals(listOf("a", "b"), overridden.single().duplicateIds)
        assertEquals(2, overridden.single().duplicateIds.size)
    }

    @Test
    fun ignoredOverrideFallsBackToKeeper() {
        val groups = DuplicateMergeSelection.groups(duplicates())
        val plan =
            DuplicateMergeSelection.plan(
                groups,
                setOf(groups[0].key),
                mapOf(groups[0].key to "not-in-group"),
            )

        assertEquals("a", plan.single().keeperId)
    }

    @Test
    fun overlappingStrongAndPossiblePlansRemoveDisjointCopies() {
        val a = track("a")
        val b = track("b")
        val c = track("c")
        val groups =
            listOf(
                DuplicateGroupInfo("strong", listOf(a, b), true),
                DuplicateGroupInfo("possible", listOf(a, b, c), false),
            )

        val plans = DuplicateMergeSelection.plan(groups, setOf("strong", "possible"))

        assertEquals(2, plans.size)
        val strong = plans.single { it.key == "strong" }
        assertEquals("a", strong.keeperId)
        assertEquals(listOf("b"), strong.duplicateIds)
        val possible = plans.single { it.key == "possible" }
        assertEquals("a", possible.keeperId)
        assertEquals(listOf("c"), possible.duplicateIds)
        assertEquals(2, DuplicateMergeSelection.removedCopies(plans))
        assertTrue(plans.map { it.duplicateIds }.flatten().let { it.size == it.toSet().size })
    }

    @Test
    fun overrideToAlreadyRemovedTrackFallsBackToCandidateKeeper() {
        val a = track("a")
        val b = track("b")
        val c = track("c")
        val groups =
            listOf(
                DuplicateGroupInfo("strong", listOf(a, b), true),
                DuplicateGroupInfo("possible", listOf(a, b, c), false),
            )

        val plans =
            DuplicateMergeSelection.plan(
                groups,
                setOf("strong", "possible"),
                mapOf("possible" to "b"),
            )

        val possible = plans.single { it.key == "possible" }
        assertEquals("a", possible.keeperId)
        assertFalse("b" in possible.duplicateIds)
        assertEquals(listOf("c"), possible.duplicateIds)
    }

    @Test
    fun possibleSupersetOfTwoStrongGroupsEmitsNoPlanAndKeepsKeepers() {
        val a = track("a")
        val b = track("b")
        val c = track("c")
        val d = track("d")
        val groups =
            listOf(
                DuplicateGroupInfo("strong1", listOf(a, b), true),
                DuplicateGroupInfo("strong2", listOf(c, d), true),
                DuplicateGroupInfo("possible", listOf(a, b, c, d), false),
            )

        val plans =
            DuplicateMergeSelection.plan(
                groups,
                setOf("strong1", "strong2", "possible"),
            )

        assertEquals(2, plans.size)
        assertEquals(listOf("b"), plans.single { it.key == "strong1" }.duplicateIds)
        assertEquals(listOf("d"), plans.single { it.key == "strong2" }.duplicateIds)
        assertFalse(plans.any { it.key == "possible" })
        assertFalse(plans.any { "a" in it.duplicateIds || "c" in it.duplicateIds })
    }

    @Test
    fun removedCopiesEqualsSumOfPlanDuplicates() {
        val a = track("a")
        val b = track("b")
        val c = track("c")
        val groups =
            listOf(
                DuplicateGroupInfo("strong", listOf(a, b), true),
                DuplicateGroupInfo("possible", listOf(a, b, c), false),
            )
        val plans = DuplicateMergeSelection.plan(groups, setOf("strong", "possible"))

        assertEquals(
            plans.sumOf { it.duplicateIds.size },
            DuplicateMergeSelection.removedCopies(plans),
        )
    }

    @Test
    fun profileOnlyGroupIsNotOfferedForMerge() {
        val duplicates =
            TrackDuplicates(
                listOf(
                    track("p1", profileUserId = 9L),
                    track("p2", profileUserId = 9L),
                )
            )

        assertTrue(DuplicateMergeSelection.groups(duplicates).isEmpty())
    }

    @Test
    fun mixedGroupOffersOnlyLibraryTracksAndNeverPlansProfileTracks() {
        val a = track("a")
        val b = track("b")
        val profile = track("profile", profileUserId = 9L)
        val groups = DuplicateMergeSelection.groups(TrackDuplicates(listOf(a, b, profile)))

        val group = groups.single()
        assertTrue(group.strong)
        assertEquals(setOf("a", "b"), group.tracks.map { it.id }.toSet())
        assertTrue(group.tracks.none { it.profileUserId != 0L })

        val plans = DuplicateMergeSelection.plan(groups, setOf(group.key))
        assertFalse(plans.flatMap { it.duplicateIds }.contains(profile.id))
        assertTrue(plans.flatMap { it.duplicateIds }.all { it in setOf(a.id, b.id) })
    }

    @Test
    fun everyGroupKeyBelongsToItsTracks() {
        val groups = DuplicateMergeSelection.groups(duplicates())

        assertTrue(groups.any { it.strong })
        assertTrue(groups.any { !it.strong })
        for (group in groups) {
            // Strong keys are the id itself; possible keys are namespaced so both plan kinds
            // stay selectable independently, but still identify a member of the group.
            val memberId =
                if (group.strong) group.key else group.key.removePrefix("possible:")
            assertTrue(memberId in group.tracks.map { it.id })
        }
    }

    @Test
    fun mixedProfileGroupKeyIsAFilteredMemberEvenWhenProfileComesFirst() {
        // The full strong group's first track is the profile track, which is excluded from
        // merging; the key must still belong to the filtered library members.
        val profile = track("profile", profileUserId = 9L)
        val a = track("a")
        val b = track("b")
        val groups = DuplicateMergeSelection.groups(TrackDuplicates(listOf(profile, a, b)))

        val group = groups.single()
        assertTrue(group.strong)
        assertEquals("a", group.key)
        assertTrue(group.key in group.tracks.map { it.id })
        assertTrue(group.tracks.none { it.profileUserId != 0L })
    }

    @Test
    fun planExcludesProfileTracksEvenWhenGroupIsUnfiltered() {
        val profileFirst = track("profile-first", profileUserId = 9L)
        val a = track("a")
        val b = track("b", size = 500)
        val profileLast = track("profile-last", profileUserId = 9L)
        val group =
            DuplicateGroupInfo("mixed", listOf(profileFirst, a, b, profileLast), true)

        val plan = DuplicateMergeSelection.plan(listOf(group), setOf("mixed")).single()

        assertEquals("a", plan.keeperId)
        assertEquals(listOf("b"), plan.duplicateIds)
        assertTrue(plan.duplicateIds.none { it in setOf(profileFirst.id, profileLast.id) })
    }
}
