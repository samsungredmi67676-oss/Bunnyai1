package com.bunnyai.runner

import android.graphics.Bitmap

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
    val turnUrgency: Float? = null
)

/**
 * Fail-closed analysis boundary.
 *
 * A real Bunny Runner 3D classifier and path/turn estimator must be calibrated using
 * representative screenshots or video from the target game and device. Generic
 * pixel motion is not enough to infer the bunny's lane or corner timing.
 */
class VisionEngine {
    fun analyze(frame: Bitmap): VisionResult {
        if (frame.width < 2 || frame.height < 2) {
            return VisionResult(GameScreenState.UNKNOWN, 0f, "Invalid frame")
        }
        return VisionResult(
            state = GameScreenState.UNKNOWN,
            confidence = 0f,
            note = "Uncalibrated: Bunny Runner 3D visual model and turn policy are not installed"
        )
    }
}
