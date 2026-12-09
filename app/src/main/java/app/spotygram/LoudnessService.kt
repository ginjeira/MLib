package app.spotygram

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/**
 * Runs the explicit per-track loudness analysis in the background so leaving the screen or
 * the app does not cancel it. It only caches measurements; no gain is applied and no
 * playback or Settings state is touched.
 */
class LoudnessService : Service() {
    private val app get() = (application as AndroidApplication).model
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var job: Job? = null

    override fun onCreate() {
        super.onCreate()
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(
                CHANNEL,
                tr(R.string.loudness_job_channel),
                NotificationManager.IMPORTANCE_DEFAULT,
            )
        )
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_CANCEL) {
            job?.cancel()
            job = null
            app.cancelLoudnessJob()
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
            return START_NOT_STICKY
        }
        val trackIds = intent?.getStringArrayExtra(EXTRA_TRACK_IDS)?.toSet()
        ServiceCompat.startForeground(
            this,
            PROGRESS_ID,
            progressNotification("", 0, 0),
            if (Build.VERSION.SDK_INT >= 29) ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC else 0,
        )
        job?.cancel()
        job =
            scope.launch {
                try {
                    app.runLoudnessJob(trackIds) { done, total, title ->
                        notify(PROGRESS_ID, progressNotification(title, done, total))
                    }
                    when (val state = app.loudnessJob.value) {
                        is LoudnessJobState.Done ->
                            notify(COMPLETION_ID, completionNotification(state))
                        is LoudnessJobState.Failed ->
                            notify(COMPLETION_ID, failureNotification(state.message))
                        else -> Unit
                    }
                } finally {
                    stopForeground(STOP_FOREGROUND_REMOVE)
                    stopSelf()
                }
            }
        return START_NOT_STICKY
    }

    private fun notify(id: Int, notification: Notification) {
        getSystemService(NotificationManager::class.java).notify(id, notification)
    }

    private fun progressNotification(title: String, done: Int, total: Int): Notification {
        val cancel =
            PendingIntent.getService(
                this,
                1,
                Intent(this, LoudnessService::class.java).setAction(ACTION_CANCEL),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
        val progress = if (total > 0) ((done.toLong() * 100L) / total).toInt().coerceIn(0, 100) else 0
        val text =
            if (total > 0 && title.isNotEmpty()) {
                tr(R.string.loudness_job_analyzing, title, done, total)
            } else {
                tr(R.string.loudness_job_running)
            }
        return NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(tr(R.string.loudness_job_running))
            .setContentText(text)
            .setOnlyAlertOnce(true)
            .setOngoing(true)
            .setProgress(100, progress, total <= 0)
            .setContentIntent(openApp())
            .addAction(0, tr(R.string.loudness_job_cancel), cancel)
            .build()
    }

    private fun completionNotification(state: LoudnessJobState.Done): Notification {
        val text = tr(R.string.loudness_job_done_counts, state.analyzed, state.failed)
        return NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(tr(R.string.loudness_job_done))
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setAutoCancel(true)
            .setContentIntent(openApp())
            .build()
    }

    private fun failureNotification(message: String): Notification =
        NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(tr(R.string.loudness_job_failed))
            .setContentText(message)
            .setStyle(NotificationCompat.BigTextStyle().bigText(message))
            .setAutoCancel(true)
            .setContentIntent(openApp())
            .build()

    private fun openApp(): PendingIntent =
        PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onTimeout(startId: Int, fgsType: Int) {
        app.cancelLoudnessJob()
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        job?.cancel()
        scope.cancel()
        super.onDestroy()
    }

    companion object {
        const val ACTION_START = "loudness.start"
        const val ACTION_CANCEL = "loudness.cancel"
        const val EXTRA_TRACK_IDS = "loudness.trackIds"
        private const val CHANNEL = "loudness"
        private const val PROGRESS_ID = 40
        private const val COMPLETION_ID = 41
    }
}
