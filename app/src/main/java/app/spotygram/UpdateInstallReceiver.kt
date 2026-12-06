package app.spotygram

import android.annotation.SuppressLint
import android.app.DownloadManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.os.Build
import java.io.File

/** Receives the terminal result of the explicit PackageInstaller session. */
class UpdateInstallReceiver : BroadcastReceiver() {
    @Suppress("DEPRECATION")
    @SuppressLint("UnsafeIntentLaunch")
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != ACTION_INSTALL_STATUS) return
        val status =
            intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)
        if (status == PackageInstaller.STATUS_PENDING_USER_ACTION) {
            val confirmation =
                if (Build.VERSION.SDK_INT >= 33) {
                    intent.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java)
                } else {
                    intent.getParcelableExtra(Intent.EXTRA_INTENT)
                }
            if (confirmation != null) {
                confirmation.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                runCatching { context.startActivity(confirmation) }
            }
            return
        }
        val installer =
            runCatching {
                    ((context.applicationContext as? AndroidApplication)?.model?.updates?.installer as?
                        UpdateInstaller)
                }
                .getOrNull()
        if (installer != null) {
            installer.onPackageResult(status)
        } else {
            clear(context)
        }
    }

    private fun clear(context: Context) {
        val prefs = context.getSharedPreferences("update_install", Context.MODE_PRIVATE)
        val id = prefs.getLong("download_id", 0)
        if (id != 0L) context.getSystemService(DownloadManager::class.java)?.remove(id)
        File(context.cacheDir, "updates").deleteRecursively()
        prefs.edit().clear().commit()
    }

    companion object {
        const val ACTION_INSTALL_STATUS = "app.spotygram.UPDATE_INSTALL_STATUS"
        const val EXTRA_SESSION_ID = "session_id"
    }
}
