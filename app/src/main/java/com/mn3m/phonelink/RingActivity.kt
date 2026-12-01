package com.mn3m.phonelink

import android.app.Activity
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView

class RingActivity : Activity() {
    private val closer = object : BroadcastReceiver() {
        override fun onReceive(c: Context?, i: Intent?) { finish() }
    }

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        if (Build.VERSION.SDK_INT >= 27) { setShowWhenLocked(true); setTurnScreenOn(true) }
        window.addFlags(
            WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON or
                WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED or
                WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON or
                WindowManager.LayoutParams.FLAG_DISMISS_KEYGUARD
        )
        val label = intent.getStringExtra("label") ?: ""
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setBackgroundColor(Color.BLACK)
            setPadding(48, 48, 48, 48)
            layoutDirection = View.LAYOUT_DIRECTION_RTL
        }
        root.addView(TextView(this).apply {
            text = "⏰"; textSize = 72f; gravity = Gravity.CENTER; setTextColor(Color.WHITE)
        })
        root.addView(TextView(this).apply {
            text = if (label.isEmpty()) getString(R.string.app_name) else label
            textSize = 30f; gravity = Gravity.CENTER; setTextColor(Color.WHITE); setPadding(0, 24, 0, 64)
        })
        root.addView(Button(this).apply {
            text = getString(R.string.dismiss); textSize = 26f
            setOnClickListener { act(AlarmService.ACTION_DISMISS) }
        }, LinearLayout.LayoutParams(-1, 220))
        root.addView(Button(this).apply {
            text = getString(R.string.snooze); textSize = 20f
            setOnClickListener { act(AlarmService.ACTION_SNOOZE) }
        }, LinearLayout.LayoutParams(-1, 160).apply { topMargin = 32 })
        setContentView(root)
        val f = IntentFilter(ACTION_CLOSE)
        if (Build.VERSION.SDK_INT >= 33) registerReceiver(closer, f, Context.RECEIVER_NOT_EXPORTED) else registerReceiver(closer, f)
    }

    private fun act(a: String) {
        startService(Intent(this, AlarmService::class.java).setAction(a))
        finish()
    }

    override fun onDestroy() {
        try { unregisterReceiver(closer) } catch (e: Exception) { }
        super.onDestroy()
    }

    companion object { const val ACTION_CLOSE = "com.mn3m.phonelink.CLOSE_RING" }
}
