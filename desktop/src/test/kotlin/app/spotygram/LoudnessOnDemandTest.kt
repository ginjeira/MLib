package app.spotygram

import java.io.File
import java.nio.file.Files
import java.util.Locale
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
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

class LoudnessOnDemandTest {
    @Test
    fun completeCacheIsAnalyzedLinkedAndDeduped() {
        val started = CountDownLatch(1)
        val release = CountDownLatch(1)
        val calls = AtomicInteger()
        withApp(
            analyzer = {
                started.countDown()
                release.await(5, TimeUnit.SECONDS)
                calls.incrementAndGet()
                analysis()
            }
        ) { app, root ->
            app.changeLoudnessMode(LoudnessMode.MEASURED)
            val cached = File(root, "cache.mp3").apply { writeBytes(byteArrayOf(1, 2, 3, 4)) }
            val track = track(fileId = 7, fileKey = "cache-key")
            app.library.state.value = LibraryState(tracks = listOf(track))
            app.telegram.files[7] = state(7, cached, complete = true)

            app.requestTrackLoudness(track.id)
            assertTrue(started.await(5, TimeUnit.SECONDS))
            app.requestTrackLoudness(track.id)
            release.countDown()

            val store = app.library.loudnessStore()
            awaitReady(store, "fk:cache-key")

            assertEquals(1, calls.get())
            val record = store.track("fk:cache-key")
            assertNotNull(record)
            assertEquals(LoudnessStatus.READY, record!!.status)
            assertEquals(-20.0, record.lufs!!, 0.001)
            assertEquals("fk:cache-key", store.contentKeyForTrack(track.id))
        }
    }

    @Test
    fun partialCacheFileIsNotAnalyzedOrStored() {
        val calls = AtomicInteger()
        withApp(
            analyzer = {
                calls.incrementAndGet()
                analysis()
            }
        ) { app, root ->
            app.changeLoudnessMode(LoudnessMode.MEASURED)
            val growing = File(root, "growing.mp3").apply { writeBytes(byteArrayOf(1)) }
            val track = track(fileId = 7, fileKey = "partial-key")
            app.library.state.value = LibraryState(tracks = listOf(track))
            app.telegram.files[7] = state(7, growing, complete = false)

            app.ensureTrackLoudness(track.id)

            assertEquals(0, calls.get())
            assertNull(app.library.loudnessStore().track("fk:partial-key"))
        }
    }

    @Test
    fun existingReadyRecordIsLinkedWithoutAnalyzing() {
        val calls = AtomicInteger()
        withApp(
            analyzer = {
                calls.incrementAndGet()
                analysis()
            }
        ) { app, root ->
            app.changeLoudnessMode(LoudnessMode.MEASURED)
            val cached = File(root, "ready.mp3").apply { writeBytes(byteArrayOf(1, 2, 3)) }
            val track = track(fileId = 7, fileKey = "ready-key")
            app.library.state.value = LibraryState(tracks = listOf(track))
            app.telegram.files[7] = state(7, cached, complete = true)
            app.library.saveLoudness(
                LoudnessTrackRecord(
                    contentKey = "fk:ready-key",
                    fileKey = "ready-key",
                    sourceSize = cached.length(),
                    sourceMtime = cached.lastModified(),
                    lufs = -14.0,
                    truePeakDbtp = -2.0,
                    status = LoudnessStatus.READY,
                    analysisVersion = LOUDNESS_ANALYSIS_VERSION,
                ),
            )

            assertFalse(app.ensureTrackLoudness(track.id))

            assertEquals(0, calls.get())
            assertEquals(
                "fk:ready-key",
                app.library.loudnessStore().contentKeyForTrack(track.id),
            )
            assertEquals(-14.0, app.library.loudnessStore().track("fk:ready-key")!!.lufs!!, 0.001)
        }
    }

    @Test
    fun payloadKeyedReuseSkipsMtimeAndStillLinks() {
        val calls = AtomicInteger()
        withApp(
            analyzer = {
                calls.incrementAndGet()
                analysis()
            }
        ) { app, root ->
            app.changeLoudnessMode(LoudnessMode.MEASURED)
            val cached = File(root, "reuse.mp3").apply { writeBytes(byteArrayOf(1, 2, 3)) }
            val track = track(fileId = 7, fileKey = "reuse-key")
            app.library.state.value = LibraryState(tracks = listOf(track))
            app.telegram.files[7] = state(7, cached, complete = true)
            app.library.saveLoudness(
                LoudnessTrackRecord(
                    contentKey = "fk:reuse-key",
                    fileKey = "reuse-key",
                    sourceSize = cached.length(),
                    sourceMtime = cached.lastModified() - 10_000,
                    lufs = -14.0,
                    truePeakDbtp = -2.0,
                    status = LoudnessStatus.READY,
                    analysisVersion = LOUDNESS_ANALYSIS_VERSION,
                ),
            )

            app.ensureTrackLoudness(track.id)

            assertEquals(0, calls.get())
            assertEquals(
                "fk:reuse-key",
                app.library.loudnessStore().contentKeyForTrack(track.id),
            )
            assertEquals(-14.0, app.library.loudnessStore().track("fk:reuse-key")!!.lufs!!, 0.001)
        }
    }

