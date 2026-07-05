package com.outcoached.app.notifications

import android.Manifest
import android.content.pm.PackageManager
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.google.firebase.messaging.FirebaseMessagingService
import com.google.firebase.messaging.RemoteMessage
import com.outcoached.app.R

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
        Log.d(TAG, "Notification received: $title / $body")

        val hasPermission = ContextCompat.checkSelfPermission(
            this,
            Manifest.permission.POST_NOTIFICATIONS,
        ) == PackageManager.PERMISSION_GRANTED
        if (!hasPermission) {
            Log.w(TAG, "Notification suppressed — POST_NOTIFICATIONS not granted")
            return
        }

        val notification = NotificationCompat.Builder(this, getString(R.string.game_notifications_channel_id))
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .setContentTitle(title)
            .setContentText(body)
            .setAutoCancel(true)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .build()

        NotificationManagerCompat.from(this).notify(System.currentTimeMillis().toInt(), notification)
    }

    // No onNewToken override — topic-based messaging only (see
    // notifications.ts), so there's no per-device token registry to update.
}
