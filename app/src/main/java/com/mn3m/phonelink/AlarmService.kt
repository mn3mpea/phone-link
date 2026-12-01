package com.mn3m.phonelink

import android.app.Notification
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.media.RingtoneManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.os.VibrationEffect
import android.os.Vibrator
import androidx.core.app.NotificationCompat
import org.json.JSONObject

class AlarmService : Service() {
    private var player: MediaPlayer? = null
    private var wake: PowerManager.WakeLock? = null
    private var curId: String = ""
    private var curSeq: Long = 0
    private val handler = Handler(Looper.getMainLooper())
    private val timeout = Runnable { finishRinging("timeout", false) }

    override fun onBind(i: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_DISMISS -> { finishRinging("dismissed", false) }
            ACTION_SNOOZE -> { finishRinging("snoozed", true) }
            else -> start(intent?.getStringExtra("id") ?: "")
        }
        return START_NOT_STICKY
    }

    private fun start(id: String) {
        val a = Prefs.getAlarm(this, id)
        val label = a?.optString("label", "") ?: ""
        curId = id
        curSeq = a?.optLong("seq", 0) ?: 0
        val full = PendingIntent.getActivity(
            this, 3,
            Intent(this, RingActivity::class.java).putExtra("label", label).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val dis = PendingIntent.getService(
            this, 4, Intent(this, AlarmService::class.java).setAction(ACTION_DISMISS),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val snz = PendingIntent.getService(
            this, 5, Intent(this, AlarmService::class.java).setAction(ACTION_SNOOZE),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val n: Notification = NotificationCompat.Builder(this, PhoneLinkApp.CH_ALARM)
            .setSmallIcon(android.R.drawable.ic_lock_idle_alarm)
            .setContentTitle(if (label.isEmpty()) getString(R.string.app_name) else label)
            .setContentText("⏰")
            .setCategory(NotificationCompat.CATEGORY_ALARM)
            .setPriority(NotificationCompat.PRIORITY_MAX)
            .setOngoing(true)
            .setFullScreenIntent(full, true)
            .setContentIntent(full)
            .addAction(0, getString(R.string.dismiss), dis)
            .addAction(0, getString(R.string.snooze), snz)
            .build()
        if (Build.VERSION.SDK_INT >= 29) {
            startForeground(NOTIF_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK)
        } else startForeground(NOTIF_ID, n)

        wake = (getSystemService(Context.POWER_SERVICE) as PowerManager)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "phonelink:alarm").also { it.acquire(11 * 60 * 1000L) }

        playSound(a)
        vibrate()
        Report.send(this, curSeq, "ringing")
        handler.postDelayed(timeout, 10 * 60 * 1000L)
        // Also try to open the screen directly (works when the app is allowed to show over other apps).
        try { startActivity(Intent(this, RingActivity::class.java).putExtra("label", label).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) } catch (e: Exception) { }
    }

    private fun playSound(a: JSONObject?) {
        val attrs = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_ALARM)
            .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
            .build()
        val loop = a?.optBoolean("loop", true) ?: true
        val audio = a?.optString("audio", "") ?: ""
        val mp = MediaPlayer()
        try {
            mp.setAudioAttributes(attrs)
            val f = if (audio.isNotEmpty()) Alarms.audioFile(this, audio) else null
            if (f != null && f.exists() && f.length() > 0) {
                mp.setDataSource(f.path)
            } else {
                val uri = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM)
                    ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE)
                mp.setDataSource(this, uri)
            }
            mp.isLooping = loop || audio.isEmpty()
            mp.setOnCompletionListener { if (!mp.isLooping) { /* voice note finished; screen stays until dismissed */ } }
            mp.prepare()
            mp.start()
            player = mp
        } catch (e: Exception) {
            try {
                mp.reset()
                mp.setAudioAttributes(attrs)
                mp.setDataSource(this, RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION))
                mp.isLooping = true
                mp.prepare(); mp.start()
                player = mp
            } catch (e2: Exception) { Report.send(this, curSeq, "sound_failed") }
        }
    }

    @Suppress("DEPRECATION")
    private fun vibrate() {
        val v = getSystemService(Context.VIBRATOR_SERVICE) as Vibrator
        val pat = longArrayOf(0, 700, 500)
        if (Build.VERSION.SDK_INT >= 26) v.vibrate(VibrationEffect.createWaveform(pat, 0)) else v.vibrate(pat, 0)
    }

    private fun finishRinging(event: String, snooze: Boolean) {
        handler.removeCallbacks(timeout)
        try { player?.stop(); player?.release() } catch (e: Exception) { }
        player = null
        try { (getSystemService(Context.VIBRATOR_SERVICE) as Vibrator).cancel() } catch (e: Exception) { }
        try { if (wake?.isHeld == true) wake?.release() } catch (e: Exception) { }
        val id = curId
        val a = Prefs.getAlarm(this, id)
        if (snooze && a != null) {
            val mins = a.optInt("snooze", 5)
            a.put("at", System.currentTimeMillis() + mins * 60000L)
            Prefs.putAlarm(this, a)
            Alarms.schedule(this, a)
        } else if (id.isNotEmpty()) {
            Prefs.removeAlarm(this, id)
        }
        Report.send(this, curSeq, event)
        sendBroadcast(Intent(RingActivity.ACTION_CLOSE).setPackage(packageName))
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        try { player?.release() } catch (e: Exception) { }
        super.onDestroy()
    }

    companion object {
        const val ACTION_START = "start"
        const val ACTION_DISMISS = "dismiss"
        const val ACTION_SNOOZE = "snooze"
        const val NOTIF_ID = 4242
    }
}
