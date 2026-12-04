package dev.mate.assistant

import dev.mate.commands.*
import dev.mate.tools.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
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
        LocalLlmEngine(
            primaryProvider = ChainedLlmProvider(listOf(app.network.remoteLlmProvider, slmProvider))
        )
    }
    val reasonerV2 by lazy { AutonReasonerV2(toolRegistry, llmEngine) }

    val executionState: StateFlow<AutonExecutionState> get() = reasonerV2.executionState
    val lastThought = MutableStateFlow<AutonThought?>(null)
    val stateLabel = MutableStateFlow("Ready")

    fun finishThinking() {
        llmEngine.unloadIfIdle()
        if (stateLabel.value == "Thinking…") stateLabel.value = "Ready"
        reasonerV2.resetToIdle()
    }

    fun onTrimMemory(level: Int) {
        if (slmProvider.onTrimMemory(level)) {
            llmEngine.evictOnMemoryPressure()
        }
    }

    @Volatile private var pendingUnknownPhrase: String? = null
    @Volatile private var pendingUnknownAt: Long = 0L

    suspend fun plan(raw: String, currentPkg: String, memory: SessionMemory): AutonV2Plan {
        stateLabel.value = "Thinking…"
        val prefs = app.preferences
        val lessons = if (prefs.privacyMode) emptyList() else dao.recentLessons().map {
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
        val workingInput = if (prefs.privacyMode) raw else app.memoryEngine.workingContext.resolveCoreference(raw)
        val plan = reasonerV2.plan(
            raw = workingInput,
            currentPkg = currentPkg,
            memory = memory,
            lessons = lessons,
            fuzzy = prefs.fuzzyEnabled,
            threshold = prefs.matchThreshold.toDouble(),
            margin = prefs.matchMargin.toDouble()
        )
        lastThought.value = plan.thought
        return plan
    }

    suspend fun executePlan(
        plan: AutonV2Plan,
        ctx: ToolExecutionContext,
        memory: SessionMemory
    ): AutonV2Outcome {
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
                dao.findLesson(AutonReasoner.KIND_PHRASE_FIX, rawKey, "")?.let { lesson ->
                    dao.updateLesson(lesson.copy(successCount = lesson.successCount + 1, updatedAt = now))
                }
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
