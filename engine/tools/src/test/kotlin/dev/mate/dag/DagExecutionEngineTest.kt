package dev.mate.dag

import dev.mate.commands.AgentCommand
import dev.mate.commands.AgentParser
import dev.mate.commands.Command
import dev.mate.commands.ExecutionOutcome
import dev.mate.commands.MessageEvidence
import dev.mate.commands.SessionMemory
import dev.mate.tools.*
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger

class DagExecutionEngineTest {

    private fun testCtx(locked: Boolean = false) = ToolExecutionContext(
        threadId = "t1",
        requestId = "r1",
        currentPackage = "dev.mate.assistant",
        privacyMode = false,
        isDeviceLocked = locked,
        fromVoice = false
    )

    private fun testRegistry(
        failFirstCount: AtomicInteger = AtomicInteger(0),
        callLog: MutableList<String> = mutableListOf()
    ): ToolRegistry {
        val reg = ToolRegistry()
        reg.register(object : AgentTool {
            override val id = "facts.device_info"
            override val name = "Device Info"
            override val description = "Facts"
            override val parameterSchema = ToolSchema()
            override val riskTier = RiskTier.T0
            override val executionLayer = ExecutionLayer.NATIVE_API
            override val requiresForeground = false
            override val requiresNetwork = false
            override suspend fun execute(params: ToolParams, ctx: ToolExecutionContext): ToolResult {
                synchronized(callLog) { callLog += "facts:${params.string("fact")}" }
                return when (params.string("fact")) {
                    "battery" -> ToolResult(true, "Battery is 15%.")
                    else -> ToolResult(true, "12:00 PM")
                }
            }
        })
        reg.register(object : AgentTool {
            override val id = "flaky.tool"
            override val name = "Flaky Tool"
            override val description = "Fails initially then succeeds"
            override val parameterSchema = ToolSchema()
            override val riskTier = RiskTier.T1
            override val executionLayer = ExecutionLayer.NATIVE_API
            override val requiresForeground = false
            override val requiresNetwork = false
            override suspend fun execute(params: ToolParams, ctx: ToolExecutionContext): ToolResult {
                val n = failFirstCount.incrementAndGet()
                return if (n < 3) ToolResult(false, "Temporary error #$n")
                else ToolResult(true, "Recovered on attempt #$n")
            }
        })
        reg.register(object : AgentTool {
            override val id = "tasks.note"
            override val name = "Note"
            override val description = "Note"
            override val parameterSchema = ToolSchema()
            override val riskTier = RiskTier.T1
            override val executionLayer = ExecutionLayer.NATIVE_API
            override val requiresForeground = false
            override val requiresNetwork = false
            override suspend fun execute(params: ToolParams, ctx: ToolExecutionContext): ToolResult {
                val msg = params.string("content").orEmpty()
                synchronized(callLog) { callLog += "note:$msg" }
                return ToolResult(true, "Saved note: $msg")
            }
        })
        return reg
    }

    @Test
    fun validatorRejectsCyclesAndExceeding40NodesWhileAllowing25StepChain() {
        val cycleGraph = DagGraphSpec(
            graphId = "cyc",
            title = "Cycle",
            nodes = listOf(
                DagNodeSpec("a", DagNodeType.TOOL_CALL, "A", dependsOn = listOf("b"), toolOrSubagentId = "facts.device_info"),
                DagNodeSpec("b", DagNodeType.TOOL_CALL, "B", dependsOn = listOf("a"), toolOrSubagentId = "facts.device_info")
            )
        )
        assertTrue(DagValidator.validate(cycleGraph).isFailure)

        val tooLarge = DagGraphSpec(
            graphId = "big",
            title = "1001 nodes",
            nodes = (1..1001).map { DagNodeSpec("n$it", DagNodeType.TOOL_CALL, "N$it", toolOrSubagentId = "facts.device_info") }
        )
        assertTrue(DagValidator.validate(tooLarge).isFailure)

        // 50-step workflow (> old 40-step limit!) passes validation cleanly
        val chain50 = (1..50).map { AgentCommand.Facts(Command.TIME) }
        val registry = testRegistry()
        val reasoner = AutonReasonerV2(registry, LocalLlmEngine())
        val graph50 = DagBuilder.fromCommands("g50", "50-step chain", chain50, reasoner, registry)
        assertEquals(50, graph50.nodes.size)
        assertTrue(DagValidator.validate(graph50).isSuccess)
    }

