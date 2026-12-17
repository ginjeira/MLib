package app.spotygram

import java.io.File
import java.nio.file.Files
import java.util.Locale
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MoodContinuationTest {
    private fun track(
        id: String,
        title: String = "Song $id",
        artist: String = "Artist $id",
        year: Int = 0,
        genre: String = "",
        duration: Int = 180,
        available: Boolean = true,
        localPath: String = "",
        temporary: Boolean = false,
        liked: Boolean = false,
        inLibrary: Boolean = true,
        source: String = "Source",
        size: Long = 1_000,
        date: Long = 1,
        fileKey: String = "",
    ) = Track(
        id = id,
        chatId = 1,
        messageId = id.hashCode().toLong(),
        fileId = 0,
        title = title,
        artist = artist,
        duration = duration,
        size = size,
        source = source,
        date = date,
        path = localPath,
        liked = liked,
        available = available,
        temporary = temporary,
        inLibrary = inLibrary,
        year = year,
        genre = genre,
        fileKey = fileKey,
    )

    private fun album(
        id: String,
        title: String = "Album $id",
        year: String = "",
        genre: String = "",
        tracks: List<String>,
    ) = Album(
        id = id,
        title = title,
        artist = "Artist",
        year = year,
        genre = genre,
        createdAt = 1,
        updatedAt = 1,
        tracks = tracks,
    )

    private fun ids(result: MoodContinuationResult): List<String> = result.tracks.map { it.id }

    private suspend fun awaitCondition(
        timeoutMs: Long = 5_000L,
        condition: () -> Boolean,
    ) {
        withTimeout(timeoutMs) {
            while (!condition()) delay(10)
        }
    }

    @Suppress("UNCHECKED_CAST")
    private fun moodAnchors(queue: PlaybackQueue): List<String> {
        val field = PlaybackQueue::class.java.getDeclaredField("moodAnchorIds")
        field.isAccessible = true
        return field.get(queue) as List<String>
    }

    @Test
    fun moodContinuationModeKeysDefaultsAndCorruptValuesAreExplicit() {
        assertEquals("off", MoodContinuationMode.OFF.key)
        assertEquals("prompt", MoodContinuationMode.PROMPT.key)
        assertEquals("always", MoodContinuationMode.ALWAYS.key)
        assertEquals(MoodContinuationMode.ALWAYS, MoodContinuationMode.DEFAULT)
        assertEquals("mood_continuation_mode", MoodContinuationMode.PREF_KEY)
        for (mode in MoodContinuationMode.entries) {
            assertEquals(mode, MoodContinuationMode.fromKey(mode.key))
            assertEquals(mode, MoodContinuationMode.fromKey("  ${mode.key.uppercase()}  "))
        }
        assertEquals(MoodContinuationMode.DEFAULT, MoodContinuationMode.fromKey(null))
        assertEquals(MoodContinuationMode.DEFAULT, MoodContinuationMode.fromKey(""))
        assertEquals(MoodContinuationMode.DEFAULT, MoodContinuationMode.fromKey("   "))
        assertEquals(MoodContinuationMode.DEFAULT, MoodContinuationMode.fromKey("corrupt"))
        assertEquals(MoodContinuationMode.DEFAULT, MoodContinuationMode.fromKey("OFFF"))
        assertEquals(MoodContinuationMode.ALWAYS, MoodContinuationMode.fromKey(null))
    }

    @Test
    fun moodContinuationPreferenceIsLocalPersistedAndUpdatesFlow() {
        val root = Files.createTempDirectory("mlib-mood-pref").toFile()
        val platform = MoodTestPlatform(root)
        val apps = ArrayList<SpotygramApp>()
        try {
            assertFalse("mood_continuation_mode" in LibrarySync.settings)
            val app = SpotygramApp(platform).also { apps += it }
            assertEquals(MoodContinuationMode.ALWAYS, app.moodContinuationMode.value)
            app.changeMoodContinuationMode(MoodContinuationMode.PROMPT)
            assertEquals(MoodContinuationMode.PROMPT, app.moodContinuationMode.value)
            assertEquals(
                "prompt",
                platform.preferences("settings").getString("mood_continuation_mode", null),
            )
            app.changeMoodContinuationMode(MoodContinuationMode.OFF)
            assertEquals(MoodContinuationMode.OFF, app.moodContinuationMode.value)
            assertEquals(
                "off",
                platform.preferences("settings").getString("mood_continuation_mode", null),
            )

            runBlocking { app.applyCloudPreferences(mapOf("mood_continuation_mode" to "always")) }
            assertEquals(MoodContinuationMode.OFF, app.moodContinuationMode.value)
            assertEquals(
                "off",
                platform.preferences("settings").getString("mood_continuation_mode", null),
            )

            val reloaded = SpotygramApp(platform).also { apps += it }
            assertEquals(MoodContinuationMode.OFF, reloaded.moodContinuationMode.value)

            platform
                .preferences("settings")
                .edit()
                .putString("mood_continuation_mode", "garbage")
                .apply()
            val corrupt = SpotygramApp(platform).also { apps += it }
            assertEquals(MoodContinuationMode.ALWAYS, corrupt.moodContinuationMode.value)
        } finally {
            apps.forEach { it.scope.cancel() }
            root.deleteRecursively()
        }
    }

    @Test
    fun deriveMoodProfileAggregatesCanonicalGenresEnergyIntentsAndDecades() {
        val seed1 = track("s1", genre = "Rock & Roll", year = 1985, artist = "Seed One")
        val seed2 =
            track("s2", genre = "Eletrónica; Dance", year = 1992, artist = "Seed Two")
        val profile = deriveMoodProfile(LibraryState(), listOf(seed2, seed1))

        assertEquals(listOf("rock", "dance", "electronic"), profile.genres)
        assertEquals(0.7875, profile.energy!!, 1e-9)
        assertEquals(
            setOf(
                SmartIntent.ENERGETIC,
                SmartIntent.HAPPY,
                SmartIntent.PARTY,
                SmartIntent.WORKOUT,
                SmartIntent.DRIVE,
                SmartIntent.NIGHT,
            ),
            profile.intents,
        )
        assertEquals(setOf(1980, 1990), profile.decades)
        assertEquals(setOf("s1", "s2"), profile.seedIds)

        val reversed = deriveMoodProfile(LibraryState(), listOf(seed1, seed2))
        assertEquals(profile, reversed)
        val duplicateSeed = deriveMoodProfile(LibraryState(), listOf(seed1, seed1))
        assertEquals(0.75, duplicateSeed.energy!!, 1e-9)
        assertEquals(setOf("s1"), duplicateSeed.seedIds)
    }

    @Test
    fun deriveMoodProfileKeepsMissingMetadataNeutralAndUsesAlbumFallback() {
        val missing = track("missing", artist = "No Metadata")
        val missingProfile = deriveMoodProfile(LibraryState(), listOf(missing))
        assertTrue(missingProfile.genres.isEmpty())
        assertNull(missingProfile.energy)
        assertTrue(missingProfile.intents.isEmpty())
        assertTrue(missingProfile.decades.isEmpty())
        assertEquals(setOf("missing"), missingProfile.seedIds)

        val unknown = track("unknown", genre = "Zebra")
        val unknownProfile = deriveMoodProfile(LibraryState(), listOf(unknown))
        assertEquals(listOf("zebra"), unknownProfile.genres)
        assertNull(unknownProfile.energy)
        assertTrue(unknownProfile.intents.isEmpty())
        assertTrue(unknownProfile.decades.isEmpty())

        val albumTrack = track("albumTrack", artist = "Album Artist")
        val state =
            LibraryState(
                tracks = listOf(albumTrack),
                albums = listOf(album("ambientAlbum", year = "1979", genre = "Ambient", tracks = listOf("albumTrack"))),
            )
        val albumProfile = deriveMoodProfile(state, listOf(albumTrack))
        assertEquals(listOf("ambient"), albumProfile.genres)
        assertEquals(0.15, albumProfile.energy!!, 1e-9)
        assertEquals(
            setOf(SmartIntent.CALM, SmartIntent.SLEEP, SmartIntent.FOCUS, SmartIntent.RAINY),
            albumProfile.intents,
        )
        assertEquals(setOf(1970), albumProfile.decades)

        val mix = deriveMoodProfile(LibraryState(), listOf(missing, unknown))
        assertEquals(listOf("zebra"), mix.genres)
        assertNull(mix.energy)
        assertEquals(setOf("missing", "unknown"), mix.seedIds)
    }

    @Test
    fun deriveMoodProfileChangesWithDifferentSeeds() {
        val rock = track("r", genre = "Rock", artist = "Rock Band")
        val ambient = track("a", genre = "Ambient", artist = "Ambient Act")
        val rockProfile = deriveMoodProfile(LibraryState(), listOf(rock))
        val ambientProfile = deriveMoodProfile(LibraryState(), listOf(ambient))
        assertEquals(0.75, rockProfile.energy!!, 1e-9)
        assertEquals(0.15, ambientProfile.energy!!, 1e-9)
        assertTrue(SmartIntent.ENERGETIC in rockProfile.intents)
        assertTrue(SmartIntent.CALM in ambientProfile.intents)
        assertFalse(rockProfile == ambientProfile)
    }

    @Test
    fun continuationRanksMoodAlignedCandidatesSoftlyWithoutHardFilters() {
        val seed = track("seed", title = "Seed", artist = "Seed Artist", genre = "Rock", year = 1980)
        val rock =
            track("rockCand", title = "Rock", artist = "Rock Artist", genre = "Rock", year = 1982)
        val distantRock =
            track(
                "distantRock",
                title = "Distant Rock",
                artist = "Distant Artist",
                genre = "Rock",
                year = 2020,
            )
        val pop = track("popCand", title = "Pop", artist = "Pop Artist", genre = "Pop", year = 1981)
        val ambient =
            track(
                "ambientCand",
                title = "Ambient",
                artist = "Ambient Artist",
                genre = "Ambient",
                year = 1980,
            )
        val neutral =
            track("neutralCand", title = "Unknown", artist = "Neutral Artist", year = 0)
        val state = LibraryState(tracks = listOf(neutral, ambient, pop, distantRock, rock, seed))

        val result =
            SmartMix.continueMood(
                state,
                listOf(seed),
                excludedIds = setOf("seed"),
                options = MoodContinuationOptions(limit = 5),
            )

        assertEquals(
            listOf("rockCand", "distantRock", "popCand", "ambientCand", "neutralCand"),
            ids(result),
        )
        assertEquals(listOf("rock"), result.profile.genres)
        assertFalse("seed" in ids(result))
        assertTrue(result.exhausted)
        assertTrue(result.tracks.any { it.id == "neutralCand" })
        assertTrue(result.tracks.any { it.id == "distantRock" })
    }

    @Test
    fun continuationUsesEnergyIntentAndSoftDecadeProximityRanking() {
        val calmSeed = track("calmSeed", genre = "Ambient", artist = "Calm Seed")
        val ambient = track("ambientCand", genre = "Ambient", artist = "A", year = 1990)
        val classical = track("classicalCand", genre = "Classical", artist = "B", year = 1991)
        val metal = track("metalCand", genre = "Metal", artist = "C", year = 1990)
        val calmState =
            LibraryState(tracks = listOf(metal, classical, ambient, calmSeed))
        val calmResult =
            SmartMix.continueMood(
                calmState,
                listOf(calmSeed),
                excludedIds = setOf("calmSeed"),
                options = MoodContinuationOptions(limit = 3),
            )
        val calmIds = ids(calmResult)
        assertTrue(calmIds.indexOf("ambientCand") < calmIds.indexOf("classicalCand"))
        assertTrue(calmIds.indexOf("classicalCand") < calmIds.indexOf("metalCand"))

        val seed80 = track("seed80", genre = "Rock", artist = "Seed 80", year = 1980)
        val n80 = track("n80", genre = "Rock", artist = "A", year = 1985)
        val n90 = track("n90", genre = "Rock", artist = "B", year = 1995)
        val n20 = track("n20", genre = "Rock", artist = "C", year = 2020)
        val decadeState = LibraryState(tracks = listOf(n20, n90, n80, seed80))
        val decadeResult =
            SmartMix.continueMood(
                decadeState,
                listOf(seed80),
                excludedIds = setOf("seed80"),
                options = MoodContinuationOptions(limit = 3),
            )
        assertEquals(listOf("n80", "n90", "n20"), ids(decadeResult))
    }

    @Test
    fun continuationExcludesQueueIdsDuplicateAliasesArtistsUnavailableAndNonLibrary() {
        val seed =
            track(
                "seed",
                title = "Seed Song",
                artist = "Seed Artist",
                genre = "Rock",
                duration = 201,
            )
        val duplicateRemote =
            track(
                "dupRemote",
                title = "Same",
                artist = "Dup Artist",
                genre = "Rock",
                duration = 200,
                size = 5_000,
            )
        val duplicateLocal =
            track(
                "dupLocal",
                title = "Same",
                artist = "Dup Artist",
                genre = "Rock",
                duration = 200,
                size = 5_000,
                localPath = "/music/dup.mp3",
                available = false,
            )
        val queueId = track("queueId", title = "Queue", artist = "Queue Artist", genre = "Rock")
        val muted = track("mutedTrack", title = "Muted", artist = "  MuTeD  ", genre = "Rock")
        val muted2 = track("mutedTrack2", title = "Muted Two", artist = "MUTED", genre = "Rock")
        val unavailable =
            track("unavailable", title = "Unavailable", artist = "Other", genre = "Rock", available = false)
        val nonLibrary =
            track("nonLibrary", title = "NonLibrary", artist = "Other 2", genre = "Rock", inLibrary = false)
        val localOnly =
            track(
                "localOnly",
                title = "Local",
                artist = "Local Artist",
                genre = "Rock",
                localPath = "/music/local.mp3",
                available = false,
            )
        val allowed = track("allowed", title = "Allowed", artist = "Allowed Artist", genre = "Rock")
        val state =
            LibraryState(
                tracks =
                    listOf(
                        duplicateRemote,
                        duplicateLocal,
                        queueId,
                        muted,
                        muted2,
                        unavailable,
                        nonLibrary,
                        localOnly,
                        allowed,
                        seed,
                    )
            )

        val result =
            SmartMix.continueMood(
                state,
                listOf(seed),
                excludedIds = setOf("dupRemote", "queueId"),
                excludedArtists = setOf(" MUTED "),
                options = MoodContinuationOptions(limit = 10),
            )
        val resultIds = ids(result).toSet()
        assertFalse("seed" in resultIds)
        assertFalse("dupRemote" in resultIds)
        assertFalse("dupLocal" in resultIds)
        assertFalse("queueId" in resultIds)
        assertFalse("mutedTrack" in resultIds)
        assertFalse("mutedTrack2" in resultIds)
        assertFalse("unavailable" in resultIds)
        assertFalse("nonLibrary" in resultIds)
        assertTrue("localOnly" in resultIds)
        assertTrue("allowed" in resultIds)
        assertEquals(2, result.tracks.size)
        assertEquals(result.tracks.size, resultIds.size)
        assertTrue(result.exhausted)
        val groups = result.tracks.map { state.duplicates.key(it.id) }
        assertEquals(groups.size, groups.toSet().size)
    }

    @Test
    fun continuationHideDuplicatesFalseKeepsAliasUnlessDirectlyExcluded() {
        val seed = track("seed", title = "Seed", artist = "Seed Artist", genre = "Rock", duration = 201)
        val remote =
            track("remote", title = "Twin", artist = "Twin Artist", genre = "Rock", duration = 180, size = 4_000)
        val local =
            track(
                "local",
                title = "Twin",
                artist = "Twin Artist",
                genre = "Rock",
                duration = 180,
                size = 4_000,
                localPath = "/music/twin.mp3",
            )
        val state = LibraryState(tracks = listOf(seed, remote, local))

        val visible =
            SmartMix.continueMood(
                state,
                listOf(seed),
                excludedIds = setOf("remote"),
                options = MoodContinuationOptions(limit = 5, hideDuplicates = false),
            )
        assertEquals(setOf("local"), ids(visible).toSet())

        val hidden =
            SmartMix.continueMood(
                state,
                listOf(seed),
                excludedIds = setOf("remote"),
                options = MoodContinuationOptions(limit = 5, hideDuplicates = true),
            )
        assertTrue(hidden.tracks.isEmpty())
        assertTrue(hidden.exhausted)
    }

    @Test
    fun continuationHonorsArtistCapIncludingBlankGroupAndPreservesRankedOrder() {
        val alpha1 = track("a1", title = "Song 1", artist = "Alpha", genre = "Rock")
        val alpha2 = track("a2", title = "Song 2", artist = " alpha ", genre = "Rock")
        val alpha3 = track("a3", title = "Song 3", artist = "ALPHA", genre = "Rock")
        val beta1 = track("b1", title = "Song 1", artist = "Beta", genre = "Rock")
        val beta2 = track("b2", title = "Song 2", artist = "Beta", genre = "Rock")
        val gamma = track("c1", title = "Song 1", artist = "Gamma", genre = "Rock")
        val blank1 = track("u1", title = "Song 1", artist = "", genre = "Rock")
        val blank2 = track("u2", title = "Song 2", artist = "   ", genre = "Rock")
        val seed =
            track("seed", title = "Seed", artist = "Seed Artist", genre = "Rock", duration = 200)
        val state =
            LibraryState(
                tracks = listOf(gamma, beta2, alpha3, blank2, alpha1, beta1, blank1, alpha2, seed)
            )

        val capped =
            SmartMix.continueMood(
                state,
                listOf(seed),
                options = MoodContinuationOptions(limit = 10, maxPerArtist = 2),
            )
        assertEquals(listOf("u1", "u2", "a1", "a2", "b1", "b2", "c1"), ids(capped))
        assertFalse(capped.exhausted)

        val blankCap =
            SmartMix.continueMood(
                state,
                listOf(seed),
                options = MoodContinuationOptions(limit = 10, maxPerArtist = 1),
            )
        assertEquals(listOf("u1", "a1", "b1", "c1"), ids(blankCap))
    }

    @Test
    fun continuationClampsLimitAndHandlesInvalidOptionsSafely() {
        val seed =
            track("seed", title = "Seed", artist = "Seed Artist", genre = "Rock", duration = 200)
        val tracks =
            (1..30).map { index ->
                val suffix = index.toString().padStart(2, '0')
                track("t$suffix", title = "Song $index", artist = "Artist $suffix", genre = "Rock")
            }
        val state = LibraryState(tracks = tracks + seed)

        val defaultResult = SmartMix.continueMood(state, listOf(seed))
        assertEquals(20, defaultResult.tracks.size)
        assertFalse(defaultResult.exhausted)

        val maxResult =
            SmartMix.continueMood(
                state,
                listOf(seed),
                options = MoodContinuationOptions(limit = 100, maxPerArtist = 2),
            )
        assertEquals(25, maxResult.tracks.size)
        assertFalse(maxResult.exhausted)

        val zero = SmartMix.continueMood(state, listOf(seed), options = MoodContinuationOptions(limit = 0))
        assertTrue(zero.tracks.isEmpty())
        assertTrue(zero.exhausted)

        val negative =
            SmartMix.continueMood(state, listOf(seed), options = MoodContinuationOptions(limit = -5))
        assertTrue(negative.tracks.isEmpty())
        assertTrue(negative.exhausted)

        val zeroCap =
            SmartMix.continueMood(
                state,
                listOf(seed),
                options = MoodContinuationOptions(limit = 5, maxPerArtist = 0),
            )
        assertTrue(zeroCap.tracks.isEmpty())
        assertTrue(zeroCap.exhausted)

        val negativeCap =
            SmartMix.continueMood(
                state,
                listOf(seed),
                options = MoodContinuationOptions(limit = 5, maxPerArtist = -2),
            )
        assertTrue(negativeCap.tracks.isEmpty())
        assertTrue(negativeCap.exhausted)
    }

    @Test
    fun continuationArtistCapSkipsDoNotExhaustAndRepeatedCallsConsumePool() {
        val seed = track("seed", title = "Seed", artist = "Seed Artist", genre = "Rock")
        val sameArtist = (1..5).map { index -> track("s$index", title = "Song $index", artist = "Alpha", genre = "Rock") }
        val state = LibraryState(tracks = sameArtist + seed)
        val options = MoodContinuationOptions(limit = 10, maxPerArtist = 2)

        val first = SmartMix.continueMood(state, listOf(seed), options = options)
        assertEquals(2, first.tracks.size)
        assertFalse(first.exhausted)

        val second =
            SmartMix.continueMood(
                state,
                listOf(seed),
                excludedIds = ids(first).toSet(),
                options = options,
            )
        assertEquals(2, second.tracks.size)
        assertFalse(second.exhausted)
        assertTrue(ids(first).intersect(ids(second).toSet()).isEmpty())

        val third =
            SmartMix.continueMood(
                state,
                listOf(seed),
                excludedIds = (ids(first) + ids(second)).toSet(),
                options = options,
            )
        assertEquals(1, third.tracks.size)
        assertTrue(third.exhausted)
        assertEquals(5, (ids(first) + ids(second) + ids(third)).toSet().size)

        val limitCut =
            SmartMix.continueMood(
                LibraryState(
                    tracks =
                        (1..5).map { index ->
                            track("d$index", title = "Song $index", artist = "Artist $index", genre = "Rock")
                        } + seed
                ),
                listOf(seed),
                options = MoodContinuationOptions(limit = 2, maxPerArtist = 10),
            )
        assertEquals(2, limitCut.tracks.size)
        assertFalse(limitCut.exhausted)
    }

    @Test
    fun continuationReportsExhaustedAndHandlesEmptyPools() {
        val t1 = track("t1", title = "Song 1", artist = "Alpha", genre = "Rock")
        val t2 = track("t2", title = "Song 2", artist = "Beta", genre = "Rock")
        val state = LibraryState(tracks = listOf(t1, t2))

        val fewer = SmartMix.continueMood(state, emptyList(), options = MoodContinuationOptions(limit = 3))
        assertEquals(listOf("t1", "t2"), ids(fewer))
        assertTrue(fewer.exhausted)
        assertEquals(
            MoodProfile(emptyList(), null, emptySet(), emptySet(), emptySet()),
            fewer.profile,
        )

        val exact = SmartMix.continueMood(state, emptyList(), options = MoodContinuationOptions(limit = 2))
        assertEquals(2, exact.tracks.size)
        assertTrue(exact.exhausted)

        val emptyLibrary = SmartMix.continueMood(LibraryState(), emptyList())
        assertTrue(emptyLibrary.tracks.isEmpty())
        assertTrue(emptyLibrary.exhausted)

        val excludedAll =
            SmartMix.continueMood(state, emptyList(), excludedIds = setOf("t1", "t2"))
        assertTrue(excludedAll.tracks.isEmpty())
        assertTrue(excludedAll.exhausted)
    }

    @Test
    fun continuationNoRepeatIsDeterministicStableAndIgnoresDate() {
        val seed =
            track("seed", title = "Seed", artist = "Seed Artist", genre = "Rock", duration = 200)
        val pool =
            (1..6).map { index ->
                track(
                    "p$index",
                    title = "Song $index",
                    artist = "Artist $index",
                    genre = "Rock",
                    year = 1980 + index,
                )
            }
        val state = LibraryState(tracks = pool + seed)
        val first =
            SmartMix.continueMood(
                state,
                listOf(seed),
                options = MoodContinuationOptions(limit = 3),
            )
        val repeat =
            SmartMix.continueMood(
                state,
                listOf(seed),
                options = MoodContinuationOptions(limit = 3),
            )
        assertEquals(ids(first), ids(repeat))
        assertEquals(3, first.tracks.size)
        assertEquals(3, ids(first).toSet().size)
        assertFalse(first.exhausted)

        val second =
            SmartMix.continueMood(
                state,
                listOf(seed) + first.tracks,
                excludedIds = setOf("seed") + ids(first),
                options = MoodContinuationOptions(limit = 3),
            )
        assertEquals(3, second.tracks.size)
        assertTrue(second.exhausted)
        assertTrue(ids(first).intersect(ids(second).toSet()).isEmpty())

        val reverseState = LibraryState(tracks = state.tracks.reversed())
        assertEquals(
            ids(first),
            ids(
                SmartMix.continueMood(
                    reverseState,
                    listOf(seed),
                    options = MoodContinuationOptions(limit = 3),
                )
            ),
        )

        val a =
            track(
                "a",
                title = "Same Song",
                artist = "Same Artist",
                genre = "Rock",
                duration = 180,
                date = 1,
            )
        val z =
            track(
                "z",
                title = " same song ",
                artist = "same artist",
                genre = "Rock",
                duration = 181,
                date = 999_999,
            )
        val dateStateForward = LibraryState(tracks = listOf(a, z))
        val dateStateReverse = LibraryState(tracks = listOf(z, a))
        val expected = listOf("a", "z")
        assertEquals(
            expected,
            ids(SmartMix.continueMood(dateStateForward, emptyList(), options = MoodContinuationOptions(limit = 2))),
        )
        assertEquals(
            expected,
            ids(SmartMix.continueMood(dateStateReverse, emptyList(), options = MoodContinuationOptions(limit = 2))),
        )

        val liked =
            track(
                "liked",
                title = "Same Song",
                artist = "Same Artist",
                genre = "Rock",
                duration = 182,
                liked = true,
            )
        val unliked =
            track(
                "unliked",
                title = "Same Song",
                artist = "Same Artist",
                genre = "Rock",
                duration = 183,
            )
        val likedResult =
            SmartMix.continueMood(
                LibraryState(tracks = listOf(unliked, liked)),
                emptyList(),
                options = MoodContinuationOptions(limit = 2),
            )
        assertEquals(listOf("liked", "unliked"), ids(likedResult))
    }

    @Test
    fun appendMoodContinuationPreservesOrderedShuffledReversedAndSnapshotPaths() {
        val ids = listOf("a", "b", "c")
        val paths =
            mapOf(
                "ordered" to listOf(0, 1, 2),
                "shuffled" to listOf(2, 0, 1),
                "reversed" to listOf(2, 1, 0),
            )
        for ((label, path) in paths) {
            val result = appendMoodContinuation(ids, path, listOf("d", "e"))
            assertNotNull(label, result)
            assertEquals(listOf("a", "b", "c", "d", "e"), result!!.ids)
            assertEquals(path + listOf(3, 4), result.path)
            assertEquals(3, result.appendedStartIndex)
            assertEquals(listOf(3, 4), result.appendedIndices)
            assertEquals(result.ids.indices.toList(), result.path.sorted())
        }

        val snapshotIds = listOf("a", "b", "c", "d")
        val snapshotPath = listOf(2, 0, 3, 1)
        val appended = appendMoodContinuation(snapshotIds, snapshotPath, listOf("e", "f"))
        assertNotNull(appended)
        assertEquals(snapshotPath, appended!!.path.take(snapshotIds.size))
        assertEquals(listOf(4, 5), appended.path.drop(snapshotIds.size))
        assertEquals((0..5).toList(), appended.path.sorted())
        assertEquals(4, appended.appendedStartIndex)
        assertEquals(listOf(4, 5), appended.appendedIndices)
        assertEquals(
            appended.ids.indices.toSet(),
            appended.path.chunked(appended.ids.size).single().toSet(),
        )
    }

    @Test
    fun appendMoodContinuationRejectsInvalidExtensionsAndPaths() {
        assertNull(appendMoodContinuation(listOf("a"), listOf(0), emptyList()))
        assertNull(appendMoodContinuation(listOf("a"), listOf(0), listOf("b", " ")))
        assertNull(appendMoodContinuation(listOf("a"), listOf(0), listOf("", "b")))
        assertNull(appendMoodContinuation(listOf("a"), listOf(0), listOf("b", "b")))
        assertNull(appendMoodContinuation(listOf("a"), listOf(0), listOf("a")))
        assertNull(appendMoodContinuation(listOf("a", "b"), listOf(0), listOf("c")))
        assertNull(appendMoodContinuation(listOf("a", "b"), listOf(0, 0), listOf("c")))
        assertNull(appendMoodContinuation(listOf("a", "b"), listOf(0, 2), listOf("c")))
        assertNull(appendMoodContinuation(listOf("a", "b"), listOf(-1, 0), listOf("c")))
        assertNull(appendMoodContinuation(listOf("a", "b"), emptyList(), listOf("c")))
        assertNull(appendMoodContinuation(emptyList(), listOf(0), listOf("a")))
        assertNull(appendMoodContinuation(emptyList(), emptyList(), listOf("a", "a")))
        assertNull(appendMoodContinuation(emptyList(), emptyList(), listOf("a", " ")))
    }

    @Test
    fun appendMoodContinuationSupportsEmptyPathEdgeAndRepeatedExtensions() {
        val empty = appendMoodContinuation(emptyList(), emptyList(), listOf("a", "b"))
        assertNotNull(empty)
        assertEquals(listOf("a", "b"), empty!!.ids)
        assertEquals(listOf(0, 1), empty.path)
        assertEquals(0, empty.appendedStartIndex)
        assertEquals(listOf(0, 1), empty.appendedIndices)

        val originalIds = mutableListOf("a", "b")
        val originalPath = mutableListOf(1, 0)
        val first = appendMoodContinuation(originalIds, originalPath, listOf("c", "d"))
        assertNotNull(first)
        assertEquals(listOf("a", "b"), originalIds)
        assertEquals(listOf(1, 0), originalPath)
        val firstIds = first!!.ids.toList()
        val firstPath = first.path.toList()

        val second = appendMoodContinuation(first.ids, first.path, listOf("e"))
        assertNotNull(second)
        assertEquals(listOf("a", "b", "c", "d", "e"), second!!.ids)
        assertEquals(firstPath, second.path.take(firstPath.size))
        assertEquals(listOf(4), second.path.drop(firstPath.size))
        assertEquals(4, second.appendedStartIndex)
        assertEquals(listOf(4), second.appendedIndices)
        assertEquals(firstIds, first.ids)
        assertEquals(firstPath, first.path)
        assertEquals(second.ids.size, second.path.size)
        assertEquals(second.ids.indices.toSet(), second.path.toSet())

        val third = appendMoodContinuation(second.ids, second.path, listOf("f", "g"))
        assertNotNull(third)
        assertEquals(listOf(5, 6), third!!.appendedIndices)
        assertEquals(5, third.appendedStartIndex)
        assertEquals(second.path, third.path.take(second.path.size))
        assertEquals(third.ids.indices.toSet(), third.path.toSet())
    }

    @Test
    fun queueStartWithMoodContinuationAppendsEvenWhenModeOff() {
        val root = Files.createTempDirectory("mlib-mood-queue").toFile()
        val platform = MoodTestPlatform(root)
        val app = SpotygramApp(platform)
        app.library = Library(platform)
        val seed = track("seed", genre = "Rock", artist = "Seed")
        val candidates =
            (1..4).map { track("c$it", genre = "Rock", artist = "Artist $it") }
        app.library.state.value = LibraryState(tracks = candidates + seed)
        app.changeMoodContinuationMode(MoodContinuationMode.OFF)
        val player = MoodTestPlayer()
        val queue = PlaybackQueue(app, player)
        try {
            runBlocking { delay(100) }
            assertTrue(queue.startWithMoodContinuation(listOf(seed)))
            runBlocking {
                withTimeout(5_000L) {
                    while (
                        queue.moodContinuation.value.busy ||
                            queue.moodContinuation.value.appendedCount == 0
                    )
                        delay(10)
                }
            }
            val state = queue.moodContinuation.value
            assertTrue(state.continuationActive)
            assertFalse(state.promptVisible)
            assertFalse(state.busy)
            assertEquals(4, state.appendedCount)
            assertTrue(state.exhausted)
            assertEquals(listOf("seed", "c1", "c2", "c3", "c4"), queue.snapshot().ids)
            assertEquals(Player.REPEAT_MODE_OFF, player.repeatMode)
            assertEquals(PlaybackMode(PlaybackOrder.ORDERED, Player.REPEAT_MODE_OFF), app.playbackMode.value)
        } finally {
            runBlocking { queue.close().join() }
            app.scope.cancel()
            app.library.close()
            root.deleteRecursively()
        }
    }

    @Test
    fun queuePromptOnlyAppendsAfterConfirmAndDismissSuppressesRetries() {
        val root = Files.createTempDirectory("mlib-mood-prompt").toFile()
        val platform = MoodTestPlatform(root)
        val app = SpotygramApp(platform)
        app.library = Library(platform)
        val seed = track("seed", genre = "Rock", artist = "Seed")
        val candidates =
            (1..3).map { track("c$it", genre = "Rock", artist = "Artist $it") }
        app.library.state.value = LibraryState(tracks = candidates + seed)
        app.changeMoodContinuationMode(MoodContinuationMode.PROMPT)
        val player = MoodTestPlayer()
        val queue = PlaybackQueue(app, player)
        try {
            runBlocking { delay(100) }
            queue.start(
                listOf(seed),
                0,
                PlaybackOrder.ORDERED,
                Player.REPEAT_MODE_OFF,
                persistMode = false,
            )
            runBlocking {
                withTimeout(5_000L) {
                    while (!queue.moodContinuation.value.promptVisible) delay(10)
                }
            }
            assertEquals(listOf("seed"), queue.snapshot().ids)
            queue.confirmMoodContinuation()
            runBlocking {
                withTimeout(5_000L) {
                    while (
                        queue.moodContinuation.value.busy ||
                            queue.moodContinuation.value.appendedCount == 0
                    )
                        delay(10)
                }
            }
            assertEquals(3, queue.moodContinuation.value.appendedCount)
            assertFalse(queue.moodContinuation.value.promptVisible)
            assertEquals(4, queue.snapshot().ids.size)

            val seed2 = track("seed2", genre = "Rock", artist = "Seed")
            queue.start(
                listOf(seed2),
                0,
                PlaybackOrder.ORDERED,
                Player.REPEAT_MODE_OFF,
                persistMode = false,
            )
            runBlocking {
                withTimeout(5_000L) {
                    while (!queue.moodContinuation.value.promptVisible) delay(10)
                }
            }
            queue.dismissMoodPrompt()
            runBlocking { awaitCondition { !queue.moodContinuation.value.busy } }
            assertFalse(queue.moodContinuation.value.promptVisible)
            assertEquals(1, queue.snapshot().ids.size)
            queue.continueMoodNow()
            runBlocking {
                awaitCondition {
                    !queue.moodContinuation.value.busy &&
                        queue.moodContinuation.value.appendedCount == 4
                }
            }
            assertFalse(queue.moodContinuation.value.promptVisible)
            assertEquals(5, queue.snapshot().ids.size)
            assertTrue(queue.moodContinuation.value.exhausted)
        } finally {
            runBlocking { queue.close().join() }
            app.scope.cancel()
            app.library.close()
            root.deleteRecursively()
        }
    }

    @Test
    fun queueModeChangeOffHidesPromptAndReenableTriggersWithoutPlayerEvent() {
        val root = Files.createTempDirectory("mlib-mood-mode-change").toFile()
        val platform = MoodTestPlatform(root)
        val app = SpotygramApp(platform)
        app.library = Library(platform)
        val seed = track("seed", genre = "Rock", artist = "Seed")
        val candidates = (1..3).map { track("c$it", genre = "Rock", artist = "Artist $it") }
        app.library.state.value = LibraryState(tracks = candidates + seed)
        app.changeMoodContinuationMode(MoodContinuationMode.PROMPT)
        val player = MoodTestPlayer()
        val queue = PlaybackQueue(app, player)
        try {
            runBlocking { delay(100) }
            queue.start(
                listOf(seed),
                0,
                PlaybackOrder.ORDERED,
                Player.REPEAT_MODE_OFF,
                persistMode = false,
            )
            runBlocking { awaitCondition { queue.moodContinuation.value.promptVisible } }
            app.changeMoodContinuationMode(MoodContinuationMode.OFF)
            runBlocking {
                awaitCondition {
                    !queue.moodContinuation.value.promptVisible &&
                        !queue.moodContinuation.value.busy &&
                        !queue.moodContinuation.value.continuationActive
                }
            }
            assertEquals(listOf("seed"), queue.snapshot().ids)

            app.changeMoodContinuationMode(MoodContinuationMode.ALWAYS)
            runBlocking {
                awaitCondition {
                    !queue.moodContinuation.value.busy &&
                        queue.moodContinuation.value.appendedCount == 3
                }
            }
            assertEquals(listOf("seed", "c1", "c2", "c3"), queue.snapshot().ids)
            assertTrue(queue.moodContinuation.value.exhausted)
        } finally {
            runBlocking { queue.close().join() }
            app.scope.cancel()
            app.library.close()
            root.deleteRecursively()
        }
    }

    @Test
    fun queueConfirmWhenModeOffDismissesPromptWithoutAppending() {
        val root = Files.createTempDirectory("mlib-mood-confirm-off").toFile()
        val platform = MoodTestPlatform(root)
        val app = SpotygramApp(platform)
        app.library = Library(platform)
        val seed = track("seed", genre = "Rock", artist = "Seed")
        val candidates = (1..3).map { track("c$it", genre = "Rock", artist = "Artist $it") }
        app.library.state.value = LibraryState(tracks = candidates + seed)
        app.changeMoodContinuationMode(MoodContinuationMode.PROMPT)
        val player = MoodTestPlayer()
        val queue = PlaybackQueue(app, player)
        try {
            runBlocking { delay(100) }
            queue.start(
                listOf(seed),
                0,
                PlaybackOrder.ORDERED,
                Player.REPEAT_MODE_OFF,
                persistMode = false,
            )
            runBlocking { awaitCondition { queue.moodContinuation.value.promptVisible } }
            app.changeMoodContinuationMode(MoodContinuationMode.OFF)
            queue.confirmMoodContinuation()
            runBlocking {
                awaitCondition {
                    !queue.moodContinuation.value.promptVisible &&
                        !queue.moodContinuation.value.busy
                }
            }
            assertEquals(listOf("seed"), queue.snapshot().ids)
            assertEquals(0, queue.moodContinuation.value.appendedCount)
        } finally {
            runBlocking { queue.close().join() }
            app.scope.cancel()
            app.library.close()
            root.deleteRecursively()
        }
    }

    @Test
    fun queueConfirmAtEndedAdvancesToFirstAppendedTrack() {
        val root = Files.createTempDirectory("mlib-mood-ended-advance").toFile()
        val platform = MoodTestPlatform(root)
        val app = SpotygramApp(platform)
        app.library = Library(platform)
        val seed = track("seed", genre = "Rock", artist = "Seed")
        val candidates = (1..3).map { track("c$it", genre = "Rock", artist = "Artist $it") }
        app.library.state.value = LibraryState(tracks = candidates + seed)
        app.changeMoodContinuationMode(MoodContinuationMode.PROMPT)
        val player = MoodTestPlayer()
        val queue = PlaybackQueue(app, player)
        try {
            runBlocking { delay(100) }
            queue.start(
                listOf(seed),
                0,
                PlaybackOrder.ORDERED,
                Player.REPEAT_MODE_OFF,
                persistMode = false,
            )
            runBlocking { awaitCondition { queue.moodContinuation.value.promptVisible } }
            player.finishPlaybackToEnded()
            queue.confirmMoodContinuation()
            runBlocking {
                awaitCondition {
                    !queue.moodContinuation.value.busy &&
                        queue.moodContinuation.value.appendedCount == 3 &&
                        queue.snapshot().ids.getOrNull(queue.snapshot().current) == "c1"
                }
            }
            assertEquals("c1", player.currentMediaItem?.mediaId)
            assertEquals(Player.STATE_READY, player.playbackState)
        } finally {
            runBlocking { queue.close().join() }
            app.scope.cancel()
            app.library.close()
            root.deleteRecursively()
        }
    }

    @Test
    fun queuePauseHidesPromptAndResumeShowsItAgain() {
        val root = Files.createTempDirectory("mlib-mood-pause-resume").toFile()
        val platform = MoodTestPlatform(root)
        val app = SpotygramApp(platform)
        app.library = Library(platform)
        val seed = track("seed", genre = "Rock", artist = "Seed")
        val candidates = (1..3).map { track("c$it", genre = "Rock", artist = "Artist $it") }
        app.library.state.value = LibraryState(tracks = candidates + seed)
        app.changeMoodContinuationMode(MoodContinuationMode.PROMPT)
        val player = MoodTestPlayer()
        val queue = PlaybackQueue(app, player)
        try {
            runBlocking { delay(100) }
            queue.start(
                listOf(seed),
                0,
                PlaybackOrder.ORDERED,
                Player.REPEAT_MODE_OFF,
                persistMode = false,
            )
            runBlocking { awaitCondition { queue.moodContinuation.value.promptVisible } }
            player.simulatePause()
            runBlocking {
                awaitCondition {
                    !queue.moodContinuation.value.promptVisible &&
                        !queue.moodContinuation.value.continuationActive
                }
            }
            player.simulateResume()
            runBlocking { awaitCondition { queue.moodContinuation.value.promptVisible } }
        } finally {
            runBlocking { queue.close().join() }
            app.scope.cancel()
            app.library.close()
            root.deleteRecursively()
        }
    }

    @Test
    fun queueRepeatRandomAndExternalGuardsBlockContinuation() {
        val root = Files.createTempDirectory("mlib-mood-guards").toFile()
        val platform = MoodTestPlatform(root)
        val app = SpotygramApp(platform)
        app.library = Library(platform)
        val seed = track("seed", genre = "Rock", artist = "Seed")
        val candidates = (1..3).map { track("c$it", genre = "Rock", artist = "Artist $it") }
        app.library.state.value = LibraryState(tracks = candidates + seed)
        app.changeMoodContinuationMode(MoodContinuationMode.ALWAYS)
        val player = MoodTestPlayer()
        val queue = PlaybackQueue(app, player)
        try {
            runBlocking { delay(100) }
            queue.start(
                listOf(seed),
                0,
                PlaybackOrder.ORDERED,
                Player.REPEAT_MODE_ONE,
                persistMode = false,
            )
            runBlocking { delay(100) }
            assertEquals(0, queue.moodContinuation.value.appendedCount)
            assertEquals(listOf("seed"), queue.snapshot().ids)

            queue.setMode(PlaybackOrder.ORDERED, Player.REPEAT_MODE_ALL)
            runBlocking { delay(100) }
            assertEquals(0, queue.moodContinuation.value.appendedCount)

            queue.setMode(PlaybackOrder.RANDOM, Player.REPEAT_MODE_OFF)
            runBlocking { delay(100) }
            assertEquals(0, queue.moodContinuation.value.appendedCount)

            player.externalMode = true
            queue.setMode(PlaybackOrder.ORDERED, Player.REPEAT_MODE_OFF)
            runBlocking { delay(100) }
            assertEquals(0, queue.moodContinuation.value.appendedCount)

            player.externalMode = false
            queue.select(0)
            runBlocking {
                awaitCondition {
                    !queue.moodContinuation.value.busy &&
                        queue.moodContinuation.value.appendedCount == 3
                }
            }
            assertEquals(4, queue.snapshot().ids.size)
        } finally {
            runBlocking { queue.close().join() }
            app.scope.cancel()
            app.library.close()
            root.deleteRecursively()
        }
    }

    @Test
    fun queueStopSuppressesRetryAndMutationResetsForFreshEvaluation() {
        val root = Files.createTempDirectory("mlib-mood-cancel").toFile()
        val platform = MoodTestPlatform(root)
        val app = SpotygramApp(platform)
        app.library = Library(platform)
        val seed = track("seed", genre = "Rock", artist = "Seed")
        val candidates =
            (1..1000).map { track("c$it", genre = "Rock", artist = "Artist $it") }
        app.library.state.value = LibraryState(tracks = candidates + seed)
        app.changeMoodContinuationMode(MoodContinuationMode.ALWAYS)
        val player = MoodTestPlayer()
        val queue = PlaybackQueue(app, player)
        try {
            runBlocking { delay(100) }
            queue.start(
                listOf(seed),
                0,
                PlaybackOrder.ORDERED,
                Player.REPEAT_MODE_OFF,
                persistMode = false,
            )
            assertTrue(queue.moodContinuation.value.busy)
            queue.cancelMoodContinuation()
            runBlocking {
                awaitCondition {
                    !queue.moodContinuation.value.busy &&
                        !queue.moodContinuation.value.continuationActive
                }
            }
            assertEquals(0, queue.moodContinuation.value.appendedCount)
            assertEquals(listOf("seed"), queue.snapshot().ids)
            assertFalse(queue.moodContinuation.value.exhausted)

            player.finishPlaybackToEnded()
            runBlocking { delay(150) }
            assertEquals(0, queue.moodContinuation.value.appendedCount)

            queue.select(0)
            runBlocking {
                awaitCondition {
                    !queue.moodContinuation.value.busy &&
                        queue.moodContinuation.value.appendedCount == 20
                }
            }
            assertEquals(21, queue.snapshot().ids.size)
        } finally {
            runBlocking { queue.close().join() }
            app.scope.cancel()
            app.library.close()
            root.deleteRecursively()
        }
    }

    @Test
    fun queueExtensionCapStopsFurtherManualExtensions() {
        val root = Files.createTempDirectory("mlib-mood-cap").toFile()
        val platform = MoodTestPlatform(root)
        val app = SpotygramApp(platform)
        app.library = Library(platform)
        val seed = track("seed", genre = "Rock", artist = "Seed")
        val candidates =
            (1..430).map { track("c$it", genre = "Rock", artist = "Artist $it") }
        app.library.state.value = LibraryState(tracks = candidates + seed)
        app.changeMoodContinuationMode(MoodContinuationMode.ALWAYS)
        val player = MoodTestPlayer()
        val queue = PlaybackQueue(app, player)
        try {
            runBlocking { delay(100) }
            queue.start(
                listOf(seed),
                0,
                PlaybackOrder.ORDERED,
                Player.REPEAT_MODE_OFF,
                persistMode = false,
            )
            runBlocking {
                awaitCondition {
                    !queue.moodContinuation.value.busy &&
                        queue.moodContinuation.value.appendedCount == 20
                }
            }
            for (extension in 2..20) {
                queue.continueMoodNow()
                val expected = extension * 20
                runBlocking {
                    awaitCondition {
                        !queue.moodContinuation.value.busy &&
                            queue.moodContinuation.value.appendedCount == expected
                    }
                }
            }
            assertTrue(queue.moodContinuation.value.exhausted)
            assertEquals(400, queue.moodContinuation.value.appendedCount)
            queue.continueMoodNow()
            runBlocking { delay(100) }
            assertEquals(400, queue.moodContinuation.value.appendedCount)
            assertEquals(401, queue.snapshot().ids.size)
        } finally {
            runBlocking { queue.close().join() }
            app.scope.cancel()
            app.library.close()
            root.deleteRecursively()
        }
    }

    @Test
    fun restoredQueueKeepsAppendedTracksAndResetsMoodState() {
        val root = Files.createTempDirectory("mlib-mood-restore").toFile()
        val platform = MoodTestPlatform(root, database = true)
        val app = SpotygramApp(platform)
        app.start()
        runBlocking { app.awaitLibrary() }
        val seed = track("seed", genre = "Rock", artist = "Seed")
        val candidates = (1..3).map { track("c$it", genre = "Rock", artist = "Artist $it") }
        app.library.state.value = LibraryState(tracks = candidates + seed)
        app.changeMoodContinuationMode(MoodContinuationMode.OFF)
        val firstPlayer = MoodTestPlayer()
        val first = PlaybackQueue(app, firstPlayer)
        var firstClosed = false
        try {
            runBlocking { delay(100) }
            assertTrue(first.startWithMoodContinuation(listOf(seed)))
            runBlocking {
                awaitCondition {
                    !first.moodContinuation.value.busy &&
                        first.moodContinuation.value.appendedCount == 3
                }
            }
            val persistedIds = first.snapshot().ids
            assertEquals(listOf("seed", "c1", "c2", "c3"), persistedIds)
            runBlocking { first.close().join() }
            firstClosed = true

            val restored = PlaybackQueue(app, MoodTestPlayer())
            try {
                runBlocking { awaitCondition { restored.snapshot().ids == persistedIds } }
                val snapshot = restored.snapshot()
                assertEquals(persistedIds, snapshot.ids)
                assertEquals(snapshot.ids.indices.toList(), snapshot.order.sorted())
                assertTrue(snapshot.current in snapshot.ids.indices)
                val mood = restored.moodContinuation.value
                assertFalse(mood.promptVisible)
                assertFalse(mood.busy)
                assertFalse(mood.continuationActive)
                assertEquals(0, mood.appendedCount)
                assertFalse(mood.exhausted)
            } finally {
                runBlocking { restored.close().join() }
            }
        } finally {
            if (!firstClosed) runBlocking { first.close().join() }
            app.scope.cancel()
            app.library.close()
            root.deleteRecursively()
        }
    }
    @Test
    fun queueAlwaysProactivelyTopsUpSingleTrackBeforeEndAndNextIsReady() {
        val root = Files.createTempDirectory("mlib-mood-proactive-single").toFile()
        val platform = MoodTestPlatform(root)
        val app = SpotygramApp(platform)
        app.library = Library(platform)
        val seed = track("seed", genre = "Rock", artist = "Seed")
        val candidates = (1..3).map { track("c$it", genre = "Rock", artist = "Artist $it") }
        app.library.state.value = LibraryState(tracks = candidates + seed)
        app.changeMoodContinuationMode(MoodContinuationMode.ALWAYS)
        val player = MoodTestPlayer()
        val queue = PlaybackQueue(app, player)
        try {
            runBlocking { delay(100) }
            queue.start(
                listOf(seed),
                0,
                PlaybackOrder.ORDERED,
                Player.REPEAT_MODE_OFF,
                persistMode = false,
            )
            assertTrue(queue.moodContinuation.value.busy)
            runBlocking {
                awaitCondition {
                    !queue.moodContinuation.value.busy &&
                        queue.moodContinuation.value.appendedCount == 3
                }
            }
            val mood = queue.moodContinuation.value
            assertTrue(mood.continuationActive)
            assertTrue(mood.exhausted)
            assertFalse(mood.promptVisible)
            assertEquals(listOf("seed", "c1", "c2", "c3"), queue.snapshot().ids)
            assertEquals(Player.STATE_READY, player.playbackState)
            assertTrue(player.isPlaying)
            assertTrue(player.autoAdvance())
            runBlocking {
                awaitCondition {
                    val snapshot = queue.snapshot()
                    snapshot.ids.getOrNull(snapshot.current) == "c1"
                }
            }
        } finally {
            runBlocking { queue.close().join() }
            app.scope.cancel()
            app.library.close()
            root.deleteRecursively()
        }
    }

    @Test
    fun queueProactiveTopUpStartsAtSecondOfFourTracksAndRepeatsAtLaterThreshold() {
        val root = Files.createTempDirectory("mlib-mood-proactive-playlist").toFile()
        val platform = MoodTestPlatform(root)
        val app = SpotygramApp(platform)
        app.library = Library(platform)
        val playlist = (1..4).map { track("q$it", genre = "Rock", artist = "Queue $it") }
        val candidates =
            (1..30).map { track("m$it", genre = "Rock", artist = "Artist $it") }
        app.library.state.value = LibraryState(tracks = playlist + candidates)
        app.changeMoodContinuationMode(MoodContinuationMode.ALWAYS)
        val player = MoodTestPlayer()
        val queue = PlaybackQueue(app, player)
        try {
            runBlocking { delay(100) }
            queue.start(
                playlist,
                0,
                PlaybackOrder.ORDERED,
                Player.REPEAT_MODE_OFF,
                persistMode = false,
            )
            runBlocking { delay(150) }
            assertEquals(0, queue.moodContinuation.value.appendedCount)
            assertEquals(4, queue.snapshot().ids.size)

            assertTrue(player.autoAdvance())
            runBlocking {
                awaitCondition {
                    !queue.moodContinuation.value.busy &&
                        queue.moodContinuation.value.appendedCount == 20
                }
            }
            val snapshotAfterFirst = queue.snapshot()
            assertEquals(24, snapshotAfterFirst.ids.size)
            val firstCursor = snapshotAfterFirst.order.indexOf(snapshotAfterFirst.current)
            assertTrue(snapshotAfterFirst.order.size - 1 - firstCursor >= 3)

            queue.select(22)
            runBlocking {
                awaitCondition {
                    !queue.moodContinuation.value.busy &&
                        queue.moodContinuation.value.appendedCount == 30
                }
            }
            val finalSnapshot = queue.snapshot()
            assertEquals(34, finalSnapshot.ids.size)
            assertEquals(finalSnapshot.ids.size, finalSnapshot.ids.toSet().size)
            assertTrue(queue.moodContinuation.value.exhausted)
        } finally {
            runBlocking { queue.close().join() }
            app.scope.cancel()
            app.library.close()
            root.deleteRecursively()
        }
    }

    @Test
    fun queuePromptModeAppearsEarlyOnceAndConfirmStillWorks() {
        val root = Files.createTempDirectory("mlib-mood-proactive-prompt").toFile()
        val platform = MoodTestPlatform(root)
        val app = SpotygramApp(platform)
        app.library = Library(platform)
        val playlist = (1..4).map { track("q$it", genre = "Rock", artist = "Queue $it") }
        val candidates = (1..3).map { track("m$it", genre = "Rock", artist = "Artist $it") }
        app.library.state.value = LibraryState(tracks = playlist + candidates)
        app.changeMoodContinuationMode(MoodContinuationMode.PROMPT)
        val player = MoodTestPlayer()
        val queue = PlaybackQueue(app, player)
        try {
            runBlocking { delay(100) }
            queue.start(
                playlist,
                0,
                PlaybackOrder.ORDERED,
                Player.REPEAT_MODE_OFF,
                persistMode = false,
            )
            runBlocking { delay(150) }
            assertFalse(queue.moodContinuation.value.promptVisible)
            assertEquals(4, queue.snapshot().ids.size)

            assertTrue(player.autoAdvance())
            runBlocking { awaitCondition { queue.moodContinuation.value.promptVisible } }
            assertFalse(queue.moodContinuation.value.busy)
            assertEquals(4, queue.snapshot().ids.size)

            runBlocking { delay(100) }
            assertTrue(player.autoAdvance())
            runBlocking { delay(150) }
            assertTrue(queue.moodContinuation.value.promptVisible)
            assertEquals(4, queue.snapshot().ids.size)

            queue.confirmMoodContinuation()
            runBlocking {
                awaitCondition {
                    !queue.moodContinuation.value.busy &&
                        queue.moodContinuation.value.appendedCount == 3
                }
            }
            assertFalse(queue.moodContinuation.value.promptVisible)
            assertEquals(7, queue.snapshot().ids.size)
            assertTrue(queue.moodContinuation.value.exhausted)
        } finally {
            runBlocking { queue.close().join() }
            app.scope.cancel()
            app.library.close()
            root.deleteRecursively()
        }
    }

    @Test
    fun queueOffModeDoesNoWorkDuringEarlyPlaybackOrTransitions() {
        val root = Files.createTempDirectory("mlib-mood-proactive-off").toFile()
        val platform = MoodTestPlatform(root)
        val app = SpotygramApp(platform)
        app.library = Library(platform)
        val playlist = (1..4).map { track("q$it", genre = "Rock", artist = "Queue $it") }
        val candidates = (1..4).map { track("m$it", genre = "Rock", artist = "Artist $it") }
        app.library.state.value = LibraryState(tracks = playlist + candidates)
        app.changeMoodContinuationMode(MoodContinuationMode.OFF)
        val player = MoodTestPlayer()
        val queue = PlaybackQueue(app, player)
        try {
            runBlocking { delay(100) }
            queue.start(
                playlist,
                1,
                PlaybackOrder.ORDERED,
                Player.REPEAT_MODE_OFF,
                persistMode = false,
            )
            runBlocking { delay(150) }
            assertFalse(queue.moodContinuation.value.busy)
            assertFalse(queue.moodContinuation.value.promptVisible)
            assertEquals(0, queue.moodContinuation.value.appendedCount)
            assertEquals(4, queue.snapshot().ids.size)

            assertTrue(player.autoAdvance())
            runBlocking { delay(150) }
            assertEquals(0, queue.moodContinuation.value.appendedCount)
            assertEquals(4, queue.snapshot().ids.size)
        } finally {
            runBlocking { queue.close().join() }
            app.scope.cancel()
            app.library.close()
            root.deleteRecursively()
        }
    }

    @Test
    fun queuePlaylistGuardsBlockProactiveTopUp() {
        val root = Files.createTempDirectory("mlib-mood-proactive-guards").toFile()
        val platform = MoodTestPlatform(root)
        val app = SpotygramApp(platform)
        app.library = Library(platform)
        val playlist = (1..4).map { track("q$it", genre = "Rock", artist = "Queue $it") }
        val candidates = (1..4).map { track("m$it", genre = "Rock", artist = "Artist $it") }
        app.library.state.value = LibraryState(tracks = playlist + candidates)
        app.changeMoodContinuationMode(MoodContinuationMode.ALWAYS)
        val player = MoodTestPlayer()
        val queue = PlaybackQueue(app, player)
        try {
            runBlocking { delay(100) }
            queue.start(
                playlist,
                1,
                PlaybackOrder.ORDERED,
                Player.REPEAT_MODE_ONE,
                persistMode = false,
            )
            runBlocking { delay(150) }
            assertEquals(0, queue.moodContinuation.value.appendedCount)

            queue.setMode(PlaybackOrder.ORDERED, Player.REPEAT_MODE_ALL)
            runBlocking { delay(150) }
            assertEquals(0, queue.moodContinuation.value.appendedCount)

            queue.setMode(PlaybackOrder.RANDOM, Player.REPEAT_MODE_OFF)
            runBlocking { delay(150) }
            assertEquals(0, queue.moodContinuation.value.appendedCount)

            player.externalMode = true
            queue.setMode(PlaybackOrder.ORDERED, Player.REPEAT_MODE_OFF)
            runBlocking { delay(150) }
            assertEquals(0, queue.moodContinuation.value.appendedCount)

            player.externalMode = false
            queue.select(1)
            runBlocking {
                awaitCondition {
                    !queue.moodContinuation.value.busy &&
                        queue.moodContinuation.value.appendedCount == 4
                }
            }
            assertEquals(8, queue.snapshot().ids.size)
        } finally {
            runBlocking { queue.close().join() }
            app.scope.cancel()
            app.library.close()
            root.deleteRecursively()
        }
    }

    @Test
    fun queueForcedContinuationTopsUpMixPlaylistAndDjMixOverride() {
        val root = Files.createTempDirectory("mlib-mood-proactive-forced-mix").toFile()
        val platform = MoodTestPlatform(root)
        val app = SpotygramApp(platform)
        app.library = Library(platform)
        val seed = track("seed", genre = "Rock", artist = "Seed")
        val candidates = (1..3).map { track("c$it", genre = "Rock", artist = "Artist $it") }
        app.library.state.value =
            LibraryState(
                tracks = candidates + seed,
                playlists = listOf(Playlist(id = 1L, name = "Mix", tracks = emptyList(), mixEnabled = true)),
            )
        app.changeMoodContinuationMode(MoodContinuationMode.OFF)
        val firstPlayer = MoodTestPlayer()
        val first = PlaybackQueue(app, firstPlayer)
        var firstClosed = false
        try {
            runBlocking { delay(100) }
            assertTrue(first.startWithMoodContinuation(listOf(seed), sourcePlaylistId = 1L))
            assertTrue(first.isMixQueueActive())
            runBlocking {
                awaitCondition {
                    !first.moodContinuation.value.busy &&
                        first.moodContinuation.value.appendedCount == 3
                }
            }
            assertEquals(listOf("seed", "c1", "c2", "c3"), first.snapshot().ids)
            runBlocking { first.close().join() }
            firstClosed = true

            val seed2 = track("seed2", genre = "Jazz", artist = "Seed Two")
            val djs = (1..3).map { track("d$it", genre = "Jazz", artist = "DJ $it") }
            app.library.state.value = LibraryState(tracks = djs + seed2)
            val secondPlayer = MoodTestPlayer()
            val second = PlaybackQueue(app, secondPlayer)
            try {
                runBlocking { delay(100) }
                assertTrue(
                    second.startWithMoodContinuation(
                        listOf(seed2),
                        mixOverride = true,
                    )
                )
                assertTrue(second.mixOverride)
                assertTrue(second.isMixQueueActive())
                runBlocking {
                    awaitCondition {
                        !second.moodContinuation.value.busy &&
                            second.moodContinuation.value.appendedCount == 3
                    }
                }
                assertEquals(listOf("seed2", "d1", "d2", "d3"), second.snapshot().ids)
            } finally {
                runBlocking { second.close().join() }
            }
        } finally {
            if (!firstClosed) runBlocking { first.close().join() }
            app.scope.cancel()
            app.library.close()
            root.deleteRecursively()
        }
    }

    @Test
    fun queueAnchorsAreReusedAcrossGenerationsResetOnNewQueueAndFallBackWhenMissing() {
        val root = Files.createTempDirectory("mlib-mood-anchors").toFile()
        val platform = MoodTestPlatform(root)
        val app = SpotygramApp(platform)
        app.library = Library(platform)
        val seed = track("seed", genre = "Rock", artist = "Seed")
        val candidates =
            (1..45).map { track("m$it", genre = "Rock", artist = "Artist $it") }
        val newSeed = track("newSeed", genre = "Jazz", artist = "New Seed")
        app.library.state.value = LibraryState(tracks = candidates + seed + newSeed)
        app.changeMoodContinuationMode(MoodContinuationMode.ALWAYS)
        val player = MoodTestPlayer()
        val queue = PlaybackQueue(app, player)
        try {
            runBlocking { delay(100) }
            queue.start(
                listOf(seed),
                0,
                PlaybackOrder.ORDERED,
                Player.REPEAT_MODE_OFF,
                persistMode = false,
            )
            runBlocking {
                awaitCondition {
                    !queue.moodContinuation.value.busy &&
                        queue.moodContinuation.value.appendedCount == 20
                }
            }
            assertEquals(listOf("seed"), moodAnchors(queue))

            val currentCandidate = queue.snapshot().ids[1]
            queue.select(1)
            queue.continueMoodNow()
            runBlocking {
                awaitCondition {
                    !queue.moodContinuation.value.busy &&
                        queue.moodContinuation.value.appendedCount == 40
                }
            }
            assertEquals(listOf("seed"), moodAnchors(queue))

            app.library.state.value =
                LibraryState(tracks = app.library.state.value.tracks.filter { it.id != "seed" })
            queue.continueMoodNow()
            runBlocking {
                awaitCondition {
                    !queue.moodContinuation.value.busy &&
                        queue.moodContinuation.value.appendedCount > 40
                }
            }
            assertEquals(listOf(currentCandidate), moodAnchors(queue))

            queue.start(
                listOf(newSeed),
                0,
                PlaybackOrder.ORDERED,
                Player.REPEAT_MODE_OFF,
                persistMode = false,
            )
            runBlocking {
                awaitCondition {
                    !queue.moodContinuation.value.busy &&
                        queue.moodContinuation.value.appendedCount > 0
                }
            }
            assertEquals(listOf("newSeed"), moodAnchors(queue))
        } finally {
            runBlocking { queue.close().join() }
            app.scope.cancel()
            app.library.close()
            root.deleteRecursively()
        }
    }

    @Test
    fun queueCrossfadeActiveDefersResultAndRetriesAfterTransition() {
        val root = Files.createTempDirectory("mlib-mood-crossfade-retry").toFile()
        val platform = MoodTestPlatform(root)
        val app = SpotygramApp(platform)
        app.library = Library(platform)
        val seed = track("seed", genre = "Rock", artist = "Seed")
        val candidates =
            (1..500).map { track("m$it", genre = "Rock", artist = "Artist $it") }
        app.library.state.value = LibraryState(tracks = candidates + seed)
        app.changeMoodContinuationMode(MoodContinuationMode.ALWAYS)
        val player = MoodTestPlayer()
        val queue = PlaybackQueue(app, player)
        try {
            runBlocking { delay(100) }
            queue.start(
                listOf(seed),
                0,
                PlaybackOrder.ORDERED,
                Player.REPEAT_MODE_OFF,
                persistMode = false,
            )
            assertTrue(queue.moodContinuation.value.busy)
            app.crossfadeState.value =
                CrossfadeUiState(active = true, phase = CrossfadePhase.CROSSFADING)
            runBlocking {
                awaitCondition {
                    !queue.moodContinuation.value.busy &&
                        !queue.moodContinuation.value.continuationActive
                }
            }
            assertEquals(0, queue.moodContinuation.value.appendedCount)
            assertFalse(queue.moodContinuation.value.exhausted)

            app.crossfadeState.value = CrossfadeUiState.IDLE
            runBlocking {
                awaitCondition {
                    !queue.moodContinuation.value.busy &&
                        queue.moodContinuation.value.appendedCount == 20
                }
            }
            assertEquals(21, queue.snapshot().ids.size)
        } finally {
            runBlocking { queue.close().join() }
            app.scope.cancel()
            app.library.close()
            root.deleteRecursively()
        }
    }

    @Test
    fun queuePausedEarlyTopUpCancelsStaleResultRetainsAppendAndResumes() {
        val root = Files.createTempDirectory("mlib-mood-pause-early").toFile()
        val platform = MoodTestPlatform(root)
        val app = SpotygramApp(platform)
        app.library = Library(platform)
        val seed = track("seed", genre = "Rock", artist = "Seed")
        val candidates =
            (1..500).map { track("m$it", genre = "Rock", artist = "Artist $it") }
        app.library.state.value = LibraryState(tracks = candidates + seed)
        app.changeMoodContinuationMode(MoodContinuationMode.ALWAYS)
        val player = MoodTestPlayer()
        val queue = PlaybackQueue(app, player)
        try {
            runBlocking { delay(100) }
            queue.start(
                listOf(seed),
                0,
                PlaybackOrder.ORDERED,
                Player.REPEAT_MODE_OFF,
                persistMode = false,
            )
            assertTrue(queue.moodContinuation.value.busy)
            player.simulatePause()
            runBlocking {
                awaitCondition {
                    !queue.moodContinuation.value.busy &&
                        !queue.moodContinuation.value.continuationActive
                }
            }
            runBlocking { delay(100) }
            assertEquals(0, queue.moodContinuation.value.appendedCount)
            assertEquals(1, queue.snapshot().ids.size)

            player.simulateResume()
            runBlocking {
                awaitCondition {
                    !queue.moodContinuation.value.busy &&
                        queue.moodContinuation.value.appendedCount == 20
                }
            }
            assertEquals(21, queue.snapshot().ids.size)

            player.simulatePause()
            runBlocking { delay(100) }
            assertEquals(20, queue.moodContinuation.value.appendedCount)
            assertEquals(21, queue.snapshot().ids.size)
            player.simulateResume()
            runBlocking { delay(150) }
            assertEquals(20, queue.moodContinuation.value.appendedCount)
            assertEquals(21, queue.snapshot().ids.size)
        } finally {
            runBlocking { queue.close().join() }
            app.scope.cancel()
            app.library.close()
            root.deleteRecursively()
        }
    }

    @Test
    fun queueEndedAlwaysStartsFirstAppendedTrackCleanly() {
        val root = Files.createTempDirectory("mlib-mood-ended-always").toFile()
        val platform = MoodTestPlatform(root)
        val app = SpotygramApp(platform)
        app.library = Library(platform)
        val seed = track("seed", genre = "Rock", artist = "Seed")
        val candidates = (1..3).map { track("c$it", genre = "Rock", artist = "Artist $it") }
        app.library.state.value = LibraryState(tracks = candidates + seed)
        app.changeMoodContinuationMode(MoodContinuationMode.OFF)
        val player = MoodTestPlayer()
        val queue = PlaybackQueue(app, player)
        try {
            runBlocking { delay(100) }
            queue.start(
                listOf(seed),
                0,
                PlaybackOrder.ORDERED,
                Player.REPEAT_MODE_OFF,
                persistMode = false,
            )
            runBlocking { delay(100) }
            assertEquals(0, queue.moodContinuation.value.appendedCount)
            player.finishPlaybackToEnded()
            app.changeMoodContinuationMode(MoodContinuationMode.ALWAYS)
            runBlocking {
                awaitCondition {
                    !queue.moodContinuation.value.busy &&
                        queue.moodContinuation.value.appendedCount == 3 &&
                        queue.snapshot().ids.getOrNull(queue.snapshot().current) == "c1"
                }
            }
            assertEquals("c1", player.currentMediaItem?.mediaId)
            assertEquals(Player.STATE_READY, player.playbackState)
        } finally {
            runBlocking { queue.close().join() }
            app.scope.cancel()
            app.library.close()
            root.deleteRecursively()
        }
    }
}

