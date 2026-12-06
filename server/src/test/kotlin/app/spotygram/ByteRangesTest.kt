package app.spotygram

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ByteRangesTest {
    @Test
    fun missingHeaderMeansWholeFile() {
        assertTrue(ByteRanges.parse(null, 100) is ByteRanges.Result.None)
        assertTrue(ByteRanges.parse("", 100) is ByteRanges.Result.None)
    }

    @Test
    fun openAndBoundedRanges() {
        val open = ByteRanges.parse("bytes=10-", 100) as ByteRanges.Result.Valid
        assertEquals(10, open.start)
        assertEquals(99, open.end)
        assertEquals(90, open.length)
        val bounded = ByteRanges.parse("bytes=10-19", 100) as ByteRanges.Result.Valid
        assertEquals(10, bounded.start)
        assertEquals(19, bounded.end)
        assertEquals(10, bounded.length)
    }

    @Test
    fun endIsClampedToTheFileSize() {
        val clamped = ByteRanges.parse("bytes=90-999", 100) as ByteRanges.Result.Valid
        assertEquals(90, clamped.start)
        assertEquals(99, clamped.end)
    }

    @Test
    fun suffixRangesReadTheTail() {
        val suffix = ByteRanges.parse("bytes=-10", 100) as ByteRanges.Result.Valid
        assertEquals(90, suffix.start)
        assertEquals(99, suffix.end)
        assertEquals(10, suffix.length)
        val larger = ByteRanges.parse("bytes=-1000", 100) as ByteRanges.Result.Valid
        assertEquals(0, larger.start)
        assertEquals(99, larger.end)
    }

    @Test
    fun unsatisfiableBytesRangesAreRejected() {
        assertTrue(ByteRanges.parse("bytes=100-", 100) is ByteRanges.Result.Invalid)
        assertTrue(ByteRanges.parse("bytes=20-10", 100) is ByteRanges.Result.Invalid)
        assertTrue(ByteRanges.parse("bytes=0-1", 0) is ByteRanges.Result.Invalid)
    }

    @Test
    fun unsupportedUnitsAndMalformedHeadersMeanWholeFile() {
        assertTrue(ByteRanges.parse("items=0-1", 100) is ByteRanges.Result.None)
        assertTrue(ByteRanges.parse("nibbles=0-1", 100) is ByteRanges.Result.None)
        assertTrue(ByteRanges.parse("bytes=-", 100) is ByteRanges.Result.None)
        assertTrue(ByteRanges.parse("bytes=abc", 100) is ByteRanges.Result.None)
        assertTrue(ByteRanges.parse("bytes=", 100) is ByteRanges.Result.None)
        assertTrue(ByteRanges.parse("garbage", 100) is ByteRanges.Result.None)
    }

    @Test
    fun mixedMalformedAndUnsatisfiableBytesIsUnsatisfiable() {
        assertTrue(ByteRanges.parse("bytes=abc,100-", 100) is ByteRanges.Result.Invalid)
        assertTrue(ByteRanges.parse("bytes=abc,def", 100) is ByteRanges.Result.None)
    }

    @Test
    fun unitIsCaseInsensitive() {
        val upper = ByteRanges.parse("BYTES=2-4", 10) as ByteRanges.Result.Valid
        assertEquals(2, upper.start)
        assertEquals(4, upper.end)
        val mixed = ByteRanges.parse("  Bytes = 0-0 ", 10) as ByteRanges.Result.Valid
        assertEquals(0, mixed.start)
        assertEquals(0, mixed.end)
    }

    @Test
    fun multiRangeServesFirstSatisfiable() {
        val first = ByteRanges.parse("bytes=0-3,10-13", 20) as ByteRanges.Result.Valid
        assertEquals(0, first.start)
        assertEquals(3, first.end)
        val later = ByteRanges.parse("bytes=100-,5-7", 20) as ByteRanges.Result.Valid
        assertEquals(5, later.start)
        assertEquals(7, later.end)
        assertTrue(ByteRanges.parse("bytes=100-,200-", 20) is ByteRanges.Result.Invalid)
    }

    @Test
    fun overflowingNumbersClampOrStayUnsatisfiable() {
        val end = ByteRanges.parse("bytes=2-999999999999999999999", 10) as ByteRanges.Result.Valid
        assertEquals(2, end.start)
        assertEquals(9, end.end)
        val suffix = ByteRanges.parse("bytes=-999999999999999999999", 10) as ByteRanges.Result.Valid
        assertEquals(0, suffix.start)
        assertEquals(9, suffix.end)
        assertTrue(
            ByteRanges.parse("bytes=999999999999999999999-", 10) is ByteRanges.Result.Invalid
        )
    }
}
