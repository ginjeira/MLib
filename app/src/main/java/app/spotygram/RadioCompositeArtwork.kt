package app.spotygram

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.text.TextPaint
import android.text.TextUtils
import android.util.Base64
import android.util.LruCache
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URL
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Builds the Android Auto/notification artwork for a radio now-playing entry.
 *
 * With a song cover the cover stays the base and a small station logo (or the station name
 * when the logo is unavailable) is overlaid at the top-left. Without a cover the station
 * logo becomes the base, and a station name badge keeps the station identifiable. Only the
 * session-facing metadata uses these bytes; the phone UI and original artwork are untouched.
 *
 * [cached] is a synchronous LRU lookup for the session wrapper, while [compose] does the
 * network/decode/draw work off the main thread. Every failure resolves to null so artwork is
 * always optional.
 */
internal class RadioCompositeArtwork {
    private val cache =
        object : LruCache<String, ByteArray>(MAX_CACHE_ENTRIES) {
            override fun sizeOf(key: String, value: ByteArray): Int = 1
        }

    private val mutex = Mutex()

    private val imagePaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)

    /** Latest cached composite for [now] and [station], if one has already been rendered. */
    fun cached(now: RadioNowPlaying, station: RadioStation?): ByteArray? =
        try {
            cache.get(cacheKey(now, station))
        } catch (_: Exception) {
            null
        }

    /** Renders the composite, or returns null when nothing usable can be fetched/drawn. */
    suspend fun compose(now: RadioNowPlaying, station: RadioStation?): ByteArray? =
        withContext(Dispatchers.IO) {
            try {
                mutex.withLock {
                    val key = cacheKey(now, station)
                    cache.get(key)?.let { return@withLock it }
                    val bytes = render(now, station) ?: return@withLock null
                    cache.put(key, bytes)
                    bytes
                }
            } catch (_: Exception) {
                null
            }
        }

    private fun cacheKey(now: RadioNowPlaying, station: RadioStation?): String =
        buildString {
            append(now.stationUuid)
            append('\u0001')
            append(now.artworkUri)
            append('\u0001')
            append(station?.logoUrl.orEmpty())
            append('\u0001')
            append(resolvedStationName(now, station))
            append('\u0001')
            append(now.artist)
            append('\u0001')
            append(now.songTitle)
        }

    private fun resolvedStationName(now: RadioNowPlaying, station: RadioStation?): String =
        now.stationName.trim().ifBlank { station?.name?.trim().orEmpty() }

    private fun render(now: RadioNowPlaying, station: RadioStation?): ByteArray? {
        val stationName = resolvedStationName(now, station)
        val cover = loadBitmap(now.artworkUri)
        val logo = loadBitmap(station?.logoUrl)
        try {
            if (cover == null && logo == null && stationName.isEmpty()) return null
            val output = Bitmap.createBitmap(SIZE, SIZE, Bitmap.Config.ARGB_8888)
            try {
                val canvas = Canvas(output)
                canvas.drawColor(Color.rgb(12, 15, 20))
                when {
                    cover != null -> {
                        drawCenterCrop(canvas, cover, FULL_FRAME)
                        if (logo != null) drawLogoBadge(canvas, logo)
                        else drawNameBadge(canvas, stationName)
                    }
                    logo != null -> {
                        drawCenterCrop(canvas, logo, FULL_FRAME)
                        drawNameBadge(canvas, stationName)
                    }
                    else -> {
                        drawGeneratedBackground(canvas)
                        drawNameBadge(canvas, stationName)
                    }
                }
                return compress(output)
            } finally {
                output.recycle()
            }
        } catch (_: Exception) {
            return null
        } catch (_: OutOfMemoryError) {
            return null
        } finally {
            if (cover != null && cover !== logo && !cover.isRecycled) cover.recycle()
            if (logo != null && !logo.isRecycled) logo.recycle()
        }
    }

    private fun drawCenterCrop(canvas: Canvas, bitmap: Bitmap, dest: RectF) {
        val width = bitmap.width
        val height = bitmap.height
        if (width <= 0 || height <= 0) return
        val destRatio = dest.width() / dest.height()
        val src =
            if (width.toFloat() / height > destRatio) {
                val cropWidth = (height * destRatio).toInt().coerceAtLeast(1)
                val left = (width - cropWidth) / 2
                Rect(left, 0, left + cropWidth, height)
            } else {
                val cropHeight = (width / destRatio).toInt().coerceAtLeast(1)
                val top = (height - cropHeight) / 2
                Rect(0, top, width, top + cropHeight)
            }
        canvas.drawBitmap(bitmap, src, dest, imagePaint)
    }

    private fun drawLogoBadge(canvas: Canvas, logo: Bitmap) {
        val frame =
            RectF(BADGE_X, BADGE_Y, BADGE_X + BADGE_SIZE, BADGE_Y + BADGE_SIZE)
        val background =
            Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.WHITE
                style = Paint.Style.FILL
            }
        canvas.drawRoundRect(frame, BADGE_RADIUS, BADGE_RADIUS, background)

        val rounded = Path().apply {
            addRoundRect(frame, BADGE_RADIUS, BADGE_RADIUS, Path.Direction.CW)
        }
        val inset = BADGE_INSET
        canvas.save()
        canvas.clipPath(rounded)
        drawCenterCrop(
            canvas,
            logo,
            RectF(
                frame.left + inset,
                frame.top + inset,
                frame.right - inset,
                frame.bottom - inset,
            ),
        )
        canvas.restore()
    }

    private fun drawNameBadge(canvas: Canvas, name: String) {
        val label = name.trim()
        if (label.isEmpty()) return
        val text =
            TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.WHITE
                typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
                textSize = NAME_TEXT_SIZE
            }
        val maxWidth = SIZE * NAME_MAX_WIDTH_RATIO
        val maxTextWidth = maxWidth - NAME_PADDING_H * 2f
        val ellipsized =
            TextUtils.ellipsize(label, text, maxTextWidth, TextUtils.TruncateAt.END).toString()
        if (ellipsized.isEmpty()) return
        val measured = text.measureText(ellipsized).coerceAtMost(maxTextWidth)
        val width = (measured + NAME_PADDING_H * 2f).coerceAtMost(maxWidth)
        val frame = RectF(NAME_X, NAME_Y, NAME_X + width, NAME_Y + NAME_HEIGHT)
        val background =
            Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.argb(180, 0, 0, 0)
                style = Paint.Style.FILL
            }
        canvas.drawRoundRect(frame, NAME_RADIUS, NAME_RADIUS, background)
        val baseline = frame.centerY() - (text.ascent() + text.descent()) / 2f
        canvas.drawText(ellipsized, frame.left + NAME_PADDING_H, baseline, text)
    }

    private fun drawGeneratedBackground(canvas: Canvas) {
        val background =
            Paint(Paint.ANTI_ALIAS_FLAG).apply {
                shader =
                    LinearGradient(
                        0f,
                        0f,
                        SIZE.toFloat(),
                        SIZE.toFloat(),
                        intArrayOf(
                            Color.rgb(41, 48, 60),
                            Color.rgb(21, 26, 34),
                            Color.rgb(9, 11, 15),
                        ),
                        floatArrayOf(0f, 0.55f, 1f),
                        Shader.TileMode.CLAMP,
                    )
            }
        canvas.drawRect(FULL_FRAME, background)
    }

    private fun compress(bitmap: Bitmap): ByteArray? {
        var best: ByteArray? = null
        for (quality in JPEG_QUALITIES) {
            val bytes = jpeg(bitmap, quality) ?: continue
            if (best == null || bytes.size < best.size) best = bytes
            if (bytes.size <= TARGET_BYTES) return bytes
        }
        if (best != null && best.size <= MAX_BYTES) return best
        for (dimension in SCALED_DIMENSIONS) {
            if (bitmap.width <= dimension && bitmap.height <= dimension) continue
            val scaled =
                try {
                    Bitmap.createScaledBitmap(bitmap, dimension, dimension, true)
                } catch (_: Exception) {
                    null
                } ?: continue
            try {
                for (quality in SCALED_QUALITIES) {
                    val bytes = jpeg(scaled, quality) ?: continue
                    if (best == null || bytes.size < best.size) best = bytes
                    if (bytes.size <= TARGET_BYTES) return bytes
                }
            } finally {
                if (scaled !== bitmap && !scaled.isRecycled) scaled.recycle()
            }
            if (best != null && best.size <= MAX_BYTES) return best
        }
        return best
    }

    private fun jpeg(bitmap: Bitmap, quality: Int): ByteArray? =
        try {
            ByteArrayOutputStream().use { output ->
                if (bitmap.compress(Bitmap.CompressFormat.JPEG, quality, output)) {
                    output.toByteArray()
                } else {
                    null
                }
            }
        } catch (_: Exception) {
            null
        }

    private fun loadBitmap(uri: String?): Bitmap? {
        val value = uri?.trim().orEmpty()
        if (value.isEmpty()) return null
        val bytes =
            try {
                when {
                    value.startsWith("data:image/", ignoreCase = true) -> decodeDataUri(value)
                    value.startsWith("https://", ignoreCase = true) -> fetch(value)
                    else -> null
                }
            } catch (_: Exception) {
                null
            } ?: return null
        return decodeBitmap(bytes)
    }

    private fun decodeDataUri(uri: String): ByteArray? {
        val comma = uri.indexOf(',')
        if (comma <= 0) return null
        if (!uri.substring(0, comma).contains(";base64", ignoreCase = true)) return null
        return try {
            Base64.decode(uri.substring(comma + 1), Base64.DEFAULT)
        } catch (_: Exception) {
            null
        }
    }

    private fun fetch(url: String): ByteArray? {
        var connection: HttpURLConnection? = null
        return try {
            val http = URL(url).openConnection() as HttpURLConnection
            connection = http
            http.connectTimeout = TIMEOUT_MILLIS
            http.readTimeout = TIMEOUT_MILLIS
            http.instanceFollowRedirects = true
            http.setRequestProperty("User-Agent", USER_AGENT)
            http.setRequestProperty("Accept", "image/*,*/*;q=0.8")
            val status = http.responseCode
            if (status !in 200..299) return null
            val contentType = http.contentType?.lowercase().orEmpty()
            if (contentType.isNotEmpty() && !contentType.startsWith("image/")) return null
            if (http.contentLengthLong > MAX_FETCH_BYTES) return null
            http.inputStream.use { input ->
                val output = ByteArrayOutputStream()
                val buffer = ByteArray(16 * 1024)
                var total = 0
                while (total < MAX_FETCH_BYTES) {
                    val read = input.read(buffer)
                    if (read < 0) break
                    val allowed = minOf(read, MAX_FETCH_BYTES - total)
                    output.write(buffer, 0, allowed)
                    total += allowed
                    if (allowed < read) break
                }
                if (total == 0) null else output.toByteArray()
            }
        } catch (_: Exception) {
            null
        } finally {
            connection?.disconnect()
        }
    }

    private fun decodeBitmap(bytes: ByteArray): Bitmap? {
        if (bytes.isEmpty()) return null
        return try {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
            val width = bounds.outWidth
            val height = bounds.outHeight
            if (width <= 0 || height <= 0) return null
            val options =
                BitmapFactory.Options().apply {
                    inSampleSize = sampleSize(width, height)
                    inPreferredConfig = Bitmap.Config.ARGB_8888
                }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
        } catch (_: Exception) {
            null
        } catch (_: OutOfMemoryError) {
            null
        }
    }

    private fun sampleSize(width: Int, height: Int): Int {
        var sample = 1
        while (width / sample > MAX_DECODE_DIMENSION || height / sample > MAX_DECODE_DIMENSION) {
            sample *= 2
            if (sample >= 1024) break
        }
        return sample
    }

    private companion object {
        private const val SIZE = 512
        private const val MAX_CACHE_ENTRIES = 24
        private const val TARGET_BYTES = 400 * 1024
        private const val MAX_BYTES = 512 * 1024
        private const val MAX_FETCH_BYTES = 8 * 1024 * 1024
        private const val MAX_DECODE_DIMENSION = 1024
        private const val TIMEOUT_MILLIS = 8_000
        private const val USER_AGENT = "MLib"

        private const val BADGE_X = 24f
        private const val BADGE_Y = 24f
        private const val BADGE_SIZE = 96f
        private const val BADGE_RADIUS = 18f
        private const val BADGE_INSET = 8f

        private const val NAME_X = 24f
        private const val NAME_Y = 24f
        private const val NAME_HEIGHT = 64f
        private const val NAME_RADIUS = 16f
        private const val NAME_PADDING_H = 20f
        private const val NAME_TEXT_SIZE = 38f
        private const val NAME_MAX_WIDTH_RATIO = 0.6f

        private val FULL_FRAME = RectF(0f, 0f, SIZE.toFloat(), SIZE.toFloat())
        private val JPEG_QUALITIES = intArrayOf(88, 80, 70, 60, 50, 40)
        private val SCALED_QUALITIES = intArrayOf(85, 75, 65, 55)
        private val SCALED_DIMENSIONS = intArrayOf(448, 384, 320, 256, 192, 128)
    }
}
