package com.bunnyai.runner

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.media.Image
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.hardware.display.DisplayManager
import android.os.Build
import android.os.IBinder
import android.util.DisplayMetrics
import android.view.WindowManager
import androidx.core.app.NotificationCompat
import java.util.concurrent.atomic.AtomicBoolean

class BunnyCaptureService : Service() {
    private var projection: MediaProjection? = null
    private var reader: ImageReader? = null
    private val running = AtomicBoolean(false)
    private val vision = VisionEngine()
    private var lastAnalysisMs = 0L
    private var lastGameTapMs = 0L
    private var turnWasArmed = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopCapture()
            stopSelf()
            return START_NOT_STICKY
        }
        startForeground(NOTIFICATION_ID, notification("Screen capture active — AI not calibrated"))
        if (intent?.action == ACTION_START && !running.get()) {
            val resultCode = intent.getIntExtra(EXTRA_RESULT_CODE, 0)
            val data = intent.intentExtra(EXTRA_RESULT_DATA)
            if (data == null || resultCode == 0) {
                stopSelf()
                return START_NOT_STICKY
            }
            beginCapture(resultCode, data)
        }
        return START_NOT_STICKY
    }

    private fun beginCapture(resultCode: Int, data: Intent) {
        try {
            val manager = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
            projection = manager.getMediaProjection(resultCode, data)
            val metrics = DisplayMetrics()
            @Suppress("DEPRECATION")
            (getSystemService(Context.WINDOW_SERVICE) as WindowManager).defaultDisplay.getRealMetrics(metrics)
            reader = ImageReader.newInstance(metrics.widthPixels, metrics.heightPixels, PixelFormat.RGBA_8888, 2)
            projection?.registerCallback(object : MediaProjection.Callback() {
                override fun onStop() {
                    stopCapture()
                    stopSelf()
                }
            }, null)
            projection?.createVirtualDisplay(
                "BunnyAI-Capture",
                metrics.widthPixels,
                metrics.heightPixels,
                metrics.densityDpi,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                reader?.surface,
                null,
                null
            )
            reader?.setOnImageAvailableListener({ source ->
                val now = System.currentTimeMillis()
                if (now - lastAnalysisMs < ANALYSIS_INTERVAL_MS) {
                    source.acquireLatestImage()?.close()
                    return@setOnImageAvailableListener
                }
                lastAnalysisMs = now
                val image = source.acquireLatestImage() ?: return@setOnImageAvailableListener
                image.use {
                    val bitmap = imageToBitmap(it)
                    if (bitmap != null) {
                        val result = vision.analyze(bitmap)
                        if (gameAutoTapEnabled && TURN_TIMING_CALIBRATED && result.state == GameScreenState.GAMEPLAY &&
                            result.confidence >= MIN_TAP_CONFIDENCE &&
                            (result.turnUrgency ?: 0f) >= TURN_TAP_THRESHOLD &&
                            !turnWasArmed && now - lastGameTapMs >= GAME_TAP_COOLDOWN_MS) {
                            val tapX = result.bunnyCenterX ?: bitmap.width * 0.5f
                            val tapY = result.bunnyCenterY ?: bitmap.height * 0.70f
                            BunnyAccessibilityService.current()?.tap(tapX, tapY)
                            lastGameTapMs = now
                            turnWasArmed = true
                        }
                        if ((result.turnUrgency ?: 0f) < RESET_TURN_THRESHOLD) turnWasArmed = false
                        bitmap.recycle()
                        sendBroadcast(Intent(ACTION_STATUS).setPackage(packageName).apply {
                            putExtra(EXTRA_STATE, result.state.name)
                            putExtra(EXTRA_CONFIDENCE, result.confidence)
                            putExtra(EXTRA_NOTE, result.note)
                            putExtra(EXTRA_TURN_DIRECTION, result.nextTurnDirection)
                            putExtra(EXTRA_TURN_URGENCY, result.turnUrgency ?: 0f)
                            putExtra(EXTRA_PATH_BEND, result.pathBend ?: 0f)
                            putExtra(EXTRA_AUTO_TAP, gameAutoTapEnabled)
                        })
                    }
                }
            }, null)
            running.set(true)
            sendBroadcast(Intent(ACTION_STATUS).setPackage(packageName).putExtra(EXTRA_STATE, "OBSERVING"))
        } catch (e: Exception) {
            sendBroadcast(Intent(ACTION_STATUS).setPackage(packageName).putExtra(EXTRA_STATE, "PAUSED: ${e.javaClass.simpleName}"))
            stopCapture()
            stopSelf()
        }
    }

    private fun imageToBitmap(image: Image): Bitmap? {
        val plane = image.planes.firstOrNull() ?: return null
        val pixelStride = plane.pixelStride
        val rowStride = plane.rowStride
        val rowPadding = rowStride - pixelStride * image.width
        val paddedWidth = image.width + rowPadding / pixelStride
        val padded = Bitmap.createBitmap(paddedWidth, image.height, Bitmap.Config.ARGB_8888)
        val buffer = plane.buffer
        buffer.rewind()
        padded.copyPixelsFromBuffer(buffer)
        val cropped = Bitmap.createBitmap(padded, 0, 0, image.width, image.height)
        padded.recycle()
        return cropped
    }

    private fun stopCapture() {
        running.set(false)
        reader?.setOnImageAvailableListener(null, null)
        reader?.close()
        reader = null
        projection?.stop()
        projection = null
    }

    private fun notification(message: String): Notification {
        if (Build.VERSION.SDK_INT >= 26) {
            val channel = NotificationChannel(CHANNEL_ID, "Bunny AI", NotificationManager.IMPORTANCE_LOW)
            getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
        }
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_media_play)
            .setContentTitle("Bunny AI running")
            .setContentText(message)
            .setOngoing(true)
            .build()
    }

    override fun onDestroy() {
        stopCapture()
        super.onDestroy()
    }

    private fun Intent.intentExtra(key: String): Intent? {
        return if (Build.VERSION.SDK_INT >= 33) {
            getParcelableExtra(key, Intent::class.java)
        } else {
            @Suppress("DEPRECATION")
            getParcelableExtra<Intent>(key)
        }
    }

    companion object {
        const val ACTION_START = "com.bunnyai.runner.START"
        const val ACTION_STOP = "com.bunnyai.runner.STOP"
        const val ACTION_STATUS = "com.bunnyai.runner.STATUS"
        const val EXTRA_RESULT_CODE = "result_code"
        const val EXTRA_RESULT_DATA = "result_data"
        const val EXTRA_STATE = "state"
        const val EXTRA_CONFIDENCE = "confidence"
        const val EXTRA_NOTE = "note"
        const val EXTRA_TURN_DIRECTION = "turn_direction"
        const val EXTRA_TURN_URGENCY = "turn_urgency"
        const val EXTRA_PATH_BEND = "path_bend"
        const val EXTRA_AUTO_TAP = "auto_tap"
        @Volatile var gameAutoTapEnabled: Boolean = false
        // Keep false until the exact 90-degree turn frame is calibrated on-device.\n        private const val TURN_TIMING_CALIBRATED = false\n        private const val MIN_TAP_CONFIDENCE = 0.50f
        private const val TURN_TAP_THRESHOLD = 0.85f
        private const val RESET_TURN_THRESHOLD = 0.35f
        private const val GAME_TAP_COOLDOWN_MS = 900L
        private const val CHANNEL_ID = "bunny_ai_capture"
        private const val NOTIFICATION_ID = 701
        private const val ANALYSIS_INTERVAL_MS = 350L
    }
}