private class MoodTestPlayer : Player {
    private val items = mutableListOf<MediaItem>()
    private val listeners = mutableListOf<Player.Listener>()
    private var index = 0
    private var playing = false
    private var ready = false
    private var whenReady = false
    var externalMode = false
    override val isPlaying: Boolean
        get() = playing && ready
    private var position = 0L
    override val playWhenReady: Boolean
        get() = whenReady && ready
    private var state = Player.STATE_IDLE
    override val currentMediaItem: MediaItem?
        get() = items.getOrNull(index)
    override val currentMediaItemIndex: Int
        get() = index
    override val mediaItemCount: Int
        get() = items.size
    override val currentPosition: Long
        get() = position
    override val duration: Long = 180_000L
    override val playbackState: Int
        get() = state
    override val playbackParameters = PlaybackParameters()
    override var repeatMode = Player.REPEAT_MODE_OFF
    override var volume = 1f

    override fun prepare() {
        ready = true
        if (state == Player.STATE_IDLE) state = Player.STATE_READY
    }

    override fun play() {
        ready = true
        playing = true
        whenReady = true
        state = Player.STATE_READY
    }

    override fun pause() {
        playing = false
        whenReady = false
    }

    override fun stop() {
        playing = false
        whenReady = false
        state = Player.STATE_IDLE
    }

