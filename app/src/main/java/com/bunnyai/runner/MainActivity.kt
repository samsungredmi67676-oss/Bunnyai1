package com.bunnyai.runner

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.projection.MediaProjectionManager
import android.os.Bundle
import android.provider.Settings
import android.view.Gravity
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat

class MainActivity : ComponentActivity() {
    private lateinit var status: TextView
    private lateinit var level: TextView
    private lateinit var turns: TextView
    private lateinit var runtime: TextView
    private lateinit var automation: TextView
    private var receiverRegistered = false

    private val statusReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            val state = intent?.getStringExtra(BunnyCaptureService.EXTRA_STATE) ?: return
            val note = intent.getStringExtra(BunnyCaptureService.EXTRA_NOTE)
            val direction = intent.getStringExtra(BunnyCaptureService.EXTRA_TURN_DIRECTION) ?: "—"
            val urgency = intent.getFloatExtra(BunnyCaptureService.EXTRA_TURN_URGENCY, 0f)
            val bend = intent.getFloatExtra(BunnyCaptureService.EXTRA_PATH_BEND, 0f)
            val current = intent.getIntExtra(BunnyCaptureService.EXTRA_LEVEL, 1)
            val completed = intent.getIntExtra(BunnyCaptureService.EXTRA_COMPLETED, 0)
            status.text = if (note.isNullOrBlank()) "AI status: $state" else "AI status: $state — $note"
            level.text = "Level: $current    Completed: $completed"
            turns.text = "Corner: $direction    Signal: ${"%.2f".format(urgency)}"
            runtime.text = "Track geometry: ${"%.3f".format(bend)}"
        }
    }

    private val projectionLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            if (result.resultCode == RESULT_OK && result.data != null) {
                val service = Intent(this, BunnyCaptureService::class.java).apply {
                    action = BunnyCaptureService.ACTION_START
                    putExtra(BunnyCaptureService.EXTRA_RESULT_CODE, result.resultCode)
                    putExtra(BunnyCaptureService.EXTRA_RESULT_DATA, result.data)
                }
                ContextCompat.startForegroundService(this, service)
                status.text = "AI status: STARTING"
            } else {
                status.text = "AI status: SCREEN ACCESS REQUIRED"
            }
        }

    override fun onStart() {
        super.onStart()
        if (!receiverRegistered) {
            ContextCompat.registerReceiver(
                this, statusReceiver, IntentFilter(BunnyCaptureService.ACTION_STATUS),
                ContextCompat.RECEIVER_NOT_EXPORTED
            )
            receiverRegistered = true
        }
    }

    override fun onResume() {
        super.onResume()
        if (::automation.isInitialized) refreshAutomationStatus()
    }

    override fun onStop() {
        if (receiverRegistered) {
            unregisterReceiver(statusReceiver)
            receiverRegistered = false
        }
        super.onStop()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(28, 32, 28, 24)
            gravity = Gravity.CENTER_HORIZONTAL
        }
        fun line(value: String, size: Float = 16f): TextView =
            TextView(this).apply { text = value; textSize = size; setPadding(0, 8, 0, 8) }

        root.addView(line("BUNNY AI", 28f))
        root.addView(line("Automatic Bunny Runner 3D play", 17f))
        status = line("AI status: STOPPED")
        level = line("Level: 1    Completed: 0")
        turns = line("Corner: waiting")
        runtime = line("Track geometry: —")
        automation = line("Ad close: ON | Accessibility: checking")
        root.addView(status)
        root.addView(level)
        root.addView(turns)
        root.addView(runtime)
        root.addView(automation)

        root.addView(Button(this).apply {
            text = "START AUTOMATIC PLAY"
            setOnClickListener { startCaptureFlow() }
        })
        root.addView(Button(this).apply {
            text = "STOP AI"
            setOnClickListener {
                stopService(Intent(this@MainActivity, BunnyCaptureService::class.java))
                status.text = "AI status: STOPPED"
            }
        })
        root.addView(Button(this).apply {
            text = "ENABLE ACCESSIBILITY"
            setOnClickListener { startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) }
        })
        root.addView(line(
            "Before starting: open Bunny Runner 3D and leave it on the numbered-level menu. Enable Bunny AI in Android Accessibility settings, then return here and start automatic play.",
            13f
        ))
        root.addView(line(
            "The AI attempts to choose the current numbered level, start runs, close labelled ads, tap detected corners, and advance/retry. Keep the game visible and the phone charged.",
            13f
        ))
        setContentView(root)
        refreshAutomationStatus()
    }

    private fun refreshAutomationStatus() {
        automation.text =
            "Ad close: ON | Accessibility: " +
            if (BunnyAccessibilityService.current() != null) "CONNECTED" else "NOT CONNECTED"
    }

    private fun startCaptureFlow() {
        if (BunnyAccessibilityService.current() == null) {
            status.text = "AI status: ENABLE ACCESSIBILITY FIRST"
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
            return
        }
        val manager = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        status.text = "AI status: WAITING FOR SCREEN-CAPTURE CONSENT"
        projectionLauncher.launch(manager.createScreenCaptureIntent())
    }
}
