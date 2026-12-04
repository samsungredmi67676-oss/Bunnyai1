package com.bunnyai.runner

/**
 * Deterministic game-flow state machine.
 *
 * Vision code reports observations; this controller owns progression state.
 * It deliberately emits no touch actions. Touch execution is added only after
 * each screen and the turn alignment have been calibrated against the real game.
 */
enum class FlowPhase {
    WAITING_FOR_GAME,
    LEVEL_MENU,
    READY_SCREEN,
    RUNNING,
    TURN_WINDOW,
    LEVEL_FINISHED,
    AD_SCREEN,
    UNKNOWN
}

enum class FlowObservation {
    LEVEL_MENU,
    READY_SCREEN,
    GAMEPLAY_STRAIGHT,
    GAMEPLAY_TURN_WINDOW,
    LEVEL_FINISHED,
    AD_SCREEN,
    UNKNOWN
}

data class FlowSnapshot(
    val phase: FlowPhase,
    val currentLevel: Int,
    val completedLevels: Int,
    val consecutiveUnknownFrames: Int,
    val message: String
)

class GameFlowController(startingLevel: Int = 1) {
    private var phase = FlowPhase.WAITING_FOR_GAME
    private var currentLevel = startingLevel.coerceAtLeast(1)
    private var completedLevels = 0
    private var unknownFrames = 0

    @Synchronized
    fun observe(observation: FlowObservation): FlowSnapshot {
        if (observation == FlowObservation.UNKNOWN) {
            unknownFrames++
            if (unknownFrames >= UNKNOWN_RESET_FRAMES) phase = FlowPhase.UNKNOWN
            return snapshot("Waiting for a recognizable game screen")
        }

        unknownFrames = 0
        phase = when (observation) {
            FlowObservation.LEVEL_MENU -> {
                if (phase == FlowPhase.LEVEL_FINISHED) {
                    currentLevel++
                    completedLevels++
                }
                FlowPhase.LEVEL_MENU
            }
            FlowObservation.READY_SCREEN -> FlowPhase.READY_SCREEN
            FlowObservation.GAMEPLAY_STRAIGHT -> FlowPhase.RUNNING
            FlowObservation.GAMEPLAY_TURN_WINDOW -> FlowPhase.TURN_WINDOW
            FlowObservation.LEVEL_FINISHED -> FlowPhase.LEVEL_FINISHED
            FlowObservation.AD_SCREEN -> FlowPhase.AD_SCREEN
            FlowObservation.UNKNOWN -> FlowPhase.UNKNOWN
        }
        return snapshot(messageFor(phase))
    }

    @Synchronized
    fun current(): FlowSnapshot = snapshot(messageFor(phase))

    private fun snapshot(message: String) = FlowSnapshot(
        phase, currentLevel, completedLevels, unknownFrames, message
    )

    private fun messageFor(value: FlowPhase): String = when (value) {
        FlowPhase.WAITING_FOR_GAME -> "Waiting for Bunny Runner 3D"
        FlowPhase.LEVEL_MENU -> "Level menu detected"
        FlowPhase.READY_SCREEN -> "Ready screen detected"
        FlowPhase.RUNNING -> "Bunny running"
        FlowPhase.TURN_WINDOW -> "Possible turn window; timing requires calibration"
        FlowPhase.LEVEL_FINISHED -> "Level finish detected; awaiting menu confirmation"
        FlowPhase.AD_SCREEN -> "Ad screen detected; waiting for a safe close control"
        FlowPhase.UNKNOWN -> "Screen not recognized; automation remains idle"
    }

    companion object {
        private const val UNKNOWN_RESET_FRAMES = 4
    }
}