    override fun seekTo(position: Long) {
        this.position = position
    }

    override fun seekToDefaultPosition() {
        position = 0
    }

    override fun seekToPreviousMediaItem() = Unit
    override fun seekToNextMediaItem() = Unit
    override fun setPlaybackSpeed(speed: Float) = Unit
    override fun isCommandAvailable(command: Int) = false

    override fun setMediaItems(items: List<MediaItem>, index: Int, position: Long) {
        this.items.clear()
        this.items.addAll(items)
        this.index = index.coerceIn(0, (this.items.size - 1).coerceAtLeast(0))
        this.position = position
    }

    override fun clearMediaItems() {
        items.clear()
        index = 0
    }

    override fun removeMediaItems(from: Int, to: Int) {
        if (from !in 0..items.size || to < from || to > items.size) return
        val removed = to - from
        val oldIndex = index
        items.subList(from, to).clear()
        if (items.isEmpty()) {
            index = 0
            return
        }
        index =
            when {
                oldIndex < from -> oldIndex
                oldIndex < to -> from.coerceAtMost(items.lastIndex)
                else -> (oldIndex - removed).coerceAtMost(items.lastIndex)
            }
    }

    override fun addMediaItem(index: Int, item: MediaItem) {
        val at = index.coerceIn(0, items.size)
        val wasEmpty = items.isEmpty()
        items.add(at, item)
        if (wasEmpty) this.index = 0 else if (at <= this.index) this.index++
        this.index = this.index.coerceIn(0, items.lastIndex)
    }