    @Test
    fun replayGainModeNeverAnalyzesOnDemand() {
        val calls = AtomicInteger()
        withApp(
            analyzer = {
                calls.incrementAndGet()
                analysis()
            }
        ) { app, root ->
            app.changeLoudnessMode(LoudnessMode.REPLAYGAIN)
            val cached = File(root, "replay.mp3").apply { writeBytes(byteArrayOf(1, 2, 3)) }
            val track = track(fileId = 7, fileKey = "replay-key")
            app.library.state.value = LibraryState(tracks = listOf(track))
            app.telegram.files[7] = state(7, cached, complete = true)

            app.ensureTrackLoudness(track.id)
            app.requestTrackLoudness(track.id)

            assertEquals(0, calls.get())
            assertNull(app.library.loudnessStore().track("fk:replay-key"))
        }
    }

    @Test
    fun runningBulkJobDoesNotStarveOnDemandStream() {
        val calls = AtomicInteger()
        withApp(
            analyzer = {
                calls.incrementAndGet()
                analysis()
            }
        ) { app, root ->
            app.changeLoudnessMode(LoudnessMode.MEASURED)
            val cached = File(root, "stream.mp3").apply { writeBytes(byteArrayOf(1, 2, 3)) }
            val track = track(fileId = 7, fileKey = "stream-bulk-key")
            app.library.state.value = LibraryState(tracks = listOf(track))
            app.telegram.files[7] = state(7, cached, complete = true)
            app.loudnessJob.value = LoudnessJobState.Running(done = 0, total = 1, currentTitle = "bulk")

            app.requestTrackLoudness(track.id)

            awaitReady(app.library.loudnessStore(), "fk:stream-bulk-key")
            assertEquals(1, calls.get())
        }
    }

    @Test
    fun unsupportedPlatformDoesNotCreateRecords() {
        val calls = AtomicInteger()
        withApp(
            supported = false,
            analyzer = {
                calls.incrementAndGet()
                analysis()
            }
        ) { app, root ->
            app.changeLoudnessMode(LoudnessMode.MEASURED)
            val cached = File(root, "cache.mp3").apply { writeBytes(byteArrayOf(1, 2, 3)) }
            val track = track(fileId = 7, fileKey = "unsupported-key")
            app.library.state.value = LibraryState(tracks = listOf(track))
            app.telegram.files[7] = state(7, cached, complete = true)

            app.ensureTrackLoudness(track.id)
            app.requestTrackLoudness(track.id)

            assertEquals(0, calls.get())
            assertNull(app.library.loudnessStore().track("fk:unsupported-key"))
            assertTrue(app.library.loudnessCounts().values.all { it == 0 })
        }
    }

    @Test
    fun currentUnsupportedRecordIsTerminalAndLinkedWithoutAnalyzing() {
        val calls = AtomicInteger()
        withApp(
            analyzer = {
                calls.incrementAndGet()
                analysis()
            }
        ) { app, root ->
            app.changeLoudnessMode(LoudnessMode.MEASURED)
            val cached = File(root, "terminal.mp3").apply { writeBytes(byteArrayOf(1, 2, 3)) }
            val track = track(fileId = 7, fileKey = "terminal-key")
            app.library.state.value = LibraryState(tracks = listOf(track))
            app.telegram.files[7] = state(7, cached, complete = true)
            app.library.saveLoudness(
                LoudnessTrackRecord(
                    contentKey = "fk:terminal-key",
                    fileKey = "terminal-key",
                    sourceSize = cached.length(),
                    sourceMtime = cached.lastModified(),
                    status = LoudnessStatus.UNSUPPORTED,
                    analysisVersion = LOUDNESS_ANALYSIS_VERSION,
                ),
            )

            assertFalse(app.ensureTrackLoudness(track.id))

            assertEquals(0, calls.get())
            assertEquals(
                "fk:terminal-key",
                app.library.loudnessStore().contentKeyForTrack(track.id),
            )
            assertEquals(
                LoudnessStatus.UNSUPPORTED,
                app.library.loudnessStore().track("fk:terminal-key")!!.status,
            )
        }
    }

    @Test
    fun currentErrorRecordIsRetriedThenUpgradesToReady() {
        val calls = AtomicInteger()
        withApp(
            analyzer = {
                calls.incrementAndGet()
                analysis()
            }
        ) { app, root ->
            app.changeLoudnessMode(LoudnessMode.MEASURED)
            val cached = File(root, "terminal-error.mp3").apply { writeBytes(byteArrayOf(1, 2, 3)) }
            val track = track(fileId = 7, fileKey = "terminal-error-key")
            app.library.state.value = LibraryState(tracks = listOf(track))
            app.telegram.files[7] = state(7, cached, complete = true)
            app.library.saveLoudness(
                LoudnessTrackRecord(
                    contentKey = "fk:terminal-error-key",
                    fileKey = "terminal-error-key",
                    sourceSize = cached.length(),
                    sourceMtime = cached.lastModified(),
                    status = LoudnessStatus.ERROR,
                    analysisVersion = LOUDNESS_ANALYSIS_VERSION,
                ),
            )

            assertTrue(app.ensureTrackLoudness(track.id))
            assertEquals(1, calls.get())
            val record = app.library.loudnessStore().track("fk:terminal-error-key")!!
            assertEquals(LoudnessStatus.READY, record.status)
            assertEquals(-20.0, record.lufs!!, 0.001)
        }
    }