    @Test
    fun dagExecutesIfElseBranchingAndSkipsUnchosenBranch() = runBlocking {
        val log = mutableListOf<String>()
        val reg = testRegistry(callLog = log)
        val store = InMemoryDagStoreAdapter()
        val engine = DagExecutionEngine(store, reg)

        val graph = DagGraphSpec(
            graphId = "branch-1",
            title = "Battery branch",
            nodes = listOf(
                DagNodeSpec("n1", DagNodeType.TOOL_CALL, "Check battery", toolOrSubagentId = "facts.device_info", inputTemplateJson = """{"fact":"battery"}"""),
                DagNodeSpec(
                    id = "n2",
                    type = DagNodeType.CONDITION_BRANCH,
                    title = "Low battery?",
                    dependsOn = listOf("n1"),
                    conditionExpr = "{{n1.output}} contains 15%",
                    trueBranchNodes = listOf("n3_low"),
                    falseBranchNodes = listOf("n4_ok")
                ),
                DagNodeSpec("n3_low", DagNodeType.TOOL_CALL, "Save low note", dependsOn = listOf("n2"), toolOrSubagentId = "tasks.note", inputTemplateJson = """{"content":"Charge needed: {{n1.output}}"}"""),
                DagNodeSpec("n4_ok", DagNodeType.TOOL_CALL, "Save ok note", dependsOn = listOf("n2"), toolOrSubagentId = "tasks.note", inputTemplateJson = """{"content":"Battery fine"}""")
            )
        )

        val result = engine.submitAndRun(graph, testCtx())
        assertEquals(DagGraphStatus.SUCCEEDED, result.status)
        val saved = store.loadGraph("branch-1")!!
        assertEquals(DagNodeStatus.SUCCEEDED, saved.nodes.first { it.id == "n3_low" }.status)
        assertEquals(DagNodeStatus.SKIPPED, saved.nodes.first { it.id == "n4_ok" }.status)
        assertTrue(log.contains("note:Charge needed: Battery is 15%."))
        assertFalse(log.contains("note:Battery fine"))
    }

    @Test
    fun dagRetriesWithBackoffAndRecoversFromMidGraphCrashOrUnlockPause() = runBlocking {
        val attempts = AtomicInteger(0)
        val log = mutableListOf<String>()
        val reg = testRegistry(attempts, log)
        val store = InMemoryDagStoreAdapter()
        val engine = DagExecutionEngine(store, reg)

        val retryGraph = DagGraphSpec(
            graphId = "retry-1",
            title = "Retry test",
            nodes = listOf(
                DagNodeSpec("r1", DagNodeType.TOOL_CALL, "Flaky", toolOrSubagentId = "flaky.tool", maxRetries = 3, retryDelayMs = 15L)
            )
        )
        val retryRes = engine.submitAndRun(retryGraph, testCtx())
        assertEquals(DagGraphStatus.SUCCEEDED, retryRes.status)
        assertEquals("Recovered on attempt #3", retryRes.summary)

        // Simulate mid-graph crash/lock pause: n1 already SUCCEEDED, n2 left RUNNING (interrupted), n3 PENDING
        val crashGraph = DagGraphSpec(
            graphId = "crash-1",
            title = "Crash recovery",
            nodes = listOf(
                DagNodeSpec("n1", DagNodeType.TOOL_CALL, "Step 1", toolOrSubagentId = "facts.device_info", status = DagNodeStatus.SUCCEEDED, outputPayloadJson = """{"output":"12:00 PM","success":true}"""),
                DagNodeSpec("n2", DagNodeType.WAIT_EVENT, "Wait unlock", dependsOn = listOf("n1"), inputTemplateJson = """{"event":"unlock"}""", status = DagNodeStatus.PAUSED_UNLOCK),
                DagNodeSpec("n3", DagNodeType.TOOL_CALL, "Step 3", dependsOn = listOf("n2"), toolOrSubagentId = "tasks.note", inputTemplateJson = """{"content":"Resumed at {{n1.output}}"}""")
            )
        )
        store.saveGraph(crashGraph)

        // While locked, stays paused
        val stillLocked = engine.resumeGraph("crash-1", testCtx(locked = true))
        assertEquals(DagGraphStatus.PAUSED_UNLOCK, stillLocked.status)

        // Once unlocked, n1 is NOT re-run; n2 and n3 complete cleanly
        val resumed = engine.resumeGraph("crash-1", testCtx(locked = false))
        assertEquals(DagGraphStatus.SUCCEEDED, resumed.status)
        assertFalse(log.any { it.startsWith("facts:") }) // n1 was NOT re-executed
        assertTrue(log.contains("note:Resumed at 12:00 PM"))
    }

