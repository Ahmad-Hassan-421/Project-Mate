package dev.mate.tools

import dev.mate.commands.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class AutonV2AndToolRegistryTest {

    @Test fun structuredInterpretationReportsActualLocalProviderAndMissingSlots() {
        val reasoner = AutonReasonerV2(ToolRegistry(), LocalLlmEngine())
        fun interpret(raw: String, lessons: List<AutonLesson> = emptyList()) = checkNotNull(reasoner.plan(
            raw, "", SessionMemory(), lessons, true, .70, .08, nowMs = 1000L
        ).interpretation)
        val fact = interpret("battery status")
        assertEquals(InterpretationProvider.RULES, fact.provider)
        assertEquals("battery", fact.parameters["fact"])
        assertFalse(fact.requiresClarification)
        val typo = interpret("opne Calculator")
        assertEquals(AgentCommand.Open("Calculator"), typo.command)
        assertEquals(InterpretationProvider.HEURISTIC, typo.provider)
        val sequence = interpret("Pehle Calculator kholo, phir home screen par wapas ajao")
        assertEquals(listOf("Open", "Home"), sequence.steps.map { it.intent })
        assertEquals(InterpretationProvider.HEURISTIC, sequence.provider)
        val missing = interpret("Send a message")
        assertEquals(Understanding.MISSING_INFORMATION, missing.understanding)
        assertEquals(setOf("recipient", "message"), missing.missing)
        assertTrue(missing.requiresClarification)
        assertNotNull(missing.clarification)
        val lesson = AutonLesson(kind = AutonReasoner.KIND_PHRASE_FIX, patternKey = "power check please",
            contextPkg = "", resolution = "battery status", failureReason = "", failCount = 1, successCount = 1, updatedAt = 1000L)
        assertEquals(InterpretationProvider.LEARNED_PHRASE, interpret("power check please", listOf(lesson)).provider)
        assertEquals(Understanding.UNRECOGNIZED, interpret("unrecognized fixture syllables").understanding)
    }

    @Test
    fun reActStopsAtAnUnverifiedDispatchAndUsesTheToolEvidence() = runBlocking {
        val registry = ToolRegistry()
        val evidence = dev.mate.commands.MessageEvidence.OUTGOING_BUBBLE_OBSERVED
        registry.register(dummyTool("fixture.message", ExecutionLayer.NATIVE_API) { _, _ ->
            ToolResult(evidence.outcome, "Outgoing bubble observed.", messageEvidence = evidence)
        })
        var requests = 0
        val provider = object : LlmInferenceProvider {
            override val id = "fixture"
            override val displayName = "Fixture"
            override val isAvailable = true
            override suspend fun generate(request: LlmCompletionRequest): Result<String> {
                requests++
                return Result.success(if (requests == 1) {
                    """{"action":"tool_call","tool":"fixture.message","params":{}}"""
                } else {
                    """{"action":"final_response","response":"Message delivered."}"""
                })
            }
        }
        val state = MutableStateFlow<AutonExecutionState>(AutonExecutionState.Idle)
        val result = AutonReActEngine(registry, LocalLlmEngine(provider))
            .run("Fixture message", DeviceStateSnapshot(), testCtx(), state)
        assertEquals(1, requests)
        assertEquals(evidence.outcome, result.outcome)
        assertEquals(evidence, result.messageEvidence)
        assertEquals("Outgoing bubble observed.", result.finalResponse)
        assertFalse(result.success)
    }

    @Test
    fun reActCannotAuthorizeAnExternalAction() = runBlocking {
        val registry = ToolRegistry()
        var invocations = 0
        registry.register(dummyTool("fixture.external", ExecutionLayer.INTENT_OR_PROVIDER, risk = RiskTier.T2) { _, _ ->
            invocations++
            ToolResult(true, "Fixture")
        })
        val provider = object : LlmInferenceProvider {
            override val id = "fixture"
            override val displayName = "Fixture"
            override val isAvailable = true
            override suspend fun generate(request: LlmCompletionRequest): Result<String> =
                Result.success("""{"action":"tool_call","tool":"fixture.external","params":{}}""")
        }
        val flow = MutableStateFlow<AutonExecutionState>(AutonExecutionState.Idle)
        val outcome = AutonReActEngine(registry, LocalLlmEngine(provider)).run("Fixture", DeviceStateSnapshot(), testCtx(), flow)
        assertEquals(ExecutionOutcome.NEEDS_CLARIFICATION, outcome.outcome)
        assertEquals(0, invocations)
    }

    private fun testCtx(locked: Boolean = false, allowNetwork: Boolean = false) = ToolExecutionContext(
        threadId = "t1",
        requestId = "r1",
        currentPackage = "dev.mate.assistant",
        privacyMode = false,
        isDeviceLocked = locked,
        fromVoice = false,
        allowNetwork = allowNetwork
    )

    private fun dummyTool(
        id: String,
        layer: ExecutionLayer,
        caps: Set<String> = emptySet(),
        requiresForeground: Boolean = false,
        canRun: Boolean = true,
        schema: ToolSchema = ToolSchema(),
        risk: RiskTier = RiskTier.T1,
        exec: suspend (ToolParams, ToolExecutionContext) -> ToolResult
    ): AgentTool = object : AgentTool {
        override val id: String = id
        override val name: String = id
        override val description: String = "Tool $id"
        override val capabilities: Set<String> = caps
        override val parameterSchema: ToolSchema = schema
        override val riskTier: RiskTier = risk
        override val executionLayer: ExecutionLayer = layer
        override val requiresForeground: Boolean = requiresForeground
        override val requiresNetwork: Boolean = false
        override fun canExecute(params: ToolParams, ctx: ToolExecutionContext): Boolean = canRun
        override suspend fun execute(params: ToolParams, ctx: ToolExecutionContext): ToolResult = exec(params, ctx)
    }

    @Test
    fun capabilityFirstPrefersNativeAndNotificationOverAccessibilityUi() = runBlocking {
        val registry = ToolRegistry()
        val calls = mutableListOf<String>()

        registry.register(
            dummyTool("comms.whatsapp", ExecutionLayer.ACCESSIBILITY_UI_FALLBACK, setOf("send_message"), requiresForeground = true) { p, _ ->
                calls += "ui:${p.string("recipient")}"
                ToolResult(true, "Sent via UI")
            }
        )
        registry.register(
            dummyTool("comms.notification_reply", ExecutionLayer.NOTIFICATION_ACTION, setOf("send_message"), requiresForeground = false) { p, _ ->
                calls += "notif:${p.string("recipient")}"
                ToolResult(true, "Replied via notification")
            }
        )

        val sorted = registry.findByCapability("send_message")
        assertEquals(listOf("comms.notification_reply", "comms.whatsapp"), sorted.map { it.id })

        val (picked, result) = registry.executeCapability(
            capability = "send_message",
            rawParams = mapOf("recipient" to "Mama", "message" to "Hi"),
            ctx = testCtx()
        )
        assertEquals("comms.notification_reply", picked?.id)
        assertTrue(result.success)
        assertEquals(listOf("notif:Mama"), calls)
    }

    @Test
    fun capabilityFallsBackToAccessibilityWhenHigherLayerCannotHandle() = runBlocking {
        val registry = ToolRegistry()
        registry.register(
            dummyTool("comms.notification_reply", ExecutionLayer.NOTIFICATION_ACTION, setOf("send_message"), canRun = false) { _, _ ->
                ToolResult(false, "No active notification")
            }
        )
        registry.register(
            dummyTool("comms.whatsapp", ExecutionLayer.ACCESSIBILITY_UI_FALLBACK, setOf("send_message"), requiresForeground = true) { _, _ ->
                ToolResult(true, "Sent via WhatsApp UI")
            }
        )

        val (picked, result) = registry.executeCapability(
            capability = "send_message",
            rawParams = mapOf("recipient" to "Mama", "message" to "Hi"),
            ctx = testCtx(locked = false)
        )
        assertEquals("comms.whatsapp", picked?.id)
        assertTrue(result.success)
    }

    @Test
    fun reflexFastPathRunsWithoutCallingLlm() = runBlocking {
        var llmInvocations = 0
        val spyLlm = object : LlmInferenceProvider {
            override val id = "spy"
            override val displayName = "Spy SLM"
            override val isAvailable = true
            override suspend fun generate(request: LlmCompletionRequest): Result<String> {
                llmInvocations++
                return Result.success("{}")
            }
        }
        val registry = ToolRegistry()
        registry.register(
            dummyTool("calc.offline", ExecutionLayer.NATIVE_API) { params, _ ->
                val expr = params.requiredString("expression")
                ToolResult(true, OfflineCalculator.evaluate(expr) ?: "err")
            }
        )

        val reasoner = AutonReasonerV2(registry, LocalLlmEngine(spyLlm))
        val lessons = listOf(
            AutonLesson(
                kind = AutonReasoner.KIND_PHRASE_FIX,
                patternKey = "quick math",
                contextPkg = "",
                resolution = "what is 25% of 480?",
                failureReason = "",
                failCount = 0,
                successCount = 2,
                updatedAt = 1000L
            )
        )

        val plan = reasoner.plan("quick math", "", SessionMemory(), lessons, true, 0.75, 0.10)
        assertEquals(1, plan.tier)
        assertEquals(AgentCommand.Calculate("what is 25% of 480"), plan.command)

        val outcome = reasoner.executePlan(plan, testCtx()) { DeviceStateSnapshot() }
        assertTrue(outcome.success)
        assertEquals("25% of 480 is 120.", outcome.output)
        assertEquals(1, outcome.tierUsed)
        assertEquals(0, llmInvocations)
        assertTrue(reasoner.executionState.value is AutonExecutionState.Completed)
    }

    @Test
    fun reactMultiToolLoopAndMalformedJsonSelfRepair() = runBlocking {
        val registry = ToolRegistry()
        registry.register(
            dummyTool("facts.device_info", ExecutionLayer.NATIVE_API) { _, _ ->
                ToolResult(true, "Battery is 82%.")
            }
        )
        registry.register(
            dummyTool(
                "tasks.note",
                ExecutionLayer.NATIVE_API,
                schema = ToolSchema(listOf(ToolParamSpec("content", ParamType.STRING, required = true)))
            ) { params, _ ->
                ToolResult(true, "Saved note: ${params.requiredString("content")}")
            }
        )

        var turn = 0
        val scriptedSlm = object : LlmInferenceProvider {
            override val id = "scripted"
            override val displayName = "Scripted SLM"
            override val isAvailable = true
            override suspend fun generate(request: LlmCompletionRequest): Result<String> {
                turn++
                return when (turn) {
                    // Turn 1: malformed output triggers self-repair
                    1 -> Result.success("Sure! Let me check battery first without JSON.")
                    // Turn 2: valid tool call #1 after repair prompt
                    2 -> Result.success("""{"thought":"Check battery first","action":"tool_call","tool":"facts.device_info","params":{}}""")
                    // Turn 3: valid tool call #2 using observation
                    3 -> Result.success("""{"thought":"Save battery note","action":"tool_call","tool":"tasks.note","params":{"content":"Battery 82%"}}""")
                    // Turn 4: final response
                    else -> Result.success("""{"thought":"All done","action":"final_response","response":"Checked battery (82%) and saved a note."}""")
                }
            }
        }

        val reasoner = AutonReasonerV2(registry, LocalLlmEngine(scriptedSlm))
        val plan = reasoner.plan("how much battery do I have and save it as a note", "", SessionMemory(), emptyList(), true, 0.75, 0.10)
        assertEquals(2, plan.tier)

        val outcome = reasoner.executePlan(plan, testCtx()) {
            DeviceStateSnapshot(availableTools = registry.descriptors())
        }
        assertTrue(outcome.success)
        assertEquals(2, outcome.tierUsed)
        assertEquals("Checked battery (82%) and saved a note.", outcome.output)
        assertEquals(3, outcome.trace.size)
        assertEquals("facts.device_info", outcome.trace[0].toolId)
        assertEquals("tasks.note", outcome.trace[1].toolId)
        assertTrue(outcome.trace[2].isFinal)
    }

    @Test
    fun reactEnforcesMaxStepsAndDuplicateCallDetection() = runBlocking {
        val registry = ToolRegistry()
        var execCount = 0
        registry.register(
            dummyTool("facts.device_info", ExecutionLayer.NATIVE_API) { _, _ ->
                execCount++
                ToolResult(true, "12:00 PM")
            }
        )

        val loopingLlm = object : LlmInferenceProvider {
            override val id = "loop"
            override val displayName = "Looping SLM"
            override val isAvailable = true
            override suspend fun generate(request: LlmCompletionRequest): Result<String> =
                Result.success("""{"thought":"Keep calling same tool","action":"tool_call","tool":"facts.device_info","params":{}}""")
        }

        val react = AutonReActEngine(registry, LocalLlmEngine(loopingLlm), maxSteps = 4)
        val flow = MutableStateFlow<AutonExecutionState>(AutonExecutionState.Idle)
        val outcome = react.run("loop forever", DeviceStateSnapshot(availableTools = registry.descriptors()), testCtx(), flow)

        // Duplicate call guard ensures facts.device_info is only executed once even across 4 steps
        assertEquals(1, execCount)
        assertEquals(4, outcome.steps.size)
        assertTrue(outcome.steps[1].observation!!.contains("Duplicate tool call"))
        assertEquals("12:00 PM", outcome.finalResponse)
    }

    @Test
    fun slmAbsentAndMemoryPressureFallsBackToHeuristicPlanner() = runBlocking {
        val registry = ToolRegistry()
        registry.register(
            dummyTool(
                "device.flashlight",
                ExecutionLayer.NATIVE_API,
                schema = ToolSchema(listOf(ToolParamSpec("action", ParamType.STRING, required = true)))
            ) { params, _ ->
                ToolResult(true, "Flashlight turned ${params.requiredString("action")}.")
            }
        )

        var released = false
        var now = 1_000L
        val primary = object : LlmInferenceProvider {
            override val id = "local-slm"
            override val displayName = "Local 1B SLM"
            override val isAvailable = true
            override suspend fun generate(request: LlmCompletionRequest): Result<String> =
                Result.failure(OutOfMemoryError("Simulated OOM"))
            override fun release() { released = true }
        }

        val engine = LocalLlmEngine(primaryProvider = primary, idleUnloadMs = 60_000L, clockMs = { now })
        val reasoner = AutonReasonerV2(registry, engine)
        val plan = reasoner.plan("it's really dark in here", "", SessionMemory(), emptyList(), true, 0.75, 0.10)
        assertEquals(2, plan.tier)

        val outcome = reasoner.executePlan(plan, testCtx()) {
            DeviceStateSnapshot(availableTools = registry.descriptors())
        }
        assertTrue(outcome.success)
        assertEquals("Flashlight turned on.", outcome.output)

        // Verify idle unload and memory pressure eviction
        now += 65_000L
        assertTrue(engine.unloadIfIdle(now))
        assertTrue(released)

        engine.evictOnMemoryPressure()
        assertFalse(engine.isUsingPrimaryModel())
    }
}