    @Test
    fun albumRefreshWritesOnlyWhenAggregateChanges() {
        withApp(
            analyzer = {
                analysis()
            }
        ) { app, _ ->
            app.changeLoudnessMode(LoudnessMode.MEASURED)
            val track = track(fileId = 7, fileKey = "album-track")
            app.library.state.value =
                LibraryState(
                    tracks = listOf(track),
                    albums = listOf(album("album-1", track.id)),
                )
            fun saveRecord(lufs: Double, sourceSize: Long = track.size) {
                app.library.saveLoudness(
                    LoudnessTrackRecord(
                        contentKey = "fk:album-track",
                        fileKey = "album-track",
                        sourceSize = sourceSize,
                        lufs = lufs,
                        truePeakDbtp = -2.0,
                        status = LoudnessStatus.READY,
                        analysisVersion = LOUDNESS_ANALYSIS_VERSION,
                    ),
                )
                app.library.loudnessStore().linkTrack(track.id, "fk:album-track")
            }

            saveRecord(-20.0)
            assertTrue(app.refreshAlbumLoudness("album-1"))
            val first = app.library.loudnessAlbum("album-1")!!
            assertEquals(-20.0, first.lufs!!, 0.001)

            assertFalse(app.refreshAlbumLoudness("album-1"))
            assertEquals(first.analyzedAt, app.library.loudnessAlbum("album-1")!!.analyzedAt)

            saveRecord(-10.0)
            assertTrue(app.refreshAlbumLoudness("album-1"))
            assertEquals(-10.0, app.library.loudnessAlbum("album-1")!!.lufs!!, 0.001)

            saveRecord(-10.0, sourceSize = track.size + 1)
            assertTrue(app.refreshAlbumLoudness("album-1"))
        }
    }

    @Test
    fun bulkJobPersistsEnvelopeForLinkedTrack() {
        val envelope =
            TrackEnvelopeSummary(
                headSilenceMs = 120L,
                headAttackMs = 80L,
                tailSilenceMs = 500L,
                tailFadeMs = 900L,
                bodyRmsDbfs = -16.5,
                durationMs = 180_000L,
            )
        withApp(
            analyzer = { analysis().copy(envelope = envelope) }
        ) { app, root ->
            app.changeLoudnessMode(LoudnessMode.MEASURED)
            val cached = File(root, "bulk.mp3").apply { writeBytes(byteArrayOf(1, 2, 3, 4)) }
            val track =
                track(fileId = 7, fileKey = "bulk-key").copy(
                    path = cached.path,
                    size = cached.length(),
                )
            app.library.state.value = LibraryState(tracks = listOf(track))

            app.runLoudnessJob(setOf(track.id))

            assertEquals(
                LoudnessStatus.READY,
                app.library.loudnessStore().track("fk:bulk-key")?.status,
            )
            val stored = app.library.crossfadeEnvelopeStore.get(track.id)
            assertNotNull(stored)
            assertEquals("bulk-key", stored!!.fileKey)
            assertEquals(cached.length(), stored.sourceSize)
            assertEquals(cached.lastModified(), stored.sourceMtime)
            assertEquals(envelope, stored.summary)
            assertEquals(envelope, app.cachedCrossfadeEnvelope(track.id))
        }
    }

    @Test
    fun requireEnvelopeRedecodesReadyRecordMissingEnvelopeOnce() {
        val calls = AtomicInteger()
        val envelope =
            TrackEnvelopeSummary(
                tailSilenceMs = 750L,
                tailFadeMs = 1_250L,
                bodyRmsDbfs = -15.0,
                durationMs = 180_000L,
            )
        withApp(
            analyzer = {
                calls.incrementAndGet()
                analysis().copy(envelope = envelope)
            }
        ) { app, root ->
            app.changeLoudnessMode(LoudnessMode.MEASURED)
            val cached = File(root, "ready-envelope.mp3").apply { writeBytes(byteArrayOf(1, 2, 3)) }
            val track =
                track(fileId = 7, fileKey = "ready-envelope").copy(size = cached.length())
            app.library.state.value = LibraryState(tracks = listOf(track))
            app.telegram.files[7] = state(7, cached, complete = true)
            app.library.saveLoudness(
                LoudnessTrackRecord(
                    contentKey = "fk:ready-envelope",
                    fileKey = "ready-envelope",
                    sourceSize = cached.length(),
                    sourceMtime = cached.lastModified(),
                    lufs = -14.0,
                    truePeakDbtp = -2.0,
                    status = LoudnessStatus.READY,
                    analysisVersion = LOUDNESS_ANALYSIS_VERSION,
                ),
            )

            assertTrue(app.ensureTrackLoudness(track.id, requireEnvelope = true))
            assertEquals(1, calls.get())
            assertEquals(
                LoudnessStatus.READY,
                app.library.loudnessStore().track("fk:ready-envelope")?.status,
            )
            assertEquals(envelope, app.cachedCrossfadeEnvelope(track.id))
            assertNotNull(app.library.crossfadeEnvelopeStore.get(track.id))

            assertFalse(app.ensureTrackLoudness(track.id, requireEnvelope = true))
            assertEquals(1, calls.get())
        }
    }

