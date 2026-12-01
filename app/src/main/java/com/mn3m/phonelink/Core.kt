package com.mn3m.phonelink

import android.content.Context
import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

object Crypto {
    fun hmac(key: String, msg: String): String {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(key.toByteArray(Charsets.UTF_8), "HmacSHA256"))
        return Base64.encodeToString(
            mac.doFinal(msg.toByteArray(Charsets.UTF_8)),
            Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING
        )
    }

    fun constantEq(a: String, b: String): Boolean {
        if (a.length != b.length) return false
        var r = 0
        for (i in a.indices) r = r or (a[i].code xor b[i].code)
        return r == 0
    }

    fun deviceAuth(): String = hmac(BuildConfig.SIGN_KEY, "device")
}

/** Small persistent state. */
object Prefs {
    private fun sp(c: Context) = c.getSharedPreferences("pl", Context.MODE_PRIVATE)

    fun enabled(c: Context) = sp(c).getBoolean("enabled", true)
    fun setEnabled(c: Context, v: Boolean) = sp(c).edit().putBoolean("enabled", v).apply()

    fun registeredAt(c: Context) = sp(c).getLong("registeredAt", 0L)
    fun setRegisteredAt(c: Context, t: Long) = sp(c).edit().putLong("registeredAt", t).apply()

    @Synchronized
    fun seen(c: Context, seq: Long): Boolean {
        val arr = JSONArray(sp(c).getString("seen", "[]"))
        for (i in 0 until arr.length()) if (arr.getLong(i) == seq) return true
        return false
    }

    @Synchronized
    fun markSeen(c: Context, seq: Long) {
        val arr = JSONArray(sp(c).getString("seen", "[]"))
        val out = JSONArray()
        val start = maxOf(0, arr.length() - 199)
        for (i in start until arr.length()) out.put(arr.getLong(i))
        out.put(seq)
        sp(c).edit().putString("seen", out.toString()).apply()
    }

    // ---- stored alarms ----
    @Synchronized
    fun alarms(c: Context): MutableList<JSONObject> {
        val arr = JSONArray(sp(c).getString("alarms", "[]"))
        val l = mutableListOf<JSONObject>()
        for (i in 0 until arr.length()) l.add(arr.getJSONObject(i))
        return l
    }

    @Synchronized
    private fun saveAlarms(c: Context, l: List<JSONObject>) {
        val arr = JSONArray()
        l.forEach { arr.put(it) }
        sp(c).edit().putString("alarms", arr.toString()).apply()
    }

    @Synchronized
    fun putAlarm(c: Context, a: JSONObject) {
        val l = alarms(c).filter { it.getString("id") != a.getString("id") }.toMutableList()
        l.add(a)
        saveAlarms(c, l)
    }

    @Synchronized
    fun removeAlarm(c: Context, id: String) {
        saveAlarms(c, alarms(c).filter { it.getString("id") != id })
    }

    fun getAlarm(c: Context, id: String): JSONObject? = alarms(c).firstOrNull { it.getString("id") == id }
}

object Net {
    private fun open(path: String, method: String): HttpURLConnection {
        val u = URL(BuildConfig.API_BASE.trimEnd('/') + path)
        val cn = u.openConnection() as HttpURLConnection
        cn.requestMethod = method
        cn.connectTimeout = 15000
        cn.readTimeout = 30000
        cn.setRequestProperty("Authorization", "Bearer " + Crypto.deviceAuth())
        return cn
    }

    fun postJson(path: String, body: JSONObject): Boolean {
        return try {
            val cn = open(path, "POST")
            cn.doOutput = true
            cn.setRequestProperty("content-type", "application/json")
            cn.outputStream.use { it.write(body.toString().toByteArray()) }
            val ok = cn.responseCode in 200..299
            cn.disconnect()
            ok
        } catch (e: Exception) {
            false
        }
    }

    fun getText(path: String): String? {
        return try {
            val cn = open(path, "GET")
            if (cn.responseCode !in 200..299) { cn.disconnect(); return null }
            val s = cn.inputStream.bufferedReader().readText()
            cn.disconnect()
            s
        } catch (e: Exception) {
            null
        }
    }

    fun download(path: String, dest: File): Boolean {
        return try {
            val cn = open(path, "GET")
            if (cn.responseCode !in 200..299) { cn.disconnect(); return false }
            dest.parentFile?.mkdirs()
            val tmp = File(dest.path + ".part")
            cn.inputStream.use { i -> tmp.outputStream().use { o -> i.copyTo(o) } }
            cn.disconnect()
            tmp.renameTo(dest)
        } catch (e: Exception) {
            false
        }
    }
}