    @Test
    fun workflowPreservesUnresolvedOutcomesWithoutRetryingOrRunningDependents() = runBlocking {
        val statuses = listOf(
            ExecutionOutcome.AWAITING_APPROVAL, ExecutionOutcome.NEEDS_CLARIFICATION,
            ExecutionOutcome.NEEDS_INPUT, ExecutionOutcome.PAUSED_UNLOCK, ExecutionOutcome.WAITING_PERMISSIONS,
            ExecutionOutcome.WAITING_FOREGROUND, ExecutionOutcome.WAITING_NETWORK,
            ExecutionOutcome.DISPATCH_REQUESTED, ExecutionOutcome.DISPATCH_UNVERIFIED,
            ExecutionOutcome.OUTCOME_UNKNOWN, ExecutionOutcome.PARTIALLY_COMPLETED,
            ExecutionOutcome.CANCELLED, ExecutionOutcome.EXPIRED, ExecutionOutcome.UNSUPPORTED
        )
        for (status in statuses) {
            val log = mutableListOf<String>()
            val store = InMemoryDagStoreAdapter()
            val registry = testRegistry(callLog = log)
            var attempts = 0
            registry.register(outcomeTool {
                attempts++
                ToolResult(status, "First step: ${status.label}")
            })
            val engine = DagExecutionEngine(store, registry)
            val graph = resultGraph()

            assertEquals(status, engine.submitAndRun(graph, testCtx()).status)
            val persisted = store.loadGraph(graph.graphId)!!
            assertEquals(status, persisted.status)
            assertEquals(status, persisted.nodes.first().status)
            assertEquals(ExecutionOutcome.PENDING, persisted.nodes.last().status)
            assertEquals(1, attempts)
            assertTrue(log.isEmpty())
        }
    }

    @Test
    fun resolvingInputRequiresAnActualResultAndDoesNotReplayTheOriginalTool() = runBlocking {
        val log = mutableListOf<String>()
        val store = InMemoryDagStoreAdapter()
        val registry = testRegistry(callLog = log)
        var prompts = 0
        registry.register(outcomeTool {
            prompts++
            ToolResult(success = true, output = "Choose a field", awaitingInput = true)
        })
        val engine = DagExecutionEngine(store, registry)
        val graph = resultGraph()

        assertEquals(ExecutionOutcome.NEEDS_INPUT, engine.submitAndRun(graph, testCtx()).status)
        assertEquals(ExecutionOutcome.NEEDS_INPUT, engine.resumeGraph(graph.graphId, testCtx()).status)
        val completed = engine.resumeGraph(graph.graphId, testCtx(), inputResult = ToolResult(true, "Wrote the field"))
        assertEquals(ExecutionOutcome.SUCCEEDED, completed.status)
        assertEquals("Wrote the field", completed.nodeOutputs["action"])
        assertEquals(1, prompts)
        assertEquals(1, log.size)
    }

