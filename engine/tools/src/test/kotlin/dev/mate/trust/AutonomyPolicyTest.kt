package dev.mate.trust

import dev.mate.dag.*
import dev.mate.tools.*
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class AutonomyPolicyTest {

    @Test
    fun enforcesT0ThroughT3RiskTiersStrictly() {
        val broadRule = TrustRule(
            id = 1L,
            uuid = "r-broad",
            toolId = "comms.whatsapp",
            scopePattern = "*",
            maxRiskTier = RiskTier.T3, // Even if rule claims T3, T3 NEVER auto-approves
            enabled = true
        )

        val t0 = AutonomyPolicyEngine.evaluate("facts.device_info", RiskTier.T0, trustRules = emptyList())
        assertEquals(PolicyDecision.AUTO_ALLOW, t0.decision)
        assertTrue(t0.canAutoExecute)

        val t1 = AutonomyPolicyEngine.evaluate("device.flashlight", RiskTier.T1, trustRules = emptyList())
        assertEquals(PolicyDecision.AUTO_ALLOW, t1.decision)
        assertTrue(t1.canAutoExecute)

        val t2NoRule = AutonomyPolicyEngine.evaluate("comms.whatsapp", RiskTier.T2, "Mama G", trustRules = emptyList())
        assertEquals(PolicyDecision.REQUIRE_APPROVAL, t2NoRule.decision)
        assertFalse(t2NoRule.canAutoExecute)

        val t2WithRule = AutonomyPolicyEngine.evaluate("comms.whatsapp", RiskTier.T2, "Mama G", trustRules = listOf(broadRule))
        assertEquals(PolicyDecision.AUTO_ALLOW_TRUSTED, t2WithRule.decision)
        assertTrue(t2WithRule.canAutoExecute)

        val t3 = AutonomyPolicyEngine.evaluate("comms.whatsapp", RiskTier.T3, "Mama G", trustRules = listOf(broadRule))
        assertEquals(PolicyDecision.REQUIRE_EXPLICIT_T3, t3.decision)
        assertFalse(t3.canAutoExecute)
    }

    @Test
    fun scopedTrustRulesRespectRecipientExpiryAndDisabledState() {
        val now = 10_000L
        val mamaRule = TrustRule(
            id = 1L,
            uuid = "r1",
            toolId = "comms.whatsapp",
            scopePattern = "recipient:Mama G",
            maxRiskTier = RiskTier.T2,
            enabled = true,
            expiresAtMs = now + 60_000L
        )
        val expiredRule = mamaRule.copy(id = 2L, uuid = "r2", scopePattern = "recipient:Ali", expiresAtMs = now - 1L)
        val disabledRule = mamaRule.copy(id = 3L, uuid = "r3", scopePattern = "recipient:Sara", enabled = false)
        val rules = listOf(mamaRule, expiredRule, disabledRule)

        assertTrue(AutonomyPolicyEngine.evaluate("comms.whatsapp", RiskTier.T2, "recipient:Mama G", rules, now).canAutoExecute)
        assertFalse(AutonomyPolicyEngine.evaluate("comms.whatsapp", RiskTier.T2, "recipient:Bob", rules, now).canAutoExecute)
        assertFalse(AutonomyPolicyEngine.evaluate("comms.whatsapp", RiskTier.T2, "recipient:Ali", rules, now).canAutoExecute)
        assertFalse(AutonomyPolicyEngine.evaluate("comms.whatsapp", RiskTier.T2, "recipient:Sara", rules, now).canAutoExecute)
    }

    @Test
    fun approvalGatePausesResumesOnApproveAndAbortsOnReject() = runBlocking {
        val reg = ToolRegistry()
        var sentCount = 0
        reg.register(object : AgentTool {
            override val id = "comms.whatsapp"
            override val name = "WhatsApp"
            override val description = "Send message"
            override val parameterSchema = ToolSchema()
            override val riskTier = RiskTier.T2
            override val executionLayer = ExecutionLayer.ACCESSIBILITY_UI_FALLBACK
            override val requiresForeground = false
            override val requiresNetwork = false
            override suspend fun execute(params: ToolParams, ctx: ToolExecutionContext): ToolResult {
                sentCount++
                return ToolResult(true, "Message sent")
            }
        })

        val store = InMemoryDagStoreAdapter()
        val engine = DagExecutionEngine(store, reg)
        val ctx = ToolExecutionContext("t", "r", "dev.mate.assistant", false, false, false)

        val approveGraph = DagGraphSpec(
            graphId = "ap-ok",
            title = "Approve flow",
            nodes = listOf(
                DagNodeSpec("gate", DagNodeType.APPROVAL_GATE, "Approve WhatsApp"),
                DagNodeSpec("send", DagNodeType.TOOL_CALL, "Send", dependsOn = listOf("gate"), toolOrSubagentId = "comms.whatsapp")
            )
        )
        val paused = engine.submitAndRun(approveGraph, ctx)
        assertEquals(DagGraphStatus.AWAITING_APPROVAL, paused.status)
        assertEquals("gate", paused.awaitingApprovalNodeId)
        assertEquals(0, sentCount)

        val resumed = engine.resumeGraph("ap-ok", ctx, approvedNodeIds = setOf("gate"))
        assertEquals(DagGraphStatus.SUCCEEDED, resumed.status)
        assertEquals(1, sentCount)

        // Rejection path aborts downstream execution
        val rejectGraph = approveGraph.copy(graphId = "ap-no")
        val pausedReject = engine.submitAndRun(rejectGraph, ctx)
        assertEquals(DagGraphStatus.AWAITING_APPROVAL, pausedReject.status)
        val rejected = engine.resumeGraph("ap-no", ctx, rejectedNodeIds = setOf("gate"))
        assertEquals(DagGraphStatus.CANCELLED, rejected.status)
        assertEquals(1, sentCount)
    }
}
