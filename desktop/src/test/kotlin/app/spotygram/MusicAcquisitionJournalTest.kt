package app.spotygram

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MusicAcquisitionJournalTest {
    private fun track(id: String) =
        Track(
            id = id,
            chatId = 10,
            messageId = 20,
            fileId = 123,
            title = "Song",
            artist = "Artist",
            duration = 180,
            size = 1_000,
            source = "GinjMusic",
            date = 1,
            fileKey = "file-key",
        )

    @Test
    fun reviewJournalPersistsFailedTitlesAndForwardedTracks() {
        // ACQ-04: the failed set travels with the review so it can be retried
        // after a process death instead of being lost with the in-memory dialog.
        val forwarded = track("10:20")
        val review =
            PendingReview(
                id = "review-1",
                session =
                    SearchSession(
                        search =
                            AcquisitionSearch(
                                id = "search-1",
                                query = "Album",
                                contentType = AcquisitionContentType.ALBUM,
                                provider = AcquisitionProvider.DEEZER,
                                results = listOf(AcquisitionOption(1, "Album (12 tracks)")),
                                expiresAt = 2_000L,
                            ),
                        botChatId = 99,
                        resultMessageId = 100,
                    ),
                completed =
                    listOf(
                        AcquiredItem(
                            option = AcquisitionOption(1, "Album (12 tracks)"),
                            tracks = listOf(forwarded),
                            importedIds = setOf(forwarded.id),
                        ),
                    ),
                destinationChoice = ChatChoice(10, "GinjMusic"),
                destinationTitle = "GinjMusic",
                jobId = "job-1",
                pending =
                    PendingAcquisitionJob(
                        query = "Album",
                        contentType = AcquisitionContentType.ALBUM,
                        provider = AcquisitionProvider.DEEZER,
                        selectedTitles = listOf("Album (12 tracks)"),
                        destinationChatId = 10,
                        telegramUserId = 5,
                    ),
                botTurnFinished = true,
                failedTitles = listOf("Missing Edition"),
            )

        val decoded = AcquisitionJournal.decodeReview(AcquisitionJournal.encodeReview(review).toString())

        assertNotNull(decoded)
        assertEquals("review-1", decoded!!.id)
        assertEquals("job-1", decoded.jobId)
        assertEquals(10L, decoded.destinationChoice.id)
        assertEquals("GinjMusic", decoded.destinationTitle)
        assertEquals(10L, decoded.pending.destinationChatId)
        assertEquals(listOf("Album (12 tracks)"), decoded.pending.selectedTitles)
        assertEquals(listOf("Missing Edition"), decoded.failedTitles)
        assertEquals(1, decoded.completed.size)
        assertEquals(forwarded.id, decoded.completed.single().tracks.single().id)
        assertEquals(setOf(forwarded.id), decoded.completed.single().importedIds)
        // TDLib file ids are scoped to a client lifetime and must be rebound.
        assertEquals(0, decoded.completed.single().tracks.single().fileId)
    }

    @Test
    fun deletionIsConfirmedOnlyByAnOkResponse() {
        // ACQ-03: an error object must never be treated as a successful deletion.
        assertTrue(AcquisitionJournal.deletionConfirmed(JSONObject().put("@type", "ok")))
        assertFalse(
            AcquisitionJournal.deletionConfirmed(
                JSONObject().put("@type", "error").put("message", "not enough rights"),
            )
        )
    }

    private fun job(id: String, status: AcquisitionJobStatus) =
        AcquisitionJob(
            id = id,
            query = "Query",
            contentType = AcquisitionContentType.TRACK,
            provider = AcquisitionProvider.DEEZER,
            destinationChatId = 10,
            destinationTitle = "GinjMusic",
            status = status,
            createdAt = 1,
            updatedAt = 1,
            items = emptyList(),
        )

    @Test
    fun startupKeepsQueuedJobsAndReconcilesOnlyInFlightJobs() {
        val reconciled =
            reconcileStaleJobs(
                listOf(
                    job("queued", AcquisitionJobStatus.QUEUED),
                    job("running", AcquisitionJobStatus.RUNNING),
                    job("forwarding", AcquisitionJobStatus.FORWARDING),
                    job("completed", AcquisitionJobStatus.COMPLETED),
                ),
                reviewJobId = "running",
            ) { "reason-$it" }
                .associateBy { it.id }

        assertEquals(AcquisitionJobStatus.QUEUED, reconciled.getValue("queued").status)
        assertEquals(AcquisitionJobStatus.PARTIAL, reconciled.getValue("running").status)
        assertEquals(AcquisitionJobStatus.PARTIAL, reconciled.getValue("forwarding").status)
        assertEquals(AcquisitionJobStatus.COMPLETED, reconciled.getValue("completed").status)
        assertEquals(
            "reason-${R.string.acq_review_pending}",
            reconciled.getValue("running").error,
        )
        assertEquals("reason-${R.string.acq_partial}", reconciled.getValue("forwarding").error)
    }

    @Test
    fun reviewHandoffWritesRetryAndRemovesReviewInOneCommit() {
        val prefs = JournalPreferences()
        prefs.edit().putString("review", "old-review").putString("pending", "old-job").commit()
        prefs.commits = 0
        val retry =
            PendingAcquisitionJob(
                query = "Query",
                contentType = AcquisitionContentType.TRACK,
                provider = AcquisitionProvider.DEEZER,
                selectedTitles = listOf("Retry me"),
                destinationChatId = 10,
                telegramUserId = 5,
            )

        assertTrue(AcquisitionJournal.handoff(prefs.edit(), "review", "pending", retry))

        assertEquals(1, prefs.commits)
        assertFalse(prefs.contains("review"))
        val decoded =
            AcquisitionJournal.decodePendingJob(JSONObject(prefs.getString("pending", null)!!))
        assertEquals(listOf("Retry me"), decoded.selectedTitles)
    }

    @Test
    fun failedReviewHandoffLeavesReviewAndPendingJobUntouched() {
        val prefs = JournalPreferences()
        prefs.edit().putString("review", "old-review").putString("pending", "old-job").commit()
        prefs.failCommit = true
        prefs.commits = 0
        val retry =
            PendingAcquisitionJob(
                query = "Query",
                contentType = AcquisitionContentType.TRACK,
                provider = AcquisitionProvider.DEEZER,
                selectedTitles = listOf("Retry me"),
                destinationChatId = 10,
                telegramUserId = 5,
            )

        assertFalse(AcquisitionJournal.handoff(prefs.edit(), "review", "pending", retry))

        assertEquals(1, prefs.commits)
        assertEquals("old-review", prefs.getString("review", null))
        assertEquals("old-job", prefs.getString("pending", null))
    }
}

