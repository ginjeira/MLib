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
 * Runs the explicit metadata fill in the background so leaving the screen or the app does not
 * cancel it. It only publishes a Ready preview; applying is always a separate user action.
 */
class MetadataService : Service() {
    private val app get() = (application as AndroidApplication).model
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var job: Job? = null

    override fun onCreate() {
        super.onCreate()
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(
                CHANNEL,
                tr(R.string.metadata_job_channel),
                NotificationManager.IMPORTANCE_DEFAULT,
            )
        )
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_CANCEL) {
            job?.cancel()
            job = null
            app.cancelMetadataJob()
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
            return START_NOT_STICKY
        }
        val providers = intent?.getStringArrayExtra(EXTRA_PROVIDERS)?.toSet() ?: emptySet()
        ServiceCompat.startForeground(
            this,
            PROGRESS_ID,
            progressNotification(METADATA_STAGE_LOCAL, 0, 0),
            if (Build.VERSION.SDK_INT >= 29) ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC else 0,
        )
        job?.cancel()
        job =
            scope.launch {
                var stage = METADATA_STAGE_LOCAL
                var done = 0
                var total = 0
                try {
                    app.runMetadataJob(
                        providers,
                        onStage = { value ->
                            stage = value
                            done = 0
                            total = 0
                            notify(PROGRESS_ID, progressNotification(stage, done, total))
                        },
                        onProgress = { current, count ->
                            done = current
                            total = count
                            notify(PROGRESS_ID, progressNotification(stage, done, total))
                        },
                    )
                    when (val state = app.metadataJob.value) {
                        is MetadataJobState.Ready ->
                            notify(COMPLETION_ID, completionNotification(state.preview))
                        is MetadataJobState.Failed -> notify(COMPLETION_ID, failureNotification(state.message))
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

    private fun progressNotification(stage: String, done: Int, total: Int): Notification {
        val cancel =
            PendingIntent.getService(
                this,
                1,
                Intent(this, MetadataService::class.java).setAction(ACTION_CANCEL),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
        val progress = if (total > 0) ((done.toLong() * 100L) / total).toInt().coerceIn(0, 100) else 0
        val text =
            if (stage == METADATA_STAGE_ONLINE && total > 0) {
                stageText(stage) + " · " + tr(R.string.metadata_job_progress, done, total)
            } else {
                stageText(stage)
            }
        return NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(tr(R.string.metadata_job_running))
            .setContentText(text)
            .setOnlyAlertOnce(true)
            .setOngoing(true)
            .setProgress(100, progress, stage != METADATA_STAGE_ONLINE || total <= 0)
            .setContentIntent(openApp())
            .addAction(0, tr(R.string.metadata_job_cancel), cancel)
            .build()
    }

    private fun completionNotification(preview: CombinedMetadataPreview): Notification {
        val text =
            tr(
                R.string.metadata_job_ready_counts,
                preview.fill.yearCount,
                preview.fill.genreCount,
            )
        return NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(tr(R.string.metadata_job_ready_title))
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setAutoCancel(true)
            .setContentIntent(openApp())
            .build()
    }

    private fun failureNotification(message: String): Notification =
        NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(tr(R.string.metadata_job_failed))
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

    private fun stageText(stage: String): String =
        when (stage) {
            METADATA_STAGE_LOCAL -> tr(R.string.metadata_job_stage_local)
            METADATA_STAGE_ONLINE -> tr(R.string.metadata_job_stage_online)
            else -> tr(R.string.metadata_job_running)
        }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onTimeout(startId: Int, fgsType: Int) {
        app.cancelMetadataJob()
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        job?.cancel()
        scope.cancel()
        super.onDestroy()
    }

    companion object {
        const val EXTRA_PROVIDERS = "metadata.providers"
        const val ACTION_CANCEL = "metadata.cancel"
        private const val CHANNEL = "metadata"
        private const val PROGRESS_ID = 30
        private const val COMPLETION_ID = 31
    }
}