    @Test
    fun measuredEnvelopeRequestUsesSingleLoudnessDecodeAndSavesBoth() {
        val calls = AtomicInteger()
        val envelope =
            TrackEnvelopeSummary(
                headSilenceMs = 100L,
                tailSilenceMs = 400L,
                tailFadeMs = 800L,
                bodyRmsDbfs = -17.0,
                durationMs = 180_000L,
            )
        withApp(
            analyzer = {
                calls.incrementAndGet()
                analysis().copy(envelope = envelope)
            }
        ) { app, root ->
            app.changeLoudnessMode(LoudnessMode.MEASURED)
            val cached = File(root, "measured-envelope.mp3").apply { writeBytes(byteArrayOf(5, 6, 7)) }
            val track =
                track(fileId = 7, fileKey = "measured-envelope").copy(size = cached.length())
            app.library.state.value = LibraryState(tracks = listOf(track))
            app.telegram.files[7] = state(7, cached, complete = true)
            app.library.saveLoudness(
                LoudnessTrackRecord(
                    contentKey = "fk:measured-envelope",
                    fileKey = "measured-envelope",
                    sourceSize = cached.length(),
                    sourceMtime = cached.lastModified(),
                    lufs = -14.0,
                    truePeakDbtp = -2.0,
                    status = LoudnessStatus.READY,
                    analysisVersion = LOUDNESS_ANALYSIS_VERSION,
                ),
            )

            app.requestCrossfadeEnvelope(track.id)
            awaitEnvelope(app, track.id)

            assertEquals(1, calls.get())
            assertEquals(envelope, app.cachedCrossfadeEnvelope(track.id))
            assertEquals(
                LoudnessStatus.READY,
                app.library.loudnessStore().track("fk:measured-envelope")?.status,
            )
            assertNotNull(app.library.crossfadeEnvelopeStore.get(track.id))
        }
    }

    @Test
    fun inFlightLoudnessRequestSavesEnvelopeForConcurrentCrossfadeRequest() {
        val started = CountDownLatch(1)
        val release = CountDownLatch(1)
        val calls = AtomicInteger()
        val envelope =
            TrackEnvelopeSummary(
                tailSilenceMs = 300L,
                tailFadeMs = 700L,
                bodyRmsDbfs = -16.0,
                durationMs = 180_000L,
            )
        withApp(
            analyzer = {
                started.countDown()
                release.await(5, TimeUnit.SECONDS)
                calls.incrementAndGet()
                analysis().copy(envelope = envelope)
            }
        ) { app, root ->
            app.changeLoudnessMode(LoudnessMode.MEASURED)
            val cached = File(root, "inflight.mp3").apply { writeBytes(byteArrayOf(9, 8, 7)) }
            val track = track(fileId = 7, fileKey = "inflight").copy(size = cached.length())
            app.library.state.value = LibraryState(tracks = listOf(track))
            app.telegram.files[7] = state(7, cached, complete = true)

            app.requestTrackLoudness(track.id)
            assertTrue(started.await(5, TimeUnit.SECONDS))
            app.requestCrossfadeEnvelope(track.id)
            release.countDown()

            awaitReady(app.library.loudnessStore(), "fk:inflight")
            awaitEnvelope(app, track.id)
            assertEquals(1, calls.get())
            assertEquals(envelope, app.cachedCrossfadeEnvelope(track.id))
        }
    }

    @Test
    fun envelopeRequestRetriesAfterBusyLoudnessFinishesWithoutEnvelope() {
        val started = CountDownLatch(1)
        val release = CountDownLatch(1)
        val calls = AtomicInteger()
        val envelope =
            TrackEnvelopeSummary(
                tailSilenceMs = 350L,
                tailFadeMs = 750L,
                bodyRmsDbfs = -17.0,
                durationMs = 180_000L,
            )
        withApp(
            analyzer = {
                val call = calls.incrementAndGet()
                if (call == 1) {
                    started.countDown()
                    release.await(5, TimeUnit.SECONDS)
                    analysis()
                } else {
                    analysis().copy(envelope = envelope)
                }
            }
        ) { app, root ->
            app.changeLoudnessMode(LoudnessMode.MEASURED)
            val cached = File(root, "retry.mp3").apply { writeBytes(byteArrayOf(1, 2, 3)) }
            val track = track(fileId = 7, fileKey = "retry").copy(size = cached.length())
            app.library.state.value = LibraryState(tracks = listOf(track))
            app.telegram.files[7] = state(7, cached, complete = true)

            app.requestTrackLoudness(track.id)
            assertTrue(started.await(5, TimeUnit.SECONDS))
            app.requestCrossfadeEnvelope(track.id)
            app.requestCrossfadeEnvelope(track.id)
            release.countDown()

            awaitReady(app.library.loudnessStore(), "fk:retry")
            assertEquals(envelope, awaitEnvelope(app, track.id))
            delay(100)
            assertEquals(2, calls.get())
        }
    }

