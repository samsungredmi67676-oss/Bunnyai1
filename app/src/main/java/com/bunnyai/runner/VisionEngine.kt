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
    val pathBend: Float? = null,
    val turnCandidate: Boolean = false
)

/**
 * Estimates the visible track ribbon from its colour, then measures lateral
 * displacement of the track immediately ahead of the runner. A temporal
 * hysteresis filter prevents repeated taps while the same corner is visible.
 *
 * The game has no public control API; all control is screen-based and therefore
 * remains dependent on the rendering, camera angle and track colours.
 */
class VisionEngine {
    private data class RowCenter(val y: Int, val x: Float, val width: Int)
    private val recentBends = ArrayDeque<Float>()
    private var previousBend = 0f
    private var lastTurnSign = 0
    private var turnLatched = false
    private var stableStraightFrames = 0

    fun analyze(frame: Bitmap, recognizedText: String = ""): VisionResult {
        if (frame.width < 2 || frame.height < 2) {
            return VisionResult(GameScreenState.UNKNOWN, 0f, "Invalid frame")
        }

        val words = recognizedText.lowercase().replace(Regex("[^a-z0-9 ]"), " ")
            .replace(Regex("\\s+"), " ").trim()
        fun has(value: String) = words.contains(value)

        if (has("tap to start") || has("ready")) {
            resetTurnFilter()
            return VisionResult(GameScreenState.READY_SCREEN, 0.96f, "Ready screen recognised")
        }
        if (has("level completed") || has("level complete") || has("level cleared") ||
            has("next level") || has("continue")) {
            resetTurnFilter()
            return VisionResult(GameScreenState.LEVEL_COMPLETE, 0.96f, "Level completion recognised")
        }
        if (has("game over") || has("try again") || has("failed")) {
            resetTurnFilter()
            return VisionResult(GameScreenState.GAME_OVER, 0.94f, "Game-over screen recognised")
        }
        if (has("advertisement") || has("sponsored") || has("install") ||
            has("learn more") || has("play now") || has("ad choices") || has("close ad")) {
            resetTurnFilter()
            return VisionResult(GameScreenState.AD_OR_EXTERNAL_SCREEN, 0.90f, "Advertisement recognised")
        }
        if (has("endless") || has("select level") ||
            Regex("\\blevel\\s*\\d+\\b").containsMatchIn(words)) {
            resetTurnFilter()
            return VisionResult(GameScreenState.MENU, 0.90f, "Level menu recognised")
        }

        val w = frame.width
        val h = frame.height
        val rows = ArrayList<RowCenter>()
        val yStart = (h * 0.43f).toInt()
        val yEnd = (h * 0.88f).toInt()
        val xStart = (w * 0.06f).toInt()
        val xEnd = (w * 0.94f).toInt()
        val stride = max(2, w / 320)
        var y = yStart
        while (y <= yEnd) {
            var bestStart = -1
            var bestEnd = -1
            var runStart = -1
            var x = xStart
            while (x <= xEnd) {
                val pixel = frame.getPixel(x, y)
                val r = (pixel ushr 16) and 0xff
                val g = (pixel ushr 8) and 0xff
                val b = pixel and 0xff
                val pathPixel = r in 65..225 && g in 28..165 && b in 5..125 &&
                    r > g * 1.12f && g > b * 1.08f
                if (pathPixel) {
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
            val runWidth = bestEnd - bestStart
            if (bestStart >= 0 && runWidth >= (w * 0.12f).toInt() &&
                runWidth <= (w * 0.94f).toInt()) {
                rows.add(RowCenter(y, (bestStart + bestEnd) / 2f, runWidth))
            }
            y += max(2, h / 150)
        }

        if (rows.size < 7) {
            stableStraightFrames = 0
            return VisionResult(GameScreenState.UNKNOWN, 0.12f,
                if (words.isBlank()) "Track not confidently visible" else "Unclassified screen")
        }

        // Use bands around the runner and farther up the track, not the extremes
        // of the image, which are more affected by shadows and scenery.
        fun centerAt(fraction: Float): Float? {
            val target = h * fraction
            val nearest = rows.sortedBy { abs(it.y - target) }.take(3)
            if (nearest.size < 2) return null
            return nearest.map { it.x }.average().toFloat()
        }
        val near = centerAt(0.76f) ?: return VisionResult(GameScreenState.UNKNOWN, 0.1f, "Track centre unavailable")
        val middle = centerAt(0.66f) ?: near
        val far = centerAt(0.54f) ?: middle

        // Positive values mean the visible track shifts right toward the runner.
        val nearShift = (near - far) / w
        val localShift = (near - middle) / w
        val rawBend = (nearShift * 0.68f + localShift * 0.32f).coerceIn(-0.5f, 0.5f)
        recentBends.addLast(rawBend)
        while (recentBends.size > 3) recentBends.removeFirst()
        val smoothed = recentBends.average().toFloat()
        val change = smoothed - previousBend
        previousBend = smoothed

        val sign = when {
            smoothed > 0.105f -> 1
            smoothed < -0.105f -> -1
            else -> 0
        }
        val geometrySpread = rows.maxOf { it.x } - rows.minOf { it.x }
        val widthConsistency = rows.map { it.width }.average().toFloat() / w
        val confidence = (
            (rows.size / 15f).coerceIn(0.25f, 0.78f) *
            (1f - (geometrySpread / w).coerceIn(0f, 0.75f) * 0.35f) *
            (if (widthConsistency in 0.18f..0.88f) 1f else 0.65f)
        ).coerceIn(0.15f, 0.82f)

        val candidate = sign != 0 && confidence >= 0.32f &&
            (abs(smoothed) >= 0.125f || abs(change) >= 0.035f)
        var fire = false
        if (candidate && !turnLatched) {
            fire = true
            turnLatched = true
            lastTurnSign = sign
            stableStraightFrames = 0
        } else if (abs(smoothed) < 0.055f) {
            stableStraightFrames++
            if (stableStraightFrames >= 3) {
                turnLatched = false
                lastTurnSign = 0
            }
        } else {
            stableStraightFrames = 0
            // A clear opposite bend is a new corner only after the prior one
            // has returned through the neutral band.
            if (sign != 0 && lastTurnSign != 0 && sign != lastTurnSign &&
                abs(smoothed) > 0.22f && abs(change) > 0.06f) {
                fire = true
                lastTurnSign = sign
            }
        }

        return VisionResult(
            state = GameScreenState.GAMEPLAY,
            confidence = confidence,
            note = when {
                fire -> "Turn threshold crossed; one tap requested"
                candidate -> "Track bend detected; turn latched"
                else -> "Track centre tracked; waiting for next corner"
            },
            bunnyCenterX = w * 0.5f,
            bunnyCenterY = h * 0.70f,
            nextTurnDirection = when {
                sign > 0 -> "RIGHT"
                sign < 0 -> "LEFT"
                else -> null
            },
            turnUrgency = (abs(smoothed) / 0.22f).coerceIn(0f, 1f),
            pathCenterX = near,
            pathBend = smoothed,
            turnCandidate = fire
        )
    }

    private fun resetTurnFilter() {
        recentBends.clear()
        previousBend = 0f
        lastTurnSign = 0
        turnLatched = false
        stableStraightFrames = 0
    }
}
