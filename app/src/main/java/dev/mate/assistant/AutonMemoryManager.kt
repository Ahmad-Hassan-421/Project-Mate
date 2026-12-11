package dev.mate.assistant

import android.content.ComponentCallbacks2
import dev.mate.commands.*
import dev.mate.tools.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

/**
 * Auton 2.0 persistent learning, ToolRegistry host, and hybrid reasoning adapter.
 * Coordinates local SLM lifecycle, idle/trim memory eviction, and AutonLesson persistence.
 */
internal class AutonMemoryManager(private val app: MateApp) {
    private val dao get() = app.tasksStore.tasks()
    val toolRegistry = ToolRegistry()
    val slmProvider = OnDeviceSlmProvider(app)
    val llmEngine by lazy {
        LocalLlmEngine(primaryProvider = slmProvider)
    }
    val reasonerV2 by lazy { AutonReasonerV2(toolRegistry, llmEngine) }
    private val geminiRouter by lazy {
        CommandUnderstandingRouter(
            client = app.network.geminiClient,
            enabled = app.network::geminiPermitted,
            fallbackEnabled = { app.preferences.geminiFallbackEnabled },
            registeredToolIds = { toolRegistry.all().mapTo(hashSetOf()) { it.id } },
            appPermitted = { !AppAccessPolicy.blocksName(it) && !AppAccessPolicy.blocksPackage(it.lowercase(java.util.Locale.ROOT)) },
            primaryModel = { app.preferences.geminiModel },
            reasoningMode = { app.preferences.geminiReasoning },
            failoverClient = app.network.groqFailover
        )
    }

    val executionState: StateFlow<AutonExecutionState> get() = reasonerV2.executionState
    val lastThought = MutableStateFlow<AutonThought?>(null)
    val stateLabel = MutableStateFlow("Ready")

    fun finishThinking() {
        llmEngine.unloadIfIdle()
        if (stateLabel.value == "Thinking…") stateLabel.value = "Ready"
        reasonerV2.resetToIdle()
    }

    fun onTrimMemory(level: Int) {
        if (level >= ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW) {
            llmEngine.evictOnMemoryPressure()
        }
    }

    @Volatile private var pendingUnknownPhrase: String? = null
    @Volatile private var pendingUnknownAt: Long = 0L

    suspend fun plan(raw: String, currentPkg: String, memory: SessionMemory): AutonV2Plan {
        stateLabel.value = "Thinking…"
        val prefs = app.preferences
        val lessons = if (prefs.privacyMode) emptyList() else dao.recentLessons().filter {
            it.kind != AutonReasoner.KIND_GEMINI_PHRASE || prefs.geminiLearningEnabled
        }.map {
            AutonLesson(
                id = it.id,
                kind = it.kind,
                patternKey = it.patternKey,
                contextPkg = it.contextPkg,
                resolution = it.resolution,
                failureReason = it.failureReason,
                failCount = it.failCount,
                successCount = it.successCount,
                updatedAt = it.updatedAt
            )
        }
        val workingInput = if (prefs.privacyMode) raw else app.memoryEngine.workingContext.resolveTopicReference(raw)
        val plan = reasonerV2.plan(
            raw = workingInput,
            currentPkg = currentPkg,
            memory = if (prefs.privacyMode) SessionMemory() else memory,
            lessons = lessons,
            fuzzy = prefs.fuzzyEnabled,
            threshold = prefs.matchThreshold.toDouble(),
            margin = prefs.matchMargin.toDouble()
        )
        lastThought.value = plan.thought
        return plan
    }

    suspend fun assistWithGemini(original: String, local: AutonV2Plan, onSending: suspend () -> Unit): GeminiRoute = withContext(Dispatchers.IO) {
        geminiRouter.route(original, local.interpretation, onSending).also { if (!app.preferences.privacyMode) app.geminiBrain.usage.route(it) }
    }

    fun reviewedGeminiPlan(review: GeminiRoute.Review): AutonV2Plan {
        val command = review.command
        val (tool, capability) = reasonerV2.mapCommandToTarget(command)
        val thought = AutonThought(model = review.model.id, intentSummary = command.javaClass.simpleName,
            planSteps = emptyList(), strategy = "USER_REVIEWED", provider = InterpretationProvider.GEMINI)
        lastThought.value = thought
        return AutonV2Plan(command, "Gemini-assisted command", thought, 1, tool, capability,
            reasonerV2.interpretCommand(command, InterpretationProvider.GEMINI))
    }

