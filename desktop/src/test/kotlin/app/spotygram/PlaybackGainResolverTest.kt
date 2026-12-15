package app.spotygram

import java.io.File
import java.nio.file.Files
import java.util.Locale
import kotlinx.coroutines.cancel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PlaybackGainResolverTest {
    @Test
    fun emptyPathAvailableTrackWithoutRecordResolvesFallback() {
        withApp { app, _ ->
            app.changeLoudnessMode(LoudnessMode.MEASURED)
            app.changeNormalizePreampDb(-3f)
            val track = track("stream", path = "")
            app.library.state.value = LibraryState(tracks = listOf(track))

            val lookup = PlaybackGainResolver(app).load(track.id) as PlaybackGainLookup.Ready
            assertEquals(GainSource.FALLBACK, lookup.target.source)
            assertTrue(lookup.target.resolved)
            assertTrue(lookup.pending)
            assertEquals(-9f, lookup.target.gainDb!!, 0.001f)
            assertNull(lookup.replayGain)
        }
    }

    @Test
    fun unknownOrUnavailableTrackIsNotReady() {
        withApp { app, _ ->
            app.changeLoudnessMode(LoudnessMode.MEASURED)
            val resolver = PlaybackGainResolver(app)
            assertEquals(PlaybackGainLookup.NotReady, resolver.load("absent"))

            app.library.state.value =
                LibraryState(tracks = listOf(track("unavailable", path = "", available = false)))
            assertEquals(PlaybackGainLookup.NotReady, resolver.load("unavailable"))
        }
    }

    @Test
    fun emptyPathUsesMeasurementLinkedByTrackId() {
        withApp { app, _ ->
            app.changeLoudnessMode(LoudnessMode.MEASURED)
            val track = track("linked", path = "")
            app.library.state.value = LibraryState(tracks = listOf(track))
            app.library.saveLoudness(
                LoudnessTrackRecord(
                    contentKey = "fk:linked",
                    fileKey = "linked",
                    sourceSize = track.size,
                    sourceMtime = 123,
                    lufs = -20.0,
                    truePeakDbtp = -2.0,
                    status = LoudnessStatus.READY,
                    analysisVersion = LOUDNESS_ANALYSIS_VERSION,
                ),
            )
            app.library.loudnessStore().linkTrack(track.id, "fk:linked")

            val lookup = PlaybackGainResolver(app).load(track.id) as PlaybackGainLookup.Ready
            assertEquals(GainSource.MEASURED, lookup.target.source)
            assertEquals(2f, lookup.target.gainDb!!, 0.001f)
            assertFalse(lookup.pending)
            assertNull(lookup.replayGain)
        }
    }

    @Test
    fun emptyPathUsesMeasurementByFileKeyWithoutLink() {
        withApp { app, _ ->
            app.changeLoudnessMode(LoudnessMode.MEASURED)
            val track = track("fk-only", path = "", fileKey = "fk-only")
            app.library.state.value = LibraryState(tracks = listOf(track))
            app.library.saveLoudness(
                LoudnessTrackRecord(
                    contentKey = "fk:fk-only",
                    fileKey = "fk-only",
                    sourceSize = track.size,
                    lufs = -20.0,
                    truePeakDbtp = -2.0,
                    status = LoudnessStatus.READY,
                    analysisVersion = LOUDNESS_ANALYSIS_VERSION,
                ),
            )

            val lookup = PlaybackGainResolver(app).load(track.id) as PlaybackGainLookup.Ready
            assertEquals(GainSource.MEASURED, lookup.target.source)
            assertEquals(2f, lookup.target.gainDb!!, 0.001f)
            assertFalse(lookup.pending)
        }
    }

    @Test
    fun emptyPathWithSizeMismatchResolvesPendingFallback() {
        withApp { app, _ ->
            app.changeLoudnessMode(LoudnessMode.MEASURED)
            val track = track("mismatch", path = "", fileKey = "mismatch", size = 100)
            app.library.state.value = LibraryState(tracks = listOf(track))
            app.library.saveLoudness(
                LoudnessTrackRecord(
                    contentKey = "fk:mismatch",
                    fileKey = "mismatch",
                    sourceSize = 50,
                    lufs = -20.0,
                    truePeakDbtp = -2.0,
                    status = LoudnessStatus.READY,
                    analysisVersion = LOUDNESS_ANALYSIS_VERSION,
                ),
            )

            val lookup = PlaybackGainResolver(app).load(track.id) as PlaybackGainLookup.Ready
            assertEquals(GainSource.FALLBACK, lookup.target.source)
            assertTrue(lookup.target.resolved)
            assertTrue(lookup.pending)
            assertEquals(-6f, lookup.target.gainDb!!, 0.001f)
        }
    }

    @Test
    fun readyRecordWithNonFiniteLufsIsFinalFallbackWithoutPending() {
        withApp { app, _ ->
            app.changeLoudnessMode(LoudnessMode.MEASURED)
            val track = track("silent", path = "", fileKey = "silent-key")
            app.library.state.value = LibraryState(tracks = listOf(track))
            app.library.saveLoudness(
                LoudnessTrackRecord(
                    contentKey = "fk:silent-key",
                    fileKey = "silent-key",
                    sourceSize = track.size,
                    lufs = null,
                    truePeakDbtp = null,
                    status = LoudnessStatus.READY,
                    analysisVersion = LOUDNESS_ANALYSIS_VERSION,
                ),
            )
            app.library.loudnessStore().linkTrack(track.id, "fk:silent-key")

            val lookup = PlaybackGainResolver(app).load(track.id) as PlaybackGainLookup.Ready
            assertEquals(GainSource.FALLBACK, lookup.target.source)
            assertTrue(lookup.target.resolved)
            assertFalse(lookup.pending)
        }
    }

    @Test
    fun readyCurrentMeasurementIsUsedWhenFileMatches() {
        withApp { app, root ->
            val file = File(root, "audio.mp3").apply { writeBytes(byteArrayOf(1, 2, 3, 4)) }
            app.changeLoudnessMode(LoudnessMode.MEASURED)
            val track = track("one", file.path, fileKey = "key")
            app.library.state.value = LibraryState(tracks = listOf(track))
            linkRecord(app, track.id, "fk:key", file, lufs = -20.0, truePeakDbtp = -2.0)

            val lookup = PlaybackGainResolver(app).load(track.id) as PlaybackGainLookup.Ready
            assertEquals(GainSource.MEASURED, lookup.target.source)
            assertTrue(lookup.target.resolved)
            assertEquals(2f, lookup.target.gainDb!!, 0.001f)
            assertNull(lookup.replayGain)
        }
    }

    @Test
    fun changedFileSizeOrMtimeDoesNotReuseStaleMeasurement() {
        withApp { app, root ->
            val file = File(root, "changed.mp3").apply { writeBytes(byteArrayOf(1, 2, 3)) }
            app.changeLoudnessMode(LoudnessMode.MEASURED)
            val track = track("changed", file.path, fileKey = "changed")
            app.library.state.value = LibraryState(tracks = listOf(track))
            linkRecord(app, track.id, "fk:changed", file, lufs = -20.0, truePeakDbtp = -2.0)

            val resolver = PlaybackGainResolver(app)
            val before = resolver.load(track.id) as PlaybackGainLookup.Ready
            assertEquals(GainSource.MEASURED, before.target.source)

            file.appendBytes(byteArrayOf(9, 9))

            val lookup = resolver.load(track.id) as PlaybackGainLookup.Ready
            assertEquals(GainSource.FALLBACK, lookup.target.source)
            assertEquals(-6f, lookup.target.gainDb!!, 0.001f)
            assertTrue(lookup.target.resolved)
            assertTrue(lookup.pending)
        }
    }

    @Test
    fun missingLinkFallsBackToResolvedFallback() {
        withApp { app, root ->
            val file = File(root, "unlinked.mp3").apply { writeBytes(byteArrayOf(1)) }
            app.changeLoudnessMode(LoudnessMode.MEASURED)
            val track = track("unlinked", file.path)
            app.library.state.value = LibraryState(tracks = listOf(track))
            app.library.saveLoudness(
                LoudnessTrackRecord(
                    contentKey = "fk:unlinked",
                    fileKey = "unlinked",
                    sourceSize = file.length(),
                    sourceMtime = file.lastModified(),
                    lufs = -20.0,
                    truePeakDbtp = -2.0,
                    status = LoudnessStatus.READY,
                    analysisVersion = LOUDNESS_ANALYSIS_VERSION,
                ),
            )

            val lookup = PlaybackGainResolver(app).load(track.id) as PlaybackGainLookup.Ready
            assertEquals(GainSource.FALLBACK, lookup.target.source)
            assertTrue(lookup.target.resolved)
            assertTrue(lookup.pending)
        }
    }

    @Test
    fun offModeReturnsNeutralReadyWithoutPending() {
        withApp { app, _ ->
            app.changeLoudnessMode(LoudnessMode.OFF)
            val track = track("off", path = "")
            app.library.state.value = LibraryState(tracks = listOf(track))

            val lookup = PlaybackGainResolver(app).load(track.id) as PlaybackGainLookup.Ready
            assertEquals(GainSource.NEUTRAL, lookup.target.source)
            assertEquals(0f, lookup.target.gainDb!!, 0.001f)
            assertTrue(lookup.target.resolved)
            assertFalse(lookup.pending)
        }
    }

    @Test
    fun pendingFallbackIsNotMemoized() {
        withApp { app, _ ->
            app.changeLoudnessMode(LoudnessMode.MEASURED)
            val track = track("upgradable", path = "", fileKey = "upgradable")
            app.library.state.value = LibraryState(tracks = listOf(track))
            val resolver = PlaybackGainResolver(app)

            val pending = resolver.load(track.id) as PlaybackGainLookup.Ready
            assertEquals(GainSource.FALLBACK, pending.target.source)
            assertTrue(pending.pending)

            app.library.saveLoudness(
                LoudnessTrackRecord(
                    contentKey = "fk:upgradable",
                    fileKey = "upgradable",
                    sourceSize = track.size,
                    lufs = -20.0,
                    truePeakDbtp = -2.0,
                    status = LoudnessStatus.READY,
                    analysisVersion = LOUDNESS_ANALYSIS_VERSION,
                ),
            )

            val measured = resolver.load(track.id) as PlaybackGainLookup.Ready
            assertEquals(GainSource.MEASURED, measured.target.source)
            assertTrue(measured.target.resolved)
            assertFalse(measured.pending)
        }
    }

    @Test
    fun replayGainTagsAreUsedWhenMeasurementIsMissing() {
        withApp { app, root ->
            val file =
                File(root, "tags.mp3").apply {
                    writeBytes(
                        id3v23(
                            txxx("REPLAYGAIN_TRACK_GAIN", "-7.00 dB"),
                            txxx("REPLAYGAIN_TRACK_PEAK", "0.5"),
                        )
                    )
                }
            app.changeLoudnessMode(LoudnessMode.MEASURED)
            val track = track("tags", file.path)
            app.library.state.value = LibraryState(tracks = listOf(track))

            val lookup = PlaybackGainResolver(app).load(track.id) as PlaybackGainLookup.Ready
            assertEquals(GainSource.REPLAYGAIN, lookup.target.source)
            assertTrue(lookup.target.resolved)
            assertEquals(-7f, lookup.target.gainDb!!, 0.001f)
            assertEquals(-7f, lookup.replayGain!!.gainDb, 0.001f)
        }
    }

    @Test
    fun replayGainModeWithNoTagsIsFallbackWithoutPending() {
        withApp { app, _ ->
            app.changeLoudnessMode(LoudnessMode.REPLAYGAIN)
            val track = track("replay-missing", path = "")
            app.library.state.value = LibraryState(tracks = listOf(track))

            val lookup = PlaybackGainResolver(app).load(track.id) as PlaybackGainLookup.Ready
            assertEquals(GainSource.FALLBACK, lookup.target.source)
            assertTrue(lookup.target.resolved)
            assertFalse(lookup.pending)
        }
    }

    @Test
    fun payloadKeyedMeasurementIgnoresMtimeButRequiresSize() {
        withApp { app, root ->
            val file = File(root, "payload.mp3").apply { writeBytes(byteArrayOf(1, 2, 3)) }
            app.changeLoudnessMode(LoudnessMode.MEASURED)
            val track = track("payload", file.path, fileKey = "payload-key")
            app.library.state.value = LibraryState(tracks = listOf(track))
            app.library.saveLoudness(
                LoudnessTrackRecord(
                    contentKey = "fk:payload-key",
                    fileKey = "payload-key",
                    sourceSize = file.length(),
                    sourceMtime = file.lastModified() - 10_000,
                    lufs = -20.0,
                    truePeakDbtp = -2.0,
                    status = LoudnessStatus.READY,
                    analysisVersion = LOUDNESS_ANALYSIS_VERSION,
                ),
            )
            app.library.loudnessStore().linkTrack(track.id, "fk:payload-key")

            val lookup = PlaybackGainResolver(app).load(track.id) as PlaybackGainLookup.Ready
            assertEquals(GainSource.MEASURED, lookup.target.source)
            assertEquals(2f, lookup.target.gainDb!!, 0.001f)
            assertFalse(lookup.pending)
        }
    }

    @Test
    fun pathOnlyMeasurementWithDifferentMtimeIsStale() {
        withApp { app, root ->
            val file = File(root, "path-only.mp3").apply { writeBytes(byteArrayOf(1, 2, 3)) }
            app.changeLoudnessMode(LoudnessMode.MEASURED)
            val track = track("path-only", file.path)
            app.library.state.value = LibraryState(tracks = listOf(track))
            app.library.saveLoudness(
                LoudnessTrackRecord(
                    contentKey = "path:${file.absolutePath}",
                    sourceSize = file.length(),
                    sourceMtime = file.lastModified() - 10_000,
                    lufs = -20.0,
                    truePeakDbtp = -2.0,
                    status = LoudnessStatus.READY,
                    analysisVersion = LOUDNESS_ANALYSIS_VERSION,
                ),
            )
            app.library.loudnessStore().linkTrack(track.id, "path:${file.absolutePath}")

            val lookup = PlaybackGainResolver(app).load(track.id) as PlaybackGainLookup.Ready
            assertEquals(GainSource.FALLBACK, lookup.target.source)
            assertTrue(lookup.target.resolved)
            assertTrue(lookup.pending)
        }
    }

    @Test
    fun invalidateDropsTheMemoizedTarget() {
        withApp { app, root ->
            val file = File(root, "cached.mp3").apply { writeBytes(byteArrayOf(1, 2)) }
            app.changeLoudnessMode(LoudnessMode.MEASURED)
            val track = track("cached", file.path, fileKey = "cached")
            app.library.state.value = LibraryState(tracks = listOf(track))
            linkRecord(app, track.id, "fk:cached", file, lufs = -20.0, truePeakDbtp = -2.0)

            val resolver = PlaybackGainResolver(app)
            val first = resolver.load(track.id) as PlaybackGainLookup.Ready
            assertEquals(2f, first.target.gainDb!!, 0.001f)

            app.library.saveLoudness(
                LoudnessTrackRecord(
                    contentKey = "fk:cached",
                    fileKey = "cached",
                    sourceSize = file.length(),
                    sourceMtime = file.lastModified(),
                    lufs = -10.0,
                    truePeakDbtp = -2.0,
                    status = LoudnessStatus.READY,
                    analysisVersion = LOUDNESS_ANALYSIS_VERSION,
                ),
            )
            assertEquals(2f, (resolver.load(track.id) as PlaybackGainLookup.Ready).target.gainDb!!, 0.001f)

            resolver.invalidate()
            assertEquals(-8f, (resolver.load(track.id) as PlaybackGainLookup.Ready).target.gainDb!!, 0.001f)
        }
    }

    @Test
    fun albumModeSelectsAlbumTagsAndIsPartOfTheMemoKey() {
        withApp { app, root ->
            val file =
                File(root, "album-tags.mp3").apply {
                    writeBytes(
                        id3v23(
                            txxx("REPLAYGAIN_TRACK_GAIN", "-7.00 dB"),
                            txxx("REPLAYGAIN_TRACK_PEAK", "0.9"),
                            txxx("REPLAYGAIN_ALBUM_GAIN", "-3.00 dB"),
                            txxx("REPLAYGAIN_ALBUM_PEAK", "0.5"),
                        )
                    )
                }
            app.changeLoudnessMode(LoudnessMode.REPLAYGAIN)
            val track = track("album-tags", file.path)
            app.library.state.value = LibraryState(tracks = listOf(track))
            val resolver = PlaybackGainResolver(app)

            val trackTarget = resolver.load(track.id) as PlaybackGainLookup.Ready
            assertEquals(GainSource.REPLAYGAIN, trackTarget.target.source)
            assertEquals(-7f, trackTarget.target.gainDb!!, 0.001f)

            val albumTarget = resolver.load(track.id, albumMode = true) as PlaybackGainLookup.Ready
            assertEquals(GainSource.REPLAYGAIN, albumTarget.target.source)
            assertEquals(-3f, albumTarget.target.gainDb!!, 0.001f)

            val trackAgain = resolver.load(track.id) as PlaybackGainLookup.Ready
            assertEquals(-7f, trackAgain.target.gainDb!!, 0.001f)
        }
    }

    @Test
    fun measuredAlbumQueueIgnoresAlbumTagsAndAlbumRecord() {
        withApp { app, root ->
            val file =
                File(root, "album-priority.mp3").apply {
                    writeBytes(
                        id3v23(
                            txxx("REPLAYGAIN_TRACK_GAIN", "-7.00 dB"),
                            txxx("REPLAYGAIN_TRACK_PEAK", "0.9"),
                            txxx("REPLAYGAIN_ALBUM_GAIN", "-3.00 dB"),
                            txxx("REPLAYGAIN_ALBUM_PEAK", "0.5"),
                        )
                    )
                }
            app.changeLoudnessMode(LoudnessMode.MEASURED)
            val track = track("album-priority", file.path, fileKey = "album-priority")
            app.library.state.value =
                LibraryState(tracks = listOf(track), albums = listOf(album("album-a", track.id)))
            linkRecord(app, track.id, "fk:album-priority", file, lufs = -20.0, truePeakDbtp = -10.0)
            saveAlbum(app, "album-a", lufs = -10.0, truePeakDbtp = -10.0, analyzedAt = 1)

            val resolver = PlaybackGainResolver(app)
            val trackTarget = resolver.load(track.id) as PlaybackGainLookup.Ready
            assertEquals(GainSource.MEASURED, trackTarget.target.source)
            assertEquals(2f, trackTarget.target.gainDb!!, 0.001f)

            val albumTarget =
                resolver.load(track.id, albumMode = true) as PlaybackGainLookup.Ready
            assertEquals(GainSource.MEASURED, albumTarget.target.source)
            assertEquals(2f, albumTarget.target.gainDb!!, 0.001f)
            assertFalse(albumTarget.pending)
        }
    }

    @Test
    fun measuredAlbumIsIgnoredAndTrackMeasurementIsUsed() {
        withApp { app, root ->
            val file = File(root, "album-measured.mp3").apply { writeBytes(byteArrayOf(1, 2)) }
            app.changeLoudnessMode(LoudnessMode.MEASURED)
            val track = track("album-measured", file.path, fileKey = "album-measured")
            app.library.state.value =
                LibraryState(tracks = listOf(track), albums = listOf(album("album-b", track.id)))
            linkRecord(
                app,
                track.id,
                "fk:album-measured",
                file,
                lufs = -20.0,
                truePeakDbtp = -10.0,
            )
            saveAlbum(app, "album-b", lufs = -10.0, truePeakDbtp = -10.0, analyzedAt = 1)

            val resolver = PlaybackGainResolver(app)
            val albumTarget =
                resolver.load(track.id, albumMode = true) as PlaybackGainLookup.Ready
            assertEquals(GainSource.MEASURED, albumTarget.target.source)
            assertEquals(2f, albumTarget.target.gainDb!!, 0.001f)

            val trackTarget = resolver.load(track.id) as PlaybackGainLookup.Ready
            assertEquals(GainSource.MEASURED, trackTarget.target.source)
            assertEquals(2f, trackTarget.target.gainDb!!, 0.001f)
        }
    }

    @Test
    fun albumQueueMeasuredUsesEachTrackOwnLufsAndPeak() {
        withApp { app, root ->
            val quietFile =
                File(root, "quiet.mp3").apply {
                    writeBytes(
                        id3v23(
                            txxx("REPLAYGAIN_TRACK_GAIN", "-7.00 dB"),
                            txxx("REPLAYGAIN_TRACK_PEAK", "0.9"),
                            txxx("REPLAYGAIN_ALBUM_GAIN", "-3.00 dB"),
                            txxx("REPLAYGAIN_ALBUM_PEAK", "0.5"),
                        )
                    )
                }
            val loudFile = File(root, "loud.mp3").apply { writeBytes(byteArrayOf(4, 5, 6, 7)) }
            app.changeLoudnessMode(LoudnessMode.MEASURED)
            val quiet = track("quiet", quietFile.path, fileKey = "quiet")
            val loud = track("loud", loudFile.path, fileKey = "loud")
            app.library.state.value =
                LibraryState(
                    tracks = listOf(quiet, loud),
                    albums = listOf(album("album-mixed", quiet.id, loud.id)),
                )
            linkRecord(app, quiet.id, "fk:quiet", quietFile, lufs = -26.0, truePeakDbtp = -4.0)
            linkRecord(app, loud.id, "fk:loud", loudFile, lufs = -8.0, truePeakDbtp = -1.0)
            saveAlbum(app, "album-mixed", lufs = -12.0, truePeakDbtp = -1.0, analyzedAt = 1)

            val resolver = PlaybackGainResolver(app)
            val quietTarget =
                resolver.load(quiet.id, albumMode = true) as PlaybackGainLookup.Ready
            assertEquals(GainSource.MEASURED, quietTarget.target.source)
            assertEquals(8f, quietTarget.target.gainDb!!, 0.001f)

            val loudTarget =
                resolver.load(loud.id, albumMode = true) as PlaybackGainLookup.Ready
            assertEquals(GainSource.MEASURED, loudTarget.target.source)
            assertEquals(-10f, loudTarget.target.gainDb!!, 0.001f)
        }
    }

    @Test
    fun measuredAlbumQueueFallsBackToPerTrackReplayGainTags() {
        withApp { app, root ->
            val measuredFile = File(root, "mixed-measured.mp3").apply { writeBytes(byteArrayOf(1, 2)) }
            val tagsFile =
                File(root, "mixed-tags.mp3").apply {
                    writeBytes(
                        id3v23(
                            txxx("REPLAYGAIN_TRACK_GAIN", "-9.00 dB"),
                            txxx("REPLAYGAIN_TRACK_PEAK", "0.8"),
                            txxx("REPLAYGAIN_ALBUM_GAIN", "-2.00 dB"),
                            txxx("REPLAYGAIN_ALBUM_PEAK", "0.5"),
                        )
                    )
                }
            app.changeLoudnessMode(LoudnessMode.MEASURED)
            val measuredTrack =
                track("mixed-measured", measuredFile.path, fileKey = "mixed-measured")
            val tagsTrack = track("mixed-tags", tagsFile.path, fileKey = "mixed-tags")
            app.library.state.value =
                LibraryState(
                    tracks = listOf(measuredTrack, tagsTrack),
                    albums =
                        listOf(album("album-fallback", measuredTrack.id, tagsTrack.id)),
                )
            linkRecord(
                app,
                measuredTrack.id,
                "fk:mixed-measured",
                measuredFile,
                lufs = -20.0,
                truePeakDbtp = -10.0,
            )
            saveAlbum(app, "album-fallback", lufs = -10.0, truePeakDbtp = -10.0, analyzedAt = 1)

            val resolver = PlaybackGainResolver(app)
            val measuredTarget =
                resolver.load(measuredTrack.id, albumMode = true)
                    as PlaybackGainLookup.Ready
            assertEquals(GainSource.MEASURED, measuredTarget.target.source)
            assertEquals(2f, measuredTarget.target.gainDb!!, 0.001f)

            val fallbackTarget =
                resolver.load(tagsTrack.id, albumMode = true) as PlaybackGainLookup.Ready
            assertEquals(GainSource.REPLAYGAIN, fallbackTarget.target.source)
            assertEquals(-9f, fallbackTarget.target.gainDb!!, 0.001f)
            assertFalse(fallbackTarget.pending)
        }
    }

    @Test
    fun albumModeWithoutAnyAlbumDataFallsBackToTrackMeasurement() {
        withApp { app, _ ->
            app.changeLoudnessMode(LoudnessMode.MEASURED)
            val track = track("album-no-record", path = "", fileKey = "album-no-record")
            app.library.state.value =
                LibraryState(
                    tracks = listOf(track),
                    albums = listOf(album("album-c", track.id)),
                )
            app.library.saveLoudness(
                LoudnessTrackRecord(
                    contentKey = "fk:album-no-record",
                    fileKey = "album-no-record",
                    sourceSize = track.size,
                    lufs = -20.0,
                    truePeakDbtp = -10.0,
                    status = LoudnessStatus.READY,
                    analysisVersion = LOUDNESS_ANALYSIS_VERSION,
                ),
            )
            app.library.loudnessStore().linkTrack(track.id, "fk:album-no-record")

            val lookup =
                PlaybackGainResolver(app).load(track.id, albumMode = true)
                    as PlaybackGainLookup.Ready
            assertEquals(GainSource.MEASURED, lookup.target.source)
            assertEquals(2f, lookup.target.gainDb!!, 0.001f)
            assertFalse(lookup.pending)
        }
    }

    @Test
    fun albumModeWithoutAlbumOrTrackDataResolvesPendingFallback() {
        withApp { app, _ ->
            app.changeLoudnessMode(LoudnessMode.MEASURED)
            val track = track("album-empty", path = "")
            app.library.state.value =
                LibraryState(
                    tracks = listOf(track),
                    albums = listOf(album("album-d", track.id)),
                )

            val lookup =
                PlaybackGainResolver(app).load(track.id, albumMode = true)
                    as PlaybackGainLookup.Ready
            assertEquals(GainSource.FALLBACK, lookup.target.source)
            assertEquals(-6f, lookup.target.gainDb!!, 0.001f)
            assertTrue(lookup.pending)
        }
    }

    @Test
    fun measuredAlbumRecordChangesDoNotAffectTrackLevelGain() {
        withApp { app, _ ->
            app.changeLoudnessMode(LoudnessMode.MEASURED)
            val track = track("album-cache", path = "", fileKey = "album-cache")
            app.library.state.value =
                LibraryState(
                    tracks = listOf(track),
                    albums = listOf(album("album-e", track.id)),
                )
            app.library.saveLoudness(
                LoudnessTrackRecord(
                    contentKey = "fk:album-cache",
                    fileKey = "album-cache",
                    sourceSize = track.size,
                    lufs = -20.0,
                    truePeakDbtp = -10.0,
                    status = LoudnessStatus.READY,
                    analysisVersion = LOUDNESS_ANALYSIS_VERSION,
                ),
            )
            app.library.loudnessStore().linkTrack(track.id, "fk:album-cache")
            saveAlbum(app, "album-e", lufs = -20.0, truePeakDbtp = -10.0, analyzedAt = 1)

            val resolver = PlaybackGainResolver(app)
            val first =
                resolver.load(track.id, albumMode = true) as PlaybackGainLookup.Ready
            assertEquals(GainSource.MEASURED, first.target.source)
            assertEquals(2f, first.target.gainDb!!, 0.001f)

            saveAlbum(app, "album-e", lufs = -10.0, truePeakDbtp = -10.0, analyzedAt = 2)

            val second =
                resolver.load(track.id, albumMode = true) as PlaybackGainLookup.Ready
            assertEquals(GainSource.MEASURED, second.target.source)
            assertEquals(2f, second.target.gainDb!!, 0.001f)
        }
    }

    @Test
    fun nonAlbumModeIgnoresTheMeasuredAlbumRecord() {
        withApp { app, _ ->
            app.changeLoudnessMode(LoudnessMode.MEASURED)
            val track = track("album-ignored", path = "", fileKey = "album-ignored")
            app.library.state.value =
                LibraryState(
                    tracks = listOf(track),
                    albums = listOf(album("album-f", track.id)),
                )
            app.library.saveLoudness(
                LoudnessTrackRecord(
                    contentKey = "fk:album-ignored",
                    fileKey = "album-ignored",
                    sourceSize = track.size,
                    lufs = -20.0,
                    truePeakDbtp = -10.0,
                    status = LoudnessStatus.READY,
                    analysisVersion = LOUDNESS_ANALYSIS_VERSION,
                ),
            )
            app.library.loudnessStore().linkTrack(track.id, "fk:album-ignored")
            saveAlbum(app, "album-f", lufs = -10.0, truePeakDbtp = -10.0, analyzedAt = 1)

            val resolver = PlaybackGainResolver(app)
            val albumTarget =
                resolver.load(track.id, albumMode = true) as PlaybackGainLookup.Ready
            assertEquals(GainSource.MEASURED, albumTarget.target.source)
            assertEquals(2f, albumTarget.target.gainDb!!, 0.001f)

            val trackTarget = resolver.load(track.id) as PlaybackGainLookup.Ready
            assertEquals(GainSource.MEASURED, trackTarget.target.source)
            assertEquals(2f, trackTarget.target.gainDb!!, 0.001f)
        }
    }

    @Test
    fun currentUnsupportedIsTerminalFallbackWithoutPending() {
        withApp { app, root ->
            val file = File(root, "terminal.mp3").apply { writeBytes(byteArrayOf(1, 2, 3)) }
            app.changeLoudnessMode(LoudnessMode.MEASURED)
            val track = track("terminal", file.path, fileKey = "terminal-key")
            app.library.state.value = LibraryState(tracks = listOf(track))
            app.library.loudnessStore().linkTrack(track.id, "fk:terminal-key")
            app.library.saveLoudness(
                LoudnessTrackRecord(
                    contentKey = "fk:terminal-key",
                    fileKey = "terminal-key",
                    sourceSize = file.length(),
                    sourceMtime = file.lastModified(),
                    status = LoudnessStatus.UNSUPPORTED,
                    analysisVersion = LOUDNESS_ANALYSIS_VERSION,
                ),
            )

            val lookup = PlaybackGainResolver(app).load(track.id) as PlaybackGainLookup.Ready
            assertEquals(GainSource.FALLBACK, lookup.target.source)
            assertEquals(-6f, lookup.target.gainDb!!, 0.001f)
            assertTrue(lookup.target.resolved)
            assertFalse(lookup.pending)
        }
    }

    @Test
    fun currentErrorRemainsPendingForRetryThenUpgradesToReady() {
        withApp { app, root ->
            val file = File(root, "retry.mp3").apply { writeBytes(byteArrayOf(1, 2, 3)) }
            app.changeLoudnessMode(LoudnessMode.MEASURED)
            val track = track("retry", file.path, fileKey = "retry-key")
            app.library.state.value = LibraryState(tracks = listOf(track))
            app.library.loudnessStore().linkTrack(track.id, "fk:retry-key")
            app.library.saveLoudness(
                LoudnessTrackRecord(
                    contentKey = "fk:retry-key",
                    fileKey = "retry-key",
                    sourceSize = file.length(),
                    sourceMtime = file.lastModified(),
                    status = LoudnessStatus.ERROR,
                    analysisVersion = LOUDNESS_ANALYSIS_VERSION,
                ),
            )
            val resolver = PlaybackGainResolver(app)
            val failed = resolver.load(track.id) as PlaybackGainLookup.Ready
            assertEquals(GainSource.FALLBACK, failed.target.source)
            assertEquals(-6f, failed.target.gainDb!!, 0.001f)
            assertTrue(failed.target.resolved)
            assertTrue(failed.pending)

            app.library.saveLoudness(
                LoudnessTrackRecord(
                    contentKey = "fk:retry-key",
                    fileKey = "retry-key",
                    sourceSize = file.length(),
                    sourceMtime = file.lastModified(),
                    lufs = -20.0,
                    truePeakDbtp = -2.0,
                    status = LoudnessStatus.READY,
                    analysisVersion = LOUDNESS_ANALYSIS_VERSION,
                ),
            )
            val ready = resolver.load(track.id) as PlaybackGainLookup.Ready
            assertEquals(GainSource.MEASURED, ready.target.source)
            assertEquals(2f, ready.target.gainDb!!, 0.001f)
            assertFalse(ready.pending)
        }
    }

    @Test
    fun staleTerminalRecordStillRequestsAnalysis() {
        withApp { app, root ->
            val file = File(root, "stale-terminal.mp3").apply { writeBytes(byteArrayOf(1, 2, 3)) }
            app.changeLoudnessMode(LoudnessMode.MEASURED)
            val track = track("stale-terminal", file.path, fileKey = "stale-terminal")
            app.library.state.value = LibraryState(tracks = listOf(track))
            app.library.saveLoudness(
                LoudnessTrackRecord(
                    contentKey = "fk:stale-terminal",
                    fileKey = "stale-terminal",
                    sourceSize = file.length() - 1,
                    status = LoudnessStatus.ERROR,
                    analysisVersion = LOUDNESS_ANALYSIS_VERSION,
                ),
            )
            app.library.loudnessStore().linkTrack(track.id, "fk:stale-terminal")

            val lookup = PlaybackGainResolver(app).load(track.id) as PlaybackGainLookup.Ready
            assertEquals(GainSource.FALLBACK, lookup.target.source)
            assertTrue(lookup.pending)
        }
    }

    @Test
    fun replayGainAndMeasuredModesIgnoreMeasuredAlbumRecord() {
        withApp { app, _ ->
            app.changeLoudnessMode(LoudnessMode.REPLAYGAIN)
            val track = track("mode-album", path = "", fileKey = "mode-album")
            app.library.state.value =
                LibraryState(
                    tracks = listOf(track),
                    albums = listOf(album("album-mode", track.id)),
                )
            saveAlbum(app, "album-mode", lufs = -10.0, truePeakDbtp = -10.0, analyzedAt = 1)

            val resolver = PlaybackGainResolver(app)
            val replayGain =
                resolver.load(track.id, albumMode = true) as PlaybackGainLookup.Ready
            assertEquals(GainSource.FALLBACK, replayGain.target.source)
            assertFalse(replayGain.pending)

            app.changeLoudnessMode(LoudnessMode.MEASURED)
            val measured =
                resolver.load(track.id, albumMode = true) as PlaybackGainLookup.Ready
            assertEquals(GainSource.FALLBACK, measured.target.source)
            assertEquals(-6f, measured.target.gainDb!!, 0.001f)
            assertTrue(measured.pending)
        }
    }

    @Test
    fun localSourceSizeWinsOverStaleCatalogSize() {
        withApp { app, root ->
            val file = File(root, "stale-catalog-size.mp3").apply { writeBytes(byteArrayOf(1, 2, 3)) }
            app.changeLoudnessMode(LoudnessMode.MEASURED)
            val track = track("stale-catalog", file.path, fileKey = "stale-catalog", size = 999)
            app.library.state.value = LibraryState(tracks = listOf(track))
            linkRecord(app, track.id, "fk:stale-catalog", file, lufs = -20.0, truePeakDbtp = -2.0)

            val lookup = PlaybackGainResolver(app).load(track.id) as PlaybackGainLookup.Ready
            assertEquals(GainSource.MEASURED, lookup.target.source)
            assertEquals(2f, lookup.target.gainDb!!, 0.001f)
            assertFalse(lookup.pending)
        }
    }

    @Test
    fun completeTdlibFileSizeWinsOverStaleCatalogSize() {
        withApp { app, root ->
            val file = File(root, "tdlib-complete.mp3").apply { writeBytes(byteArrayOf(4, 5, 6)) }
            app.changeLoudnessMode(LoudnessMode.MEASURED)
            val track =
                track("tdlib", path = "", fileKey = "tdlib-key", size = 999).copy(fileId = 7)
            app.library.state.value = LibraryState(tracks = listOf(track))
            app.telegram.files[7] =
                FileState(
                    id = 7,
                    path = file.path,
                    size = file.length(),
                    downloaded = file.length(),
                    offset = 0,
                    prefix = 0,
                    complete = true,
                    active = false,
                )
            linkRecord(app, track.id, "fk:tdlib-key", file, lufs = -20.0, truePeakDbtp = -2.0)

            val lookup = PlaybackGainResolver(app).load(track.id) as PlaybackGainLookup.Ready
            assertEquals(GainSource.MEASURED, lookup.target.source)
            assertEquals(2f, lookup.target.gainDb!!, 0.001f)
            assertFalse(lookup.pending)
        }
    }

    @Test
    fun oldAnalysisVersionIsStaleAndRequestsReanalysis() {
        withApp { app, root ->
            val file = File(root, "old-version.mp3").apply { writeBytes(byteArrayOf(1, 2, 3)) }
            app.changeLoudnessMode(LoudnessMode.MEASURED)
            val track = track("old-version", file.path, fileKey = "old-version")
            app.library.state.value = LibraryState(tracks = listOf(track))
            app.library.saveLoudness(
                LoudnessTrackRecord(
                    contentKey = "fk:old-version",
                    fileKey = "old-version",
                    sourceSize = file.length(),
                    sourceMtime = file.lastModified(),
                    lufs = -20.0,
                    truePeakDbtp = -2.0,
                    status = LoudnessStatus.READY,
                    analysisVersion = LOUDNESS_ANALYSIS_VERSION - 1,
                ),
            )
            app.library.loudnessStore().linkTrack(track.id, "fk:old-version")

            val lookup = PlaybackGainResolver(app).load(track.id) as PlaybackGainLookup.Ready
            assertEquals(GainSource.FALLBACK, lookup.target.source)
            assertEquals(-6f, lookup.target.gainDb!!, 0.001f)
            assertTrue(lookup.pending)
        }
    }

    @Test
    fun streamingMissingFileResolvesPendingFallback() {
        withApp { app, _ ->
            app.changeLoudnessMode(LoudnessMode.MEASURED)
            val track = track("stream-missing", path = "", fileKey = "stream-missing").copy(fileId = 7)
            app.library.state.value = LibraryState(tracks = listOf(track))

            val lookup = PlaybackGainResolver(app).load(track.id) as PlaybackGainLookup.Ready
            assertEquals(GainSource.FALLBACK, lookup.target.source)
            assertEquals(-6f, lookup.target.gainDb!!, 0.001f)
            assertTrue(lookup.target.resolved)
            assertTrue(lookup.pending)
        }
    }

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

    private fun saveAlbum(
        app: SpotygramApp,
        albumId: String,
        lufs: Double,
        truePeakDbtp: Double,
        analyzedAt: Long,
    ) {
        app.library.saveLoudnessAlbum(
            LoudnessAlbumRecord(
                albumId = albumId,
                lufs = lufs,
                truePeakDbtp = truePeakDbtp,
                trackCount = 1,
                memberFingerprint = "$albumId-$analyzedAt",
                analysisVersion = LOUDNESS_ANALYSIS_VERSION,
                analyzedAt = analyzedAt,
                status = LoudnessStatus.READY,
            ),
        )
    }

    private fun linkRecord(
        app: SpotygramApp,
        trackId: String,
        contentKey: String,
        file: File,
        lufs: Double,
        truePeakDbtp: Double,
    ) {
        app.library.saveLoudness(
            LoudnessTrackRecord(
                contentKey = contentKey,
                fileKey = contentKey.removePrefix("fk:"),
                sourceSize = file.length(),
                sourceMtime = file.lastModified(),
                lufs = lufs,
                truePeakDbtp = truePeakDbtp,
                status = LoudnessStatus.READY,
                analysisVersion = LOUDNESS_ANALYSIS_VERSION,
            ),
        )
        app.library.loudnessStore().linkTrack(trackId, contentKey)
    }

    @Test
    fun loudnessSettingsExposeLimiterHeadroomOnlyWhenLimiterIsActive() {
        withApp { app, _ ->
            app.changeLoudnessMode(LoudnessMode.MEASURED)
            assertEquals(LIMITER_HEADROOM_DB, app.loudnessSettings().limiterHeadroomDb, 0.001f)
            val track = track("headroom", path = "")
            app.library.state.value = LibraryState(tracks = listOf(track))
            app.library.saveLoudness(
                LoudnessTrackRecord(
                    contentKey = "fk:headroom",
                    fileKey = "headroom",
                    sourceSize = track.size,
                    sourceMtime = 123,
                    lufs = -30.0,
                    truePeakDbtp = -3.0,
                    status = LoudnessStatus.READY,
                    analysisVersion = LOUDNESS_ANALYSIS_VERSION,
                ),
            )
            app.library.loudnessStore().linkTrack(track.id, "fk:headroom")
            val lookup = PlaybackGainResolver(app).load(track.id) as PlaybackGainLookup.Ready
            // Static cap is +2 dB; +6 dB limiter headroom caps the target at +8 dB.
            assertEquals(8f, lookup.target.gainDb!!, 0.001f)

            app.changeLoudnessMode(LoudnessMode.REPLAYGAIN)
            assertEquals(0f, app.loudnessSettings().limiterHeadroomDb, 0.001f)
            app.changeLoudnessMode(LoudnessMode.OFF)
            assertEquals(0f, app.loudnessSettings().limiterHeadroomDb, 0.001f)
        }
    }

    private fun withApp(block: (SpotygramApp, File) -> Unit) {
        val root = Files.createTempDirectory("mlib-gain-resolver").toFile()
        try {
            val platform = PlaybackGainTestPlatform(root)
            AppText.initialize(platform)
            val app = SpotygramApp(platform)
            app.library = Library(platform)
            app.telegram = Telegram(platform, app.scope) {}
            try {
                block(app, root)
            } finally {
                app.library.close()
                app.scope.cancel()
            }
        } finally {
            root.deleteRecursively()
        }
    }

    private fun track(
        id: String,
        path: String,
        fileKey: String = "",
        size: Long = 1,
        available: Boolean = true,
    ) =
        Track(
            id = id,
            chatId = 0,
            messageId = 0,
            fileId = 0,
            title = "Track $id",
            artist = "Artist",
            duration = 180,
            size = size,
            source = "Local",
            date = 0,
            path = path,
            available = available,
            fileKey = fileKey,
        )

    private fun id3v23(vararg frames: ByteArray): ByteArray {
        val body = frames.fold(ByteArray(0)) { acc, frame -> acc + frame }
        return byteArrayOf(
            'I'.code.toByte(),
            'D'.code.toByte(),
            '3'.code.toByte(),
            3,
            0,
            0,
            ((body.size shr 21) and 0x7f).toByte(),
            ((body.size shr 14) and 0x7f).toByte(),
            ((body.size shr 7) and 0x7f).toByte(),
            (body.size and 0x7f).toByte(),
        ) + body
    }

    private fun txxx(description: String, value: String): ByteArray {
        val payload =
            byteArrayOf(0) +
                description.toByteArray(Charsets.ISO_8859_1) +
                byteArrayOf(0) +
                value.toByteArray(Charsets.ISO_8859_1)
        val size = payload.size
        return byteArrayOf(
            'T'.code.toByte(),
            'X'.code.toByte(),
            'X'.code.toByte(),
            'X'.code.toByte(),
            (size shr 24).toByte(),
            (size shr 16).toByte(),
            (size shr 8).toByte(),
            size.toByte(),
            0,
            0,
        ) + payload
    }
}

private class PlaybackGainTestPlatform(override val filesDir: File) : Platform {
    override val cacheDir = File(filesDir, "cache").apply { mkdirs() }
    override val fullOptics = true
    override val deviceModel = "gain-resolver-test"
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
    private val preferences = mutableMapOf<String, PlaybackGainTestPreferences>()

    override fun preferences(name: String): Preferences =
        preferences.getOrPut(name) { PlaybackGainTestPreferences() }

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
    override fun openUrl(url: String) = Unit
    override fun personalMessageLink(user: Long, message: Long, account: Long) = ""
    override fun languageSettings(app: SpotygramApp) = Unit
    override fun startDownloads(app: SpotygramApp) = Unit
    override fun stopDownloads(app: SpotygramApp) = Unit
    override fun installer(app: SpotygramApp): UpdateInstallation = error("Not used in gain tests")
    override fun assetName(version: String, abi: String) = ""
    override fun logPlaybackError(code: String) = Unit
}

private class PlaybackGainTestPreferences : Preferences {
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