    @Test
    fun nonMeasuredEnvelopeRequestUsesEnvelopeAnalyzerWithoutLoudnessRecords() {
        val loudnessCalls = AtomicInteger()
        val envelopeCalls = AtomicInteger()
        val envelope =
            TrackEnvelopeSummary(
                headSilenceMs = 50L,
                tailSilenceMs = 250L,
                tailFadeMs = 500L,
                bodyRmsDbfs = -14.0,
                durationMs = 180_000L,
            )
        withApp(
            supported = true,
            analyzer = {
                loudnessCalls.incrementAndGet()
                analysis()
            },
            envelopeAnalyzer = {
                envelopeCalls.incrementAndGet()
                envelope
            },
        ) { app, root ->
            app.changeLoudnessMode(LoudnessMode.REPLAYGAIN)
            val cached = File(root, "separate.mp3").apply { writeBytes(byteArrayOf(1, 2, 3)) }
            val track =
                track(fileId = 7, fileKey = "separate").copy(size = cached.length())
            app.library.state.value = LibraryState(tracks = listOf(track))
            app.telegram.files[7] = state(7, cached, complete = true)

            app.requestCrossfadeEnvelope(track.id)
            awaitEnvelope(app, track.id)

            assertEquals(1, envelopeCalls.get())
            assertEquals(0, loudnessCalls.get())
            assertEquals(envelope, app.cachedCrossfadeEnvelope(track.id))
            assertNull(app.library.loudnessStore().track("fk:separate"))
            assertNotNull(app.library.crossfadeEnvelopeStore.get(track.id))
        }
    }

    @Test
    fun envelopeCacheRejectsMetadataMismatchAndReplacesStaleRecord() {
        val calls = AtomicInteger()
        val envelopes =
            listOf(
                TrackEnvelopeSummary(tailSilenceMs = 100L, durationMs = 180_000L),
                TrackEnvelopeSummary(tailSilenceMs = 600L, durationMs = 180_000L),
                TrackEnvelopeSummary(tailSilenceMs = 900L, durationMs = 180_000L),
            )
        withApp(
            supported = true,
            analyzer = { analysis() },
            envelopeAnalyzer = {
                envelopes[calls.getAndIncrement().coerceAtMost(envelopes.lastIndex)]
            },
        ) { app, root ->
            app.changeLoudnessMode(LoudnessMode.REPLAYGAIN)
            val cached = File(root, "freshness.mp3").apply { writeBytes(byteArrayOf(1, 2, 3, 4)) }
            val original =
                track(fileId = 7, fileKey = "fresh-key").copy(
                    path = cached.path,
                    size = cached.length(),
                )
            app.library.state.value = LibraryState(tracks = listOf(original))
            app.telegram.files[7] = state(7, cached, complete = true)

            app.requestCrossfadeEnvelope(original.id)
            assertEquals(envelopes[0], awaitEnvelope(app, original.id))
            assertEquals(1, calls.get())

            // A fileKey change fails closed immediately until reanalysis replaces the record.
            val renamed = original.copy(fileKey = "renamed-key")
            app.library.state.value = LibraryState(tracks = listOf(renamed))
            assertNull(app.cachedCrossfadeEnvelope(renamed.id))
            app.requestCrossfadeEnvelope(renamed.id)
            assertEquals(envelopes[1], awaitEnvelope(app, renamed.id))
            assertEquals(2, calls.get())
            val replaced = app.library.crossfadeEnvelopeStore.get(renamed.id)
            assertEquals("renamed-key", replaced?.fileKey)
            assertEquals(cached.length(), replaced?.sourceSize)

            // An in-place size change similarly invalidates and triggers a fresh analysis.
            cached.writeBytes(byteArrayOf(1, 2, 3, 4, 5))
            val resized = renamed.copy(size = cached.length())
            app.library.state.value = LibraryState(tracks = listOf(resized))
            assertNull(app.cachedCrossfadeEnvelope(resized.id))
            app.requestCrossfadeEnvelope(resized.id)
            assertEquals(envelopes[2], awaitEnvelope(app, resized.id))
            assertEquals(3, calls.get())
            assertEquals(cached.length(), app.library.crossfadeEnvelopeStore.get(resized.id)?.sourceSize)
        }
    }

    @Test
    fun persistedEnvelopeFreshnessChecksSourceMtimeOnIo() {
        val calls = AtomicInteger()
        val envelope =
            TrackEnvelopeSummary(tailSilenceMs = 450L, durationMs = 180_000L)
        withApp(
            supported = true,
            analyzer = { analysis() },
            envelopeAnalyzer = {
                calls.incrementAndGet()
                envelope
            },
        ) { app, root ->
            app.changeLoudnessMode(LoudnessMode.REPLAYGAIN)
            val cached = File(root, "stale-mtime.mp3").apply { writeBytes(byteArrayOf(1, 2, 3)) }
            val track =
                track(fileId = 7, fileKey = "stale-mtime").copy(
                    path = cached.path,
                    size = cached.length(),
                )
            app.library.state.value = LibraryState(tracks = listOf(track))
            app.telegram.files[7] = state(7, cached, complete = true)
            app.library.crossfadeEnvelopeStore.put(
                CrossfadeEnvelopeRecord(
                    trackId = track.id,
                    fileKey = track.fileKey,
                    sourceSize = cached.length(),
                    sourceMtime = cached.lastModified() - 10_000L,
                    analysisVersion = ENVELOPE_ANALYSIS_VERSION,
                    analyzedAt = 1L,
                    summary = TrackEnvelopeSummary(tailSilenceMs = 1L, durationMs = 180_000L),
                ),
            )
            assertNull(app.cachedCrossfadeEnvelope(track.id))

            app.requestCrossfadeEnvelope(track.id)
            assertEquals(envelope, awaitEnvelope(app, track.id))
            assertEquals(1, calls.get())
            val replaced = app.library.crossfadeEnvelopeStore.get(track.id)
            assertEquals(cached.lastModified(), replaced?.sourceMtime)
            assertEquals(envelope, replaced?.summary)
        }
    }