    suspend fun learnReviewedGemini(review: GeminiRoute.Review) {
        if (app.preferences.privacyMode || !app.preferences.geminiLearningEnabled) return
        val (pattern, resolution) = review.learning ?: return
        val now = System.currentTimeMillis()
        val existing = dao.findLesson(AutonReasoner.KIND_GEMINI_PHRASE, pattern, "")
        if (existing == null) {
            dao.insertLesson(AutonLessonEntity(kind = AutonReasoner.KIND_GEMINI_PHRASE, patternKey = pattern,
                contextPkg = "", resolution = resolution, failureReason = "", failCount = 0, successCount = 1, updatedAt = now))
        } else {
            dao.updateLesson(existing.copy(resolution = resolution, successCount = existing.successCount + 1, updatedAt = now))
        }
    }

    suspend fun executePlan(
        plan: AutonV2Plan,
        ctx: ToolExecutionContext,
        memory: SessionMemory
    ): AutonV2Outcome {
        val cloud = plan.command as? AgentCommand.CloudQuery
        if (cloud != null && ctx.allowNetwork && !ctx.privacyMode) {
            val connector = app.network.remoteLlmProvider
            val result = connector.generate(LlmCompletionRequest(listOf(
                LlmMessage("system", "Answer the user's question. You have no access to their device or apps."),
                LlmMessage("user", cloud.prompt)
            )))
            val answer = result.getOrNull()
            val outcome = if (answer != null) ExecutionOutcome.SUCCEEDED else ExecutionOutcome.FAILED
            return AutonV2Outcome(
                output = answer?.let { "LAN answer: $it" } ?: "The LAN connector could not answer. Check its connection settings.",
                outcome = outcome,
                tierUsed = 2,
                modelUsed = connector.displayName
            )
        }
        return reasonerV2.executePlan(plan, ctx) {
            val battery = runCatching { CommandRunner(app).readBattery() }.getOrNull()
            val (semanticMemories, openCommitments) = app.memoryEngine.buildPromptContext(plan.resolvedInput)
            val fallbackSnippets = if (ctx.privacyMode) emptyList() else buildList {
                memory.lastApp?.let { add("Recent app: $it") }
                memory.lastContact?.let { add("Recent contact: $it") }
                memory.lastQuery?.let { add("Recent query: $it") }
            }
            val memorySnippets = if (semanticMemories.isNotEmpty()) semanticMemories else fallbackSnippets
            DeviceStateSnapshot(
                activePackage = ctx.currentPackage,
                batteryPercent = battery?.percent,
                isCharging = battery?.charging,
                localTimeText = LocalTime.now().format(DateTimeFormatter.ofLocalizedTime(FormatStyle.SHORT)),
                isLocked = ctx.isDeviceLocked,
                privacyMode = ctx.privacyMode,
                memorySnippets = memorySnippets,
                activeCommitments = openCommitments,
                availableTools = toolRegistry.search(plan.resolvedInput, maxResults = 10, allowNetwork = ctx.allowNetwork)
            )
        }
    }

