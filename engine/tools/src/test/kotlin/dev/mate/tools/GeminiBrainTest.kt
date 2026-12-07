package dev.mate.tools

import dev.mate.commands.*
import dev.mate.network.*
import java.net.InetAddress
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class GeminiBrainTest {
    private val available = setOf("facts.device_info", "device.flashlight", "app.launch", "ui.navigate", "comms.whatsapp")
    private val unknown = CommandInterpretation(null, emptyMap(), AgentCommand.Unknown("fixture"),
        InterpretationProvider.RULES, Understanding.UNRECOGNIZED)

    @Test fun localUnderstandingAndConsentAvoidCloudRequests() = runBlocking {
        var requests = 0
        var enabled = false
        val router = router({ _ -> requests++; envelope(proposal(listOf(node()))) }, enabled = { enabled })
        assertEquals(GeminiRoute.Local, router.route("Illuminate the dark", unknown))
        enabled = true
        assertEquals(GeminiRoute.Local, router.route("Battery status", unknown.copy(understanding = Understanding.UNDERSTOOD)))
        assertEquals(GeminiRoute.Local, router.route("Message her", unknown.copy(understanding = Understanding.MISSING_INFORMATION)))
        assertEquals(GeminiRoute.Local, router.route("Use my account password to open the app", unknown))
        assertEquals(0, requests)
    }

    @Test fun nativeRequestUsesStructuredSchemaAndKeepsLiteralsLocal() = runBlocking {
        val calls = mutableListOf<HttpRequestSpec>()
        val authKey = "fixture-key"
        var observedUsage: GeminiUsage? = null
        val response = proposal(listOf(node(tool = "comms.whatsapp", arguments = mapOf("recipient_ref" to "ref_1", "text_ref" to "ref_2"))))
        val client = GeminiRestClient({ request -> calls += request; envelope(response) }, { authKey }, { true })
        val router = CommandUnderstandingRouter(client, { true }, { false }, { available }, { true }) { model, usage, failure ->
            assertEquals(GeminiModel.HYDROGEN, model)
            assertNull(failure)
            observedUsage = usage
        }
        val outcome = router.route("Could you message Arden Gray saying \"helo  twice!\" via whatsapp?", unknown) as GeminiRoute.Review
        val request = calls.single()
        assertEquals("https://generativelanguage.googleapis.com/v1beta/models/gemini-4-hydrogen:generateContent", request.url)
        assertEquals(GeminiRestClient.HOST, request.requiredHttpsHost)
        assertEquals("POST", request.method)
        assertEquals(authKey, request.headers["x-goog-api-key"])
        assertFalse(request.headers.keys.any { it.equals("authorization", true) })
        val body = checkNotNull(request.body)
        assertTrue(body.contains("responseJsonSchema"))
        assertTrue(body.contains("application/json"))
        assertTrue(body.contains("\"thinkingLevel\":\"LOW\""))
        assertTrue(body.contains("ref_1 saying ref_2"))
        assertFalse(body.contains("Arden"))
        assertFalse(body.contains("helo"))
        assertEquals(GeminiUsage(25, 12, null), observedUsage)
        assertEquals(AgentCommand.Communicate(CommunicationKind.Message, "Arden Gray", "helo  twice!", CommunicationPolicy.whatsappPackage), outcome.command)
    }

    @Test fun fallbackUsesOnlyConfiguredModelAndRejectsAuthenticationRetries() = runBlocking {
        val calls = mutableListOf<HttpRequestSpec>()
        val router = router({ request ->
            calls += request
            if (calls.size == 1) HttpResponseSpec(404, "{}") else envelope(proposal(listOf(node())))
        }, fallback = { true })
        assertEquals(GeminiModel.FLASH_LITE, (router.route("Illuminate the dark", unknown) as GeminiRoute.Review).model)
        assertEquals(2, calls.size)
        assertTrue(calls.last().url.endsWith("/gemini-3.5-flash-lite:generateContent"))
        assertTrue(calls.last().body.orEmpty().contains("\"thinkingLevel\":\"MINIMAL\""))

        var authAttempts = 0
        val invalidKey = router({ _ ->
            authAttempts++
            HttpResponseSpec(400, """{"error":{"details":[{"reason":"API_KEY_INVALID"}]}}""")
        }, fallback = { true })
        assertEquals(GeminiRoute.Unavailable(GeminiFailure.AUTHENTICATION), invalidKey.route("Illuminate the dark", unknown))
        assertEquals(1, authAttempts)
    }

    @Test fun stalePolicyAndInvalidPlansCannotProduceAnOffer() = runBlocking {
        var consent = true
        val client = GeminiRestClient({
            consent = false
            envelope(proposal(listOf(node())))
        }, { "fixture" }, { consent })
        val routed = CommandUnderstandingRouter(client, { consent }, { true }, { available }, { true })
        assertEquals(GeminiRoute.Unavailable(GeminiFailure.DISABLED), routed.route("Illuminate the dark", unknown))

        val input = checkNotNull(GeminiCommandInput.minimize("Could you open Toolhouse and then run home after five minutes"))
        fun validate(nodes: List<Map<String, Any?>>) = GeminiCommandProposal.validate(proposal(nodes), input, available, { it != "Toolhouse" })
        assertNull(validate(listOf(node(tool = "app.launch", arguments = mapOf("name_ref" to "ref_1")))))
        assertNull(validate(listOf(node(tool = "unknown.machine"))))
        assertNull(validate(listOf(node(arguments = mapOf("action" to true)))))
        assertNull(validate(listOf(node(arguments = mapOf("action" to "on", "permission" to "grant")))))
        assertNull(validate(listOf(node(timeRef = "ref_1"))))
        assertNull(validate(listOf(node(id = "a", deps = listOf("b")), node(id = "b", deps = listOf("a")))))
        assertNull(validate(listOf(node(id = "a"), node(id = "a"))))
        assertNull(validate(List(9) { node(id = "step$it") }))
        assertNull(GeminiCommandProposal.validate(proposal(listOf(node())).replace("\"schema_version\":1", "\"schema_version\":1,\"schema_version\":1"), input, available, { true }))
        assertNull(GeminiCommandProposal.validate("extra text ${proposal(listOf(node()))}", input, available, { true }))
    }

    @Test fun scheduledDependenciesAreOrderedAndIdsStayLocal() = runBlocking {
        val raw = "Could you open Toolhouse and then go home after five minutes"
        val response = proposal(listOf(
            node(id = "untrustedSecond", tool = "ui.navigate", arguments = mapOf("action" to "home"), deps = listOf("untrustedFirst"), timeRef = "ref_2"),
            node(id = "untrustedFirst", tool = "app.launch", arguments = mapOf("name_ref" to "ref_1"), timeRef = "ref_2")
        ))
        val route = router({ spec ->
            assertTrue(spec.body.orEmpty().contains("\"thinkingLevel\":\"MEDIUM\""))
            assertFalse(spec.body.orEmpty().contains("Toolhouse"))
            assertFalse(spec.body.orEmpty().contains("five minutes"))
            envelope(response)
        }).route(raw, unknown) as GeminiRoute.Review
        val chain = route.command as AgentCommand.ScheduledChain
        assertEquals("after five minutes", chain.timeSpec)
        assertEquals(listOf(AgentCommand.Open("Toolhouse"), AgentCommand.Home), AgentParser.parseChainSteps(chain.stepsRaw))
        assertFalse(chain.rawInput.contains("untrusted"))
    }

    @Test fun exactOriginAndRevocationAreCheckedByTransportPolicy() = runBlocking {
        var allowed = true
        var count = 0
        val gate = NetworkPolicyGate({ NetworkPolicyConfig(NetworkMode.ALLOWLISTED_CONNECTORS, allowlistedHosts = setOf(GeminiRestClient.HOST)) },
            dnsResolver = { listOf(InetAddress.getByAddress(byteArrayOf(8, 8, 8, 8))) })
        val http = SafeHttpClient(gate, HttpTransport { _, _ ->
            count++
            allowed = false
            envelope(proposal(listOf(node())))
        })
        val client = GeminiRestClient(http::execute, { "fixture-key" }, { allowed })
        val result = CommandUnderstandingRouter(client, { allowed }, { true }, { available }, { true })
            .route("Illuminate the dark", unknown)
        assertEquals(GeminiRoute.Unavailable(GeminiFailure.DISABLED), result)
        assertEquals(1, count)
    }

    @Test fun clarificationAndPhraseLearningStayLocal() = runBlocking {
        val missing = proposal(emptyList()).replace("\"understood\"", "\"needs_clarification\"")
            .replace("\"missing_parameters\":[]", "\"missing_parameters\":[\"name_ref\"]")
            .replace("\"clarification_question\":\"\"", "\"clarification_question\":\"raw provider text\"")
        assertEquals(GeminiRoute.Clarify("Which app should Mate open?"),
            router({ envelope(missing) }).route("Could you launch the app", unknown))

        val phrase = "Illuminate the dark"
        val review = router({ envelope(proposal(listOf(node()), "illuminate the dark")) }).route(phrase, unknown) as GeminiRoute.Review
        val (pattern, resolution) = checkNotNull(review.learning)
        assertEquals("illuminate the dark" to "turn on flashlight", pattern to resolution)
        val lesson = AutonLesson(kind = AutonReasoner.KIND_GEMINI_PHRASE, patternKey = pattern,
            contextPkg = "", resolution = resolution, failureReason = "", failCount = 0, successCount = 1, updatedAt = 0)
        val planned = AutonReasoner.plan(phrase, "", SessionMemory(), listOf(lesson), false, .75, .08)
        assertEquals(review.command, planned.command)
        assertEquals(InterpretationProvider.LEARNED_PHRASE, planned.thought.provider)

        val conditional = router({ envelope(proposal(listOf(node()))) }).route("If it is dark then illuminate the screen", unknown)
        assertEquals(GeminiRoute.Unavailable(GeminiFailure.INVALID_RESPONSE), conditional)
    }

    @Test fun connectionCheckRequiresARealStructuredFixtureFromTheSelectedModel() = runBlocking {
        val requests = mutableListOf<HttpRequestSpec>()
        var candidate = """{"connected":"true"}"""
        var evidence: GeminiRequestEvidence? = null
        val client = GeminiRestClient({ request -> requests += request; envelope(candidate) }, { "fixture-key" },
            { true }, observe = { evidence = it })
        assertEquals(GeminiConnectionCheck.Failed(GeminiFailure.INVALID_RESPONSE), client.testConnection(GeminiModel.FLASH_LITE))
        candidate = """{"connected":true,"extra":false}"""
        assertEquals(GeminiConnectionCheck.Failed(GeminiFailure.INVALID_RESPONSE), client.testConnection(GeminiModel.FLASH_LITE))
        candidate = """{"connected":true}"""
        assertEquals(GeminiConnectionCheck.Verified(GeminiModel.FLASH_LITE, null), client.testConnection(GeminiModel.FLASH_LITE))
        assertEquals(3, requests.size)
        assertTrue(requests.all { it.url.endsWith("/gemini-3.5-flash-lite:generateContent") })
        assertTrue(requests.all { it.body.orEmpty().contains("Synthetic Mate connection test.") })
        assertEquals(GeminiUsage(25, 12, null), evidence?.usage)
    }

    @Test fun budgetPersistsBeforeRequestsAndRollsOverByDeviceDay() {
        var today = "2026-12-06"
        var disk = ""
        var durableWrites = 0
        var storageReady = true
        fun load() = GeminiUsageLedger(GeminiUsageSummary.decode(disk), { today }) { next, durable ->
            if (durable) durableWrites++
            if (storageReady) disk = next.encode()
            storageReady
        }
        var ledger = load()
        assertTrue(ledger.reserve(2))
        ledger.localCommand()
        ledger = load()
        assertEquals(1L, ledger.summary.value.localCommands)
        assertEquals(1, ledger.attemptsToday())
        assertTrue(ledger.reserve(2))
        assertFalse(ledger.reserve(2))
        assertEquals(2, durableWrites)
        today = "2026-12-07"
        assertEquals(0, ledger.attemptsToday())
        storageReady = false
        assertFalse(ledger.reserve(2))
        assertEquals(0, ledger.attemptsToday())
        storageReady = true
        assertTrue(ledger.reserve(2))
        assertEquals(1, ledger.attemptsToday())
    }

    @Test fun usageReportsVerifiedProviderMetadataAndLocalOutcomesSeparately() {
        val ledger = GeminiUsageLedger(GeminiUsageSummary(), { "2026-12-06" }) { _, _ -> true }
        ledger.localCommand()
        ledger.route(GeminiRoute.Clarify("Which app?"))
        ledger.route(GeminiRoute.Review(AgentCommand.Home, "Go home", GeminiModel.HYDROGEN))
        ledger.native(GeminiRequestEvidence(GeminiModel.HYDROGEN, "gemini-4-hydrogen-001", GeminiUsage(20, 8, null), null, 82L))
        ledger.native(GeminiRequestEvidence(GeminiModel.HYDROGEN, null, null, GeminiFailure.KEY_MISSING, 0L))
        ledger.verifiedConnection(1234L)
        val stats = ledger.summary.value
        assertEquals(1L, stats.localCommands)
        assertEquals(2L, stats.assistedCommands)
        assertEquals(1L, stats.interpretations)
        assertEquals(1L, stats.clarifications)
        assertEquals(0L, stats.failedRequests)
        assertEquals("gemini-4-hydrogen-001", stats.lastModel)
        assertEquals(82L, stats.latencyMs)
        assertEquals(20L, stats.inputTokens)
        assertNull(stats.thinkingTokens)
        assertEquals(1234L, stats.lastSuccessfulConnectionMs)
        assertFalse(stats.encode().contains("Which app?"))
    }

    @Test fun cancellingGeminiLeavesOtherConnectorsRunning() = runBlocking {
        val fixtureHost = "fixture.example"
        val geminiStarted = CompletableDeferred<Unit>()
        val otherStarted = CompletableDeferred<Unit>()
        val releaseOther = CompletableDeferred<Unit>()
        val gate = NetworkPolicyGate({ NetworkPolicyConfig(NetworkMode.ALLOWLISTED_CONNECTORS,
            allowlistedHosts = setOf(GeminiRestClient.HOST, fixtureHost)) },
            dnsResolver = { listOf(InetAddress.getByAddress(byteArrayOf(8, 8, 8, 8))) })
        val http = SafeHttpClient(gate, HttpTransport { request, _ ->
            if (request.toolId == GeminiRestClient.TOOL_ID) {
                geminiStarted.complete(Unit)
                val waitForCancellation = CompletableDeferred<HttpResponseSpec>()
                waitForCancellation.await()
            } else {
                otherStarted.complete(Unit)
                releaseOther.await()
                HttpResponseSpec(200, "fixture")
            }
        })
        val gemini = async { http.execute(HttpRequestSpec("https://${GeminiRestClient.HOST}", toolId = GeminiRestClient.TOOL_ID)) }
        val other = async { http.execute(HttpRequestSpec("https://$fixtureHost", toolId = "fixture.other")) }
        geminiStarted.await()
        otherStarted.await()
        http.cancelActiveRequests(GeminiRestClient.TOOL_ID)
        gemini.join()
        assertTrue(gemini.isCancelled)
        assertTrue(other.isActive)
        releaseOther.complete(Unit)
        assertEquals(HttpResponseSpec(200, "fixture"), other.await())
    }

    @Test fun showsRequestProgressOnlyWhenAnEligibleCallStarts() = runBlocking {
        val phases = mutableListOf<String>()
        val router = router({ phases.add("transport"); envelope(proposal(listOf(node()))) })
        router.route("Battery status", unknown.copy(understanding = Understanding.UNDERSTOOD)) { phases.add("progress") }
        assertTrue(phases.isEmpty())
        val result = router.route("Illuminate the dark", unknown) { phases.add("progress") }
        assertTrue(result is GeminiRoute.Review)
        assertEquals(listOf("progress", "transport"), phases)

        phases.clear()
        val missingKey = GeminiRestClient({ phases.add("transport"); envelope(proposal(listOf(node()))) }, { "" }, { true })
        val local = CommandUnderstandingRouter(missingKey, { true }, { false }, { available }, { true })
        assertEquals(GeminiRoute.Unavailable(GeminiFailure.KEY_MISSING), local.route("Illuminate the dark", unknown) { phases.add("progress") })
        assertTrue(phases.isEmpty())
    }

    @Test fun unquotedVoiceLiteralsAndExpandedToolsStaySafeAndWorkCleanly() = runBlocking {
        val allTools = available + setOf("device.media", "device.clock", "tasks.note", "calc.offline", "comms.notifications", "ui.navigate")
        val calls = mutableListOf<HttpRequestSpec>()

        val whatsappRoute = CommandUnderstandingRouter(
            GeminiRestClient({ req -> calls += req; envelope(proposal(listOf(node(
                tool = "comms.whatsapp",
                arguments = mapOf("recipient_ref" to "ref_1", "text_ref" to "ref_2")
            )))) }, { "fixture-key" }, { true }),
            { true }, { false }, { allTools }, { true }
        ).route("Could you message Arden Gray saying I will reach soon via whatsapp", unknown) as GeminiRoute.Review

        val body = calls.single().body.orEmpty()
        assertTrue(body.contains("ref_1 saying ref_2"))
        assertFalse(body.contains("Arden"))
        assertFalse(body.contains("reach soon"))
        assertEquals(AgentCommand.Communicate(CommunicationKind.Message, "Arden Gray", "I will reach soon", CommunicationPolicy.whatsappPackage), whatsappRoute.command)

        // Control words still block unquoted commands
        assertEquals(GeminiRoute.Local, CommandUnderstandingRouter(
            GeminiRestClient({ envelope(proposal(listOf(node()))) }, { "fixture-key" }, { true }),
            { true }, { false }, { allTools }, { true }
        ).route("Take a note with my bank password now", unknown))

        // Timer + Note + Broadened phrase learning
        val timerRoute = CommandUnderstandingRouter(
            GeminiRestClient({ envelope(proposal(listOf(node(
                tool = "device.clock",
                arguments = mapOf("action" to "set_timer", "time_ref" to "ref_1")
            )))) }, { "fixture-key" }, { true }),
            { true }, { false }, { allTools }, { true }
        ).route("Set a timer for 10 minutes", unknown) as GeminiRoute.Review
        assertEquals(AgentCommand.DeviceControl("set_timer", "10 minutes"), timerRoute.command)

        val learnVolume = CommandUnderstandingRouter(
            GeminiRestClient({ envelope(proposal(listOf(node(
                tool = "device.volume",
                arguments = mapOf("action" to "up")
            )), pattern = "crank the sound up")) }, { "fixture-key" }, { true }),
            { true }, { false }, { allTools + "device.volume" }, { true }
        ).route("Crank the sound up", unknown) as GeminiRoute.Review
        assertEquals("crank the sound up" to "volume up", learnVolume.learning)
    }

    @Test fun geminiMiddlemanTranslatesGenericCategoryCommandsSafely() = runBlocking {
        val packTools = available + setOf("device.system", "tasks.finance", "wellbeing.control")
        val dimScreen = CommandUnderstandingRouter(
            GeminiRestClient({ envelope(proposal(listOf(node(
                tool = "device.system",
                arguments = mapOf("action" to "set_brightness", "value_ref" to "ref_1")
            )))) }, { "fixture-key" }, { true }),
            { true }, { false }, { packTools }, { true }
        ).route("Make screen brightness level 40 please", unknown) as GeminiRoute.Review
        assertEquals(AgentCommand.SystemSetting("set_brightness", "set_brightness", value = "40"), dimScreen.command)

        val focusMode = CommandUnderstandingRouter(
            GeminiRestClient({ envelope(proposal(listOf(node(
                tool = "wellbeing.control",
                arguments = mapOf("action" to "focus_start", "time_ref" to "ref_1")
            )))) }, { "fixture-key" }, { true }),
            { true }, { false }, { packTools }, { true }
        ).route("Start focus mode for 25 minutes", unknown) as GeminiRoute.Review
        assertEquals(AgentCommand.WellbeingOp("focus_start", durationOrTime = "for 25 minutes"), focusMode.command)
    }

    private fun router(send: suspend (HttpRequestSpec) -> HttpResponseSpec, enabled: () -> Boolean = { true },
        fallback: () -> Boolean = { false }) = CommandUnderstandingRouter(GeminiRestClient(send, { "fixture-key" }, enabled),
        enabled, fallback, { available }, { true })

    private fun envelope(text: String) = HttpResponseSpec(200, JsonCodec.encode(mapOf(
        "candidates" to listOf(mapOf("finishReason" to "STOP", "content" to mapOf("parts" to listOf(mapOf("text" to text))))),
        "usageMetadata" to mapOf("promptTokenCount" to 25, "candidatesTokenCount" to 12)
    )))

    private fun proposal(nodes: List<Map<String, Any?>>, pattern: String = "") = JsonCodec.encode(linkedMapOf(
        "schema_version" to 1, "interpretation_status" to "understood", "refined_command" to "fixture action",
        "intent" to "fixture", "confidence" to .9, "required_parameters" to emptyList<String>(),
        "missing_parameters" to emptyList<String>(), "clarification_question" to "", "assumptions" to emptyList<String>(),
        "dag_nodes" to nodes, "reusable_phrase_pattern" to pattern
    ))

    private fun node(id: String = "fixture", tool: String = "device.flashlight", arguments: Map<String, Any?> = mapOf("action" to "on"),
        deps: List<String> = emptyList(), timeRef: String = "") = linkedMapOf(
        "node_id" to id, "tool_id" to tool, "arguments" to arguments, "depends_on" to deps,
        "time_ref" to timeRef, "constraints" to emptyList<String>()
    )
}
