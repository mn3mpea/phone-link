package com.mn3m.phonelink

import android.Manifest
import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.Worker
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.google.firebase.messaging.FirebaseMessaging
import org.json.JSONObject
import java.io.File
import java.util.concurrent.TimeUnit

object Report {
    fun send(c: Context, seq: Long, event: String, note: String = "") {
        val req = OneTimeWorkRequestBuilder<ReportWorker>()
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)
            .setInputData(workDataOf("seq" to seq, "event" to event, "note" to note))
            .build()
        WorkManager.getInstance(c).enqueue(req)
    }
}

class ReportWorker(ctx: Context, p: WorkerParameters) : Worker(ctx, p) {
    override fun doWork(): Result {
        val o = JSONObject()
            .put("seq", inputData.getLong("seq", 0))
            .put("event", inputData.getString("event") ?: "")
            .put("note", inputData.getString("note") ?: "")
        return if (Net.postJson("/report", o)) Result.success() else if (runAttemptCount < 8) Result.retry() else Result.failure()
    }
}

object Registrar {
    fun register(c: Context) {
        try {
            FirebaseMessaging.getInstance().token.addOnSuccessListener { t ->
                Thread {
                    val o = JSONObject().put("token", t).put("model", Build.MANUFACTURER + " " + Build.MODEL)
                    if (Net.postJson("/register", o)) Prefs.setRegisteredAt(c, System.currentTimeMillis())
                }.start()
            }
        } catch (e: Exception) { /* firebase not ready; the sync worker retries */ }
    }
}

class SyncWorker(ctx: Context, p: WorkerParameters) : Worker(ctx, p) {
    override fun doWork(): Result {
        val ctx = applicationContext
        try {
            val t = com.google.android.gms.tasks.Tasks.await(FirebaseMessaging.getInstance().token, 30, TimeUnit.SECONDS)
            val o = JSONObject().put("token", t).put("model", Build.MANUFACTURER + " " + Build.MODEL)
            if (Net.postJson("/register", o)) Prefs.setRegisteredAt(ctx, System.currentTimeMillis())
        } catch (e: Exception) { }
        val txt = Net.getText("/pending?after=0") ?: return Result.retry()
        try {
            val arr = JSONObject(txt).getJSONArray("commands")
            for (i in 0 until arr.length()) {
                val c = arr.getJSONObject(i)
                CommandProcessor.handle(ctx, c.getString("payload"), c.getString("sig"))
            }
        } catch (e: Exception) { return Result.failure() }
        return Result.success()
    }
}

object CommandProcessor {
    /** Returns true if the command was accepted and acted on. */
    fun handle(c: Context, payload: String, sig: String): Boolean {
        if (BuildConfig.SIGN_KEY.isEmpty()) return false
        if (!Crypto.constantEq(Crypto.hmac(BuildConfig.SIGN_KEY, payload), sig)) return false
        val cmd = try { JSONObject(payload) } catch (e: Exception) { return false }
        val seq = cmd.optLong("seq", -1)
        if (seq < 0) return false
        val now = System.currentTimeMillis()
        if (cmd.optLong("exp", 0) < now) return false
        if (Prefs.seen(c, seq)) return false
        if (!Prefs.enabled(c)) return false
        Prefs.markSeen(c, seq)

        when (cmd.optString("type")) {
            "ping" -> Report.send(c, seq, "pong")
            "notify" -> {
                Notifier.show(c, seq.toInt(), cmd.optString("label", ""), cmd.optString("text", ""))
                Report.send(c, seq, "shown")
            }
            "alarm", "voice" -> {
                val at = cmd.optLong("at", 0)
                if (at < now - 120000) { Report.send(c, seq, "missed", "time already passed"); return true }
                val isVoice = cmd.optString("type") == "voice"
                val a = JSONObject()
                    .put("id", cmd.optString("id", seq.toString()))
                    .put("seq", seq)
                    .put("at", maxOf(at, now + 2000))
                    .put("label", cmd.optString("label", ""))
                    .put("audio", cmd.optString("audio", ""))
                    .put("loop", cmd.optBoolean("loop", !isVoice))
                    .put("snooze", cmd.optInt("snooze", 5))
                Prefs.putAlarm(c, a)
                Alarms.schedule(c, a)
                val audio = a.optString("audio")
                if (audio.isNotEmpty()) Thread { Alarms.ensureAudio(c, audio) }.start()
                Report.send(c, seq, "scheduled", "at=" + a.getLong("at"))
            }
            "cancel" -> {
                val id = cmd.optString("id", "")
                if (id.isNotEmpty()) { Alarms.cancel(c, id); Report.send(c, seq, "cancelled", id) }
            }
            else -> return false
        }
        return true
    }
}