private class JournalPreferences : Preferences {
    val values = mutableMapOf<String, Any?>()
    var commits = 0
    var failCommit = false

    override fun contains(key: String) = values.containsKey(key)
    override fun getString(key: String, default: String?) = values[key] as? String ?: default
    override fun getBoolean(key: String, default: Boolean) = values[key] as? Boolean ?: default
    override fun getInt(key: String, default: Int) = values[key] as? Int ?: default
    override fun getLong(key: String, default: Long) = values[key] as? Long ?: default
    override fun getFloat(key: String, default: Float) = values[key] as? Float ?: default

    override fun edit(): Preferences.Editor = object : Preferences.Editor {
        private val ops = mutableMapOf<String, Any?>()
        private val removes = mutableSetOf<String>()

        override fun putString(key: String, value: String?) = apply {
            if (value == null) {
                removes += key
                ops.remove(key)
            } else {
                ops[key] = value
            }
        }
        override fun putBoolean(key: String, value: Boolean) = apply { ops[key] = value }
        override fun putInt(key: String, value: Int) = apply { ops[key] = value }
        override fun putLong(key: String, value: Long) = apply { ops[key] = value }
        override fun putFloat(key: String, value: Float) = apply { ops[key] = value }
        override fun remove(key: String) = apply { removes += key; ops.remove(key) }
        override fun clear() = apply { removes += values.keys; ops.clear() }
        override fun commit(): Boolean {
            commits++
            if (failCommit) return false
            removes.forEach(values::remove)
            ops.forEach { (key, value) -> values[key] = value }
            return true
        }
        override fun apply() = Unit
    }
}
