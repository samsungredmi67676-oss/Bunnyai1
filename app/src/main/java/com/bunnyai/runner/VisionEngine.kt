package com.bunnyai.runner

import android.graphics.Bitmap
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

enum class GameScreenState {
    GAMEPLAY, READY_SCREEN, LEVEL_COMPLETE, GAME_OVER, MENU, AD_OR_EXTERNAL_SCREEN, UNKNOWN
}

data class VisionResult(
    val state: GameScreenState,
    val confidence: Float,
    val note: String,
    val bunnyCenterX: Float? = null,
    val bunnyCenterY: Float? = null,
    val nextTurnDirection: String? = null,
    val turnUrgency: Float? = null,
    val pathCenterX: Float? = null,
    val pathBend: Float? = null
)

/** OCR-assisted screen classification plus a conservative path geometry estimate. */
class VisionEngine {
    private data class RowCenter(val y: Int, val x: Float)
    private val recentBends = ArrayDeque<Float>()

    fun analyze(frame: Bitmap, recognizedText: String = ""): VisionResult {
        if (frame.width < 2 || frame.height < 2) {
            return VisionResult(GameScreenState.UNKNOWN, 0f, "Invalid frame")
        }

        val words = recognizedText.lowercase().replace(Regex("[^a-z0-9 ]"), " ")
            .replace(Regex("\\s+"), " ").trim()
        fun has(value: String) = words.contains(value)

        // Prefer high-confidence text labels over visual guesses.
        if (has("tap to start") || has("ready")) {
            return VisionResult(GameScreenState.READY_SCREEN, 0.92f, "Ready screen recognised by on-device OCR")
        }
        if (has("level completed") || has("level complete") || has("level cleared") || has("next level")) {
            return VisionResult(GameScreenState.LEVEL_COMPLETE, 0.92f, "Level completion text recognised")
        }
        if (has("game over") || has("try again") || has("failed")) {
            return VisionResult(GameScreenState.GAME_OVER, 0.90f, "Game-over text recognised")
        }
        if (has("advertisement") || has("sponsored") || has("install now") ||
            has("learn more") || has("play now") || has("ad choices") || has("close ad")) {
            return VisionResult(GameScreenState.AD_OR_EXTERNAL_SCREEN, 0.88f, "Advertisement text recognised")
        }
        if (has("endless") || has("select level") || Regex("\\blevel\\s*\\d+\\b").containsMatchIn(words)) {
            return VisionResult(GameScreenState.MENU, 0.86f, "Level menu text recognised")
        }

        val w = frame.width
        val h = frame.height
        val rows = ArrayList<RowCenter>()
        val yStart = (h * 0.55f).toInt()
        val yEnd = (h * 0.86f).toInt()
        val xStart = (w * 0.08f).toInt()
        val xEnd = (w * 0.92f).toInt()
        val stride = max(2, w / 240)
        var y = yStart
        while (y <= yEnd) {
            var bestStart = -1
            var bestEnd = -1
            var runStart = -1
            var x = xStart
            while (x <= xEnd) {
                val pixel = frame.getPixel(x, y)
                val r = (pixel shr 16) and 0xff
                val g = (pixel shr 8) and 0xff
                val b = pixel and 0xff
                val isPath = r in 75..210 && g in 35..145 && b in 10..105 &&
                    r > g * 1.18f && g > b * 1.12f
                if (isPath) {
                    if (runStart < 0) runStart = x
                } else if (runStart >= 0) {
                    if (x - runStart > bestEnd - bestStart) {
                        bestStart = runStart
                        bestEnd = x
                    }
                    runStart = -1
                }
                x += stride
            }
            if (runStart >= 0 && xEnd - runStart > bestEnd - bestStart) {
                bestStart = runStart
                bestEnd = xEnd
            }
            val minRun = (w * 0.16f).toInt()
            if (bestStart >= 0 && bestEnd - bestStart >= minRun) {
                rows.add(RowCenter(y, (bestStart + bestEnd) / 2f))
            }
            y += max(3, h / 100)
        }

        if (rows.size < 5) {
            return VisionResult(GameScreenState.UNKNOWN, 0.15f,
                if (words.isBlank()) "No readable game labels or path surface" else "Unclassified screen; OCR: $words")
        }

        val near = rows.takeLast(max(2, rows.size / 3)).map { it.x }.average().toFloat()
        val far = rows.take(max(2, rows.size / 3)).map { it.x }.average().toFloat()
        val bend = ((near - far) / w).coerceIn(-1f, 1f)
        recentBends.addLast(bend)
        while (recentBends.size > 5) recentBends.removeFirst()
        val smoothed = recentBends.average().toFloat()
        val spread = rows.maxOf { it.x } - rows.minOf { it.x }
        val geometryConfidence = (rows.size / 10f).coerceIn(0.15f, 0.65f) *
            (1f - (spread / w).coerceIn(0f, 0.5f) * 0.5f)
        val candidate = abs(smoothed) > 0.075f
        return VisionResult(
            state = GameScreenState.GAMEPLAY,
            confidence = geometryConfidence,
            note = if (candidate) "Possible path bend; exact turn alignment is not calibrated"
                else "Path tracked; waiting for a detectable bend",
            bunnyCenterX = w * 0.5f,
            bunnyCenterY = h * 0.70f,
            nextTurnDirection = when {
                smoothed > 0.075f -> "RIGHT"
                smoothed < -0.075f -> "LEFT"
                else -> null
            },
            turnUrgency = if (candidate) min(1f, abs(smoothed) / 0.18f) else 0f,
            pathCenterX = near,
            pathBend = smoothed
        )
    }
}
