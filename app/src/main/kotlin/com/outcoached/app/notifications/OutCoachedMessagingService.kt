package com.outcoached.app.notifications

import android.Manifest
import android.app.PendingIntent
import android.content.Intent
import android.content.pm.PackageManager
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.google.firebase.messaging.FirebaseMessagingService
import com.google.firebase.messaging.RemoteMessage
import com.outcoached.app.MainActivity
import com.outcoached.app.R
import com.outcoached.app.util.Obs

private const val TAG = "OutCoachedMessaging"

/**
 * DESIGN.md §5.1/§9 step 3 — FCM game-start pings. The backend sends to the
 * `game_{gameId}` topic (see GameRepository.joinGame for the subscribe
 * side); Android auto-displays the notification when the app is
 * backgrounded, but foreground delivery lands here and has to be shown
 * manually — that's the only reason this class exists.
 */
class OutCoachedMessagingService : FirebaseMessagingService() {

    override fun onMessageReceived(message: RemoteMessage) {
        val title = message.notification?.title ?: getString(R.string.app_name)
        val body = message.notification?.body ?: return
        Obs.info(TAG, "Foreground notification received")

        val hasPermission = ContextCompat.checkSelfPermission(
            this,
            Manifest.permission.POST_NOTIFICATIONS,
        ) == PackageManager.PERMISSION_GRANTED
        if (!hasPermission) {
            Obs.info(TAG, "Notification suppressed — POST_NOTIFICATIONS not granted")
            return
        }

        // Tapping opens the app, matching what the system does for a
        // background-delivered notification. Without a content intent the
        // tap did nothing.
        val openApp = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val notification = NotificationCompat.Builder(this, getString(R.string.game_notifications_channel_id))
            .setSmallIcon(R.drawable.ic_stat_notification)
            .setContentTitle(title)
            .setContentText(body)
            .setContentIntent(openApp)
            .setAutoCancel(true)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .build()

        NotificationManagerCompat.from(this).notify(System.currentTimeMillis().toInt(), notification)
    }

    // No onNewToken override — topic-based messaging only (see
    // notifications.ts), so there's no per-device token registry to update.
}
