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
    private var receiverRegistered = false

    private val statusReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            val state = intent?.getStringExtra(BunnyCaptureService.EXTRA_STATE) ?: return
            val note = intent.getStringExtra(BunnyCaptureService.EXTRA_NOTE)
            status.text = if (note.isNullOrBlank()) "Status: $state" else "Status: $state — $note"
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
                this,
                statusReceiver,
                IntentFilter(BunnyCaptureService.ACTION_STATUS),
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
        level = line("Current level: —")
        turns = line("Successful turns: 0   Failed attempts: 0")
        runtime = line("Runtime: 0s   Recoveries: 0")
        root.addView(status)
        root.addView(level)
        root.addView(turns)
        root.addView(runtime)

        val start = Button(this).apply {
            text = "START AUTONOMOUS AI"
            setOnClickListener { startCaptureFlow() }
        }
        val stop = Button(this).apply {
            text = "STOP AI"
            setOnClickListener {
                stopService(Intent(this@MainActivity, BunnyCaptureService::class.java))
                status.text = "Status: STOPPED"
            }
        }
        val accessibility = Button(this).apply {
            text = "ENABLE ACCESSIBILITY SERVICE"
            setOnClickListener { startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) }
        }
        root.addView(start)
        root.addView(stop)
        root.addView(accessibility)
        root.addView(line("Safety: no gameplay taps are issued until a validated game-specific vision model is available.", 13f))
        root.addView(line("Keep the game in the foreground. Android may stop capture after screen lock, force-stop, or system restrictions.", 13f))
        setContentView(root)
    }

    private fun startCaptureFlow() {
        val manager = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        status.text = "Status: WAITING FOR SCREEN-CAPTURE CONSENT"
        projectionLauncher.launch(manager.createScreenCaptureIntent())
    }
}
