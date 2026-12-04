package com.bunnyai.runner

import android.graphics.Bitmap
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

enum class GameScreenState {
    GAMEPLAY, LEVEL_COMPLETE, GAME_OVER, MENU, AD_OR_EXTERNAL_SCREEN, UNKNOWN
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

/**
 * Conservative first-pass path geometry.
 *
 * It samples the brown running surface in the lower gameplay region and estimates
 * its centerline. A bend is only reported as a candidate; this is not a calibrated
 * turn-timing model and must not be used to issue unattended taps yet.
 */
class VisionEngine {
    private data class RowCenter(val y: Int, val x: Float)
    private val recentBends = ArrayDeque<Float>()

    fun analyze(frame: Bitmap): VisionResult {
        if (frame.width < 2 || frame.height < 2) {
            return VisionResult(GameScreenState.UNKNOWN, 0f, "Invalid frame")
        }

        val w = frame.width
        val h = frame.height
        val rows = ArrayList<RowCenter>()
        val yStart = (h * 0.55f).toInt()
        val yEnd = (h * 0.86f).toInt()
        val xStart = (w * 0.08f).toInt()
        val xEnd = (w * 0.92f).toInt()

        // The path is brown in the supplied gameplay screenshots. Ignore narrow
        // runs such as fence posts by requiring a minimum contiguous width.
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
            return VisionResult(
                GameScreenState.UNKNOWN, 0.15f,
                "Path surface not confidently visible; no tap permitted"
            )
        }

        // A straight path has a comparatively stable centerline. A turn causes
        // a horizontal centerline displacement across nearby depth samples.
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
            note = if (candidate)
                "Possible path bend detected; turn timing is not calibrated, no tap permitted"
            else
                "Path tracked; waiting for a detectable bend, no tap permitted",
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
