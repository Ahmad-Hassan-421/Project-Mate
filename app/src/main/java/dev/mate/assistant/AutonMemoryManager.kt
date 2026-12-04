package dev.mate.assistant

import dev.mate.commands.*
import kotlinx.coroutines.flow.MutableStateFlow

/**
 * Auton 1.0 persistent learning & reasoning adapter.
 * Maintains a minimal RAM footprint by caching only bounded lessons and tracking error avoidance.
 */
internal class AutonMemoryManager(private val app: MateApp) {
    private val dao get() = app.tasksStore.tasks()
    val lastThought = MutableStateFlow<AutonThought?>(null)
    val stateLabel = MutableStateFlow("Ready")

    fun finishThinking() {
        if (stateLabel.value == "Thinking…") stateLabel.value = "Ready"
    }

    @Volatile private var pendingUnknownPhrase: String? = null
    @Volatile private var pendingUnknownAt: Long = 0L

    suspend fun plan(raw: String, currentPkg: String, memory: SessionMemory): AutonPlan {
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
        val plan = AutonReasoner.plan(
            raw = raw,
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
            // Record failure lesson so Auton 1.0 adapts next time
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
