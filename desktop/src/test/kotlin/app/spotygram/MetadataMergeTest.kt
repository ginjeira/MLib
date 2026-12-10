package app.spotygram

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class MetadataMergeTest {
    private fun track(
        id: String,
        year: Int = 0,
        genre: String = "",
        art: String = "",
        yearSource: String = "",
        yearLocked: Boolean = false,
        genreSource: String = "",
        genreLocked: Boolean = false,
        size: Long = 1_000,
        path: String = "",
        available: Boolean = true,
        temporary: Boolean = false,
    ) = Track(
        id = id,
        chatId = 1,
        messageId = id.hashCode().toLong(),
        fileId = 0,
        title = "Song",
        artist = "Artist",
        duration = 180,
        size = size,
        source = "Source",
        date = 1,
        art = art,
        path = path,
        available = available,
        temporary = temporary,
        year = year,
        genre = genre,
        yearSource = yearSource,
        yearLocked = yearLocked,
        genreSource = genreSource,
        genreLocked = genreLocked,
    )

    @Test
    fun fillsMissingYearGenreAndArt() {
        val keeper = track("keeper")
        val donor =
            track(
                "donor",
                year = 1999,
                genre = "Rock",
                art = "https://example.test/art.jpg",
                yearSource = "TAG",
                genreSource = "ALBUM",
            )

        val plan = MetadataMerge.plan(keeper, listOf(donor))

        assertEquals(YearMerge(1999, "TAG", false), plan.year)
        assertEquals(GenreMerge("Rock", "ALBUM", false), plan.genre)
        assertEquals("https://example.test/art.jpg", plan.art)
    }

    @Test
    fun neverOverwritesExistingOrLockedFields() {
        val keeper =
            track(
                "keeper",
                year = 2001,
                genre = "Jazz",
                art = "https://example.test/keep.jpg",
                yearLocked = true,
                genreLocked = true,
            )
        val donor =
            track(
                "donor",
                year = 1980,
                genre = "Pop",
                art = "https://example.test/donor.jpg",
                yearSource = "USER",
                genreSource = "USER",
            )

        val plan = MetadataMerge.plan(keeper, listOf(donor))

        assertNull(plan.year)
        assertNull(plan.genre)
        assertNull(plan.art)
    }

    @Test
    fun lockedEmptyFieldsAreNotFilled() {
        val keeper = track("keeper", yearLocked = true, genreLocked = true)
        val donor =
            track(
                "donor",
                year = 1980,
                genre = "Pop",
                art = "https://example.test/donor.jpg",
                yearSource = "USER",
                genreSource = "USER",
            )

        val plan = MetadataMerge.plan(keeper, listOf(donor))

        assertNull(plan.year)
        assertNull(plan.genre)
        assertEquals("https://example.test/donor.jpg", plan.art)
    }

    @Test
    fun prefersUserAndCopiesLock() {
        val keeper = track("keeper")
        val tagged = track("tag", year = 1990, genre = "Rock", yearSource = "TAG", genreSource = "TAG")
        val user =
            track(
                "user",
                year = 1980,
                genre = "Pop",
                yearSource = "USER",
                yearLocked = true,
                genreSource = "USER",
                genreLocked = true,
            )

        val plan = MetadataMerge.plan(keeper, listOf(tagged, user))

        assertEquals(YearMerge(1980, "USER", true), plan.year)
        assertEquals(GenreMerge("Pop", "USER", true), plan.genre)
    }

    @Test
    fun ignoresBlankArt() {
        val keeper = track("keeper")
        val blank = track("blank", art = "")
        val whitespace = track("whitespace", art = "   ")

        val plan = MetadataMerge.plan(keeper, listOf(blank, whitespace))

        assertNull(plan.art)
    }

    @Test
    fun tagBeatsAlbum() {
        val keeper = track("keeper")
        val album = track("album", year = 1990, genre = "Album", yearSource = "ALBUM", genreSource = "ALBUM")
        val tag = track("tag", year = 1991, genre = "Tag", yearSource = "TAG", genreSource = "TAG")

        val plan = MetadataMerge.plan(keeper, listOf(album, tag))

        assertEquals(YearMerge(1991, "TAG", false), plan.year)
        assertEquals(GenreMerge("Tag", "TAG", false), plan.genre)
    }

    @Test
    fun albumBeatsMusicBrainz() {
        val keeper = track("keeper")
        val musicBrainz =
            track(
                "musicbrainz",
                year = 1991,
                genre = "MusicBrainz",
                yearSource = "MUSICBRAINZ",
                genreSource = "MUSICBRAINZ",
            )
        val album = track("album", year = 1990, genre = "Album", yearSource = "ALBUM", genreSource = "ALBUM")

        val plan = MetadataMerge.plan(keeper, listOf(musicBrainz, album))

        assertEquals(YearMerge(1990, "ALBUM", false), plan.year)
        assertEquals(GenreMerge("Album", "ALBUM", false), plan.genre)
    }

    @Test
    fun musicBrainzBeatsItunesAndDeezer() {
        val keeper = track("keeper")
        val deezer = track("deezer", year = 1992, yearSource = "DEEZER")
        val itunes = track("itunes", year = 1991, yearSource = "ITUNES")
        val musicBrainz = track("musicbrainz", year = 1990, yearSource = "MUSICBRAINZ")

        val plan = MetadataMerge.plan(keeper, listOf(deezer, itunes, musicBrainz))

        assertEquals(YearMerge(1990, "MUSICBRAINZ", false), plan.year)
    }

    @Test
    fun lockedDonorBeatsUserAndTag() {
        val keeper = track("keeper")
        val user = track("user", year = 1999, genre = "User", yearSource = "USER", genreSource = "USER")
        val tag = track("tag", year = 1998, genre = "Tag", yearSource = "TAG", genreSource = "TAG")
        val locked =
            track(
                "locked",
                year = 1980,
                genre = "Locked",
                yearSource = "TAG",
                yearLocked = true,
                genreSource = "TAG",
                genreLocked = true,
            )

        val plan = MetadataMerge.plan(keeper, listOf(user, tag, locked))

        assertEquals(YearMerge(1980, "TAG", true), plan.year)
        assertEquals(GenreMerge("Locked", "TAG", true), plan.genre)
    }

    @Test
    fun skipsBlankAndZeroValues() {
        val keeper = track("keeper")
        val emptyYear = track("empty-year", year = 0, yearSource = "USER")
        val blankGenre = track("blank-genre", genre = "   ", genreSource = "USER", year = 1970)
        val blankArt = track("blank-art", art = "   ")

        val plan = MetadataMerge.plan(keeper, listOf(emptyYear, blankGenre, blankArt))

        assertEquals(YearMerge(1970, "", false), plan.year)
        assertNull(plan.genre)
        assertNull(plan.art)
    }

    @Test
    fun noChangePlanForCompleteKeeper() {
        val keeper =
            track(
                "keeper",
                year = 2001,
                genre = "Jazz",
                art = "https://example.test/keep.jpg",
            )
        val donor = track("donor", year = 1980, genre = "Pop", art = "https://example.test/donor.jpg")

        val plan = MetadataMerge.plan(keeper, listOf(donor))

        assertNull(plan.year)
        assertNull(plan.genre)
        assertNull(plan.art)
    }
}