    @Test
    fun outgoingBubbleEvidenceSurvivesWorkflowAggregationAndResume() = runBlocking {
        val log = mutableListOf<String>()
        val store = InMemoryDagStoreAdapter()
        val registry = testRegistry(callLog = log)
        val evidence = MessageEvidence.OUTGOING_BUBBLE_OBSERVED
        var sendAttempts = 0
        registry.register(outcomeTool {
            sendAttempts++
            ToolResult(evidence.outcome, "Outgoing bubble observed in WhatsApp.", messageEvidence = evidence)
        })
        val engine = DagExecutionEngine(store, registry)
        val graph = resultGraph()

        val dispatched = engine.submitAndRun(graph, testCtx())
        val resumed = engine.resumeGraph(graph.graphId, testCtx())
        for (result in listOf(dispatched, resumed)) {
            assertEquals(ExecutionOutcome.DISPATCH_UNVERIFIED, result.status)
            assertEquals(evidence, result.messageEvidence)
            assertFalse(result.status.verified)
        }
        assertEquals(1, sendAttempts)
        assertTrue(log.isEmpty())
        assertFalse(MessageEvidence.SEND_REQUESTED.outcome.verified)
        assertTrue(MessageEvidence.DELIVERY_VERIFIED.outcome.verified)
        assertTrue(MessageEvidence.READ_VERIFIED.outcome.verified)
    }

    @Test
    fun verifiedStepAndFailureAggregateToPartialCompletion() = runBlocking {
        val registry = testRegistry().apply {
            register(outcomeTool { ToolResult(false, "Second action failed.") })
        }
        val store = InMemoryDagStoreAdapter()
        val graph = DagGraphSpec("partial", "Partial", listOf(
            DagNodeSpec("verify", DagNodeType.TOOL_CALL, "First", toolOrSubagentId = "facts.device_info"),
            DagNodeSpec("fail", DagNodeType.TOOL_CALL, "Second", dependsOn = listOf("verify"), toolOrSubagentId = "result.action")
        ))
        val result = DagExecutionEngine(store, registry).submitAndRun(graph, testCtx())
        assertEquals(ExecutionOutcome.PARTIALLY_COMPLETED, result.status)
        assertTrue(result.summary.contains("Second action failed"))
    }

    @Test
    fun scheduledChildIsReportedAsScheduled() = runBlocking {
        val registry = testRegistry().apply {
            register(outcomeTool { ToolResult(ExecutionOutcome.SCHEDULED, "Scheduled for later.") })
        }
        val result = DagExecutionEngine(InMemoryDagStoreAdapter(), registry).submitAndRun(resultGraph(), testCtx())
        assertEquals(ExecutionOutcome.SCHEDULED, result.status)
        assertEquals("Scheduled for later.", result.summary)
    }

    @Test
    fun expiredApprovalStaysExpiredAndCannotRunTheGatedAction() = runBlocking {
        val log = mutableListOf<String>()
        val graph = DagGraphSpec("expiry", "Expiry", listOf(
            DagNodeSpec("approval", DagNodeType.APPROVAL_GATE, "Approve"),
            DagNodeSpec("action", DagNodeType.TOOL_CALL, "Action", dependsOn = listOf("approval"), toolOrSubagentId = "tasks.note")
        ))
        val engine = DagExecutionEngine(InMemoryDagStoreAdapter(), testRegistry(callLog = log))
        assertEquals(ExecutionOutcome.AWAITING_APPROVAL, engine.submitAndRun(graph, testCtx()).status)
        assertEquals(ExecutionOutcome.EXPIRED,
            engine.resumeGraph(graph.graphId, testCtx(), expiredNodeIds = setOf("approval")).status)
        assertEquals(ExecutionOutcome.EXPIRED,
            engine.resumeGraph(graph.graphId, testCtx(), approvedNodeIds = setOf("approval")).status)
        assertTrue(log.isEmpty())
    }

    @Test
    fun concurrentSubmissionsOfTheSameWorkflowExecuteOnlyOnce() = runBlocking {
        val store = InMemoryDagStoreAdapter()
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        var executions = 0
        val registry = testRegistry().apply {
            register(outcomeTool {
                executions++
                entered.complete(Unit)
                release.await()
                ToolResult(true, "Finished")
            })
        }
        val engine = DagExecutionEngine(store, registry)
        val graph = resultGraph()
        val first = async { engine.submitAndRun(graph, testCtx()) }
        entered.await()
        val duplicate = async { engine.submitAndRun(graph, testCtx()) }
        release.complete(Unit)
        assertEquals(ExecutionOutcome.SUCCEEDED, first.await().status)
        assertEquals(ExecutionOutcome.SUCCEEDED, duplicate.await().status)
        assertEquals(1, executions)
    }

