package com.mn3m.phonelink

import android.Manifest
import android.app.Activity
import android.app.AlarmManager
import android.app.NotificationManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.content.ContextCompat
import org.json.JSONObject

class MainActivity : Activity() {
    private lateinit var status: TextView
    private lateinit var rows: LinearLayout
    private lateinit var wakeBtn: Button
    private lateinit var toggle: Button

    private fun notifOk() = Build.VERSION.SDK_INT < 33 ||
        ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED

    private fun fsiOk() = Build.VERSION.SDK_INT < 34 ||
        getSystemService(NotificationManager::class.java).canUseFullScreenIntent()

    private fun batteryOk() =
        getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(packageName)

    private fun openNotif() {
        if (Build.VERSION.SDK_INT >= 33) requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1)
    }

    private fun openFsi() {
        if (Build.VERSION.SDK_INT >= 34)
            startActivity(Intent(Settings.ACTION_MANAGE_APP_USE_FULL_SCREEN_INTENT, Uri.parse("package:$packageName")))
    }

    private fun openBattery() {
        try {
            startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$packageName")))
        } catch (e: Exception) { openAppInfo() }
    }

    private fun openAppInfo() {
        startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")))
    }

    private fun openAutostart() {
        val tries = listOf(
            ComponentName("com.miui.securitycenter", "com.miui.permcenter.autostart.AutoStartManagementActivity"),
            ComponentName("com.miui.securitycenter", "com.miui.powerkeeper.ui.HiddenAppsConfigActivity")
        )
        for (cn in tries) {
            try { startActivity(Intent().setComponent(cn)); return } catch (e: Exception) { }
        }
        openAppInfo()
    }

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        val scroll = ScrollView(this)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(40, 56, 40, 56)
            layoutDirection = View.LAYOUT_DIRECTION_RTL
            setBackgroundColor(Color.BLACK)
        }
        scroll.addView(root)
        setContentView(scroll)

        root.addView(tv(getString(R.string.app_name), 34f, true))
        status = tv("", 18f, false)
        root.addView(status)

        wakeBtn = Button(this).apply {
            textSize = 26f
            setOnClickListener { nextStep() }
        }
        root.addView(wakeBtn, LinearLayout.LayoutParams(-1, 220).apply { topMargin = 32; bottomMargin = 24 })

        rows = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        root.addView(rows)

        root.addView(Button(this).apply {
            text = "جرّب منبه بعد ١٥ ثانية"
            setOnClickListener { testAlarm() }
        }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = 24 })

        toggle = Button(this).apply { setOnClickListener { toggleEnabled() } }
        root.addView(toggle, LinearLayout.LayoutParams(-1, -2).apply { topMargin = 12 })

        root.addView(tv(GUIDE, 15f, false).apply { setPadding(0, 40, 0, 0) })
        Registrar.register(this)
    }

    override fun onResume() {
        super.onResume()
        refresh()
    }

    override fun onRequestPermissionsResult(r: Int, p: Array<out String>, g: IntArray) {
        refresh()
    }

    private fun tv(t: String, size: Float, bold: Boolean) = TextView(this).apply {
        text = t; textSize = size; setTextColor(Color.WHITE)
        if (bold) setTypeface(typeface, android.graphics.Typeface.BOLD)
        setPadding(0, 8, 0, 8)
    }

    private data class Step(val label: String, val ok: Boolean, val act: () -> Unit)

    private fun steps(): List<Step> {
        val l = mutableListOf<Step>()
        l.add(Step("الإشعارات", notifOk()) { openNotif() })
        l.add(Step("شاشة المنبه فوق القفل", fsiOk()) { openFsi() })
        l.add(Step("عدم تحسين البطارية", batteryOk()) { openBattery() })
        return l
    }

    private fun refresh() {
        val st = steps()
        rows.removeAllViews()
        for (s in st) {
            val r = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
            r.addView(tv((if (s.ok) "✅ " else "❌ ") + s.label, 18f, false), LinearLayout.LayoutParams(0, -2, 1f))
            if (!s.ok) r.addView(Button(this).apply { text = "فعّل"; setOnClickListener { s.act() } })
            rows.addView(r)
        }
        val r = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        r.addView(tv("⚙️ التشغيل التلقائي (شاومي)", 18f, false), LinearLayout.LayoutParams(0, -2, 1f))
        r.addView(Button(this).apply { text = "افتح"; setOnClickListener { openAutostart() } })
        rows.addView(r)

        val allOk = st.all { it.ok }
        wakeBtn.text = if (allOk) "جاهز ✅" else getString(R.string.wake_me)
        val reg = Prefs.registeredAt(this)
        status.text = (if (!Prefs.enabled(this)) "الحالة: موقوف ⛔" else if (reg > 0) "الحالة: متصل ✅" else "الحالة: بيتصل... ⏳") +
            (if (BuildConfig.API_BASE.isEmpty()) "\n(نسخة بدون إعدادات)" else "")
        toggle.text = if (Prefs.enabled(this)) "فصل (إيقاف استقبال الأوامر)" else "وصل (تشغيل استقبال الأوامر)"
    }

    private fun nextStep() {
        Registrar.register(this)
        val s = steps().firstOrNull { !it.ok }
        if (s != null) s.act() else refresh()
    }

    private fun toggleEnabled() {
        val now = !Prefs.enabled(this)
        Prefs.setEnabled(this, now)
        if (!now) for (a in Prefs.alarms(this)) Alarms.cancel(this, a.getString("id"))
        refresh()
    }

    private fun testAlarm() {
        val a = JSONObject().put("id", "test").put("seq", 0).put("at", System.currentTimeMillis() + 15000)
            .put("label", "تجربة").put("audio", "").put("loop", true).put("snooze", 5)
        Prefs.putAlarm(this, a)
        Alarms.schedule(this, a)
        status.text = "المنبه هيرن بعد ١٥ ثانية. اقفل الشاشة وجرب."
    }

    companion object {
        const val GUIDE = """طريقة الضبط على شاومي (مرة واحدة):
١) دوس «صحيني» وفعّل كل ❌ لحد ما يبقوا ✅.
٢) التشغيل التلقائي: دوس «افتح» وشغّل البرنامج.
٣) إعدادات ← التطبيقات ← إدارة التطبيقات ← رابط ← توفير البطارية ← «بدون قيود».
٤) نفس الصفحة: أذونات أخرى ← فعّل «عرض على شاشة القفل» و«عرض نوافذ منبثقة أثناء التشغيل في الخلفية».
٥) في شاشة التطبيقات الأخيرة: اسحب بطاقة البرنامج لتحت واختار القفل 🔒 عشان شاومي ماتقفلوش.
٦) لا تعمل «إيقاف إجباري» للبرنامج.
٧) جرّب بزر «جرّب منبه»: لازم يرن والشاشة مقفولة.

البرنامج بيستقبل أوامر موقّعة بس. مفيش تتبع ولا قراءة رسايل ولا صور ولا مايك."""
    }
}
