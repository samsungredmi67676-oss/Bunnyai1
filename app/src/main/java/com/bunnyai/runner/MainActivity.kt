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
                status.text = "Status: OBSERVING — gameplay model not calibrated"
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
        root.addView(line("Autonomous gameplay research build"))
        status = line("Status: STOPPED")
        level = line("Current level: awaiting game-state detector")
        turns = line("Turn detector: not calibrated")
        runtime = line("Runtime: 0s")
        automation = line("Ad close: OFF | Game taps: OFF")
        root.addView(status)
        root.addView(level)
        root.addView(turns)
        root.addView(runtime)
        root.addView(automation)

        root.addView(Button(this).apply {
            text = "ENABLE / DISABLE AD CLOSE"
            setOnClickListener {
                BunnyAccessibilityService.autoAdDismissEnabled =
                    !BunnyAccessibilityService.autoAdDismissEnabled
                refreshAutomationStatus()
            }
        })
        root.addView(Button(this).apply {
            text = "ENABLE / DISABLE EXPERIMENTAL GAME TAPS"
            setOnClickListener {
                BunnyCaptureService.gameAutoTapEnabled =
                    !BunnyCaptureService.gameAutoTapEnabled
                refreshAutomationStatus()
            }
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
            "Game taps are experimental and must remain OFF until turn timing is calibrated and tested while watching. Ad closing only uses explicit Close/Dismiss labels.",
            13f
        ))
        root.addView(line(
            "Keep the game in the foreground. Android may stop capture after screen lock or system restrictions.",
            13f
        ))
        setContentView(root)
        refreshAutomationStatus()
    }

    private fun refreshAutomationStatus() {
        automation.text =
            "Ad close: ${if (BunnyAccessibilityService.autoAdDismissEnabled) "ON" else "OFF"} | " +
            "Game taps: ${if (BunnyCaptureService.gameAutoTapEnabled) "ON (EXPERIMENTAL)" else "OFF"}"
    }

    private fun startCaptureFlow() {
        val manager = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        status.text = "Status: WAITING FOR SCREEN-CAPTURE CONSENT"
        projectionLauncher.launch(manager.createScreenCaptureIntent())
    }
}