    @Test
    fun streamingMissingFileRetriesUntilCompleteFileAppears() {
        val calls = AtomicInteger()
        withApp(
            analyzer = {
                calls.incrementAndGet()
                analysis()
            }
        ) { app, root ->
            app.changeLoudnessMode(LoudnessMode.MEASURED)
            val growing = File(root, "partial-stream.mp3").apply { writeBytes(byteArrayOf(1)) }
            val track = track(fileId = 7, fileKey = "partial-stream-key")
            app.library.state.value = LibraryState(tracks = listOf(track))
            app.telegram.files[7] = state(7, growing, complete = false)

            app.requestTrackLoudness(track.id)
            delay(30)
            assertEquals(0, calls.get())
            assertNull(app.library.loudnessStore().track("fk:partial-stream-key"))

            val complete = File(root, "complete-stream.mp3").apply {
                writeBytes(byteArrayOf(1, 2, 3, 4))
            }
            app.telegram.files[7] = state(7, complete, complete = true)

            awaitReady(app.library.loudnessStore(), "fk:partial-stream-key")
            assertEquals(1, calls.get())
        }
    }

    @Test
    fun streamingMissingFileRetriesDoNotTightLoop() {
        val calls = AtomicInteger()
        withApp(
            analyzer = {
                calls.incrementAndGet()
                analysis()
            }
        ) { app, root ->
            app.changeLoudnessMode(LoudnessMode.MEASURED)
            val growing = File(root, "still-partial.mp3").apply { writeBytes(byteArrayOf(1)) }
            val track = track(fileId = 7, fileKey = "still-partial-key")
            app.library.state.value = LibraryState(tracks = listOf(track))
            app.telegram.files[7] = state(7, growing, complete = false)

            app.requestTrackLoudness(track.id)
            delay(250)
            assertEquals(0, calls.get())
            assertNull(app.library.loudnessStore().track("fk:still-partial-key"))
        }
    }

    @Test
    fun handleFileCompleteBindsPathDespiteCatalogSizeMismatchAndAnalyzes() {
        val calls = AtomicInteger()
        withApp(
            analyzer = {
                calls.incrementAndGet()
                analysis()
            }
        ) { app, root ->
            app.changeLoudnessMode(LoudnessMode.MEASURED)
            val completed = File(root, "completed-download.mp3").apply {
                writeBytes(byteArrayOf(1, 2, 3, 4))
            }
            val track = track(fileId = 7, fileKey = "complete-key").copy(size = 999)
            app.library.upsert(listOf(track))
            app.library.reload()
            app.telegram.files[7] = state(7, completed, complete = true)

            app.handleFileComplete(7, completed.path)

            awaitReady(app.library.loudnessStore(), "fk:complete-key")
            assertEquals(1, calls.get())
            val stored = app.library.state.value.byId[track.id]!!
            assertEquals(completed.path, stored.path)
            assertEquals(
                LoudnessStatus.READY,
                app.library.loudnessStore().track("fk:complete-key")!!.status,
            )
        }
    }

    @Test
    fun handleFileCompleteRequestsLoudnessEvenWhenRowWasAlreadyBound() {
        val calls = AtomicInteger()
        withApp(
            analyzer = {
                calls.incrementAndGet()
                analysis()
            }
        ) { app, root ->
            app.changeLoudnessMode(LoudnessMode.MEASURED)
            val completed = File(root, "already-bound.mp3").apply {
                writeBytes(byteArrayOf(5, 6, 7))
            }
            val track =
                track(fileId = 7, fileKey = "already-bound-key").copy(
                    path = completed.path,
                    size = completed.length(),
                )
            app.library.upsert(listOf(track))
            app.library.reload()
            app.telegram.files[7] = state(7, completed, complete = true)

            app.handleFileComplete(7, completed.path)

            awaitReady(app.library.loudnessStore(), "fk:already-bound-key")
            assertEquals(1, calls.get())
        }
    }

    @Test
    fun retryableOutcomeIsStoredThenRetriedToReady() {
        val calls = AtomicInteger()
        withApp(
            analyzer = { error("legacy analyzer must not run when outcome is overridden") },
            outcomeAnalyzer = {
                val call = calls.incrementAndGet()
                if (call == 1) {
                    LoudnessAnalyzeOutcome.Retryable("transient codec error")
                } else {
                    LoudnessAnalyzeOutcome.Success(analysis())
                }
            },
        ) { app, root ->
            app.changeLoudnessMode(LoudnessMode.MEASURED)
            val cached = File(root, "retryable.mp3").apply { writeBytes(byteArrayOf(1, 2, 3)) }
            val track = track(fileId = 7, fileKey = "retryable-key")
            app.library.state.value = LibraryState(tracks = listOf(track))
            app.telegram.files[7] = state(7, cached, complete = true)

            app.requestTrackLoudness(track.id)
            awaitReady(app.library.loudnessStore(), "fk:retryable-key")
            assertEquals(2, calls.get())
            val record = app.library.loudnessStore().track("fk:retryable-key")!!
            assertEquals(LoudnessStatus.READY, record.status)
            assertEquals(-20.0, record.lufs!!, 0.001)
        }
    }

