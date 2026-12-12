package app.spotygram

import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Test

class PodcastRegionTest {
    @Test
    fun portuguesePortugalUsesPt() {
        assertEquals("PT", podcastRegionCode(Locale.forLanguageTag("pt-PT")))
    }

    @Test
    fun portugueseBrazilUsesBr() {
        assertEquals("BR", podcastRegionCode(Locale.forLanguageTag("pt-BR")))
    }

    @Test
    fun englishUnitedStatesUsesUs() {
        assertEquals("US", podcastRegionCode(Locale.forLanguageTag("en-US")))
    }

    @Test
    fun englishUnitedKingdomUsesGb() {
        assertEquals("GB", podcastRegionCode(Locale.forLanguageTag("en-GB")))
    }

    @Test
    fun rootLocaleFallsBackToUs() {
        assertEquals("US", podcastRegionCode(Locale.ROOT))
    }

    @Test
    fun portugueseWithoutCountryFallsBackToPt() {
        val portuguese = Locale.Builder().setLanguage("pt").build()
        assertEquals("", portuguese.country)
        assertEquals("PT", podcastRegionCode(portuguese))
    }
}