    override fun isExternalMode(): Boolean = externalMode

    override fun addListener(listener: Player.Listener) {
        listeners.add(listener)
    }

    override fun removeListener(listener: Player.Listener) {
        listeners.remove(listener)
    }

    override fun release() = Unit

    fun finishPlaybackToEnded() {
        playing = false
        ready = true
        whenReady = true
        state = Player.STATE_ENDED
        position = 0
        notifyPlaying(false)
        notifyEvents(Player.EVENT_PLAYBACK_STATE_CHANGED, Player.EVENT_POSITION_DISCONTINUITY)
    }

    fun simulatePause() {
        playing = false
        whenReady = false
        if (state != Player.STATE_ENDED) state = Player.STATE_READY
        notifyPlaying(false)
        notifyEvents(Player.EVENT_PLAYBACK_STATE_CHANGED, Player.EVENT_PLAY_WHEN_READY_CHANGED)
    }

    fun simulateResume() {
        ready = true
        playing = true
        whenReady = true
        state = Player.STATE_READY
        notifyPlaying(true)
        notifyEvents(Player.EVENT_PLAYBACK_STATE_CHANGED, Player.EVENT_PLAY_WHEN_READY_CHANGED)
    }

    fun autoAdvance(): Boolean {
        val next = index + 1
        if (next !in items.indices) return false
        index = next
        position = 0
        state = Player.STATE_READY
        ready = true
        playing = true
        whenReady = true
        listeners.toList().forEach {
            it.onMediaItemTransition(items[index], Player.MEDIA_ITEM_TRANSITION_REASON_AUTO)
        }
        return true
    }