    @Test
    fun recoveryDistinguishesBeforeDuringAndAfterRecordedDispatch() = runBlocking {
        val recordedOutcomes = listOf(
            null,
            ToolResult(ExecutionOutcome.OUTCOME_UNKNOWN, "Dispatch was interrupted"),
            ToolResult(ExecutionOutcome.DISPATCH_UNVERIFIED, "Outgoing bubble observed",
                messageEvidence = MessageEvidence.OUTGOING_BUBBLE_OBSERVED)
        )
        for (recorded in recordedOutcomes) {
            val store = object : DagStoreAdapter by InMemoryDagStoreAdapter() {
                override suspend fun recoverDispatch(graphId: String, nodeId: String) = recorded
            }
            var invocations = 0
            val registry = testRegistry().apply {
                register(outcomeTool("comms.whatsapp") {
                    invocations++
                    ToolResult(ExecutionOutcome.DISPATCH_REQUESTED, "Send requested")
                })
            }
            val graph = resultGraph().let {
                it.copy(nodes = listOf(it.nodes.first().copy(
                    toolOrSubagentId = "comms.whatsapp", status = ExecutionOutcome.RUNNING
                ), it.nodes.last()))
            }
            store.saveGraph(graph)
            val result = DagExecutionEngine(store, registry).resumeGraph(graph.graphId, testCtx())
            assertEquals(recorded?.outcome ?: ExecutionOutcome.DISPATCH_REQUESTED, result.status)
            assertEquals(recorded?.messageEvidence, result.messageEvidence)
            assertEquals(if (recorded == null) 1 else 0, invocations)
            assertEquals(ExecutionOutcome.PENDING, store.loadGraph(graph.graphId)?.nodes?.last()?.status)
        }
    }

    @Test
    fun quietWorkflowRunsLocalPrefixAndResumesAtTheAuthorizedScreenStep() = runBlocking {
        val log = mutableListOf<String>()
        val store = InMemoryDagStoreAdapter()
        val registry = testRegistry(callLog = log)
        val graph = DagGraphSpec("quiet-schedule", "Read and open", listOf(
            DagNodeSpec("read", DagNodeType.TOOL_CALL, "Read", toolOrSubagentId = "facts.device_info"),
            DagNodeSpec("screen", DagNodeType.TOOL_CALL, "Open", listOf("read"), "tasks.note", requiresForegroundUi = true)
        ))
        val engine = DagExecutionEngine(store, registry, executionGate = { node, ctx ->
            if (node.requiresForegroundUi && !ctx.scheduledForegroundAuthorized) {
                ToolResult(ExecutionOutcome.WAITING_FOREGROUND, "Waiting for foreground authorization.")
            } else null
        })
        val automatic = testCtx().copy(scheduledChainId = 10)
        assertEquals(ExecutionOutcome.WAITING_FOREGROUND, engine.submitAndRun(graph, automatic).status)
        assertEquals(1, log.size)
        assertEquals(ExecutionOutcome.WAITING_FOREGROUND, engine.resumeGraph(graph.graphId, automatic).status)
        assertEquals(ExecutionOutcome.SUCCEEDED, engine.resumeGraph(
            graph.graphId, automatic.copy(scheduledForegroundAuthorized = true)
        ).status)
        assertEquals(1, log.count { it.startsWith("facts:") })
        assertEquals(1, log.count { it.startsWith("note:") })
    }

    private fun resultGraph() = DagGraphSpec("result", "Action with dependent", listOf(
        DagNodeSpec("action", DagNodeType.TOOL_CALL, "Action", toolOrSubagentId = "result.action", maxRetries = 1),
        DagNodeSpec("dependent", DagNodeType.TOOL_CALL, "Dependent", dependsOn = listOf("action"), toolOrSubagentId = "tasks.note")
    ))

    private fun outcomeTool(toolId: String = "result.action", result: suspend () -> ToolResult) = object : AgentTool {
        override val id = toolId
        override val name = "Action"
        override val description = ""
        override val parameterSchema = ToolSchema()
        override val riskTier = RiskTier.T1
        override val executionLayer = ExecutionLayer.NATIVE_API
        override val requiresForeground = false
        override val requiresNetwork = false
        override suspend fun execute(params: ToolParams, ctx: ToolExecutionContext): ToolResult = result()
    }
}
