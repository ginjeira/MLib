package app.spotygram

/** One band of a graphic equalizer. [hz] is the centre frequency, [gainDb] the boost or cut. */
data class EqBand(val hz: Int, val gainDb: Float)

/**
 * Local, per-device playback equalizer presets. The keys are persisted in the settings
 * preferences and intentionally stay out of `LibrarySync.settings` so two devices can use
 * different curves.
 */
enum class EqualizerPreset(val key: String) {
    OFF("off"),
    FLAT("flat"),
    ROCK("rock"),
    POP("pop"),
    JAZZ("jazz"),
    BASS("bass"),
    VOCAL("vocal"),
}

private const val MIN_GAIN_DB = -12f
private const val MAX_GAIN_DB = 12f

private val EQ_FREQUENCIES = listOf(60, 120, 250, 500, 1000, 2000, 4000, 8000)

/** Eight octave-spaced bands covering bass through treble; gains are clamped to ±12 dB. */
fun EqualizerPreset.bands(): List<EqBand> =
    when (this) {
        EqualizerPreset.OFF -> emptyList()
        EqualizerPreset.FLAT -> curve(0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f)
        EqualizerPreset.ROCK -> curve(5f, 4f, 2f, -1f, -2f, -1f, 3f, 4f)
        EqualizerPreset.POP -> curve(1f, 2f, 2f, 0f, 0f, 1f, 2f, 2f)
        EqualizerPreset.JAZZ -> curve(3f, 2f, 1f, 2f, 2f, 1f, 2f, 3f)
        EqualizerPreset.BASS -> curve(10f, 8f, 5f, 2f, 0f, 0f, 0f, 0f)
        EqualizerPreset.VOCAL -> curve(-4f, -2f, 0f, 3f, 5f, 4f, 2f, 0f)
    }

/** Parses a persisted preset key; an unknown or blank value falls back to [EqualizerPreset.OFF]. */
fun equalizerPreset(key: String): EqualizerPreset =
    EqualizerPreset.entries.firstOrNull { it.key.equals(key.trim(), ignoreCase = true) }
        ?: EqualizerPreset.OFF

private fun curve(vararg gains: Float): List<EqBand> =
    EQ_FREQUENCIES.mapIndexed { index, hz ->
            EqBand(hz = hz, gainDb = (gains.getOrElse(index) { 0f }).coerceIn(MIN_GAIN_DB, MAX_GAIN_DB))
        }
        .sortedBy { it.hz }
