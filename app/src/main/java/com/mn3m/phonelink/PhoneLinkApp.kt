package com.mn3m.phonelink

import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import com.google.firebase.FirebaseApp
import com.google.firebase.FirebaseOptions
import java.util.concurrent.TimeUnit

class PhoneLinkApp : Application() {
    override fun onCreate() {
        super.onCreate()
        if (FirebaseApp.getApps(this).isEmpty()) {
            val o = FirebaseOptions.Builder()
                .setApiKey(BuildConfig.FB_API_KEY)
                .setApplicationId(BuildConfig.FB_APP_ID)
                .setProjectId(BuildConfig.FB_PROJECT_ID)
                .setGcmSenderId(BuildConfig.FB_SENDER_ID)
                .build()
            FirebaseApp.initializeApp(this, o)
        }
        createChannels()
        // Safety net: pick up anything FCM missed, a few times a day.
        val req = PeriodicWorkRequestBuilder<SyncWorker>(3, TimeUnit.HOURS).build()
        WorkManager.getInstance(this)
            .enqueueUniquePeriodicWork("sync", ExistingPeriodicWorkPolicy.KEEP, req)
    }

    private fun createChannels() {
        val nm = getSystemService(NotificationManager::class.java)
        val alarm = NotificationChannel(CH_ALARM, getString(R.string.channel_alarm), NotificationManager.IMPORTANCE_HIGH)
        alarm.setSound(null, null)
        alarm.enableVibration(false)
        alarm.lockscreenVisibility = android.app.Notification.VISIBILITY_PUBLIC
        nm.createNotificationChannel(alarm)
        val info = NotificationChannel(CH_INFO, getString(R.string.channel_info), NotificationManager.IMPORTANCE_HIGH)
        info.enableVibration(true)
        nm.createNotificationChannel(info)
        // Backup if the ringing service cannot start: the system itself plays the alarm sound.
        val fb = NotificationChannel(CH_ALARM_FB, getString(R.string.channel_alarm), NotificationManager.IMPORTANCE_HIGH)
        fb.setSound(
            android.media.RingtoneManager.getDefaultUri(android.media.RingtoneManager.TYPE_ALARM),
            android.media.AudioAttributes.Builder()
                .setUsage(android.media.AudioAttributes.USAGE_ALARM)
                .setContentType(android.media.AudioAttributes.CONTENT_TYPE_SONIFICATION).build()
        )
        fb.enableVibration(true)
        fb.vibrationPattern = longArrayOf(0, 700, 500, 700, 500, 700)
        fb.lockscreenVisibility = android.app.Notification.VISIBILITY_PUBLIC
        nm.createNotificationChannel(fb)
    }

    companion object {
        const val CH_ALARM = "alarm"
        const val CH_INFO = "info"
        const val CH_ALARM_FB = "alarm_fb"
    }
}
