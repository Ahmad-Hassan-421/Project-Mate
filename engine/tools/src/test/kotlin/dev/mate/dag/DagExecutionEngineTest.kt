package dev.mate.dag

import dev.mate.commands.AgentCommand
import dev.mate.commands.AgentParser
import dev.mate.commands.Command
import dev.mate.commands.SessionMemory
import dev.mate.tools.*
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
            title = "41 nodes",
            nodes = (1..41).map { DagNodeSpec("n$it", DagNodeType.TOOL_CALL, "N$it", toolOrSubagentId = "facts.device_info") }
        )
        assertTrue(DagValidator.validate(tooLarge).isFailure)

        // 25-step workflow (> old 10-step limit!) passes validation cleanly
        val chain25 = (1..25).map { AgentCommand.Facts(Command.TIME) }
        val registry = testRegistry()
        val reasoner = AutonReasonerV2(registry, LocalLlmEngine())
        val graph25 = DagBuilder.fromCommands("g25", "25-step chain", chain25, reasoner, registry)
        assertEquals(25, graph25.nodes.size)
        assertTrue(DagValidator.validate(graph25).isSuccess)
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
}
