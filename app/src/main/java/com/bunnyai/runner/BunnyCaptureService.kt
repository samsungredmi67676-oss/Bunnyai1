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
import android.os.PowerManager
import android.util.DisplayMetrics
import android.view.WindowManager
import androidx.core.app.NotificationCompat
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.Text
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import java.util.concurrent.atomic.AtomicBoolean

class BunnyCaptureService : Service() {
    private var projection: MediaProjection? = null
    private var reader: ImageReader? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private val running = AtomicBoolean(false)
    private val ocrBusy = AtomicBoolean(false)
    private val vision = VisionEngine()
    private val textRecognizer by lazy { TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS) }
    private var lastAnalysisMs = 0L
    private var lastGameTapMs = 0L
    private var lastOcrAdActionMs = 0L
    private var lastScreenActionMs = 0L
    private var currentLevel = 1
    private var completedLevels = 0

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopCapture()
            stopSelf()
            return START_NOT_STICKY
        }
        startForeground(NOTIFICATION_ID, notification("Bunny AI automation active"))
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
            reader = ImageReader.newInstance(metrics.widthPixels, metrics.heightPixels, PixelFormat.RGBA_8888, 3)
            projection?.registerCallback(object : MediaProjection.Callback() {
                override fun onStop() {
                    stopCapture()
                    stopSelf()
                }
            }, null)
            projection?.createVirtualDisplay(
                "BunnyAI-Capture", metrics.widthPixels, metrics.heightPixels, metrics.densityDpi,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, reader?.surface, null, null
            )
            val power = getSystemService(Context.POWER_SERVICE) as PowerManager
            wakeLock = power.newWakeLock(
                PowerManager.SCREEN_BRIGHT_WAKE_LOCK or PowerManager.ACQUIRE_CAUSES_WAKEUP,
                "BunnyAI:GameSession"
            ).apply { acquire() }

            reader?.setOnImageAvailableListener({ source ->
                val now = System.currentTimeMillis()
                if (now - lastAnalysisMs < ANALYSIS_INTERVAL_MS || !ocrBusy.compareAndSet(false, true)) {
                    source.acquireLatestImage()?.close()
                    return@setOnImageAvailableListener
                }
                lastAnalysisMs = now
                val image = source.acquireLatestImage()
                if (image == null) {
                    ocrBusy.set(false)
                    return@setOnImageAvailableListener
                }
                val bitmap = image.use { imageToBitmap(it) }
                if (bitmap == null) ocrBusy.set(false) else recognizeFrame(bitmap, now)
            }, null)
            running.set(true)
            sendState("RUNNING", "Automatic screen control started")
        } catch (e: Exception) {
            sendState("ERROR", e.message ?: "Screen capture could not start")
            stopCapture()
            stopSelf()
        }
    }

    private fun recognizeFrame(bitmap: Bitmap, frameTime: Long) {
        try {
            textRecognizer.process(InputImage.fromBitmap(bitmap, 0))
                .addOnSuccessListener { recognized ->
                    try {
                        val result = vision.analyze(bitmap, recognized.text)
                        when (result.state) {
                            GameScreenState.AD_OR_EXTERNAL_SCREEN -> tryCloseOcrLabel(recognized, frameTime)
                            GameScreenState.READY_SCREEN,
                            GameScreenState.MENU,
                            GameScreenState.LEVEL_COMPLETE,
                            GameScreenState.GAME_OVER -> handleScreenAction(recognized, result.state, frameTime)
                            else -> Unit
                        }
                        publishResult(result)
                    } finally {
                        bitmap.recycle()
                        ocrBusy.set(false)
                    }
                }
                .addOnFailureListener {
                    try { publishResult(vision.analyze(bitmap)) }
                    finally {
                        bitmap.recycle()
                        ocrBusy.set(false)
                    }
                }
        } catch (e: Exception) {
            bitmap.recycle()
            ocrBusy.set(false)
            sendState("OCR_ERROR", e.message ?: "Text recognition failed")
        }
    }

    private fun handleScreenAction(recognized: Text, state: GameScreenState, now: Long) {
        if (now - lastScreenActionMs < SCREEN_ACTION_COOLDOWN_MS) return
        val candidates = recognized.textBlocks.flatMap { it.lines }.flatMap { it.elements }
            .mapNotNull { element ->
                val bounds = element.boundingBox ?: return@mapNotNull null
                Triple(element.text.trim().lowercase(), bounds, element)
            }
        val action = when (state) {
            GameScreenState.READY_SCREEN -> candidates.firstOrNull {
                it.first.contains("tap to start") || it.first == "start" || it.first == "play"
            }
            GameScreenState.MENU -> candidates.firstOrNull {
                val label = it.first.replace(" ", "")
                label == "level$currentLevel" || label == currentLevel.toString()
            }
            GameScreenState.LEVEL_COMPLETE -> candidates.firstOrNull {
                it.first == "next" || it.first == "next level" || it.first == "continue"
            }
            GameScreenState.GAME_OVER -> candidates.firstOrNull {
                it.first == "retry" || it.first == "try again" || it.first == "restart"
            }
            else -> null
        } ?: return
        val service = BunnyAccessibilityService.current() ?: return
        lastScreenActionMs = now
        if (state == GameScreenState.LEVEL_COMPLETE) {
            completedLevels++
            currentLevel++
        }
        service.tap(action.second.exactCenterX().toFloat(), action.second.exactCenterY().toFloat())
        sendState("AUTO_ACTION", "Screen action: ${action.first}")
    }

    private fun tryCloseOcrLabel(recognized: Text, now: Long) {
        if (!BunnyAccessibilityService.autoAdDismissEnabled || now - lastOcrAdActionMs < OCR_AD_COOLDOWN_MS) return
        val closeElement = recognized.textBlocks.flatMap { it.lines }.flatMap { it.elements }
            .firstOrNull {
                val label = it.text.trim().lowercase()
                val box = it.boundingBox
                val topRightX = box != null && box.centerX() > 0.70f * (reader?.width ?: Int.MAX_VALUE)
                val topRightY = box != null && box.centerY() < 0.25f * (reader?.height ?: Int.MAX_VALUE)
                label == "close" || label == "close ad" || label == "dismiss" ||
                    label == "skip ad" || ((label == "x" || label == "×") && topRightX && topRightY)
            } ?: return
        val bounds = closeElement.boundingBox ?: return
        val service = BunnyAccessibilityService.current() ?: return
        lastOcrAdActionMs = now
        service.tap(bounds.exactCenterX().toFloat(), bounds.exactCenterY().toFloat())
    }

    private fun publishResult(result: VisionResult) {
        if (result.state == GameScreenState.GAMEPLAY && result.turnCandidate &&
            result.confidence >= MIN_TAP_CONFIDENCE &&
            System.currentTimeMillis() - lastGameTapMs >= GAME_TAP_COOLDOWN_MS) {
            val metrics = DisplayMetrics()
            @Suppress("DEPRECATION")
            (getSystemService(Context.WINDOW_SERVICE) as WindowManager).defaultDisplay.getRealMetrics(metrics)
            val tapX = result.bunnyCenterX ?: metrics.widthPixels * 0.5f
            val tapY = result.bunnyCenterY ?: metrics.heightPixels * 0.70f
            BunnyAccessibilityService.current()?.tap(tapX, tapY)
            lastGameTapMs = System.currentTimeMillis()
            sendState("TURN_TAP", "One tap sent for ${result.nextTurnDirection ?: "detected"} corner")
        }
        sendBroadcast(Intent(ACTION_STATUS).setPackage(packageName).apply {
            putExtra(EXTRA_STATE, result.state.name)
            putExtra(EXTRA_CONFIDENCE, result.confidence)
            putExtra(EXTRA_NOTE, result.note)
            putExtra(EXTRA_TURN_DIRECTION, result.nextTurnDirection)
            putExtra(EXTRA_TURN_URGENCY, result.turnUrgency ?: 0f)
            putExtra(EXTRA_PATH_BEND, result.pathBend ?: 0f)
            putExtra(EXTRA_AUTO_TAP, true)
            putExtra(EXTRA_LEVEL, currentLevel)
            putExtra(EXTRA_COMPLETED, completedLevels)
        })
    }

    private fun sendState(state: String, note: String) {
        sendBroadcast(Intent(ACTION_STATUS).setPackage(packageName).apply {
            putExtra(EXTRA_STATE, state)
            putExtra(EXTRA_NOTE, note)
            putExtra(EXTRA_LEVEL, currentLevel)
            putExtra(EXTRA_COMPLETED, completedLevels)
        })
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
        wakeLock?.let { if (it.isHeld) it.release() }
        wakeLock = null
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
        textRecognizer.close()
        super.onDestroy()
    }

    private fun Intent.intentExtra(key: String): Intent? {
        return if (Build.VERSION.SDK_INT >= 33) getParcelableExtra(key, Intent::class.java)
        else {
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
        const val EXTRA_LEVEL = "level"
        const val EXTRA_COMPLETED = "completed"
        @Volatile var gameAutoTapEnabled: Boolean = true
        private const val MIN_TAP_CONFIDENCE = 0.32f
        private const val GAME_TAP_COOLDOWN_MS = 650L
        private const val OCR_AD_COOLDOWN_MS = 2500L
        private const val SCREEN_ACTION_COOLDOWN_MS = 1800L
        private const val CHANNEL_ID = "bunnyai_capture"
        private const val NOTIFICATION_ID = 701
        private const val ANALYSIS_INTERVAL_MS = 350L
    }
}
