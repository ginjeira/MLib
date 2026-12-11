package app.spotygram

import kotlin.math.log10
import kotlin.math.pow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Test

class AlbumLoudnessTest {
    @Test
    fun emptyAlbumIsNull() {
        assertNull(aggregateAlbumLoudness(emptyList()))
    }

    @Test
    fun energyIsWeightedByDuration() {
        val first = member("a", duration = 100, lufs = -20.0, peak = -3.0, contentKey = "fk:a")
        val second = member("b", duration = 50, lufs = -10.0, peak = -1.0, contentKey = "fk:b")

        val aggregate = aggregateAlbumLoudness(listOf(first, second))!!

        val expected =
            10.0 *
                log10(
                    (10.0.pow(-20.0 / 10.0) * 100 + 10.0.pow(-10.0 / 10.0) * 50) /
                        (100 + 50)
                )
        assertEquals(expected, aggregate.lufs, 1e-9)
        assertEquals(2, aggregate.trackCount)
        assertEquals(LOUDNESS_ANALYSIS_VERSION, aggregate.analysisVersion)
    }

    @Test
    fun longerTrackDominatesTheAverage() {
        val long = member("long", duration = 600, lufs = -10.0, contentKey = "fk:long")
        val short = member("short", duration = 1, lufs = -30.0, contentKey = "fk:short")

        val aggregate = aggregateAlbumLoudness(listOf(long, short))!!
        assertEquals(-10.0, aggregate.lufs, 0.05)
    }

    @Test
    fun zeroDurationCountsAsOneSecond() {
        val zero = member("zero", duration = 0, lufs = -20.0, contentKey = "fk:zero")
        val one = member("one", duration = 1, lufs = -10.0, contentKey = "fk:one")

        val aggregate = aggregateAlbumLoudness(listOf(zero, one))!!
        val expected = 10.0 * log10((10.0.pow(-2.0) + 10.0.pow(-1.0)) / 2)
        assertEquals(expected, aggregate.lufs, 1e-9)
    }

    @Test
    fun truePeakIsTheMaximumFiniteValueOrNull() {
        val members =
            listOf(
                member("a", peak = -3.0, contentKey = "fk:a"),
                member("b", peak = -1.0, contentKey = "fk:b"),
                member("c", peak = Double.NEGATIVE_INFINITY, contentKey = "fk:c"),
            )
        assertEquals(-1.0, aggregateAlbumLoudness(members)!!.truePeakDbtp!!, 0.0)

        val noPeaks =
            listOf(
                member("a", peak = null, contentKey = "fk:a"),
                member("b", peak = Double.POSITIVE_INFINITY, contentKey = "fk:b"),
            )
        assertNull(aggregateAlbumLoudness(noPeaks)!!.truePeakDbtp)
    }

    @Test
    fun anyMemberThatIsNotReadyMakesTheAlbumNull() {
        val members =
            listOf(
                member("a", contentKey = "fk:a"),
                member("b", contentKey = "fk:b", status = LoudnessStatus.PENDING),
            )
        assertNull(aggregateAlbumLoudness(members))
    }

    @Test
    fun staleAnalysisVersionMakesTheAlbumNull() {
        val members =
            listOf(
                member("a", contentKey = "fk:a"),
                member("b", contentKey = "fk:b", version = LOUDNESS_ANALYSIS_VERSION + 1),
            )
        assertNull(aggregateAlbumLoudness(members))
    }

    @Test
    fun nonFiniteOrMissingLufsMakesTheAlbumNull() {
        assertNull(
            aggregateAlbumLoudness(
                listOf(member("a", lufs = Double.NEGATIVE_INFINITY, contentKey = "fk:a"))
            )
        )
        assertNull(
            aggregateAlbumLoudness(listOf(member("a", lufs = null, contentKey = "fk:a")))
        )
    }

    @Test
    fun fingerprintIsDeterministicAndOrderIndependent() {
        val a = member("a", contentKey = "fk:a", size = 10)
        val b = member("b", contentKey = "fk:b", size = 20)

        val forward = aggregateAlbumLoudness(listOf(a, b))!!
        val reverse = aggregateAlbumLoudness(listOf(b, a))!!
        assertEquals(forward.memberFingerprint, reverse.memberFingerprint)
        assertEquals(64, forward.memberFingerprint.length)
        assertEquals(
            forward.memberFingerprint,
            aggregateAlbumLoudness(listOf(a, b))!!.memberFingerprint,
        )
    }

    @Test
    fun fingerprintChangesWithMembershipOrPayload() {
        val base = listOf(member("a", contentKey = "fk:a", size = 10))
        val fingerprint = aggregateAlbumLoudness(base)!!.memberFingerprint

        val added =
            listOf(
                member("a", contentKey = "fk:a", size = 10),
                member("b", contentKey = "fk:b", size = 10),
            )
        assertNotEquals(fingerprint, aggregateAlbumLoudness(added)!!.memberFingerprint)

        val resized = listOf(member("a", contentKey = "fk:a", size = 11))
        assertNotEquals(fingerprint, aggregateAlbumLoudness(resized)!!.memberFingerprint)

        val rekeyed = listOf(member("a", contentKey = "fk:other", size = 10))
        assertNotEquals(fingerprint, aggregateAlbumLoudness(rekeyed)!!.memberFingerprint)
    }

    private fun member(
        trackId: String,
        duration: Int = 180,
        lufs: Double? = -20.0,
        peak: Double? = -2.0,
        contentKey: String = "fk:$trackId",
        size: Long = 1,
        version: Int = LOUDNESS_ANALYSIS_VERSION,
        status: LoudnessStatus = LoudnessStatus.READY,
    ): AlbumMember =
        AlbumMember(
            trackId = trackId,
            durationSeconds = duration,
            record =
                LoudnessTrackRecord(
                    contentKey = contentKey,
                    sourceSize = size,
                    lufs = lufs,
                    truePeakDbtp = peak,
                    status = status,
                    analysisVersion = version,
                ),
        )
}
