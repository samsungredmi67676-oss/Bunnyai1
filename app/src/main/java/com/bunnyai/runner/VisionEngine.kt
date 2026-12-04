package com.bunnyai.runner

import android.graphics.Bitmap
import kotlin.math.abs
import kotlin.math.atan
import kotlin.math.max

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

class VisionEngine {
    private data class RowCenter(val y: Int, val x: Float, val width: Int)
    private var turnLatched = false
    private var straightFrames = 0
    private var candidateFrames = 0

    fun analyze(frame: Bitmap, recognizedText: String = ""): VisionResult {
        if (frame.width < 2 || frame.height < 2) return VisionResult(GameScreenState.UNKNOWN, 0f, "Invalid frame")
        val words = recognizedText.lowercase().replace(Regex("[^a-z0-9 ]"), " ").replace(Regex("\\s+"), " ").trim()
        fun has(value: String) = words.contains(value)
        if (has("tap to start") || has("ready")) { resetTurnFilter(); return VisionResult(GameScreenState.READY_SCREEN, 0.96f, "Ready screen recognised") }
        if (has("level completed") || has("level complete") || has("level cleared") || has("next level") || has("continue")) { resetTurnFilter(); return VisionResult(GameScreenState.LEVEL_COMPLETE, 0.96f, "Level completion recognised") }
        if (has("game over") || has("try again") || has("failed")) { resetTurnFilter(); return VisionResult(GameScreenState.GAME_OVER, 0.94f, "Game-over screen recognised") }
        if (has("advertisement") || has("sponsored") || has("install") || has("learn more") || has("play now") || has("ad choices") || has("close ad")) { resetTurnFilter(); return VisionResult(GameScreenState.AD_OR_EXTERNAL_SCREEN, 0.90f, "Advertisement recognised") }
        if (has("endless") || has("select level") || Regex("\\blevel\\s*\\d+\\b").containsMatchIn(words)) { resetTurnFilter(); return VisionResult(GameScreenState.MENU, 0.90f, "Level menu recognised") }

        val w = frame.width
        val h = frame.height
        val rows = ArrayList<RowCenter>()
        val yStart = (h * 0.42f).toInt()
        val yEnd = (h * 0.86f).toInt()
        val xStart = (w * 0.05f).toInt()
        val xEnd = (w * 0.95f).toInt()
        val stride = max(2, w / 360)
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
                val pathPixel = r in 65..235 && g in 28..175 && b in 5..135 && r > g * 1.10f && g > b * 1.06f
                if (pathPixel) { if (runStart < 0) runStart = x }
                else if (runStart >= 0) {
                    if (x - runStart > bestEnd - bestStart) { bestStart = runStart; bestEnd = x }
                    runStart = -1
                }
                x += stride
            }
            if (runStart >= 0 && xEnd - runStart > bestEnd - bestStart) { bestStart = runStart; bestEnd = xEnd }
            val runWidth = bestEnd - bestStart
            if (bestStart >= 0 && runWidth >= (w * 0.12f).toInt() && runWidth <= (w * 0.94f).toInt()) rows.add(RowCenter(y, (bestStart + bestEnd) / 2f, runWidth))
            y += max(2, h / 180)
        }
        if (rows.size < 8) {
            candidateFrames = 0
            straightFrames = 0
            return VisionResult(GameScreenState.UNKNOWN, 0.12f, "Track not confidently visible")
        }

        fun slopeInBand(low: Float, high: Float): Float? {
            val band = rows.filter { it.y in (h * low).toInt()..(h * high).toInt() }
            if (band.size < 3) return null
            val meanY = band.map { it.y.toFloat() }.average().toFloat()
            val meanX = band.map { it.x }.average().toFloat()
            var numerator = 0f
            var denominator = 0f
            for (p in band) { val dy = p.y - meanY; numerator += dy * (p.x - meanX); denominator += dy * dy }
            if (denominator < 1f) return null
            return numerator / denominator
        }

        val upperSlope = slopeInBand(0.49f, 0.63f)
        val lowerSlope = slopeInBand(0.68f, 0.83f)
        if (upperSlope == null || lowerSlope == null) {
            candidateFrames = 0
            return VisionResult(GameScreenState.UNKNOWN, 0.15f, "Track edge incomplete near runner")
        }
        val angleDelta = (atan(lowerSlope * h / w) - atan(upperSlope * h / w)).coerceIn(-1.55f, 1.55f)
        val direction = when { angleDelta > 0f -> "RIGHT"; angleDelta < 0f -> "LEFT"; else -> null }
        val averageWidth = rows.map { it.width }.average().toFloat() / w
        val confidence = ((rows.size / 18f).coerceIn(0.25f, 0.85f) * (if (averageWidth in 0.16f..0.90f) 1f else 0.60f)).coerceIn(0.15f, 0.85f)

        val sharpCornerAtRunner = abs(angleDelta) >= 0.42f && confidence >= 0.35f
        if (sharpCornerAtRunner) candidateFrames++ else candidateFrames = 0
        var fire = false
        if (!turnLatched && candidateFrames >= 2) { fire = true; turnLatched = true; straightFrames = 0 }
        if (abs(angleDelta) < 0.16f) {
            straightFrames++
            if (straightFrames >= 4) { turnLatched = false; candidateFrames = 0 }
        } else straightFrames = 0

        val nearRows = rows.filter { it.y in (h * 0.70f).toInt()..(h * 0.82f).toInt() }
        val pathCenter = if (nearRows.isNotEmpty()) nearRows.map { it.x }.average().toFloat() else w * 0.5f
        return VisionResult(
            state = GameScreenState.GAMEPLAY,
            confidence = confidence,
            note = when { fire -> "Corner reached runner zone; single centre tap requested"; turnLatched -> "Corner tap sent; waiting for track to straighten"; sharpCornerAtRunner -> "Corner entering runner zone; confirming"; else -> "Tracking track alignment; waiting for corner at runner" },
            bunnyCenterX = w * 0.5f,
            bunnyCenterY = h * 0.70f,
            nextTurnDirection = direction,
            turnUrgency = (abs(angleDelta) / 0.90f).coerceIn(0f, 1f),
            pathCenterX = pathCenter,
            pathBend = angleDelta,
            turnCandidate = fire
        )
    }

    private fun resetTurnFilter() { turnLatched = false; straightFrames = 0; candidateFrames = 0 }
}