    @Test
    fun retryableOutcomeRetriesAreBounded() {
        val calls = AtomicInteger()
        withApp(
            analyzer = { error("legacy analyzer must not run") },
            outcomeAnalyzer = {
                calls.incrementAndGet()
                LoudnessAnalyzeOutcome.Retryable("persistent codec error")
            },
        ) { app, root ->
            app.changeLoudnessMode(LoudnessMode.MEASURED)
            val cached = File(root, "retryable-bounded.mp3").apply { writeBytes(byteArrayOf(1, 2, 3)) }
            val track = track(fileId = 7, fileKey = "retryable-bounded-key")
            app.library.state.value = LibraryState(tracks = listOf(track))
            app.telegram.files[7] = state(7, cached, complete = true)

            app.requestTrackLoudness(track.id)
            withTimeout(5_000) {
                while (calls.get() < 3) delay(10)
            }
            delay(300)
            assertEquals(3, calls.get())
            val record = app.library.loudnessStore().track("fk:retryable-bounded-key")!!
            assertEquals(LoudnessStatus.ERROR, record.status)
            assertEquals("persistent codec error", record.error)
            assertFalse(app.ensureTrackLoudness(track.id))
            assertEquals(3, calls.get())
        }
    }

    @Test
    fun unsupportedOutcomeIsTerminalAndNotRetried() {
        val calls = AtomicInteger()
        withApp(
            analyzer = { error("legacy analyzer must not run") },
            outcomeAnalyzer = {
                calls.incrementAndGet()
                LoudnessAnalyzeOutcome.Unsupported("audio/made-up")
            },
        ) { app, root ->
            app.changeLoudnessMode(LoudnessMode.MEASURED)
            val cached = File(root, "unsupported.mp3").apply { writeBytes(byteArrayOf(1, 2, 3)) }
            val track = track(fileId = 7, fileKey = "unsupported-key")
            app.library.state.value = LibraryState(tracks = listOf(track))
            app.telegram.files[7] = state(7, cached, complete = true)

            app.requestTrackLoudness(track.id)
            withTimeout(5_000) {
                while (app.library.loudnessStore().track("fk:unsupported-key")?.status !=
                    LoudnessStatus.UNSUPPORTED
                ) {
                    delay(10)
                }
            }
            delay(250)
            assertEquals(1, calls.get())
            assertFalse(app.ensureTrackLoudness(track.id))
            assertEquals(1, calls.get())
            assertEquals(
                "audio/made-up",
                app.library.loudnessStore().track("fk:unsupported-key")!!.error,
            )
        }
    }

    @Test
    fun oldAnalysisVersionReadyRecordIsReanalyzed() {
        val calls = AtomicInteger()
        withApp(
            analyzer = {
                calls.incrementAndGet()
                analysis()
            }
        ) { app, root ->
            app.changeLoudnessMode(LoudnessMode.MEASURED)
            val cached = File(root, "old-version.mp3").apply { writeBytes(byteArrayOf(1, 2, 3)) }
            val track = track(fileId = 7, fileKey = "old-version-key")
            app.library.state.value = LibraryState(tracks = listOf(track))
            app.telegram.files[7] = state(7, cached, complete = true)
            app.library.saveLoudness(
                LoudnessTrackRecord(
                    contentKey = "fk:old-version-key",
                    fileKey = "old-version-key",
                    sourceSize = cached.length(),
                    sourceMtime = cached.lastModified(),
                    lufs = -12.0,
                    truePeakDbtp = -1.0,
                    status = LoudnessStatus.READY,
                    analysisVersion = LOUDNESS_ANALYSIS_VERSION - 1,
                ),
            )

            assertTrue(app.ensureTrackLoudness(track.id))
            assertEquals(1, calls.get())
            val record = app.library.loudnessStore().track("fk:old-version-key")!!
            assertEquals(LOUDNESS_ANALYSIS_VERSION, record.analysisVersion)
            assertEquals(LOUDNESS_ANALYSIS_VERSION, 2)
            assertEquals(-20.0, record.lufs!!, 0.001)
        }
    }

    private suspend fun awaitReady(store: LoudnessStore, key: String) {
        withTimeout(5_000) {
            while (store.track(key)?.status != LoudnessStatus.READY) delay(10)
        }
    }

    private suspend fun awaitEnvelope(
        app: SpotygramApp,
        trackId: String,
    ): TrackEnvelopeSummary =
        withTimeout(5_000) {
            var summary = app.cachedCrossfadeEnvelope(trackId)
            while (summary == null) {
                delay(10)
                summary = app.cachedCrossfadeEnvelope(trackId)
            }
            summary
        }

    private fun analysis() =
        LoudnessAnalysis(
            lufs = -20.0,
            truePeakDbtp = -2.0,
            samplePeakDbfs = -2.5,
            blockCount = 10,
            sampleRate = 44_100,
            channels = 2,
        )

