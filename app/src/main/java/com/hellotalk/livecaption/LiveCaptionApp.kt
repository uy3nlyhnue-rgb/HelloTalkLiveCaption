package com.hellotalk.livecaption

import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import android.os.Build
import com.hellotalk.livecaption.data.AppDatabase
import com.hellotalk.livecaption.translation.TranslationManager

class LiveCaptionApp : Application() {
    val database by lazy { AppDatabase.getInstance(this) }
    val translationManager by lazy { TranslationManager() }

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                getString(R.string.notification_channel_id),
                getString(R.string.notification_channel_name),
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "Chạy nền hiển thị phụ đề dịch trực tiếp cho HelloTalk"
                setShowBadge(false)
            }
            val manager = getSystemService(NotificationManager::class.java)
            manager?.createNotificationChannel(channel)
        }
    }
}
