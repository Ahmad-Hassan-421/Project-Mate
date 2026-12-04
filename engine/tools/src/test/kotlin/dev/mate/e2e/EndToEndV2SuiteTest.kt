package dev.mate.e2e

import dev.mate.commands.*
import dev.mate.dag.*
import dev.mate.memory.*
import dev.mate.network.*
import dev.mate.proactive.*
import dev.mate.sync.V3ExpansionBindings
import dev.mate.tools.*
import dev.mate.trust.*
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import java.time.ZoneId
import java.time.ZonedDateTime

/**
 * End-to-End integration verification suite for Mate Agent v2.0 (Dot-class Mobile).
 */
class EndToEndV2SuiteTest {

    @Test
    fun e2e1_naturalPromptToReactToCapabilityFirstDagAndMemoryExtraction() = runBlocking {
        val registry = ToolRegistry()
        val memory = WorkingContextStore()
        val vectorIndex = LocalVectorIndex()
        val storedMemories = mutableListOf<MemoryRecord>()

        registry.register(object : AgentTool {
            override val id = "facts.device_info"
            override val name = "Device Info"
            override val description = "Read battery"
            override val capabilities = setOf("device_info", "read_battery")
            override val parameterSchema = ToolSchema()
            override val riskTier = RiskTier.T0
            override val executionLayer = ExecutionLayer.NATIVE_API
            override val requiresForeground = false
            override val requiresNetwork = false
            override suspend fun execute(params: ToolParams, ctx: ToolExecutionContext) = ToolResult(true, "Battery is 78%.")
        })
        registry.register(object : AgentTool {
            override val id = "tasks.note"
            override val name = "Save Note"
            override val description = "Save note"
            override val capabilities = setOf("note")
            override val parameterSchema = ToolSchema()
            override val riskTier = RiskTier.T1
            override val executionLayer = ExecutionLayer.NATIVE_API
            override val requiresForeground = false
            override val requiresNetwork = false
            override suspend fun execute(params: ToolParams, ctx: ToolExecutionContext): ToolResult {
                val content = params.requiredString("content")
                storedMemories += MemoryRecord(
                    id = 1L, uuid = "m1", type = "NOTE", content = content,
                    embedding = vectorIndex.embedToBytes(content), importanceScore = 0.85f,
                    createdAt = 1000L, updatedAt = 1000L, lastAccessedAt = 1000L, accessCount = 0,
                    originDeviceId = "android-test", privacyRedacted = false
                )
                return ToolResult(true, "Saved note: $content")
            }
        })

        // 1. Natural prompt triggers Auton 2.0 ReAct -> Tool -> Memory
        val llm = LocalLlmEngine()
        val reasoner = AutonReasonerV2(registry, llm)
        val plan = reasoner.plan("check battery status please", "", memory.session, emptyList(), true, 0.75, 0.10)
        val ctx = ToolExecutionContext("t1", "r1", "dev.mate.assistant", false, false, false)
        val outcome = reasoner.executePlan(plan, ctx) { DeviceStateSnapshot(availableTools = registry.descriptors()) }
        assertTrue(outcome.success)
        assertTrue(outcome.output.contains("78%"))
        memory.recordObservation("facts.device_info", outcome.output)

        // 2. DAG executes and stores semantic memory
        val dagStore = InMemoryDagStoreAdapter()
        val dag = DagExecutionEngine(dagStore, registry)
        val graph = DagGraphSpec(
            "e2e-dag", "Record battery",
            listOf(DagNodeSpec("n1", DagNodeType.TOOL_CALL, "Note", toolOrSubagentId = "tasks.note", inputTemplateJson = """{"content":"Battery was 78% before flight"}"""))
        )
        assertEquals(DagGraphStatus.SUCCEEDED, dag.submitAndRun(graph, ctx).status)

        val recalled = vectorIndex.rank("what was my battery before flight", storedMemories, nowMs = 2000L)
        assertEquals(1, recalled.size)
        assertTrue(recalled.first().record.content.contains("78%"))
    }

