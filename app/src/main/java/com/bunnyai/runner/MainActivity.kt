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
            status.text = if (note.isNullOrBlank()) "Status: $state" else "Status: $state — $note"
            level.text = "Game screen: $state"
            turns.text = "Turn candidate: $direction   Signal: ${"%.2f".format(urgency)}"
            runtime.text = "Path bend estimate: ${"%.3f".format(bend)}"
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
                status.text = "Status: OBSERVING — screen recognition starting"
            } else {
                status.text = "Status: PAUSED — screen capture permission was not granted"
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
        root.addView(line("OCR-assisted game screen recognition"))
        status = line("Status: STOPPED")
        level = line("Game screen: awaiting recognition")
        turns = line("Turn detector: not calibrated")
        runtime = line("Path bend estimate: —")
        automation = line("Ad close: ON | Accessibility: checking")
        root.addView(status)
        root.addView(level)
        root.addView(turns)
        root.addView(runtime)
        root.addView(automation)

        root.addView(Button(this).apply {
            text = "TOGGLE AUTOMATIC AD CLOSE"
            setOnClickListener {
                BunnyAccessibilityService.autoAdDismissEnabled =
                    !BunnyAccessibilityService.autoAdDismissEnabled
                refreshAutomationStatus()
            }
        })
        root.addView(Button(this).apply {
            text = "GAME TAPS LOCKED — TURN CALIBRATION REQUIRED"
            isEnabled = false
        })
        root.addView(Button(this).apply {
            text = "START SCREEN OBSERVATION"
            setOnClickListener { startCaptureFlow() }
        })
        root.addView(Button(this).apply {
            text = "STOP AI"
            setOnClickListener {
                stopService(Intent(this@MainActivity, BunnyCaptureService::class.java))
                status.text = "Status: STOPPED"
            }
        })
        root.addView(Button(this).apply {
            text = "ENABLE ACCESSIBILITY SERVICE"
            setOnClickListener { startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) }
        })
        root.addView(line(
            "OCR recognises readable menu, ready, finish and ad labels. It can close explicit Close/Dismiss labels and a top-right X on a recognised ad. Game taps remain disabled until turn timing is validated.",
            13f
        ))
        root.addView(line(
            "Keep Bunny Runner 3D in the foreground and keep the screen awake while observing.",
            13f
        ))
        setContentView(root)
        refreshAutomationStatus()
    }

    private fun refreshAutomationStatus() {
        automation.text =
            "Ad close: ${if (BunnyAccessibilityService.autoAdDismissEnabled) "ON" else "OFF"} | " +
            "Accessibility: ${if (BunnyAccessibilityService.current() != null) "CONNECTED" else "NOT CONNECTED"} | " +
            "Game taps: LOCKED"
    }

    private fun startCaptureFlow() {
        val manager = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        status.text = "Status: WAITING FOR SCREEN-CAPTURE CONSENT"
        projectionLauncher.launch(manager.createScreenCaptureIntent())
    }
}
