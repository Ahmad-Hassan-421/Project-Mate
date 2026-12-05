package dev.mate.proactive

import dev.mate.dag.*
import dev.mate.memory.CommitmentExtractor
import dev.mate.tools.*
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import java.time.ZoneId
import java.time.ZonedDateTime

class Phase1PassiveProactivityTest {

    @Test
    fun notificationCommitmentExtractionIgnoresOtpAndExtractsDeadline() {
        val zone = ZoneId.of("UTC")
        val nowMs = ZonedDateTime.of(2026, 12, 5, 10, 0, 0, 0, zone).toInstant().toEpochMilli()

        assertNull(CommitmentExtractor.extractFromNotification("BankAlert", "Your OTP verification code is 491822. Do not share.", nowMs, zone))
        assertNull(CommitmentExtractor.extractFromNotification("Alice", "ok", nowMs, zone))

        val draft = CommitmentExtractor.extractFromNotification(
            sender = "Mama",
            text = "Please call me at 5:00 pm about dinner",
            nowMs = nowMs,
            zone = zone
        )
        assertNotNull(draft)
        assertEquals("Mama", draft!!.counterpartyName)
        assertTrue(draft.dueAtMs > nowMs)
    }

    @Test
    fun passiveNudgeHonorsQuietHoursAndHourlyCap() {
        val zone = ZoneId.of("UTC")
        val manager = AttentionBudgetManager(maxNudgesPerHour = 1, quietStartHour = 22, quietEndHour = 7)

        val quietMs = ZonedDateTime.of(2026, 12, 5, 23, 30, 0, 0, zone).toInstant().toEpochMilli()
        assertEquals(
            BudgetDecision.BATCH_QUIET_HOURS,
            manager.evaluatePassiveNudge("notif:wa", "Tracked", "Call Mama", quietMs, false, zone)
        )
        assertEquals(1, manager.drainQueuedDigest().size)

        val dayMs = ZonedDateTime.of(2026, 12, 5, 11, 0, 0, 0, zone).toInstant().toEpochMilli()
        assertEquals(
            BudgetDecision.ALLOW,
            manager.evaluatePassiveNudge("notif:wa", "Tracked 1", "Detail 1", dayMs, false, zone)
        )
        assertEquals(
            BudgetDecision.SUPPRESS_HOURLY_CAP,
            manager.evaluatePassiveNudge("notif:wa", "Tracked 2", "Detail 2", dayMs + 5_000L, false, zone)
        )
    }

    @Test
    fun dagApprovalGatePausesT2NodeAndResumesToCompletion() = runBlocking {
        val registry = ToolRegistry()
        var executions = 0
        registry.register(object : AgentTool {
            override val id = "test.sensitive_send"
            override val name = "Sensitive Send"
            override val description = "Sends external message"
            override val capabilities = setOf("sensitive_send")
            override val parameterSchema = ToolSchema()
            override val riskTier = RiskTier.T2
            override val executionLayer = ExecutionLayer.INTENT_OR_PROVIDER
            override val requiresForeground = false
            override val requiresNetwork = false
            override suspend fun execute(params: ToolParams, ctx: ToolExecutionContext): ToolResult {
                executions++
                return ToolResult(true, "Dispatched cleanly (approved=${ctx.extras["dagApproved"]})")
            }
        })

        var approvedByPolicy = false
        val store = InMemoryDagStoreAdapter()
        val engine = DagExecutionEngine(
            store = store,
            toolRegistry = registry,
            approvalGate = { _, _, _ -> approvedByPolicy }
        )
        val ctx = ToolExecutionContext(
            threadId = "t1",
            requestId = "r1",
            currentPackage = "dev.mate.assistant",
            privacyMode = false,
            isDeviceLocked = false,
            fromVoice = false
        )
        val graph = DagGraphSpec(
            graphId = "g-approval-1",
            title = "Sensitive workflow",
            nodes = listOf(
                DagNodeSpec(
                    id = "n1",
                    type = DagNodeType.TOOL_CALL,
                    title = "Send external note",
                    toolOrSubagentId = "test.sensitive_send",
                    requiresForegroundUi = false
                )
            )
        )

        val paused = engine.submitAndRun(graph, ctx)
        assertEquals(DagGraphStatus.AWAITING_APPROVAL, paused.status)
        assertEquals("n1", paused.awaitingApprovalNodeId)
        assertEquals(0, executions)

        val resumed = engine.resumeGraph("g-approval-1", ctx, approvedNodeIds = setOf("n1"))
        assertEquals(DagGraphStatus.SUCCEEDED, resumed.status)
        assertEquals(1, executions)
        assertTrue(resumed.summary.contains("approved=true"))
    }
}