object Alarms {
    private fun pi(c: Context, id: String): PendingIntent {
        val i = Intent(c, AlarmReceiver::class.java).putExtra("id", id)
        return PendingIntent.getBroadcast(c, id.hashCode(), i, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
    }

    fun schedule(c: Context, a: JSONObject) {
        val am = c.getSystemService(AlarmManager::class.java)
        val show = PendingIntent.getActivity(
            c, 1, Intent(c, MainActivity::class.java), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        // setAlarmClock fires in Doze and needs no extra permission.
        am.setAlarmClock(AlarmManager.AlarmClockInfo(a.getLong("at"), show), pi(c, a.getString("id")))
    }

    fun cancel(c: Context, id: String) {
        c.getSystemService(AlarmManager::class.java).cancel(pi(c, id))
        Prefs.removeAlarm(c, id)
    }

    fun rescheduleAll(c: Context) {
        val now = System.currentTimeMillis()
        for (a in Prefs.alarms(c)) {
            if (a.getLong("at") > now - 120000) schedule(c, a) else Prefs.removeAlarm(c, a.getString("id"))
        }
    }

    fun audioFile(c: Context, id: String) = File(File(c.filesDir, "audio"), id.replace(Regex("[^A-Za-z0-9_-]"), "_"))

    fun ensureAudio(c: Context, id: String) {
        val f = audioFile(c, id)
        if (f.exists() && f.length() > 0) return
        Net.download("/audio/$id", f)
    }
}

object Notifier {
    fun alarmFallback(c: Context, label: String) {
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(c, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) return
        val open = PendingIntent.getActivity(
            c, 6, Intent(c, RingActivity::class.java).putExtra("label", label).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val n = NotificationCompat.Builder(c, PhoneLinkApp.CH_ALARM_FB)
            .setSmallIcon(android.R.drawable.ic_lock_idle_alarm)
            .setContentTitle(if (label.isEmpty()) c.getString(R.string.app_name) else label)
            .setContentText("⏰")
            .setCategory(NotificationCompat.CATEGORY_ALARM)
            .setPriority(NotificationCompat.PRIORITY_MAX)
            .setFullScreenIntent(open, true)
            .setContentIntent(open)
            .setAutoCancel(true)
            .setTimeoutAfter(10 * 60 * 1000L)
            .build()
        n.flags = n.flags or Notification.FLAG_INSISTENT
        c.getSystemService(NotificationManager::class.java).notify(4243, n)
    }

    fun show(c: Context, id: Int, title: String, text: String) {
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(c, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) return
        val open = PendingIntent.getActivity(c, 2, Intent(c, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val n = NotificationCompat.Builder(c, PhoneLinkApp.CH_INFO)
            .setSmallIcon(android.R.drawable.ic_lock_idle_alarm)
            .setContentTitle(if (title.isEmpty()) c.getString(R.string.app_name) else title)
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setDefaults(NotificationCompat.DEFAULT_ALL)
            .setAutoCancel(true)
            .setContentIntent(open)
            .build()
        c.getSystemService(NotificationManager::class.java).notify(id, n)
    }
}

class AlarmReceiver : android.content.BroadcastReceiver() {
    override fun onReceive(c: Context, i: Intent) {
        val id = i.getStringExtra("id") ?: return
        val svc = Intent(c, AlarmService::class.java).setAction(AlarmService.ACTION_START).putExtra("id", id)
        try {
            ContextCompat.startForegroundService(c, svc)
        } catch (e: Exception) {
            // Could not start the ringing service: at least show a loud notification.
            val a = Prefs.getAlarm(c, id)
            Notifier.alarmFallback(c, a?.optString("label", "") ?: "")
            Report.send(c, a?.optLong("seq", 0) ?: 0, "fallback_notification")
        }
    }
}

class BootReceiver : android.content.BroadcastReceiver() {
    override fun onReceive(c: Context, i: Intent) {
        Alarms.rescheduleAll(c)
        Registrar.register(c)
    }
}

class MessagingService : com.google.firebase.messaging.FirebaseMessagingService() {
    override fun onNewToken(token: String) {
        Registrar.register(applicationContext)
    }

    override fun onMessageReceived(m: com.google.firebase.messaging.RemoteMessage) {
        val p = m.data["p"] ?: return
        val s = m.data["s"] ?: return
        CommandProcessor.handle(applicationContext, p, s)
    }
}
