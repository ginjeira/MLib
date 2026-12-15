package app.spotygram

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SmartMixTest {
    private fun track(
        id: String,
        title: String = "Song $id",
        artist: String = "Artist",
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
        date = 1,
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

    private fun ids(result: SmartMixResult): List<String> = result.tracks.map { it.id }

    @Test
    fun parsesYearsAndDecades() {
        assertEquals(setOf(1980), SmartMix.parseQuery("anos 80").decades)
        assertEquals(setOf(1985), SmartMix.parseQuery("1985").years)
        assertEquals(setOf(1980), SmartMix.parseQuery("80s").decades)
        assertEquals(setOf(2000), SmartMix.parseQuery("2000s").decades)
        assertEquals(setOf(1990), SmartMix.parseQuery("anos noventa").decades)
        assertEquals(setOf(1970), SmartMix.parseQuery("decada de setenta").decades)
        assertEquals(setOf(2020), SmartMix.parseQuery("anos vinte").decades)
    }

    @Test
    fun parsesGenreAliasesAndAccents() {
        assertEquals(listOf("electronic"), SmartMix.parseQuery("eletrónica").genres)
        assertEquals(listOf("electronic"), SmartMix.parseQuery("eletronica").genres)
        assertEquals(listOf("dance"), SmartMix.parseQuery("dança").genres)
        assertEquals(listOf("dance"), SmartMix.parseQuery("danca").genres)
        assertEquals(listOf("electronic", "dance"), SmartMix.parseQuery("edm dance").genres)
        assertEquals(listOf("hip-hop"), SmartMix.parseQuery("hip hop").genres)
        assertEquals(listOf("hip-hop"), SmartMix.parseQuery("rap").genres)
        assertEquals(listOf("bossa nova"), SmartMix.parseQuery("bossa nova").genres)
        assertEquals(listOf("rock"), SmartMix.parseQuery("rock and roll").genres)
    }

    @Test
    fun parsesIntentsAndCombinedQueries() {
        val calmRain = SmartMix.parseQuery("calmas para chuva")
        assertEquals(setOf(SmartIntent.CALM, SmartIntent.RAINY), calmRain.intents)
        assertTrue(calmRain.keywords.isEmpty())

        val workoutRock = SmartMix.parseQuery("rock para treinar")
        assertEquals(listOf("rock"), workoutRock.genres)
        assertEquals(setOf(SmartIntent.WORKOUT), workoutRock.intents)

        assertEquals(setOf(SmartIntent.ENERGETIC), SmartMix.parseQuery("high energy").intents)
        assertEquals(setOf(SmartIntent.PARTY), SmartMix.parseQuery("up beat").intents)
        assertEquals(setOf(SmartIntent.FOCUS), SmartMix.parseQuery("foco").intents)
        assertEquals(setOf(SmartIntent.PARTY), SmartMix.parseQuery("para dançar").intents)
    }

    @Test
    fun parsesPortugueseAndEnglishNaturalLanguagePhrases() {
        val fimDoDia = SmartMix.parseQuery("música para o fim do dia")
        assertEquals(setOf(SmartIntent.NIGHT), fimDoDia.intents)
        assertTrue(fimDoDia.keywords.isEmpty())
        assertTrue(fimDoDia.excludedKeywords.isEmpty())

        val lerNoite = SmartMix.parseQuery("para ler à noite")
        assertEquals(setOf(SmartIntent.FOCUS, SmartIntent.NIGHT), lerNoite.intents)
        assertTrue(lerNoite.keywords.isEmpty())

        val chuvaVerao = SmartMix.parseQuery("chuva de verão")
        assertEquals(setOf(SmartIntent.RAINY, SmartIntent.HAPPY), chuvaVerao.intents)
        assertTrue(chuvaVerao.keywords.isEmpty())

        val cafeManha = SmartMix.parseQuery("café da manhã")
        assertEquals(setOf(SmartIntent.MORNING), cafeManha.intents)
        assertTrue(cafeManha.keywords.isEmpty())

        val roadTripSunset = SmartMix.parseQuery("road trip ao sunset")
        assertEquals(setOf(SmartIntent.DRIVE, SmartIntent.NIGHT), roadTripSunset.intents)
        assertTrue(roadTripSunset.keywords.isEmpty())

        val nascerSol = SmartMix.parseQuery("nascer do sol")
        assertEquals(setOf(SmartIntent.MORNING), nascerSol.intents)
        assertTrue(nascerSol.keywords.isEmpty())

        val endOfDay = SmartMix.parseQuery("music for the end of the day")
        assertEquals(setOf(SmartIntent.NIGHT), endOfDay.intents)
        assertTrue(endOfDay.keywords.isEmpty())

        val readAtNight = SmartMix.parseQuery("to read at night")
        assertEquals(setOf(SmartIntent.FOCUS, SmartIntent.NIGHT), readAtNight.intents)
        assertTrue(readAtNight.keywords.isEmpty())

        val summerRain = SmartMix.parseQuery("summer rain")
        assertEquals(setOf(SmartIntent.HAPPY, SmartIntent.RAINY), summerRain.intents)
        assertTrue(summerRain.keywords.isEmpty())

        val breakfast = SmartMix.parseQuery("breakfast")
        assertEquals(setOf(SmartIntent.MORNING), breakfast.intents)
        assertTrue(breakfast.keywords.isEmpty())

        val afterWork = SmartMix.parseQuery("after work")
        assertEquals(setOf(SmartIntent.NIGHT), afterWork.intents)
        assertTrue(afterWork.keywords.isEmpty())

        val englishRoadTrip = SmartMix.parseQuery("road trip at sunset")
        assertEquals(setOf(SmartIntent.DRIVE, SmartIntent.NIGHT), englishRoadTrip.intents)
        assertTrue(englishRoadTrip.keywords.isEmpty())
    }

    @Test
    fun parsesNegationWithExpandedPhrases() {
        val semFimDoDia = SmartMix.parseQuery("sem fim do dia")
        assertTrue(semFimDoDia.intents.isEmpty())
        assertEquals(setOf(SmartIntent.NIGHT), semFimDoDia.excludedIntents)
        assertTrue(semFimDoDia.keywords.isEmpty())
        assertTrue(semFimDoDia.excludedKeywords.isEmpty())

        val semCafe = SmartMix.parseQuery("sem café da manhã")
        assertTrue(semCafe.intents.isEmpty())
        assertEquals(setOf(SmartIntent.MORNING), semCafe.excludedIntents)
        assertTrue(semCafe.keywords.isEmpty())

        val semVerao = SmartMix.parseQuery("sem verão")
        assertTrue(semVerao.intents.isEmpty())
        assertEquals(setOf(SmartIntent.HAPPY), semVerao.excludedIntents)
        assertTrue(semVerao.keywords.isEmpty())

        val withoutEndOfDay = SmartMix.parseQuery("without end of day")
        assertTrue(withoutEndOfDay.intents.isEmpty())
        assertEquals(setOf(SmartIntent.NIGHT), withoutEndOfDay.excludedIntents)
        assertTrue(withoutEndOfDay.keywords.isEmpty())

        val rockSemFim = SmartMix.parseQuery("rock sem fim do dia")
        assertEquals(listOf("rock"), rockSemFim.genres)
        assertEquals(setOf(SmartIntent.NIGHT), rockSemFim.excludedIntents)
        assertTrue(rockSemFim.keywords.isEmpty())
        assertTrue(rockSemFim.excludedKeywords.isEmpty())

        val semRoadTrip = SmartMix.parseQuery("sem road trip")
        assertTrue(semRoadTrip.intents.isEmpty())
        assertEquals(setOf(SmartIntent.DRIVE), semRoadTrip.excludedIntents)
        assertTrue(semRoadTrip.keywords.isEmpty())
    }

    @Test
    fun expandsGenreAliasesAndUsesLongestPhraseMatch() {
        assertEquals("funk", normalizeSmartGenre("funk"))
        assertEquals("hip-hop", normalizeSmartGenre("hip hop"))
        assertEquals("hip-hop", normalizeSmartGenre("trap"))
        assertEquals("house", normalizeSmartGenre("house"))
        assertEquals("techno", normalizeSmartGenre("techno"))
        assertEquals("trance", normalizeSmartGenre("trance"))
        assertEquals("dance", normalizeSmartGenre("dance"))
        assertEquals("indie", normalizeSmartGenre("indie"))
        assertEquals("alternative", normalizeSmartGenre("alternative"))
        assertEquals("rock", normalizeSmartGenre("pop rock"))
        assertEquals("rock", normalizeSmartGenre("hard rock"))
        assertEquals("metal", normalizeSmartGenre("heavy metal"))
        assertEquals("punk", normalizeSmartGenre("punk"))
        assertEquals("jazz", normalizeSmartGenre("jazz"))
        assertEquals("blues", normalizeSmartGenre("blues"))
        assertEquals("soul", normalizeSmartGenre("soul"))
        assertEquals("rnb", normalizeSmartGenre("r&b"))
        assertEquals("reggae", normalizeSmartGenre("reggae"))
        assertEquals("reggaeton", normalizeSmartGenre("reggaeton"))
        assertEquals("latin", normalizeSmartGenre("latin"))
        assertEquals("world", normalizeSmartGenre("world"))
        assertEquals("classical", normalizeSmartGenre("classical"))
        assertEquals("soundtrack", normalizeSmartGenre("soundtrack"))
        assertEquals("folk", normalizeSmartGenre("folk"))
        assertEquals("country", normalizeSmartGenre("country"))
        assertEquals("fado", normalizeSmartGenre("fado"))
        assertEquals("samba", normalizeSmartGenre("samba"))
        assertEquals("pagode", normalizeSmartGenre("pagode"))
        assertEquals("bossa nova", normalizeSmartGenre("bossa nova"))
        assertEquals("mpb", normalizeSmartGenre("mpb"))
        assertEquals("kizomba", normalizeSmartGenre("kizomba"))
        assertEquals("sertanejo", normalizeSmartGenre("sertanejo"))
        assertEquals("axe", normalizeSmartGenre("axé"))
        assertEquals("gospel", normalizeSmartGenre("gospel"))
        assertEquals("k-pop", normalizeSmartGenre("k-pop"))
        assertEquals("j-pop", normalizeSmartGenre("j-pop"))
        assertEquals("anime", normalizeSmartGenre("anime"))
        assertEquals("lofi", normalizeSmartGenre("lo-fi"))
        assertEquals("lofi", normalizeSmartGenre("chillhop"))
        assertEquals("ambient", normalizeSmartGenre("ambient"))
        assertEquals("ambient", normalizeSmartGenre("new age"))
        assertEquals("disco", normalizeSmartGenre("disco"))
        assertEquals("electronic", normalizeSmartGenre("synthwave"))
        assertEquals("electronic", normalizeSmartGenre("retrowave"))

        val loFiHipHop = SmartMix.parseQuery("lo fi hip hop")
        assertEquals(listOf("lofi"), loFiHipHop.genres)
        assertTrue(loFiHipHop.keywords.isEmpty())

        val kPop = SmartMix.parseQuery("k-pop")
        assertEquals(listOf("k-pop"), kPop.genres)
        assertTrue(kPop.keywords.isEmpty())

        val hardRock = SmartMix.parseQuery("hard rock")
        assertEquals(listOf("rock"), hardRock.genres)
        assertTrue(hardRock.keywords.isEmpty())

        val newAge = SmartMix.parseQuery("new age")
        assertEquals(listOf("ambient"), newAge.genres)
        assertTrue(newAge.keywords.isEmpty())

        val funkCarioca = SmartMix.parseQuery("funk carioca")
        assertEquals(listOf("funk"), funkCarioca.genres)
        assertTrue(funkCarioca.keywords.isEmpty())
    }

    @Test
    fun parsesDurationsBoundsAndShorts() {
        val lessThanFour = SmartMix.parseQuery("menos de 4 minutos")
        assertEquals(240, lessThanFour.durationMaxSec)
        assertEquals(null, lessThanFour.durationMinSec)

        val underFive = SmartMix.parseQuery("under 5 minutes")
        assertEquals(300, underFive.durationMaxSec)

        val moreThanSix = SmartMix.parseQuery("mais de 6 minutos")
        assertEquals(360, moreThanSix.durationMinSec)
        assertEquals(null, moreThanSix.durationMaxSec)

        assertEquals(180, SmartMix.parseQuery("short").durationMaxSec)
        assertEquals(360, SmartMix.parseQuery("long").durationMinSec)
        assertEquals(120, SmartMix.parseQuery("at least 2 minutes").durationMinSec)

        val both = SmartMix.parseQuery("mais de 6 minutos menos de 10 minutos")
        assertEquals(360, both.durationMinSec)
        assertEquals(600, both.durationMaxSec)
    }

    @Test
    fun parsesOfflineAndLikedMarkers() {
        val both = SmartMix.parseQuery("offline favoritas")
        assertTrue(both.offlineOnly)
        assertTrue(both.likedOnly)
        assertTrue(SmartMix.parseQuery("descarregadas").offlineOnly)
        assertTrue(SmartMix.parseQuery("no dispositivo").offlineOnly)
        assertTrue(SmartMix.parseQuery("on device").offlineOnly)
        assertTrue(SmartMix.parseQuery("curtidas").likedOnly)
        assertTrue(SmartMix.parseQuery("favorites").likedOnly)
    }

    @Test
    fun parsesNegationsForGenresIntentsKeywordsAndYears() {
        val mixed = SmartMix.parseQuery("rock sem metal anos 80")
        assertEquals(listOf("rock"), mixed.genres)
        assertEquals(setOf("metal"), mixed.excludedGenres)
        assertEquals(setOf(1980), mixed.decades)

        val noRock = SmartMix.parseQuery("sem rock")
        assertTrue(noRock.genres.isEmpty())
        assertEquals(setOf("rock"), noRock.excludedGenres)

        val noSad = SmartMix.parseQuery("without sad")
        assertEquals(setOf(SmartIntent.SAD), noSad.excludedIntents)

        val noRap = SmartMix.parseQuery("no rap")
        assertEquals(setOf("hip-hop"), noRap.excludedGenres)

        val noKeyword = SmartMix.parseQuery("rock sem foo")
        assertEquals(listOf("rock"), noKeyword.genres)
        assertEquals(setOf("foo"), noKeyword.excludedKeywords)
        assertTrue(noKeyword.keywords.isEmpty())
    }

    @Test
    fun parserTreatsNoAsNegationOnlyBeforeRecognizedGenreOrIntent() {
        val ptRockNoKeyword = SmartMix.parseQuery("rock no zumbi")
        assertEquals(listOf("rock"), ptRockNoKeyword.genres)
        assertTrue(ptRockNoKeyword.excludedGenres.isEmpty())
        assertTrue(ptRockNoKeyword.keywords.contains("zumbi"))
        assertTrue(ptRockNoKeyword.excludedKeywords.isEmpty())

        val ptNoStyleRock = SmartMix.parseQuery("no estilo rock")
        assertEquals(listOf("rock"), ptNoStyleRock.genres)
        assertTrue(ptNoStyleRock.excludedGenres.isEmpty())
        assertTrue(ptNoStyleRock.excludedKeywords.isEmpty())
        assertTrue(ptNoStyleRock.keywords.contains("estilo"))

        val noRap = SmartMix.parseQuery("no rap")
        assertEquals(setOf("hip-hop"), noRap.excludedGenres)
        assertTrue(noRap.genres.isEmpty())

        val noSad = SmartMix.parseQuery("no sad")
        assertEquals(setOf(SmartIntent.SAD), noSad.excludedIntents)
        assertTrue(noSad.intents.isEmpty())
    }

    @Test
    fun parserExtendsEnglishNoNegationLookaheadToFiltersNonFiltersAndPortuguesePhrases() {
        val noEighties = SmartMix.parseQuery("no 80s")
        assertEquals(setOf(1980), noEighties.excludedDecades)
        assertTrue(noEighties.decades.isEmpty())

        val noYear = SmartMix.parseQuery("no 1985")
        assertEquals(setOf(1985), noYear.excludedYears)
        assertTrue(noYear.years.isEmpty())

        val noOffline = SmartMix.parseQuery("no offline")
        assertFalse(noOffline.offlineOnly)
        assertTrue(noOffline.excludedKeywords.isEmpty())

        val noShort = SmartMix.parseQuery("no short")
        assertNull(noShort.durationMaxSec)
        assertNull(noShort.durationMinSec)
        assertTrue(noShort.excludedKeywords.isEmpty())

        val noLong = SmartMix.parseQuery("no long")
        assertNull(noLong.durationMinSec)
        assertNull(noLong.durationMaxSec)
        assertTrue(noLong.excludedKeywords.isEmpty())

        val noFavorites = SmartMix.parseQuery("no favorites")
        assertFalse(noFavorites.likedOnly)
        assertTrue(noFavorites.excludedKeywords.isEmpty())

        val noLiked = SmartMix.parseQuery("no liked")
        assertFalse(noLiked.likedOnly)
        assertTrue(noLiked.excludedKeywords.isEmpty())

        val noUnderFive = SmartMix.parseQuery("no under 5 minutes")
        assertNull(noUnderFive.durationMaxSec)
        assertNull(noUnderFive.durationMinSec)
        assertTrue(noUnderFive.excludedKeywords.isEmpty())

        val ptSummer = SmartMix.parseQuery("no verao")
        assertEquals(setOf(SmartIntent.HAPPY), ptSummer.excludedIntents)
        assertFalse(ptSummer.keywords.contains("verao"))
        assertTrue(ptSummer.excludedKeywords.isEmpty())
        assertTrue(ptSummer.excludedGenres.isEmpty())
        assertTrue(ptSummer.intents.isEmpty())

        val ptStyle = SmartMix.parseQuery("no estilo rock")
        assertTrue(ptStyle.keywords.contains("estilo"))
        assertEquals(listOf("rock"), ptStyle.genres)
        assertTrue(ptStyle.excludedGenres.isEmpty())

        assertTrue(SmartMix.parseQuery("no dispositivo").offlineOnly)
    }

    @Test
    fun parserHandlesNegatedDecadesYearsOfflineLikedAndDuration() {
        val noEighties = SmartMix.parseQuery("sem anos 80")
        assertEquals(setOf(1980), noEighties.excludedDecades)
        assertTrue(noEighties.decades.isEmpty())

        val noYear = SmartMix.parseQuery("sem 1985")
        assertEquals(setOf(1985), noYear.excludedYears)
        assertTrue(noYear.years.isEmpty())

        val noOffline = SmartMix.parseQuery("sem offline")
        assertFalse(noOffline.offlineOnly)

        val noLiked = SmartMix.parseQuery("sem favoritas")
        assertFalse(noLiked.likedOnly)

        val noDurationMax = SmartMix.parseQuery("sem menos de 4 minutos")
        assertEquals(null, noDurationMax.durationMaxSec)
        assertEquals(null, noDurationMax.durationMinSec)

        val noDurationMin = SmartMix.parseQuery("sem mais de 6 minutos")
        assertEquals(null, noDurationMin.durationMaxSec)
        assertEquals(null, noDurationMin.durationMinSec)

        val mixed = SmartMix.parseQuery("rock sem metal anos 80")
        assertEquals(listOf("rock"), mixed.genres)
        assertEquals(setOf("metal"), mixed.excludedGenres)
        assertEquals(setOf(1980), mixed.decades)
        assertTrue(mixed.excludedDecades.isEmpty())
    }

    @Test
    fun searchAppliesNegatedDecadesYearsAndDoesNotTurnNegatedFiltersPositive() {
        val eightiesLocal =
            track("eightiesLocal", genre = "Rock", year = 1985, localPath = "/music/a.mp3")
        val eightiesRemote = track("eightiesRemote", genre = "Rock", year = 1987)
        val nineties = track("nineties", genre = "Rock", year = 1992)
        val likedNinetyFive =
            track("likedNinetyFive", genre = "Rock", year = 1995, liked = true)
        val state =
            LibraryState(
                tracks = listOf(eightiesLocal, eightiesRemote, nineties, likedNinetyFive)
            )

        assertEquals(
            setOf("nineties", "likedNinetyFive"),
            ids(SmartMix.search(state, "sem anos 80")).toSet(),
        )
        assertEquals(
            setOf("eightiesRemote", "nineties", "likedNinetyFive"),
            ids(SmartMix.search(state, "sem 1985")).toSet(),
        )
        assertEquals(
            setOf("eightiesLocal", "eightiesRemote", "nineties", "likedNinetyFive"),
            ids(SmartMix.search(state, "rock sem offline")).toSet(),
        )
        assertEquals(
            setOf("eightiesLocal", "eightiesRemote", "nineties", "likedNinetyFive"),
            ids(SmartMix.search(state, "rock sem favoritas")).toSet(),
        )
        assertEquals(
            setOf("eightiesLocal", "eightiesRemote", "nineties", "likedNinetyFive"),
            ids(SmartMix.search(state, "rock sem menos de 4 minutos")).toSet(),
        )
    }

    @Test
    fun searchTreatsPortugueseNoContractionAsNonNegating() {
        val rock = track("rock", title = "Rock Song", genre = "Rock")
        val pop = track("pop", title = "Pop Song", genre = "Pop")
        val state = LibraryState(tracks = listOf(rock, pop))

        val noKeyword = SmartMix.search(state, "rock no zumbi")
        assertEquals(listOf("rock"), ids(noKeyword))
        assertEquals(listOf("rock"), noKeyword.parsed.genres)
        assertTrue(noKeyword.parsed.excludedGenres.isEmpty())
        assertTrue(noKeyword.parsed.excludedKeywords.isEmpty())

        val noStyle = SmartMix.search(state, "no estilo rock")
        assertEquals(listOf("rock"), ids(noStyle))
        assertEquals(listOf("rock"), noStyle.parsed.genres)
        assertTrue(noStyle.parsed.excludedGenres.isEmpty())
    }

    @Test
    fun searchMatchesRockAndRollTagsAsCanonicalRock() {
        val rockAndRoll = track("rockAndRoll", genre = "Rock & Roll")
        val pop = track("pop", genre = "Pop")
        val state = LibraryState(tracks = listOf(rockAndRoll, pop))

        assertEquals("rock", normalizeSmartGenre("Rock & Roll"))
        assertEquals(listOf("rockAndRoll"), ids(SmartMix.search(state, "rock")))
        assertEquals(setOf("pop"), ids(SmartMix.search(state, "sem rock")).toSet())
    }

    @Test
    fun shuffleTracksIsDeterministicAndSeededByNormalizedQuery() {
        val tracks =
            (1..8).map { index ->
                track(
                    "t$index",
                    title = "Song $index",
                    artist = "Artist $index",
                    genre = "Rock",
                )
            }
        val first = SmartMix.shuffleTracks(tracks, "Rock dos Anos 80").map { it.id }
        val normalizedVariant =
            SmartMix.shuffleTracks(tracks, "  rock, dos anos 80!!!").map { it.id }

        assertEquals(first, normalizedVariant)
        assertEquals(first, SmartMix.shuffleTracks(tracks, "Rock dos Anos 80").map { it.id })
        assertEquals(tracks.map { it.id }.toSet(), first.toSet())
        assertEquals(tracks.size, first.size)
    }

    @Test
    fun parsesKeywordsAndArtistNames() {
        assertEquals(listOf("radiohead"), SmartMix.parseQuery("radiohead").keywords)
        assertEquals(listOf("massive", "attack"), SmartMix.parseQuery("massive attack").keywords)
        val midnightCity = SmartMix.parseQuery("midnight city")
        assertEquals(listOf("midnight"), midnightCity.keywords)
        assertEquals(setOf(SmartIntent.DRIVE), midnightCity.intents)
        val rockArtist = SmartMix.parseQuery("rock radiohead")
        assertEquals(listOf("rock"), rockArtist.genres)
        assertEquals(listOf("radiohead"), rockArtist.keywords)
    }

    @Test
    fun parserHandlesBlankLongMalformedAndPunctuationSafely() {
        assertEquals(SmartQuery(), SmartMix.parseQuery(""))
        assertEquals(SmartQuery(), SmartMix.parseQuery("   \t\n  "))
        assertEquals(SmartQuery(), SmartMix.parseQuery("!!! ??? ..."))

        val punctuation = SmartMix.parseQuery("rock,,, ;;; 80s !!!")
        assertEquals(listOf("rock"), punctuation.genres)
        assertEquals(setOf(1980), punctuation.decades)
        assertTrue(punctuation.keywords.isEmpty())

        val long = SmartMix.parseQuery("rock " + "x".repeat(10_000))
        assertEquals(listOf("rock"), long.genres)
        assertTrue(long.keywords.all { it.length <= 64 })

        val malformed = SmartMix.parseQuery("anos 99999 19x5")
        assertEquals(listOf("99999", "19x5"), malformed.keywords)
        assertTrue(malformed.years.isEmpty())
        assertTrue(malformed.decades.isEmpty())
    }

    @Test
    fun searchAppliesYearsDecadesAndAlbumYearFallback() {
        val direct = track("direct", year = 1985, title = "Direct")
        val eighties = track("eighties", year = 1987, title = "Eighties")
        val nineties = track("nineties", year = 1992, title = "Nineties")
        val albumYear = track("albumYear", year = 0, title = "Album Year")
        val state =
            LibraryState(
                tracks = listOf(direct, eighties, nineties, albumYear),
                albums = listOf(album("album", year = "1984", tracks = listOf("albumYear"))),
            )

        assertEquals(listOf("direct"), ids(SmartMix.search(state, "1985")))
        assertEquals(
            setOf("direct", "eighties", "albumYear"),
            ids(SmartMix.search(state, "anos 80")).toSet(),
        )
        assertEquals(listOf("nineties"), ids(SmartMix.search(state, "90s")))
    }

    @Test
    fun searchMatchesCanonicalGenresAndRequiresAllRequestedGenres() {
        val electronic = track("electronic", genre = "Electronic")
        val accented = track("accented", genre = "Eletrónica")
        val dance = track("dance", genre = "Dance")
        val both = track("both", genre = "Electronic; Dance")
        val rap = track("rap", genre = "Rap")
        val state = LibraryState(tracks = listOf(electronic, accented, dance, both, rap))

        assertEquals(setOf("electronic", "accented", "both"), ids(SmartMix.search(state, "eletrónica")).toSet())
        assertEquals(setOf("electronic", "accented", "both"), ids(SmartMix.search(state, "eletronica")).toSet())
        assertEquals(setOf("dance", "both"), ids(SmartMix.search(state, "dança")).toSet())
        assertEquals(listOf("both"), ids(SmartMix.search(state, "electronic dance")))
        assertEquals(listOf("rap"), ids(SmartMix.search(state, "hip hop")))
    }

    @Test
    fun searchAppliesDurationBoundsAndRejectsUnknownDurations() {
        val short = track("short", duration = 120)
        val medium = track("medium", duration = 240)
        val long = track("long", duration = 400)
        val unknown = track("unknown", duration = 0)
        val state = LibraryState(tracks = listOf(short, medium, long, unknown))

        assertEquals(setOf("short", "medium"), ids(SmartMix.search(state, "menos de 4 minutos")).toSet())
        assertEquals(setOf("long"), ids(SmartMix.search(state, "mais de 6 minutos")).toSet())
        assertEquals(setOf("short"), ids(SmartMix.search(state, "short")).toSet())
        assertEquals(setOf("long"), ids(SmartMix.search(state, "long")).toSet())
        assertEquals(setOf("short", "medium", "long"), ids(SmartMix.search(state, "under 10 minutes")).toSet())
    }

    @Test
    fun searchAppliesOfflineAndLikedFilters() {
        val remote = track("remote", duration = 200)
        val local = track("local", localPath = "/music/local.mp3", duration = 210)
        val temporary = track("temporary", localPath = "/music/temp.mp3", temporary = true, duration = 220)
        val likedLocal =
            track("likedLocal", localPath = "/music/liked.mp3", liked = true, duration = 230)
        val likedRemote = track("likedRemote", liked = true, duration = 240)
        val state = LibraryState(tracks = listOf(remote, local, temporary, likedLocal, likedRemote))

        assertEquals(setOf("local", "likedLocal"), ids(SmartMix.search(state, "offline")).toSet())
        assertEquals(setOf("likedLocal", "likedRemote"), ids(SmartMix.search(state, "favoritas")).toSet())
        assertEquals(listOf("likedLocal"), ids(SmartMix.search(state, "offline favoritas")))
    }

    @Test
    fun searchNeverReturnsExcludedGenreNamedTrackViaIdentityOrRelaxed() {
        val metalDisco =
            track("metalDisco", title = "Metal Disco", artist = "Alpha", genre = "Pop")
        val cleanDisco =
            track("cleanDisco", title = "Night Fever", artist = "Beta", genre = "Disco")
        val state = LibraryState(tracks = listOf(metalDisco, cleanDisco))

        val result = SmartMix.search(state, "disco sem metal")
        assertEquals(listOf("cleanDisco"), ids(result))
        assertFalse("metalDisco" in ids(result))

        val relaxedOnly = LibraryState(tracks = listOf(metalDisco))
        val relaxed = SmartMix.search(relaxedOnly, "disco sem metal")
        assertTrue(relaxed.tracks.isEmpty())
        assertEquals(SmartMixFallback.NO_MATCH, relaxed.fallback)
        assertFalse(relaxed.relaxed)
        assertTrue(relaxed.parsed.excludedGenres.contains("metal"))
    }

    @Test
    fun searchExcludedGenresMatchAllTrackFieldsAndMetadata() {
        val byTitle = track("byTitle", title = "Metal Disco", genre = "Disco")
        val byArtist = track("byArtist", title = "Night Fever", artist = "Metal Band", genre = "Disco")
        val byAlbum = track("byAlbum", title = "Dancing", artist = "Beta", genre = "Disco")
        val byGenre = track("byGenre", title = "Dancing Too", artist = "Gamma", genre = "Metal")
        val bySource =
            track(
                "bySource",
                title = "Dancing Free",
                artist = "Delta",
                genre = "Disco",
                source = "Metal Radio",
            )
        val allowed = track("allowed", title = "Night Fever", artist = "Epsilon", genre = "Disco")
        val state =
            LibraryState(
                tracks = listOf(byTitle, byArtist, byAlbum, byGenre, bySource, allowed),
                albums = listOf(album("metalAlbum", title = "Metal Album", tracks = listOf("byAlbum"))),
            )

        val result = SmartMix.search(state, "disco sem metal")
        assertEquals(listOf("allowed"), ids(result))
        assertFalse(result.tracks.any { it.id in setOf("byTitle", "byArtist", "byAlbum", "byGenre", "bySource") })
    }

    @Test
    fun searchExcludedIntentsMatchTextFieldsAndRelaxedFilters() {
        val byTitle = track("byTitle", title = "Sad Disco", genre = "Disco")
        val byArtist = track("byArtist", title = "Night Fever", artist = "Sad Band", genre = "Disco")
        val byGenre = track("byGenre", title = "Party", artist = "Gamma", genre = "Pop")
        val allowed = track("allowed", title = "Night Fever", artist = "Delta", genre = "Disco")
        val state = LibraryState(tracks = listOf(byTitle, byArtist, byGenre, allowed))

        val result = SmartMix.search(state, "disco sem triste")
        assertEquals(listOf("allowed"), ids(result))
        assertFalse("byTitle" in ids(result))
        assertFalse("byArtist" in ids(result))
    }

    @Test
    fun searchExcludesGenresIntentsAndKeywords() {
        val rock = track("rock", genre = "Rock")
        val mixed = track("mixed", genre = "Rock; Pop")
        val metal = track("metal", genre = "Metal")
        val ambient = track("ambient", genre = "Ambient")
        val rap = track("rap", genre = "Rap")
        val hipHop = track("hipHop", genre = "Hip Hop")
        val missing = track("missing", title = "Mystery")
        val state = LibraryState(tracks = listOf(rock, mixed, metal, ambient, rap, hipHop, missing))

        assertEquals(
            setOf("metal", "ambient", "rap", "hipHop", "missing"),
            ids(SmartMix.search(state, "sem rock")).toSet(),
        )
        assertEquals(
            setOf("rock", "mixed", "metal", "ambient", "missing"),
            ids(SmartMix.search(state, "no rap")).toSet(),
        )
        assertEquals(
            setOf("rock", "mixed", "ambient", "rap", "hipHop", "missing"),
            ids(SmartMix.search(state, "sem metal")).toSet(),
        )
        assertEquals(
            setOf("rock", "mixed", "ambient", "rap", "hipHop", "missing"),
            ids(SmartMix.search(state, "sem agressivo")).toSet(),
        )
    }

    @Test
    fun searchExcludedIntentsIgnoreMissingGenreMetadata() {
        val blues = track("blues", genre = "Blues")
        val pop = track("pop", genre = "Pop")
        val missing = track("missing", title = "Mystery")
        val state = LibraryState(tracks = listOf(blues, pop, missing))

        assertEquals(setOf("pop", "missing"), ids(SmartMix.search(state, "without sad")).toSet())
    }

    @Test
    fun searchExcludesKeywordsAcrossTextFields() {
        val byTitle = track("byTitle", title = "Foo Song", genre = "Rock")
        val byArtist = track("byArtist", title = "Clean", artist = "Foo Band", genre = "Rock")
        val byAlbum = track("byAlbum", title = "Clean Album", genre = "Rock")
        val byGenre = track("byGenre", title = "Clean Genre", genre = "Foo")
        val bySource = track("bySource", title = "Clean Source", genre = "Rock", source = "Foo Source")
        val clean = track("clean", title = "Clean", genre = "Rock")
        val state =
            LibraryState(
                tracks = listOf(byTitle, byArtist, byAlbum, byGenre, bySource, clean),
                albums = listOf(album("fooAlbum", title = "Foo Album", tracks = listOf("byAlbum"))),
            )

        assertEquals(listOf("clean"), ids(SmartMix.search(state, "sem foo")))
    }

    @Test
    fun searchMatchesKeywordsInTitleArtistAndAlbum() {
        val title = track("title", title = "Midnight City", artist = "A")
        val albumTrack = track("albumTrack", title = "Other", artist = "B")
        val artist = track("artist", title = "Creep", artist = "Radiohead")
        val unrelated = track("unrelated", title = "Daylight", artist = "C")
        val state =
            LibraryState(
                tracks = listOf(title, albumTrack, artist, unrelated),
                albums = listOf(album("midnightAlbum", title = "Midnight", tracks = listOf("albumTrack"))),
            )

        assertEquals(setOf("title", "albumTrack"), ids(SmartMix.search(state, "midnight")).toSet())
        assertEquals(listOf("artist"), ids(SmartMix.search(state, "radiohead")))
        assertEquals(listOf("artist"), ids(SmartMix.search(state, "creep")))

        val multiKeyword = SmartMix.search(state, "midnight radiohead")
        assertTrue(multiKeyword.tracks.isEmpty())
        assertEquals(SmartMixFallback.NO_MATCH, multiKeyword.fallback)
        assertFalse(multiKeyword.relaxed)
    }

    @Test
    fun searchTreatsKeywordsAsBoostOnlyWithSemanticConstraints() {
        val ambient = track("ambient", title = "Soft Light", genre = "Ambient")
        val sofa = track("sofa", title = "Sofa Song", genre = "Pop")
        val rock = track("rock", title = "Highway", genre = "Rock")
        val metal = track("metal", title = "Loud", genre = "Metal")
        val state = LibraryState(tracks = listOf(ambient, sofa, rock, metal))

        val matched = SmartMix.search(state, "calmas para o meu sofá")
        assertEquals(setOf("ambient", "sofa", "rock", "metal"), ids(matched).toSet())
        assertTrue(ids(matched).indexOf("ambient") < ids(matched).indexOf("metal"))
        assertEquals(SmartMixFallback.NONE, matched.fallback)
        assertFalse(matched.relaxed)

        val relaxed = SmartMix.search(state, "calmas para o meu zumbi")
        assertEquals(setOf("ambient", "sofa", "rock", "metal"), ids(relaxed).toSet())
        assertTrue(ids(relaxed).indexOf("ambient") < ids(relaxed).indexOf("metal"))
        assertEquals(SmartMixFallback.RELAXED_KEYWORDS, relaxed.fallback)
        assertTrue(relaxed.relaxed)

        val rockOnly = SmartMix.search(state, "rock para uma viagem ao fim do dia")
        assertEquals(listOf("rock"), ids(rockOnly))
        assertEquals(SmartMixFallback.NONE, rockOnly.fallback)
        assertFalse(rockOnly.relaxed)
    }

    @Test
    fun searchBroadensSmallIncidentalKeywordMatchesButKeepsIdentityAndGibberishBehavior() {
        val incidental = track("incidental", title = "Poeira do Deserto", artist = "Banda A")
        val neutral = track("neutral", title = "Neutral Song", artist = "Banda B")
        val ambient =
            track("ambient", title = "Soft Light", artist = "Banda C", genre = "Ambient")
        val rock = track("rock", title = "Highway", artist = "Banda D", genre = "Rock")
        val extra = track("extra", title = "Another Song", artist = "Banda E")
        val state =
            LibraryState(tracks = listOf(neutral, ambient, incidental, rock, extra))

        val broadened = SmartMix.search(state, "deserto sozinho")
        assertEquals(
            setOf("incidental", "neutral", "ambient", "rock", "extra"),
            ids(broadened).toSet(),
        )
        assertEquals("incidental", ids(broadened).first())
        assertEquals(SmartMixFallback.RELAXED_KEYWORDS, broadened.fallback)
        assertTrue(broadened.relaxed)

        val queen1 = track("queen1", title = "Bohemian Rhapsody", artist = "Queen")
        val queen2 = track("queen2", title = "We Will Rock You", artist = "Queen")
        val other = track("other", title = "Other Song", artist = "Other")
        val queenState = LibraryState(tracks = listOf(queen1, other, queen2))

        val identity = SmartMix.search(queenState, "Queen")
        assertEquals(setOf("queen1", "queen2"), ids(identity).toSet())
        assertEquals(SmartMixFallback.NONE, identity.fallback)
        assertFalse(identity.relaxed)

        val gibberish = SmartMix.search(queenState, "zxcvbn")
        assertEquals(setOf("queen1", "queen2", "other"), ids(gibberish).toSet())
        assertEquals(SmartMixFallback.RELAXED_KEYWORDS, gibberish.fallback)
        assertTrue(gibberish.relaxed)
    }

    @Test
    fun searchRequiresStrictRawIdentityForTitlesAndArtistTokens() {
        val midnight = track("midnight", title = "Midnight City", artist = "M83")
        val midnightOnly = track("midnightOnly", title = "Midnight", artist = "Other")
        val cityOnly = track("cityOnly", title = "City Lights", artist = "Other Two")
        val bohemian = track("bohemian", title = "Bohemian Rhapsody", artist = "Queen")
        val partialBohemian = track("partialBohemian", title = "Bohemian", artist = "Other")
        val partialRhapsody = track("partialRhapsody", title = "Rhapsody", artist = "Other")
        val beatles = track("beatles", title = "Hey Jude", artist = "The Beatles")
        val beatleTribute = track("beatleTribute", title = "Yesterday", artist = "Beatle Mania")
        val floyd = track("floyd", title = "Wish You Were Here", artist = "Pink Floyd")
        val pinkOnly = track("pinkOnly", title = "Wish You Were Here", artist = "Pink")
        val state =
            LibraryState(
                tracks =
                    listOf(
                        midnight,
                        midnightOnly,
                        cityOnly,
                        bohemian,
                        partialBohemian,
                        partialRhapsody,
                        beatles,
                        beatleTribute,
                        floyd,
                        pinkOnly,
                    )
            )

        val midnightResult = SmartMix.search(state, "Midnight City")
        assertEquals(listOf("midnight"), ids(midnightResult))
        assertEquals(SmartMixFallback.NONE, midnightResult.fallback)
        assertFalse(midnightResult.relaxed)

        val rhapsodyResult = SmartMix.search(state, "Bohemian Rhapsody")
        assertEquals(listOf("bohemian"), ids(rhapsodyResult))
        assertEquals(SmartMixFallback.NONE, rhapsodyResult.fallback)
        assertFalse(rhapsodyResult.relaxed)

        assertEquals(listOf("beatles"), ids(SmartMix.search(state, "Beatles")))
        assertEquals(listOf("floyd"), ids(SmartMix.search(state, "Floyd")))
    }

    @Test
    fun searchKeepsAliasQueriesStrictWhenTitlesMatch() {
        val work = track("work", title = "Work", artist = "Rihanna", genre = "Pop")
        val home = track("home", title = "Home", artist = "Edward Sharpe", genre = "Pop")
        val car = track("car", title = "Car", artist = "Built to Spill", genre = "Pop")
        val road = track("road", title = "Road", artist = "Band", genre = "Pop")
        val read = track("read", title = "Read", artist = "Band", genre = "Pop")
        val code = track("code", title = "Code", artist = "Band", genre = "Pop")
        val sol = track("sol", title = "Sol", artist = "Band", genre = "Pop")
        val mar = track("mar", title = "Mar", artist = "Band", genre = "Pop")
        val casa = track("casa", title = "Casa", artist = "Band", genre = "Pop")
        val anime = track("anime", title = "Anime", artist = "Band", genre = "Pop")
        val animeGenre = track("animeGenre", title = "Other Song", artist = "Band", genre = "Anime")
        val calmDecoy = track("calmDecoy", title = "Soft Light", artist = "Band", genre = "Ambient")
        val focusDecoy = track("focusDecoy", title = "Study", artist = "Band", genre = "Ambient")
        val driveDecoy = track("driveDecoy", title = "Highway", artist = "Band", genre = "Rock")
        val happyDecoy = track("happyDecoy", title = "Sunshine", artist = "Band", genre = "Pop")
        val state =
            LibraryState(
                tracks =
                    listOf(
                        work,
                        home,
                        car,
                        road,
                        read,
                        code,
                        sol,
                        mar,
                        casa,
                        anime,
                        animeGenre,
                        calmDecoy,
                        focusDecoy,
                        driveDecoy,
                        happyDecoy,
                    )
            )

        val expected =
            listOf(
                "Work" to "work",
                "Home" to "home",
                "Car" to "car",
                "Road" to "road",
                "Read" to "read",
                "Code" to "code",
                "Sol" to "sol",
                "Mar" to "mar",
                "Casa" to "casa",
                "Anime" to "anime",
            )
        for ((query, id) in expected) {
            val result = SmartMix.search(state, query)
            assertEquals(listOf(id), ids(result))
            assertEquals(SmartMixFallback.NONE, result.fallback)
            assertFalse(result.relaxed)
        }
    }

    @Test
    fun searchRockRadioheadReturnsOnlyRadioheadRock() {
        val radioheadRock = track("radioheadRock", title = "Rock Song", artist = "Radiohead", genre = "Rock")
        val radioheadPop = track("radioheadPop", title = "Pop Song", artist = "Radiohead", genre = "Pop")
        val unrelatedRock = track("unrelatedRock", title = "Rock Song", artist = "Other Band", genre = "Rock")
        val state = LibraryState(tracks = listOf(radioheadPop, unrelatedRock, radioheadRock))

        val result = SmartMix.search(state, "rock radiohead")
        assertEquals(listOf("radioheadRock"), ids(result))
        assertEquals(SmartMixFallback.NONE, result.fallback)
        assertFalse(result.relaxed)
    }

    @Test
    fun searchRadioheadSemAoVivoExcludesLiveTracks() {
        val studio = track("studio", title = "Creep", artist = "Radiohead", genre = "Alternative")
        val live = track("live", title = "Ao Vivo em Lisboa", artist = "Radiohead", genre = "Alternative")
        val studio2 = track("studio2", title = "Karma Police", artist = "Radiohead", genre = "Alternative")
        val state = LibraryState(tracks = listOf(studio, live, studio2))

        val result = SmartMix.search(state, "radiohead sem ao vivo")
        assertEquals(setOf("studio", "studio2"), ids(result).toSet())
        assertFalse(ids(result).contains("live"))
        assertEquals(SmartMixFallback.NONE, result.fallback)
        assertFalse(result.relaxed)
    }

    @Test
    fun searchSemanticDescriptiveKeywordsWithoutTitleHitsStayBroad() {
        val rock1 = track("rock1", title = "Highway", artist = "Band A", genre = "Rock")
        val rock2 = track("rock2", title = "Thunder", artist = "Band B", genre = "Rock")
        val pop = track("pop", title = "Sunshine", artist = "Band C", genre = "Pop")
        val state = LibraryState(tracks = listOf(rock1, pop, rock2))

        val rockResult = SmartMix.search(state, "rock epico")
        assertEquals(setOf("rock1", "rock2"), ids(rockResult).toSet())
        assertEquals(SmartMixFallback.RELAXED_KEYWORDS, rockResult.fallback)
        assertTrue(rockResult.relaxed)

        val calmResult = SmartMix.search(state, "calmas com violino")
        assertEquals(setOf("rock1", "pop", "rock2"), ids(calmResult).toSet())
        assertEquals(SmartMixFallback.RELAXED_KEYWORDS, calmResult.fallback)
        assertTrue(calmResult.relaxed)
    }

    @Test
    fun searchReportsFallbackFlagsAndRelaxedState() {
        val exact = track("exact", title = "Target", artist = "Band", genre = "Rock")
        val other = track("other", title = "Other", artist = "Band", genre = "Rock")
        val state = LibraryState(tracks = listOf(exact, other))

        val identity = SmartMix.search(state, "Target")
        assertEquals(listOf("exact"), ids(identity))
        assertEquals(SmartMixFallback.NONE, identity.fallback)
        assertFalse(identity.relaxed)

        val relaxedKeywords = SmartMix.search(state, "rock zzz")
        assertEquals(setOf("exact", "other"), ids(relaxedKeywords).toSet())
        assertEquals(SmartMixFallback.RELAXED_KEYWORDS, relaxedKeywords.fallback)
        assertTrue(relaxedKeywords.relaxed)

        val noMatch = SmartMix.search(state, "rock sem rock")
        assertTrue(noMatch.tracks.isEmpty())
        assertEquals(SmartMixFallback.NO_MATCH, noMatch.fallback)
        assertFalse(noMatch.relaxed)

        val contradictoryIdentity = SmartMix.search(state, "Target Other")
        assertTrue(contradictoryIdentity.tracks.isEmpty())
        assertEquals(SmartMixFallback.NO_MATCH, contradictoryIdentity.fallback)
        assertFalse(contradictoryIdentity.relaxed)
    }

    @Test
    fun searchTextScoringPrefersExactTitleOverSubstring() {
        val exact = track("exact", title = "Star", artist = "Zed")
        val substring = track("substring", title = "Starshine", artist = "Alpha")
        val artistToken = track("artistToken", title = "Other", artist = "Star Band")
        val state = LibraryState(tracks = listOf(substring, artistToken, exact))

        assertEquals(listOf("exact", "artistToken"), ids(SmartMix.search(state, "star")))
    }

    @Test
    fun searchSoftIntentRankingPrefersCalmGenresAndKeepsNeutralTracks() {
        val ambient = track("ambient", genre = "Ambient")
        val classical = track("classical", genre = "Classical")
        val metal = track("metal", genre = "Metal")
        val neutral = track("neutral", title = "Neutral")
        val state = LibraryState(tracks = listOf(metal, neutral, ambient, classical))

        val result = SmartMix.search(state, "calmas")
        assertTrue(result.tracks.any { it.id == "neutral" })
        assertTrue(result.tracks.indexOfFirst { it.id == "ambient" } < result.tracks.indexOfFirst { it.id == "metal" })
        assertTrue(result.tracks.indexOfFirst { it.id == "classical" } < result.tracks.indexOfFirst { it.id == "metal" })
        assertEquals(SmartMixFallback.NONE, result.fallback)
    }

    @Test
    fun searchWorkoutIntentRanksHighEnergyGenres() {
        val electronic = track("electronic", genre = "Electronic")
        val rock = track("rock", genre = "Rock")
        val dance = track("dance", genre = "Dance")
        val ambient = track("ambient", genre = "Ambient")
        val classical = track("classical", genre = "Classical")
        val neutral = track("neutral")
        val state = LibraryState(tracks = listOf(ambient, classical, neutral, rock, dance, electronic))

        val result = ids(SmartMix.search(state, "para treinar"))
        assertEquals(setOf("electronic", "rock", "dance"), result.take(3).toSet())
    }

    @Test
    fun searchCollapsesDuplicatesDeterministicallyWhenEnabled() {
        val remote =
            track("a-remote", title = "Same", artist = "Artist", duration = 180, size = 5_000)
        val local =
            track(
                "z-local",
                title = "Same",
                artist = "Artist",
                duration = 180,
                size = 5_000,
                localPath = "/music/same.mp3",
                available = false,
            )
        val hiddenDuplicate =
            track(
                "hidden",
                title = "Same",
                artist = "Artist",
                duration = 180,
                size = 5_000,
                inLibrary = false,
            )
        val state = LibraryState(tracks = listOf(remote, hiddenDuplicate, local))

        val hiddenResult = SmartMix.search(state, "same", SmartMixOptions(hideDuplicates = true))
        assertEquals(listOf("z-local"), ids(hiddenResult))

        val visibleResult = SmartMix.search(state, "same", SmartMixOptions(hideDuplicates = false))
        assertEquals(setOf("a-remote", "z-local"), ids(visibleResult).toSet())
        assertFalse(ids(visibleResult).contains("hidden"))
    }

    @Test
    fun searchDuplicateCollapseUsesStableIdForEqualRankCopies() {
        val second =
            track("b-copy", title = "Same", artist = "Artist", duration = 180, size = 5_000)
        val first =
            track("a-copy", title = "Same", artist = "Artist", duration = 180, size = 5_000)
        val state = LibraryState(tracks = listOf(second, first))

        assertEquals(listOf("a-copy"), ids(SmartMix.search(state, "same")))
    }

    @Test
    fun searchExcludesUnavailableAndNonLibraryTracks() {
        val remote = track("remote", title = "Melody Remote")
        val unavailable = track("unavailable", title = "Melody Unavailable", available = false)
        val local = track("local", title = "Melody Local", localPath = "/music/local.mp3", available = false)
        val hidden = track("hidden", title = "Melody Hidden", inLibrary = false)
        val state = LibraryState(tracks = listOf(remote, unavailable, local, hidden))

        assertEquals(setOf("remote", "local"), ids(SmartMix.search(state, "melody")).toSet())
    }

    @Test
    fun searchTieOrderingIsDeterministicIndependentOfInputOrder() {
        val a =
            track("a", title = "Song", artist = "Alpha", genre = "Rock", duration = 101)
        val b =
            track("b", title = "Song", artist = "alpha", genre = "Rock", duration = 102)
        val c =
            track("c", title = "Song", artist = "Beta", genre = "Rock", duration = 103)
        val d =
            track("d", title = "Another", artist = "Alpha", genre = "Rock", duration = 104)
        val forward = LibraryState(tracks = listOf(a, b, c, d))
        val reverse = LibraryState(tracks = listOf(d, c, b, a))
        val expected = listOf("d", "a", "b", "c")

        assertEquals(expected, ids(SmartMix.search(forward, "rock")))
        assertEquals(expected, ids(SmartMix.search(reverse, "rock")))
    }

    @Test
    fun searchLikedBoostBreaksOtherwiseEqualScores() {
        val unliked = track("a", title = "Song", artist = "Alpha", genre = "Rock")
        val liked = track("z", title = "Song", artist = "Zed", genre = "Rock", liked = true)
        val state = LibraryState(tracks = listOf(unliked, liked))

        assertEquals(listOf("z", "a"), ids(SmartMix.search(state, "rock")))
    }

    @Test
    fun searchHonorsLimit() {
        val tracks =
            (1..5).map { index -> track("t$index", title = "Song $index", genre = "Rock") }
        val state = LibraryState(tracks = tracks)

        assertEquals(2, SmartMix.search(state, "rock", SmartMixOptions(limit = 2)).tracks.size)
        assertTrue(SmartMix.search(state, "rock", SmartMixOptions(limit = 0)).tracks.isEmpty())
        assertTrue(SmartMix.search(state, "rock", SmartMixOptions(limit = -3)).tracks.isEmpty())
    }

    @Test
    fun searchRelaxesKeywordsWhilePreservingHardFilters() {
        val matching =
            track(
                "matching",
                title = "Unrelated",
                genre = "Rock",
                year = 1985,
                localPath = "/music/a.mp3",
            )
        val wrongGenre =
            track(
                "wrongGenre",
                title = "Zebra",
                genre = "Pop",
                year = 1985,
                localPath = "/music/b.mp3",
            )
        val wrongYear =
            track(
                "wrongYear",
                title = "Zebra",
                genre = "Rock",
                year = 1995,
                localPath = "/music/c.mp3",
            )
        val excludedGenre =
            track(
                "excludedGenre",
                title = "Zebra",
                genre = "Metal",
                year = 1985,
                localPath = "/music/d.mp3",
            )
        val remote =
            track(
                "remote",
                title = "Zebra",
                genre = "Rock",
                year = 1985,
                localPath = "",
            )
        val state =
            LibraryState(
                tracks = listOf(matching, wrongGenre, wrongYear, excludedGenre, remote)
            )

        val result = SmartMix.search(state, "zebra rock sem metal anos 80 offline")
        assertEquals(listOf("matching"), ids(result))
        assertEquals(SmartMixFallback.RELAXED_KEYWORDS, result.fallback)
        assertTrue(result.relaxed)
    }

    @Test
    fun searchReturnsNoMatchForContradictionsEmptyInputsAndUnavailableOnly() {
        val rock = track("rock", title = "Zebra", genre = "Rock")
        val metal = track("metal", title = "Zebra", genre = "Metal")
        val state = LibraryState(tracks = listOf(rock, metal))

        val contradiction = SmartMix.search(state, "rock sem rock")
        assertTrue(contradiction.tracks.isEmpty())
        assertTrue(contradiction.mixTracks.isEmpty())
        assertEquals(SmartMixFallback.NO_MATCH, contradiction.fallback)
        assertFalse(contradiction.relaxed)

        val blank = SmartMix.search(state, "   ")
        assertTrue(blank.tracks.isEmpty())
        assertEquals(SmartMixFallback.NO_MATCH, blank.fallback)
        assertFalse(blank.relaxed)

        val noLocal = SmartMix.search(state, "offline")
        assertTrue(noLocal.tracks.isEmpty())
        assertEquals(SmartMixFallback.NO_MATCH, noLocal.fallback)
        assertFalse(noLocal.relaxed)

        val emptyLibrary = SmartMix.search(LibraryState(), "rock")
        assertTrue(emptyLibrary.tracks.isEmpty())
        assertEquals(SmartMixFallback.NO_MATCH, emptyLibrary.fallback)

        val unavailableOnly =
            LibraryState(listOf(track("a", title = "Zebra", genre = "Rock", available = false)))
        val unavailableResult = SmartMix.search(unavailableOnly, "zebra")
        assertTrue(unavailableResult.tracks.isEmpty())
        assertEquals(SmartMixFallback.NO_MATCH, unavailableResult.fallback)
        assertFalse(unavailableResult.relaxed)
    }

    @Test
    fun searchRelaxesHardGenreFallbackWhenNoExactMatch() {
        val state = LibraryState(listOf(track("rock", genre = "Rock")))
        val result = SmartMix.search(state, "jazz")
        assertEquals(listOf("rock"), ids(result))
        assertEquals(SmartMixFallback.RELAXED_FILTERS, result.fallback)
        assertTrue(result.relaxed)
        assertFalse(result.parsed.genres.isEmpty())
    }

    @Test
    fun mixTracksHonorsMixLimitAndPerArtistCapInRankedOrder() {
        val state =
            LibraryState(
                tracks =
                    listOf(
                        track("a1", title = "Song 1", artist = "Alpha", genre = "Rock"),
                        track("a2", title = "Song 2", artist = "Alpha", genre = "Rock"),
                        track("a3", title = "Song 3", artist = "Alpha", genre = "Rock"),
                        track("b1", title = "Song 1", artist = "Beta", genre = "Rock"),
                        track("c1", title = "Song 1", artist = "Gamma", genre = "Rock"),
                    )
            )
        val options = SmartMixOptions(limit = 10, mixLimit = 4, maxPerArtist = 2)
        val result = SmartMix.search(state, "rock", options)

        assertEquals(listOf("a1", "a2", "a3", "b1", "c1"), ids(result))
        assertEquals(listOf("a1", "a2", "b1", "c1"), result.mixTracks.map { it.id })
        assertEquals(result.mixTracks.size, result.mixTracks.map { it.id }.distinct().size)
    }

    @Test
    fun mixTracksTreatsBlankArtistsAsOneUnknownGroup() {
        val state =
            LibraryState(
                tracks =
                    listOf(
                        track("b1", title = "A Song", artist = "", genre = "Rock"),
                        track("b2", title = "B Song", artist = "   ", genre = "Rock"),
                        track("b3", title = "C Song", artist = "", genre = "Rock"),
                    )
            )
        val result =
            SmartMix.search(state, "rock", SmartMixOptions(mixLimit = 10, maxPerArtist = 1))

        assertEquals(listOf("b1"), result.mixTracks.map { it.id })
    }

    @Test
    fun mixTracksHandlesInvalidOptionsSafely() {
        val state =
            LibraryState(
                tracks =
                    listOf(
                        track("a", title = "Song", artist = "Alpha", genre = "Rock"),
                        track("b", title = "Song", artist = "Beta", genre = "Rock"),
                    )
            )

        val zeroLimit =
            SmartMix.search(state, "rock", SmartMixOptions(limit = 0, mixLimit = -5, maxPerArtist = -1))
        assertTrue(zeroLimit.tracks.isEmpty())
        assertTrue(zeroLimit.mixTracks.isEmpty())

        val zeroMix =
            SmartMix.search(state, "rock", SmartMixOptions(limit = 10, mixLimit = 0, maxPerArtist = 2))
        assertEquals(listOf("a", "b"), ids(zeroMix))
        assertTrue(zeroMix.mixTracks.isEmpty())

        val zeroArtistCap =
            SmartMix.search(state, "rock", SmartMixOptions(limit = 10, mixLimit = 10, maxPerArtist = 0))
        assertEquals(listOf("a", "b"), ids(zeroArtistCap))
        assertTrue(zeroArtistCap.mixTracks.isEmpty())

        val negativeLimitNoMix =
            SmartMix.search(state, "rock", SmartMixOptions(limit = -1, mixLimit = 2, maxPerArtist = 1))
        assertTrue(negativeLimitNoMix.tracks.isEmpty())
    }

    @Test
    fun parserAliasesDiscotecaToDisco() {
        val discoteca = SmartMix.parseQuery("discoteca")
        assertEquals(listOf("disco"), discoteca.genres)
        assertTrue(discoteca.keywords.isEmpty())
        assertTrue(discoteca.excludedKeywords.isEmpty())
        assertEquals("disco", normalizeSmartGenre("discoteca"))

        val combined = SmartMix.parseQuery("discoteca anos 80")
        assertEquals(listOf("disco"), combined.genres)
        assertEquals(setOf(1980), combined.decades)
        assertTrue(combined.keywords.isEmpty())
    }

    @Test
    fun searchDiscotecaUsesDiscoHandlingAndRelaxesNonExactMetadata() {
        val dance = track("dance", title = "Dance Floor", artist = "Alpha", genre = "Dance")
        val funk = track("funk", title = "Funk Machine", artist = "Beta", genre = "Funk")
        val electronic = track("electronic", title = "Synth Wave", artist = "Gamma", genre = "Electronic")
        val pop = track("pop", title = "Sunshine", artist = "Delta", genre = "Pop")
        val noGenre = track("noGenre", title = "Mystery", artist = "Epsilon", genre = "")
        val state = LibraryState(tracks = listOf(noGenre, pop, dance, electronic, funk))

        val discoResult = SmartMix.search(state, "disco")
        assertEquals(setOf("dance", "funk", "electronic", "pop", "noGenre"), ids(discoResult).toSet())
        assertEquals(SmartMixFallback.RELAXED_FILTERS, discoResult.fallback)
        assertTrue(discoResult.relaxed)
        assertTrue(ids(discoResult).indexOf("dance") < ids(discoResult).indexOf("noGenre"))
        assertTrue(ids(discoResult).indexOf("funk") < ids(discoResult).indexOf("noGenre"))

        val discotecaResult = SmartMix.search(state, "discoteca")
        assertEquals(ids(discoResult), ids(discotecaResult))
        assertEquals(SmartMixFallback.RELAXED_FILTERS, discotecaResult.fallback)
        assertTrue(discotecaResult.relaxed)
    }

    @Test
    fun searchDiscoAndDiscotecaWithDecadeMetadataGapsRanksBestMatches() {
        val both =
            track("both", title = "Dance Floor", artist = "Alpha", genre = "Dance", year = 1986)
        val genreOnly =
            track("genreOnly", title = "Night Fever", artist = "Beta", genre = "Disco", year = 0)
        val yearOnly =
            track("yearOnly", title = "Retro Night", artist = "Gamma", genre = "", year = 1985)
        val wrongYear =
            track("wrongYear", title = "Modern Pop", artist = "Delta", genre = "Pop", year = 1995)
        val titleDisco =
            track("titleDisco", title = "Disco Night", artist = "Epsilon", genre = "", year = 1990)
        val state = LibraryState(tracks = listOf(wrongYear, yearOnly, titleDisco, genreOnly, both))

        for (query in listOf("disco anos 80", "discoteca anos 80")) {
            val result = SmartMix.search(state, query)
            assertEquals(SmartMixFallback.RELAXED_FILTERS, result.fallback)
            assertTrue(result.relaxed)
            assertTrue(ids(result).containsAll(listOf("both", "genreOnly", "yearOnly", "titleDisco")))
            assertEquals("both", ids(result).first())
        }
    }

    @Test
    fun searchStrictExactGenreAndDecadeStillReturnsNoneFallback() {
        val exact =
            track("exact", title = "Night Fever", artist = "Alpha", genre = "Disco", year = 1985)
        val other =
            track("other", title = "Dance Floor", artist = "Beta", genre = "Dance", year = 1985)
        val state = LibraryState(tracks = listOf(other, exact))

        val result = SmartMix.search(state, "disco anos 80")
        assertEquals(listOf("exact"), ids(result))
        assertEquals(SmartMixFallback.NONE, result.fallback)
        assertFalse(result.relaxed)

        val discotecaResult = SmartMix.search(state, "discoteca")
        assertEquals(listOf("exact"), ids(discotecaResult))
        assertEquals(SmartMixFallback.NONE, discotecaResult.fallback)
        assertFalse(discotecaResult.relaxed)
    }

    @Test
    fun searchRelaxedFiltersPreserveExclusionsDurationOfflineAndLiked() {
        val allowed =
            track(
                "allowed",
                title = "Night",
                artist = "Alpha",
                genre = "Dance",
                year = 1995,
                duration = 200,
                localPath = "/music/a.mp3",
                liked = true,
            )
        val excludedGenre =
            track(
                "excludedGenre",
                title = "Loud",
                artist = "Beta",
                genre = "Metal",
                year = 1995,
                duration = 200,
                localPath = "/music/b.mp3",
                liked = true,
            )
        val excludedDecade =
            track(
                "excludedDecade",
                title = "Retro",
                artist = "Gamma",
                genre = "Dance",
                year = 1985,
                duration = 200,
                localPath = "/music/c.mp3",
                liked = true,
            )
        val excludedKeyword =
            track(
                "excludedKeyword",
                title = "Live Night",
                artist = "Delta",
                genre = "Dance",
                year = 1995,
                duration = 200,
                localPath = "/music/d.mp3",
                liked = true,
            )
        val remote =
            track(
                "remote",
                title = "Remote",
                artist = "Epsilon",
                genre = "Dance",
                year = 1995,
                duration = 200,
                liked = true,
            )
        val unliked =
            track(
                "unliked",
                title = "Unliked",
                artist = "Zeta",
                genre = "Dance",
                year = 1995,
                duration = 200,
                localPath = "/music/e.mp3",
            )
        val tooLong =
            track(
                "tooLong",
                title = "Long",
                artist = "Eta",
                genre = "Dance",
                year = 1995,
                duration = 400,
                localPath = "/music/f.mp3",
                liked = true,
            )
        val temporary =
            track(
                "temporary",
                title = "Temp",
                artist = "Theta",
                genre = "Dance",
                year = 1995,
                duration = 200,
                localPath = "/music/g.mp3",
                temporary = true,
                liked = true,
            )
        val state =
            LibraryState(
                tracks =
                    listOf(
                        excludedGenre,
                        excludedDecade,
                        excludedKeyword,
                        remote,
                        unliked,
                        tooLong,
                        temporary,
                        allowed,
                    )
            )

        val result =
            SmartMix.search(
                state,
                "disco sem metal sem anos 80 sem live offline favoritas menos de 4 minutos",
            )
        assertEquals(listOf("allowed"), ids(result))
        assertEquals(SmartMixFallback.RELAXED_FILTERS, result.fallback)
        assertTrue(result.relaxed)
    }

    @Test
    fun searchReturnsNoMatchWhenRelaxedPoolIsEmptyOrFiltersContradict() {
        val metal = track("metal", genre = "Metal", title = "Loud")
        val metalOnly = LibraryState(tracks = listOf(metal))

        val noRelaxedCandidate = SmartMix.search(metalOnly, "disco sem metal")
        assertTrue(noRelaxedCandidate.tracks.isEmpty())
        assertEquals(SmartMixFallback.NO_MATCH, noRelaxedCandidate.fallback)
        assertFalse(noRelaxedCandidate.relaxed)

        val remote = track("remote", genre = "Dance", title = "Remote")
        val remoteOnly = SmartMix.search(LibraryState(tracks = listOf(remote)), "disco offline")
        assertTrue(remoteOnly.tracks.isEmpty())
        assertEquals(SmartMixFallback.NO_MATCH, remoteOnly.fallback)
        assertFalse(remoteOnly.relaxed)

        val contradiction = SmartMix.search(metalOnly, "disco sem disco")
        assertTrue(contradiction.tracks.isEmpty())
        assertEquals(SmartMixFallback.NO_MATCH, contradiction.fallback)
        assertFalse(contradiction.relaxed)
    }

    @Test
    fun searchRelaxedFiltersBoostKeywordsAsSoftPreference() {
        val zebra =
            track("zebra", title = "Zebra Night", artist = "Alpha", genre = "Dance", year = 1985)
        val other =
            track("other", title = "Other Song", artist = "Beta", genre = "Pop", year = 1995)
        val state = LibraryState(tracks = listOf(other, zebra))

        val result = SmartMix.search(state, "disco zebra")
        assertEquals(setOf("zebra", "other"), ids(result).toSet())
        assertEquals("zebra", ids(result).first())
        assertEquals(SmartMixFallback.RELAXED_FILTERS, result.fallback)
        assertTrue(result.relaxed)

        val unmatchedKeyword = SmartMix.search(state, "disco zzz")
        assertEquals(setOf("zebra", "other"), ids(unmatchedKeyword).toSet())
        assertEquals(SmartMixFallback.RELAXED_FILTERS, unmatchedKeyword.fallback)
        assertTrue(unmatchedKeyword.relaxed)
    }

    @Test
    fun searchIdentityRespectsPositiveFiltersAndFallsThrough() {
        val wrongTitle =
            track("wrongTitle", title = "Disco anos 80", artist = "Alpha", genre = "Pop", year = 1995)
        val rightTitle =
            track("rightTitle", title = "Disco anos 80", artist = "Beta", genre = "Pop", year = 1985)
        val strictGenre =
            track("strictGenre", title = "Night Fever", artist = "Gamma", genre = "Disco", year = 1985)

        val bothTitles = LibraryState(tracks = listOf(wrongTitle, rightTitle, strictGenre))
        val identityResult = SmartMix.search(bothTitles, "disco anos 80")
        assertEquals(listOf("rightTitle"), ids(identityResult))
        assertEquals(SmartMixFallback.NONE, identityResult.fallback)
        assertFalse(identityResult.relaxed)

        val wrongTitleOnly = LibraryState(tracks = listOf(wrongTitle, strictGenre))
        val fallThroughResult = SmartMix.search(wrongTitleOnly, "disco anos 80")
        assertEquals(listOf("strictGenre"), ids(fallThroughResult))
        assertEquals(SmartMixFallback.NONE, fallThroughResult.fallback)
        assertFalse(fallThroughResult.relaxed)
    }

    @Test
    fun searchSingleTokenDiscoTitleMatchWorksWithoutGenreMetadata() {
        val titleOnly = track("titleOnly", title = "Disco", artist = "Alpha", genre = "")
        val state = LibraryState(tracks = listOf(titleOnly))

        val result = SmartMix.search(state, "disco")
        assertEquals(listOf("titleOnly"), ids(result))
        assertEquals(SmartMixFallback.NONE, result.fallback)
        assertFalse(result.relaxed)
    }

    @Test
    fun searchIdentityHonorsDurationOfflineAndLikedFilters() {
        val short =
            track(
                "short",
                title = "Disco Short",
                artist = "Alpha",
                genre = "",
                duration = 120,
                localPath = "/music/a.mp3",
                liked = true,
            )
        val long =
            track(
                "long",
                title = "Disco Short",
                artist = "Beta",
                genre = "",
                duration = 400,
                localPath = "/music/b.mp3",
                liked = true,
            )
        val remote =
            track(
                "remote",
                title = "Disco Offline",
                artist = "Gamma",
                genre = "",
                duration = 200,
                liked = true,
            )
        val local =
            track(
                "local",
                title = "Disco Offline",
                artist = "Delta",
                genre = "",
                duration = 200,
                localPath = "/music/c.mp3",
                liked = true,
            )
        val liked =
            track(
                "liked",
                title = "Disco Favoritas",
                artist = "Epsilon",
                genre = "",
                duration = 200,
                liked = true,
            )
        val unliked =
            track(
                "unliked",
                title = "Disco Favoritas",
                artist = "Zeta",
                genre = "",
                duration = 200,
                liked = false,
            )
        val state = LibraryState(tracks = listOf(long, short, remote, local, unliked, liked))

        val shortResult = SmartMix.search(state, "disco short")
        assertEquals(listOf("short"), ids(shortResult))
        assertEquals(SmartMixFallback.NONE, shortResult.fallback)

        val offlineResult = SmartMix.search(state, "disco offline")
        assertEquals(listOf("local"), ids(offlineResult))
        assertEquals(SmartMixFallback.NONE, offlineResult.fallback)

        val likedResult = SmartMix.search(state, "disco favoritas")
        assertEquals(listOf("liked"), ids(likedResult))
        assertEquals(SmartMixFallback.NONE, likedResult.fallback)
    }

    @Test
    fun searchRelaxedFiltersAreDeterministicAndHonorLimitAndDiversity() {
        val tracks =
            listOf(
                track("a1", title = "Song A1", artist = "Alpha", genre = "Dance"),
                track("a2", title = "Song A2", artist = "Alpha", genre = "Dance"),
                track("a3", title = "Song A3", artist = "Alpha", genre = "Dance"),
                track("b1", title = "Song B1", artist = "Beta", genre = "Dance"),
                track("c1", title = "Song C1", artist = "Gamma", genre = "Dance"),
                track("d1", title = "Song D1", artist = "Delta", genre = "Pop"),
            )
        val options = SmartMixOptions(limit = 4, mixLimit = 3, maxPerArtist = 1)
        val forward = SmartMix.search(LibraryState(tracks = tracks), "disco", options)
        val reverse = SmartMix.search(LibraryState(tracks = tracks.reversed()), "disco", options)

        assertEquals(SmartMixFallback.RELAXED_FILTERS, forward.fallback)
        assertTrue(forward.relaxed)
        assertEquals(ids(forward), ids(reverse))
        assertEquals(4, forward.tracks.size)
        assertEquals(3, forward.mixTracks.size)
        assertEquals(3, forward.mixTracks.map { ArtistCatalog.normalize(it.artist) }.distinct().size)
        assertEquals(SmartMixFallback.RELAXED_FILTERS, reverse.fallback)
        assertTrue(reverse.relaxed)
    }

    @Test
    fun fallbackEnumAndUiHintMappingCoversRelaxedFilters() {
        assertEquals("RELAXED_FILTERS", SmartMixFallback.RELAXED_FILTERS.name)
        assertEquals(
            R.string.smart_mix_relaxed_hint,
            smartMixFallbackHintRes(SmartMixFallback.RELAXED_KEYWORDS),
        )
        assertEquals(
            R.string.smart_mix_relaxed_filters_hint,
            smartMixFallbackHintRes(SmartMixFallback.RELAXED_FILTERS),
        )
        assertNull(smartMixFallbackHintRes(SmartMixFallback.NONE))
        assertNull(smartMixFallbackHintRes(SmartMixFallback.NO_MATCH))
    }
}
