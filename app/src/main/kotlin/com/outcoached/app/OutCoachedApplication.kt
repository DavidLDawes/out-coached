package com.outcoached.app

import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager

/** minSdk is already 26 (O), so notification channels are unconditionally required — no version check. */
class OutCoachedApplication : Application() {
    override fun onCreate() {
        super.onCreate()
        val channel = NotificationChannel(
            getString(R.string.game_notifications_channel_id),
            "Game notifications",
            NotificationManager.IMPORTANCE_HIGH,
        ).apply {
            description = "Alerts when a game you've joined goes live"
        }
        getSystemService(NotificationManager::class.java).createNotificationChannel(channel)

        // Ads initialization happens in MainActivity, after the UMP consent
        // flow allows it (and never for premium users).
        AppContainer.premiumRepository.connect(this)
    }
}
