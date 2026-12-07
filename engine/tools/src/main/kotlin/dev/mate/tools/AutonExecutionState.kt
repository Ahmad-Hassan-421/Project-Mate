package dev.mate.tools

import dev.mate.commands.ExecutionOutcome

/** Live reasoning & execution telemetry exposed by Auton 2.0. */
sealed interface AutonExecutionState {
    data object Idle : AutonExecutionState
    data class ReflexRouting(val summary: String) : AutonExecutionState
    data class Thinking(val step: Int, val summary: String) : AutonExecutionState
    data class ExecutingTool(val toolName: String, val layer: ExecutionLayer) : AutonExecutionState
    data class WaitingUnlock(val reason: String) : AutonExecutionState
    data class Completed(val summary: String) : AutonExecutionState
    data class Failed(val reason: String) : AutonExecutionState
    data class Result(val outcome: ExecutionOutcome, val detail: String) : AutonExecutionState

    fun shortLabel(): String = when (this) {
        Idle -> "Ready"
        is ReflexRouting -> "Reflex"
        is Thinking -> "Thinking ($step)"
        is ExecutingTool -> toolName
        is WaitingUnlock -> "Pending unlock"
        is Completed -> "Ready"
        is Failed -> "Ready"
        is Result -> outcome.label
    }

    companion object {
        fun fromTool(outcome: ExecutionOutcome, detail: String): AutonExecutionState = when (outcome) {
            ExecutionOutcome.SUCCEEDED -> Completed(detail)
            ExecutionOutcome.PAUSED_UNLOCK -> WaitingUnlock(detail)
            ExecutionOutcome.FAILED -> Failed(detail)
            else -> Result(outcome, detail)
        }
    }
}