    private fun state(id: Int, file: File, complete: Boolean) =
        FileState(
            id = id,
            path = file.path,
            size = if (complete) file.length() else file.length() + 100,
            downloaded = file.length(),
            offset = 0,
            prefix = 0,
            complete = complete,
            active = !complete,
        )

    private fun track(fileId: Int, fileKey: String) =
        Track(
            id = "track-$fileKey",
            chatId = 0,
            messageId = 0,
            fileId = fileId,
            title = "Track $fileKey",
            artist = "Artist",
            duration = 180,
            size = 1,
            source = "Local",
            date = 0,
            path = "",
            fileKey = fileKey,
        )

    private fun album(id: String, vararg trackIds: String) =
        Album(
            id = id,
            title = "Album $id",
            artist = "Artist",
            isAutoDetected = false,
            createdAt = 0,
            updatedAt = 0,
            tracks = trackIds.toList(),
        )

    private fun withApp(
        supported: Boolean = true,
        analyzer: (File) -> LoudnessAnalysis?,
        outcomeAnalyzer: ((File) -> LoudnessAnalyzeOutcome)? = null,
        envelopeAnalyzer: ((File) -> TrackEnvelopeSummary?)? = null,
        block: suspend (SpotygramApp, File) -> Unit,
    ) = runBlocking {
        val root = Files.createTempDirectory("mlib-loudness-ondemand").toFile()
        val platform =
            OnDemandLoudnessPlatform(root, supported, analyzer, envelopeAnalyzer, outcomeAnalyzer)
        AppText.initialize(platform)
        val app = SpotygramApp(platform)
        app.library = Library(platform)
        app.telegram = Telegram(platform, app.scope) {}
        try {
            block(app, root)
        } finally {
            app.scope.cancel()
            app.library.close()
            root.deleteRecursively()
        }
    }
}

private class OnDemandLoudnessPlatform(
    override val filesDir: File,
    override val supportsLoudnessAnalysis: Boolean,
    private val analyzer: (File) -> LoudnessAnalysis?,
    private val envelopeAnalyzer: ((File) -> TrackEnvelopeSummary?)? = null,
    private val outcomeAnalyzer: ((File) -> LoudnessAnalyzeOutcome)? = null,
) : Platform {
    override val cacheDir = File(filesDir, "cache").apply { mkdirs() }
    override val fullOptics = true
    override val deviceModel = "loudness-test"
    override val systemVersion = "test"
    override val locale = Locale.forLanguageTag("en-US")
    override val releaseAbi = "x86_64"
    override val wifi = true
    override val tdlib = object : TdClient {
        override fun createClientId() = 1
        override fun send(client: Int, request: String) = Unit
        override fun receive(timeout: Double): String? = null
        override fun execute(request: String): String? = null
    }
    private val preferences = mutableMapOf<String, OnDemandLoudnessPreferences>()

    override fun preferences(name: String): Preferences =
        preferences.getOrPut(name) { OnDemandLoudnessPreferences() }

    override fun string(id: Int, vararg arguments: Any?) = id.toString()
    override fun plural(id: Int, quantity: Int, vararg arguments: Any?) = id.toString()

    override fun openDatabase(
        name: String,
        version: Int,
        create: (SqlDatabase) -> Unit,
        upgrade: (SqlDatabase, Int, Int) -> Unit,
        opened: (SqlDatabase) -> Unit,
    ): SqlDatabase {
        val db = DesktopDatabase(File(filesDir, name))
        try {
            val old = db.rawQuery("PRAGMA user_version", null).use { it.moveToFirst(); it.getInt(0) }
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
    override fun analyzeLoudness(file: File): LoudnessAnalysis? = analyzer(file)
    override fun analyzeLoudnessOutcome(file: File): LoudnessAnalyzeOutcome =
        outcomeAnalyzer?.invoke(file)
            ?: super.analyzeLoudnessOutcome(file)
    override val supportsCrossfadeEnvelopeAnalysis: Boolean =
        envelopeAnalyzer != null
    override fun analyzeCrossfadeEnvelope(file: File): TrackEnvelopeSummary? =
        envelopeAnalyzer?.invoke(file)
    override fun openUrl(url: String) = Unit
    override fun personalMessageLink(user: Long, message: Long, account: Long) = ""
    override fun languageSettings(app: SpotygramApp) = Unit
    override fun startDownloads(app: SpotygramApp) = Unit
    override fun stopDownloads(app: SpotygramApp) = Unit
    override fun installer(app: SpotygramApp): UpdateInstallation = error("Not used")
    override fun assetName(version: String, abi: String) = ""
    override fun logPlaybackError(code: String) = Unit
}

private class OnDemandLoudnessPreferences : Preferences {
    private val values = mutableMapOf<String, Any?>()
    override fun contains(key: String) = values.containsKey(key)
    override fun getString(key: String, default: String?) = values[key] as? String ?: default
    override fun getBoolean(key: String, default: Boolean) = values[key] as? Boolean ?: default
    override fun getInt(key: String, default: Int) = values[key] as? Int ?: default
    override fun getLong(key: String, default: Long) = values[key] as? Long ?: default
    override fun getFloat(key: String, default: Float) = values[key] as? Float ?: default

    override fun edit(): Preferences.Editor = object : Preferences.Editor {
        override fun putString(key: String, value: String?) = apply { values[key] = value }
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
