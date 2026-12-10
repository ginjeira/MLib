package app.spotygram

import kotlin.math.abs
import kotlin.math.roundToInt

/** One band of a graphic equalizer. [hz] is the centre frequency, [gainDb] the boost or cut. */
data class EqBand(val hz: Int, val gainDb: Float)

/** Playback surface whose equalizer profile is being edited. */
enum class EqualizerTarget { DEVICE, CAR }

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
    CUSTOM("custom"),
}

const val EQ_MIN_GAIN_DB = -12f
const val EQ_MAX_GAIN_DB = 12f

val EQ_FREQUENCIES = listOf(60, 120, 250, 500, 1000, 2000, 4000, 8000)

/** Eight octave-spaced bands covering bass through treble; gains are clamped to ±12 dB. */
fun EqualizerPreset.bands(): List<EqBand> =
    when (this) {
        EqualizerPreset.OFF -> emptyList()
        EqualizerPreset.CUSTOM -> emptyList()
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

/**
 * A user-defined curve over [EQ_FREQUENCIES]. Gains are clamped to ±12 dB and the preamp to
 * -12..0 dB, matching the local-only equalizer contract.
 */
data class CustomEqualizer(
    val gainsDb: List<Float> = List(EQ_FREQUENCIES.size) { 0f },
    val preampDb: Float = 0f,
) {
    fun normalized(): CustomEqualizer {
        val gains =
            List(EQ_FREQUENCIES.size) { index ->
                val gain = gainsDb.getOrElse(index) { 0f }.takeIf { it.isFinite() } ?: 0f
                gain.coerceIn(EQ_MIN_GAIN_DB, EQ_MAX_GAIN_DB)
            }
        val preamp = preampDb.takeIf { it.isFinite() } ?: 0f
        return CustomEqualizer(gains, preamp.coerceIn(EQ_MIN_GAIN_DB, 0f))
    }

    fun encodeGains(): String = gainsDb.joinToString(",") { formatEqDecimal(it) }
}

fun decodeCustomEqualizerOrNull(gains: String?, preampDb: Float): CustomEqualizer? {
    val parsed =
        gains
            ?.split(',')
            ?.map { it.trim().toFloatOrNull() }
            ?.takeIf { values ->
                values.size == EQ_FREQUENCIES.size && values.all { it != null && it.isFinite() }
            }
            ?.map { it!! }
            ?: return null
    return CustomEqualizer(parsed, preampDb).normalized()
}

fun decodeCustomEqualizer(gains: String?, preampDb: Float): CustomEqualizer =
    decodeCustomEqualizerOrNull(gains, preampDb)
        ?: CustomEqualizer(List(EQ_FREQUENCIES.size) { 0f }, preampDb).normalized()

data class EqualizerCurve(
    val enabled: Boolean,
    val bands: List<EqBand>,
    val preampDb: Float = 0f,
) {
    companion object {
        val OFF = EqualizerCurve(false, emptyList())
    }
}

fun resolveEqualizerCurve(
    preset: EqualizerPreset,
    custom: CustomEqualizer? = null,
): EqualizerCurve =
    when (preset) {
        EqualizerPreset.OFF -> EqualizerCurve.OFF
        EqualizerPreset.CUSTOM -> {
            val normalized = (custom ?: CustomEqualizer()).normalized()
            EqualizerCurve(
                enabled = true,
                bands =
                    EQ_FREQUENCIES.mapIndexed { index, hz ->
                        EqBand(hz = hz, gainDb = normalized.gainsDb[index])
                    },
                preampDb = normalized.preampDb,
            )
        }
        else -> EqualizerCurve(enabled = true, bands = preset.bands(), preampDb = 0f)
    }

/**
 * Resolves the curve for the active playback surface. The car profile is only used while a car
 * host media controller is connected; otherwise the device profile applies.
 */
fun activeEqualizerCurve(
    carActive: Boolean,
    devicePreset: EqualizerPreset,
    deviceCustom: CustomEqualizer,
    carPreset: EqualizerPreset,
    carCustom: CustomEqualizer,
): EqualizerCurve =
    if (carActive) resolveEqualizerCurve(carPreset, carCustom)
    else resolveEqualizerCurve(devicePreset, deviceCustom)

/** Falls back to the device profile until a valid car profile is explicitly stored. */
fun carEqualizerPresetKey(deviceKey: String?, carKey: String?): String {
    val device = equalizerPreset(deviceKey ?: "off").key
    if (carKey.isNullOrBlank()) return device
    val car = equalizerPreset(carKey)
    // A garbage car key also normalizes to OFF, so only an explicit "off" is stored OFF.
    if (car != EqualizerPreset.OFF || carKey.trim().equals("off", ignoreCase = true)) {
        return car.key
    }
    return device
}

fun nearestEqBand(centerHz: Int, bands: List<EqBand>): EqBand? =
    bands.minByOrNull { abs(it.hz - centerHz) }

fun equalizerLevels(
    centerHz: List<Int>,
    curve: EqualizerCurve,
    minLevelMb: Int,
    maxLevelMb: Int,
): List<Int>? {
    if (!curve.enabled || curve.bands.isEmpty() || centerHz.isEmpty()) return null
    return centerHz.map { center ->
        val band = nearestEqBand(center, curve.bands) ?: return null
        ((band.gainDb + curve.preampDb) * 100f).roundToInt().coerceIn(minLevelMb, maxLevelMb)
    }
}

fun mpvEqualizerFilter(curve: EqualizerCurve): String {
    if (!curve.enabled || curve.bands.isEmpty()) return ""
    val parts = mutableListOf<String>()
    if (curve.preampDb != 0f) parts += "volume=${formatEqDecimal(curve.preampDb)}dB"
    curve.bands.sortedBy { it.hz }.forEach { band ->
        parts +=
            "equalizer=f=${band.hz}:t=q:w=1:g=${formatEqDecimal(band.gainDb)}"
    }
    return "lavfi=[${parts.joinToString(",")}]"
}

private fun formatEqDecimal(value: Float): String = value.toString()

private fun curve(vararg gains: Float): List<EqBand> =
    EQ_FREQUENCIES.mapIndexed { index, hz ->
            EqBand(hz = hz, gainDb = (gains.getOrElse(index) { 0f }).coerceIn(EQ_MIN_GAIN_DB, EQ_MAX_GAIN_DB))
        }
        .sortedBy { it.hz }
