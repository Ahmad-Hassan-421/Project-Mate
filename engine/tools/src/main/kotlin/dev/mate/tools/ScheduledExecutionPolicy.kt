package dev.mate.tools

import dev.mate.commands.ExecutionOutcome
import dev.mate.dag.DagNodeSpec
import dev.mate.dag.DagNodeType

enum class ScheduledExecutionMode(val label: String) {
    RUN_QUIETLY("Run quietly"),
    ALLOW_FOREGROUND("Allow foreground interaction")
}

data class ScheduledRequirements(
    val foreground: Boolean = false,
    val screenControls: Boolean = false,
    val notificationAccess: Boolean = false,
    val network: Boolean = false,
    val mayRequireApproval: Boolean = false
) {
    companion object {
        fun forNode(node: DagNodeSpec, registry: ToolRegistry): ScheduledRequirements {
            val target = node.toolOrSubagentId
            val candidates = when {
                target.startsWith("cap:") -> registry.findByCapability(target.removePrefix("cap:"))
                else -> listOfNotNull(registry.get(target))
            }
            val screen = node.requiresForegroundUi || candidates.any { it.executionLayer == ExecutionLayer.ACCESSIBILITY_UI_FALLBACK } ||
                target in setOf("app.launch", "cap:open_app", "cap:close_app")
            val foreground = screen || candidates.any { it.requiresForeground } || target == "device.clock" ||
                node.type == DagNodeType.SUBAGENT_CALL
            return ScheduledRequirements(
                foreground = foreground,
                screenControls = screen,
                notificationAccess = candidates.isNotEmpty() && candidates.all { it.executionLayer == ExecutionLayer.NOTIFICATION_ACTION },
                network = candidates.isNotEmpty() && candidates.all { it.requiresNetwork },
                mayRequireApproval = node.type == DagNodeType.APPROVAL_GATE || candidates.any { it.riskTier >= RiskTier.T2 }
            )
        }
    }
}

data class ScheduledAccess(
    val foregroundAuthorized: Boolean,
    val unlocked: Boolean,
    val foregroundAvailable: Boolean,
    val screenControlsReady: Boolean,
    val notificationAccessReady: Boolean,
    val networkReady: Boolean
)

/** Decides whether the scheduled step may run now. Approval policy is evaluated separately. */
object ScheduledExecutionPolicy {
    fun blocked(
        requirements: ScheduledRequirements,
        access: ScheduledAccess,
        nowMs: Long,
        expiresAtMs: Long
    ): ToolResult? {
        val unavailable = when {
            expiresAtMs > 0 && nowMs >= expiresAtMs ->
                ExecutionOutcome.EXPIRED to "The execution deadline passed."
            requirements.foreground && !access.foregroundAuthorized ->
                ExecutionOutcome.WAITING_FOREGROUND to "Run quietly is active. Open Missions and choose Run now to allow this screen action."
            requirements.foreground && !access.unlocked ->
                ExecutionOutcome.PAUSED_UNLOCK to "Unlock your phone to continue."
            requirements.screenControls && !access.screenControlsReady ->
                ExecutionOutcome.WAITING_PERMISSIONS to "Enable Mate screen controls to continue."
            requirements.notificationAccess && !access.notificationAccessReady ->
                ExecutionOutcome.WAITING_PERMISSIONS to "Enable Mate notification access to continue."
            requirements.foreground && !access.foregroundAvailable ->
                ExecutionOutcome.WAITING_FOREGROUND to "Wait for a safe foreground screen, or open Mate and choose Run now."
            requirements.network && !access.networkReady ->
                ExecutionOutcome.WAITING_NETWORK to "Waiting for a network connection allowed by Mate’s network policy."
            else -> null
        }
        return unavailable?.let { (state, detail) -> ToolResult(state, detail) }
    }
}