    private fun notifyPlaying(value: Boolean) {
        listeners.toList().forEach { it.onIsPlayingChanged(value) }
    }

    private fun notifyEvents(vararg events: Int) {
        val wrapped = Player.Events(*events)
        listeners.toList().forEach { it.onEvents(this, wrapped) }
    }
}

private class MoodTestPlatform(
    override val filesDir: File,
    private val database: Boolean = false,
) : Platform {
    override val cacheDir = File(filesDir, "cache").apply { mkdirs() }
    override val fullOptics = true
    override val deviceModel = "mood-test"
    override val systemVersion = "test"
    override val locale = Locale.forLanguageTag("en-US")
    override val releaseAbi = "x86_64"
    override val wifi = true
    override val tdlib =
        object : TdClient {
            override fun createClientId() = 1
            override fun send(client: Int, request: String) = Unit
            override fun receive(timeout: Double): String? = null
            override fun execute(request: String): String? = null
        }
    private val preferences = mutableMapOf<String, MoodMemoryPreferences>()

    override fun preferences(name: String): Preferences =
        preferences.getOrPut(name) { MoodMemoryPreferences() }

    override fun string(id: Int, vararg arguments: Any?) = id.toString()

    override fun plural(id: Int, quantity: Int, vararg arguments: Any?) = id.toString()

    override fun openDatabase(
        name: String,
        version: Int,
        create: (SqlDatabase) -> Unit,
        upgrade: (SqlDatabase, Int, Int) -> Unit,
        opened: (SqlDatabase) -> Unit,
    ): SqlDatabase {
        if (!database) error("Not used in mood tests")
        val db = DesktopDatabase(File(filesDir, name))
        try {
            val old = db.rawQuery("PRAGMA user_version", null).use {
                it.moveToFirst()
                it.getInt(0)
            }
            db.transaction {
                if (old == 0) create(this) else if (old < version) upgrade(this, old, version)
                execSQL("PRAGMA user_version=$version")
            }
            opened(db)
            return db
        } catch (error: Throwable) {
            db.close()
            throw error
        }
    }

    override fun databaseKey() = "unused"

    override fun observeNetwork(onType: (String) -> Unit) = AutoCloseable {}

    override fun metadata(path: String, name: String) = AudioMetadata(0)

    override fun openUrl(url: String) = Unit

    override fun personalMessageLink(user: Long, message: Long, account: Long) = ""

    override fun languageSettings(app: SpotygramApp) = Unit

    override fun startDownloads(app: SpotygramApp) = Unit

    override fun stopDownloads(app: SpotygramApp) = Unit

    override fun installer(app: SpotygramApp): UpdateInstallation = error("Not used in mood tests")

    override fun assetName(version: String, abi: String) = ""

    override fun logPlaybackError(code: String) = Unit
}

private class MoodMemoryPreferences : Preferences {
    private val values = mutableMapOf<String, Any?>()

    override fun contains(key: String) = values.containsKey(key)

    override fun getString(key: String, default: String?) = values[key] as? String ?: default

    override fun getBoolean(key: String, default: Boolean) = values[key] as? Boolean ?: default

    override fun getInt(key: String, default: Int) = values[key] as? Int ?: default

    override fun getLong(key: String, default: Long) = values[key] as? Long ?: default

    override fun getFloat(key: String, default: Float) = values[key] as? Float ?: default

    override fun edit(): Preferences.Editor =
        object : Preferences.Editor {
            override fun putString(key: String, value: String?) = apply {
                if (value == null) values.remove(key) else values[key] = value
            }

            override fun putBoolean(key: String, value: Boolean) = apply { values[key] = value }

            override fun putInt(key: String, value: Int) = apply { values[key] = value }

            override fun putLong(key: String, value: Long) = apply { values[key] = value }

            override fun putFloat(key: String, value: Float) = apply { values[key] = value }

            override fun remove(key: String) = apply { values.remove(key) }

            override fun clear() = apply { values.clear() }

            override fun commit() = true

            override fun apply() = Unit
        }
}