    @Test
    fun e2e2_t2ActionApprovalPauseResumeAndAudit() = runBlocking {
        val reg = ToolRegistry()
        var dispatched = 0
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
                dispatched++
                return ToolResult(true, "Message sent to Mama")
            }
        })

        val eval = AutonomyPolicyEngine.evaluate("comms.whatsapp", RiskTier.T2, "recipient:Mama", emptyList())
        assertEquals(PolicyDecision.REQUIRE_APPROVAL, eval.decision)

        val dagStore = InMemoryDagStoreAdapter()
        val dag = DagExecutionEngine(dagStore, reg)
        val ctx = ToolExecutionContext("t1", "r2", "dev.mate.assistant", false, false, false)
        val graph = DagGraphSpec(
            "e2e-ap", "Msg Mama",
            listOf(
                DagNodeSpec("ap1", DagNodeType.APPROVAL_GATE, "Approve WhatsApp to Mama"),
                DagNodeSpec("send1", DagNodeType.TOOL_CALL, "Send", dependsOn = listOf("ap1"), toolOrSubagentId = "comms.whatsapp")
            )
        )
        val paused = dag.submitAndRun(graph, ctx)
        assertEquals(DagGraphStatus.AWAITING_APPROVAL, paused.status)
        assertEquals(0, dispatched)

        val resumed = dag.resumeGraph("e2e-ap", ctx, approvedNodeIds = setOf("ap1"))
        assertEquals(DagGraphStatus.SUCCEEDED, resumed.status)
        assertEquals(1, dispatched)
    }

    @Test
    fun e2e3_proactiveNotificationTriggerMissionBudgetAndBriefing() {
        val zone = ZoneId.of("UTC")
        val dayMs = ZonedDateTime.of(2026, 12, 5, 11, 0, 0, 0, zone).toInstant().toEpochMilli()
        val mission = MissionSpec(
            id = 10L,
            title = "VIP WhatsApp",
            goalPrompt = "Notify on Mama message",
            triggerType = TriggerType.NOTIFICATION_POSTED,
            conditionRule = "sender contains Mama",
            cooldownMinutes = 60
        )
        val event = ContextTriggerEvent(
            type = TriggerType.NOTIFICATION_POSTED,
            payload = mapOf("sender" to "Mama G", "package" to "com.whatsapp"),
            timestampMs = dayMs
        )
        assertTrue(MissionConditionEvaluator.matches(mission, event))

        val budget = AttentionBudgetManager(maxNudgesPerHour = 2)
        assertEquals(BudgetDecision.ALLOW, budget.evaluateAndConsume(mission, event, dayMs, zone))

        val briefing = budget.buildBriefing(
            kind = "MORNING_BRIEF",
            interceptedCount = 1,
            interceptedPreview = listOf("Spammer (Phone)"),
            openCommitments = listOf("Send report"),
            queuedItems = emptyList()
        )
        assertTrue(briefing.body.contains("Quiet Guard intercepted 1"))
        assertTrue(briefing.body.contains("Send report"))
    }

    @Test
    fun e2e4_privacyModeBlocksNetworkAndStillRunsLocalReflex() = runBlocking {
        val gate = NetworkPolicyGate({ NetworkPolicyConfig(NetworkMode.ALLOWLISTED_CONNECTORS, privacyMode = true, allowlistedHosts = setOf("api.example.com")) })
        val http = SafeHttpClient(gate)
        try {
            http.execute(HttpRequestSpec("https://api.example.com/test", toolId = "net.web_fetch"))
            fail("Expected NetworkBlockedByPrivacyException")
        } catch (_: NetworkBlockedByPrivacyException) {}

        val reg = ToolRegistry()
        reg.register(object : AgentTool {
            override val id = "calc.offline"
            override val name = "Calc"
            override val description = "Offline math"
            override val parameterSchema = ToolSchema()
            override val riskTier = RiskTier.T0
            override val executionLayer = ExecutionLayer.NATIVE_API
            override val requiresForeground = false
            override val requiresNetwork = false
            override suspend fun execute(params: ToolParams, ctx: ToolExecutionContext) =
                ToolResult(true, OfflineCalculator.evaluate(params.requiredString("expression")) ?: "err")
        })
        val reasoner = AutonReasonerV2(reg, LocalLlmEngine())
        val plan = reasoner.plan("what is 15% of 200?", "", SessionMemory(), emptyList(), true, 0.75, 0.10)
        val res = reasoner.executePlan(plan, ToolExecutionContext("t", "r", "", privacyMode = true, isDeviceLocked = false, fromVoice = false)) {
            DeviceStateSnapshot(privacyMode = true)
        }
        assertTrue(res.success)
        assertEquals("15% of 200 is 30.", res.output)

        // Verify v3.0 seams default to safe no-op bindings
        val v3 = V3ExpansionBindings()
        assertFalse(v3.syncTransport.isConnected)
        assertFalse(v3.computeDelegate.isRemoteComputeAvailable)
        assertFalse(v3.toolProxy.invokeRemoteTool("laptop", "shell", ToolParams(), ToolExecutionContext("t", "r", "", false, false, false)).success)
    }
}
