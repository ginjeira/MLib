package app.spotygram

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import java.io.ByteArrayOutputStream

/**
 * Text and badge providers injected by the service so the player keeps no hardcoded
 * user-facing English or Portuguese. Both functions are only called when an overlap starts.
 */
class CrossfadeText(
    val label: (outgoing: String, incoming: String) -> String,
    val badge: () -> String,
    private val modeLabel: ((CrossfadeMetadataMode, String, String) -> String)? = null,
    private val modeBadge: ((CrossfadeMetadataMode) -> String)? = null,
) {
    fun labelFor(
        mode: CrossfadeMetadataMode,
        outgoing: String,
        incoming: String,
    ): String = modeLabel?.invoke(mode, outgoing, incoming) ?: label(outgoing, incoming)

    fun badgeFor(mode: CrossfadeMetadataMode): String =
        modeBadge?.invoke(mode) ?: badge()
}

/**
 * Small placeholder cover used by the notification and Android Auto during an overlap.
 *
 * The bitmap is generated once per badge text and cached as PNG bytes. It is deliberately
 * static: Android Auto does not accept canvas/animation, and the notification must not
 * re-render on every ramp step.
 */
object CrossfadeArtwork {
    private const val SIZE = 512
    private val cache = mutableMapOf<String, ByteArray>()

    @Synchronized
    fun badge(label: String): ByteArray = cache.getOrPut(label) { draw(label) }

    private fun draw(label: String): ByteArray {
        val bitmap = Bitmap.createBitmap(SIZE, SIZE, Bitmap.Config.ARGB_8888)
        try {
            val canvas = Canvas(bitmap)
            val rect = RectF(64f, 64f, SIZE - 64f, SIZE - 64f)
            canvas.drawColor(Color.rgb(13, 20, 27))

            val arc = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
            arc.color = Color.rgb(79, 195, 247)
            canvas.drawArc(rect, 90f, 180f, true, arc)
            arc.color = Color.rgb(255, 167, 38)
            canvas.drawArc(rect, -90f, 180f, true, arc)

            val divider =
                Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = Color.argb(220, 255, 255, 255)
                    strokeWidth = 8f
                    style = Paint.Style.STROKE
                }
            canvas.drawLine(SIZE / 2f, 72f, SIZE / 2f, SIZE - 72f, divider)

            val pill = RectF(96f, 196f, SIZE - 96f, SIZE - 196f)
            val fill =
                Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = Color.argb(235, 13, 20, 27)
                    style = Paint.Style.FILL
                }
            canvas.drawRoundRect(pill, 48f, 48f, fill)

            val text =
                Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = Color.WHITE
                    textAlign = Paint.Align.CENTER
                    typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
                    textSize = if (label.length > 2) 124f else 168f
                }
            val baseline = pill.centerY() - (text.descent() + text.ascent()) / 2f
            canvas.drawText(label, SIZE / 2f, baseline, text)

            return ByteArrayOutputStream().use { output ->
                bitmap.compress(Bitmap.CompressFormat.PNG, 100, output)
                output.toByteArray()
            }
        } finally {
            bitmap.recycle()
        }
    }
}