    suspend fun learnOutcome(
        rawInput: String,
        effectiveInput: String,
        command: AgentCommand,
        contextPkg: String,
        success: Boolean,
        replyText: String
    ) {
        if (app.preferences.privacyMode) {
            stateLabel.value = "Ready"
            return
        }
        if (!CommunicationPolicy.permitsLearnedCommand(command)) {
            pendingUnknownPhrase = null
            stateLabel.value = "Ready"
            return
        }
        val now = System.currentTimeMillis()
        if (command is AgentCommand.Unknown) {
            val norm = AutonReasoner.normalizePattern(rawInput)
            if (norm.isNotBlank() && norm.length <= 120) {
                pendingUnknownPhrase = norm
                pendingUnknownAt = now
            }
            stateLabel.value = "Ready"
            return
        }

        if (success) {
            // Learn phrase correction if user followed up an unrecognized phrase with a valid command within 90s
            val prior = pendingUnknownPhrase
            if (prior != null && now - pendingUnknownAt <= 90_000L &&
                AutonReasoner.normalizePattern(rawInput) != prior &&
                isPlausibleRephrase(prior, AutonReasoner.normalizePattern(rawInput)) &&
                command !is AgentCommand.Utility &&
                command != AgentCommand.Stop &&
                command != AgentCommand.StopReading
            ) {
                val existing = dao.findLesson(AutonReasoner.KIND_PHRASE_FIX, prior, "")
                if (existing == null) {
                    dao.insertLesson(
                        AutonLessonEntity(
                            kind = AutonReasoner.KIND_PHRASE_FIX,
                            patternKey = prior,
                            contextPkg = "",
                            resolution = rawInput.trim().take(160),
                            failureReason = "",
                            failCount = 0,
                            successCount = 1,
                            updatedAt = now
                        )
                    )
                } else {
                    dao.updateLesson(
                        existing.copy(
                            resolution = rawInput.trim().take(160),
                            successCount = existing.successCount + 1,
                            updatedAt = now
                        )
                    )
                }
                pendingUnknownPhrase = null
            }

            // Reward any matching PHRASE_FIX or clear STRATEGY_AVOID on verified success
            val rawKey = AutonReasoner.normalizePattern(rawInput)
            if (rawKey != AutonReasoner.normalizePattern(effectiveInput)) {
                val ordinaryLesson = dao.findLesson(AutonReasoner.KIND_PHRASE_FIX, rawKey, "")
                val lesson = ordinaryLesson ?: dao.findLesson(AutonReasoner.KIND_GEMINI_PHRASE, rawKey, "")
                    ?.takeIf { app.preferences.geminiLearningEnabled }
                if (lesson != null) dao.updateLesson(lesson.copy(successCount = lesson.successCount + 1, updatedAt = now))
            }
            val iKey = AutonReasoner.intentKey(command)
            dao.findLesson(AutonReasoner.KIND_STRATEGY_AVOID, iKey, contextPkg)?.let { avoid ->
                if (avoid.failCount <= 1) dao.deleteLesson(avoid.id)
                else dao.updateLesson(avoid.copy(successCount = avoid.successCount + 1, updatedAt = now))
            }
            stateLabel.value = "Learned"
        } else {
            val norm = AutonReasoner.normalizePattern(rawInput)
            if (norm.isNotBlank() && norm.length <= 120) {
                pendingUnknownPhrase = norm
                pendingUnknownAt = now
            }
            // Record failure lesson so Auton 2.0 adapts next time
            val iKey = AutonReasoner.intentKey(command)
            val reason = replyText.take(120)
            val existing = dao.findLesson(AutonReasoner.KIND_STRATEGY_AVOID, iKey, contextPkg)
            if (existing == null) {
                dao.insertLesson(
                    AutonLessonEntity(
                        kind = AutonReasoner.KIND_STRATEGY_AVOID,
                        patternKey = iKey,
                        contextPkg = contextPkg,
                        resolution = "ADAPTIVE_FALLBACK",
                        failureReason = reason,
                        failCount = 1,
                        successCount = 0,
                        updatedAt = now
                    )
                )
            } else {
                dao.updateLesson(
                    existing.copy(
                        failureReason = reason,
                        failCount = existing.failCount + 1,
                        updatedAt = now
                    )
                )
            }
            stateLabel.value = "Adapted"
        }
    }
}

/**
 * A failed/unknown phrase is only "corrected" by a follow-up that actually resembles it (shared words or a small
 * typo distance). Without this, any unrelated successful command typed within 90s taught the app a wrong mapping.
 */
internal fun isPlausibleRephrase(prior: String, next: String): Boolean {
    val a = prior.split(' ').filter { it.isNotBlank() }.toSet()
    val b = next.split(' ').filter { it.isNotBlank() }.toSet()
    if (a.isEmpty() || b.isEmpty()) return false
    val jaccard = a.intersect(b).size.toDouble() / a.union(b).size
    if (jaccard >= 0.34) return true
    val maxLen = maxOf(prior.length, next.length)
    return editDistance(prior, next) <= maxOf(3, maxLen / 4)
}

private fun editDistance(x: String, y: String): Int {
    var prev = IntArray(y.length + 1) { it }
    for (i in 1..x.length) {
        val cur = IntArray(y.length + 1)
        cur[0] = i
        for (j in 1..y.length) {
            cur[j] = minOf(prev[j] + 1, cur[j - 1] + 1, prev[j - 1] + if (x[i - 1] == y[j - 1]) 0 else 1)
        }
        prev = cur
    }
    return prev[y.length]
}
