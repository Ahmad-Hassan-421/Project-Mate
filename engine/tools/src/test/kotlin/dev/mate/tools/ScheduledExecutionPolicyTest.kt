package dev.mate.tools

import dev.mate.commands.ExecutionOutcome
import dev.mate.dag.DagNodeSpec
import dev.mate.dag.DagNodeType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ScheduledExecutionPolicyTest {
    private val ready = ScheduledAccess(
        foregroundAuthorized = true, unlocked = true, foregroundAvailable = true,
        screenControlsReady = true, notificationAccessReady = true, networkReady = true
    )
    private val screen = ScheduledRequirements(foreground = true, screenControls = true)

    @Test
    fun quietModeAllowsLocalActionsAndHoldsScreenActions() {
        val quiet = ready.copy(foregroundAuthorized = false, unlocked = false, screenControlsReady = false)
        assertNull(ScheduledExecutionPolicy.blocked(ScheduledRequirements(), quiet, nowMs = 100, expiresAtMs = 0))
        assertEquals(ExecutionOutcome.WAITING_FOREGROUND, ScheduledExecutionPolicy.blocked(screen, quiet, 100, 0)?.outcome)
        assertNull(ScheduledExecutionPolicy.blocked(screen, ready, 100, 0))
    }

    @Test
    fun foregroundActionsWaitForUnlockThenForPermissionsThenForASafeScreen() {
        val denied = ready.copy(unlocked = false, screenControlsReady = false, foregroundAvailable = false)
        assertEquals(ExecutionOutcome.PAUSED_UNLOCK, ScheduledExecutionPolicy.blocked(screen, denied, 100, 0)?.outcome)
        assertEquals(ExecutionOutcome.WAITING_PERMISSIONS,
            ScheduledExecutionPolicy.blocked(screen, denied.copy(unlocked = true), 100, 0)?.outcome)
        assertEquals(ExecutionOutcome.WAITING_FOREGROUND,
            ScheduledExecutionPolicy.blocked(screen, denied.copy(unlocked = true, screenControlsReady = true), 100, 0)?.outcome)
    }

    @Test
    fun networkAndNotificationAccessHaveIndependentGatesAndExpiryWins() {
        val blocked = ready.copy(networkReady = false, notificationAccessReady = false)
        val network = ScheduledRequirements(network = true)
        val notification = ScheduledRequirements(notificationAccess = true, mayRequireApproval = true)
        assertEquals(ExecutionOutcome.WAITING_NETWORK, ScheduledExecutionPolicy.blocked(network, blocked, 100, 101)?.outcome)
        assertEquals(ExecutionOutcome.WAITING_PERMISSIONS, ScheduledExecutionPolicy.blocked(notification, blocked, 100, 101)?.outcome)
        assertEquals(ExecutionOutcome.EXPIRED, ScheduledExecutionPolicy.blocked(network, blocked, 101, 101)?.outcome)
        assertEquals(ExecutionOutcome.EXPIRED, ScheduledExecutionPolicy.blocked(screen, ready, 102, 101)?.outcome)
    }

    @Test
    fun actionRequirementsUseRegisteredToolCapabilities() {
        val registry = ToolRegistry().apply {
            register(testTool("comms.notification_reply", ExecutionLayer.NOTIFICATION_ACTION, RiskTier.T2))
            register(testTool("connector.fixture", ExecutionLayer.INTENT_OR_PROVIDER, RiskTier.T0, network = true))
            register(testTool("ui.fixture", ExecutionLayer.ACCESSIBILITY_UI_FALLBACK, RiskTier.T1))
        }
        fun requirements(target: String) = ScheduledRequirements.forNode(
            DagNodeSpec("step", DagNodeType.TOOL_CALL, target, toolOrSubagentId = target), registry
        )
        val notification = requirements("comms.notification_reply")
        assertTrue(notification.notificationAccess && notification.mayRequireApproval && !notification.foreground)
        val network = requirements("connector.fixture")
        assertTrue(network.network && !network.foreground)
        val screen = requirements("ui.fixture")
        assertTrue(screen.foreground && screen.screenControls)
        assertTrue(requirements("cap:open_app").foreground)
        assertTrue(requirements("device.clock").foreground)
    }

    private fun testTool(toolId: String, layer: ExecutionLayer, risk: RiskTier, network: Boolean = false) = object : AgentTool {
        override val id = toolId
        override val name = toolId
        override val description = ""
        override val parameterSchema = ToolSchema()
        override val riskTier = risk
        override val executionLayer = layer
        override val requiresForeground = false
        override val requiresNetwork = network
        override suspend fun execute(params: ToolParams, ctx: ToolExecutionContext) = ToolResult(true, "Test")
    }
}
