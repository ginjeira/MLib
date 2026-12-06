package app.spotygram

import android.content.ClipData
import android.content.ClipDescription
import android.content.Context
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PersistableBundle
import androidx.compose.ui.platform.ClipboardManager
import androidx.compose.ui.text.AnnotatedString

/**
 * Compose clipboard adapter that only treats selected values as sensitive, such as the
 * CloudSync recovery key. Ordinary copies keep normal clipboard semantics; sensitive
 * values are marked where Android supports it and cleared after a short delay if the
 * user has not replaced them.
 */
class SensitiveClipboardManager(
    source: Context,
    private val isSensitive: (String) -> Boolean,
    private val clearAfterMs: Long = 30_000L,
) : ClipboardManager {
    private val context = source.applicationContext ?: source
    private val clipboard = context.getSystemService(android.content.ClipboardManager::class.java)
    private val handler = Handler(Looper.getMainLooper())
    private var copiedText: String? = null

    private val clear =
        Runnable {
            val value = copiedText ?: return@Runnable
            copiedText = null
            runCatching {
                if (currentText() == value) {
                    clipboard?.setPrimaryClip(ClipData.newPlainText("", ""))
                }
            }
        }

    override fun setText(annotatedString: AnnotatedString) {
        val text = annotatedString.text
        val sensitive = isSensitive(text)
        val clip = ClipData.newPlainText("MLib", text)
        if (sensitive && Build.VERSION.SDK_INT >= 33) {
            clip.description.extras =
                PersistableBundle().apply {
                    putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true)
                }
        }
        clipboard?.setPrimaryClip(clip)
        handler.removeCallbacks(clear)
        copiedText = if (sensitive) text else null
        if (sensitive) handler.postDelayed(clear, clearAfterMs)
    }

    override fun getText(): AnnotatedString? = currentText()?.let(::AnnotatedString)

    override fun hasText(): Boolean = !currentText().isNullOrEmpty()

    private fun currentText(): String? =
        clipboard?.primaryClip
            ?.takeIf { it.itemCount > 0 }
            ?.let { it.getItemAt(0).coerceToText(context)?.toString() }
}
