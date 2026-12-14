package app.spotygram

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Bundle
import androidx.core.app.NotificationCompat
import androidx.core.graphics.drawable.IconCompat
import androidx.media3.session.CommandButton
import androidx.media3.session.MediaNotification
import androidx.media3.session.MediaSession
import com.google.common.collect.ImmutableList

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
internal class PlaybackNotificationProvider(
    private val context: Context,
    private val delegate: MediaNotification.Provider,
) : MediaNotification.Provider {
    override fun createNotification(
        session: MediaSession,
        mediaButtons: ImmutableList<CommandButton>,
        actionFactory: MediaNotification.ActionFactory,
        callback: MediaNotification.Provider.Callback,
    ): MediaNotification =
        delegate.createNotification(
            session,
            mediaButtons,
            SafeActionFactory(actionFactory),
            callback,
        )

    override fun handleCustomCommand(
        session: MediaSession,
        command: String,
        extras: Bundle,
    ): Boolean = delegate.handleCustomCommand(session, command, extras)

    private inner class SafeActionFactory(
        private val delegate: MediaNotification.ActionFactory,
    ) : MediaNotification.ActionFactory {
        override fun createMediaAction(
            session: MediaSession,
            icon: IconCompat,
            title: CharSequence,
            command: Int,
        ): NotificationCompat.Action =
            delegate.createMediaAction(session, icon, title, command)

        override fun createCustomAction(
            session: MediaSession,
            icon: IconCompat,
            title: CharSequence,
            customAction: String,
            extras: Bundle,
        ): NotificationCompat.Action =
            delegate.createCustomAction(session, icon, title, customAction, extras)

        override fun createCustomActionFromCustomCommandButton(
            session: MediaSession,
            customCommandButton: CommandButton,
        ): NotificationCompat.Action =
            delegate.createCustomActionFromCustomCommandButton(session, customCommandButton)

        override fun createMediaActionPendingIntent(
            session: MediaSession,
            action: Long,
        ): PendingIntent = delegate.createMediaActionPendingIntent(session, action)

        override fun createNotificationDismissalIntent(session: MediaSession): PendingIntent {
            // Swiping away a radio notification must not stop live playback, so only radio gets a
            // no-op dismissal intent. Music and podcasts keep the default dismissal behavior.
            if (!AutoRecommendations.isRadio(session.player.currentMediaItem?.mediaId.orEmpty())) {
                return delegate.createNotificationDismissalIntent(session)
            }
            return PendingIntent.getService(
                context,
                0,
                Intent(context, PlaybackService::class.java)
                    .setAction(ACTION_NOTIFICATION_DISMISSED),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
        }
    }

    companion object {
        const val ACTION_NOTIFICATION_DISMISSED =
            "app.spotygram.action.NOTIFICATION_DISMISSED"
    }
}
