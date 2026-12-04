package dev.mate.assistant

import dev.mate.commands.*
import kotlinx.coroutines.delay

/** Closed-loop Observe -> Think -> Act -> Verify executor for multi-step UI goals. */
internal class GoalPlanner(private val app: MateApp, private val service: MateControls) {
    private val engine = AccessibilityEngine(service)
    private val dao get() = app.store.exchanges()

    suspend fun execute(goal: AgentCommand.Goal, requestId: String): Reply {
        val target = goal.targetLabel?.trim().orEmpty()
        if (target.isBlank()) return Reply("Specify what target to find on screen.", false)
        if (AppAccessPolicy.blocksName(target)) return Reply(AppAccessPolicy.denial, false)

        val prefs = app.preferences
        var stagnant = 0
        var lastFingerprint = ""
        val direction = goal.scrollDirection ?: "up"
        val wantsScrollOnly = goal.objective.startsWith("scroll", true)

        for (step in 1..goal.maxSteps.coerceIn(1, 8)) {
            app.orchestrator.phase(ExecutionState.UNDERSTANDING, "Goal step $step: scanning screen…")
            var screen = service.explorer.understanding.capture(true)
            screen = service.explorer.understanding.enrichWithOcrIfNeeded(screen)

            if (screen.fingerprint == lastFingerprint) stagnant++ else {
                lastFingerprint = screen.fingerprint
                stagnant = 0
            }
            if (stagnant >= 2) {
                return Reply("Reached the end of the screen without finding “$target”.", false)
            }

            // Think: check actionable controls first
            val candidates = screen.elements.filter { it.actionable && (it.clickable || it.editable || it.checkable) }
                .map { MatchCandidate(it.id, it.aliases + listOfNotNull(it.groupContext.takeIf(String::isNotBlank)), it.enabled, it.actionable) }
            val match = FuzzyMatchEngine.rank(
                target,
                candidates,
                prefs.fuzzyEnabled,
                prefs.matchThreshold.toDouble(),
                prefs.matchMargin.toDouble()
            )
            if (match.selected != null || match.ambiguous) {
                if (match.selected != null && wantsScrollOnly && !goal.objective.contains(Regex("\\b(click|tap|select|open)\\b", RegexOption.IGNORE_CASE))) {
                    val matched = screen.elements.firstOrNull { it.id == match.selected!!.candidate.id }
                    dao.step(ExecutionStep(requestId = requestId, action = "GoalFound", targetPackage = screen.packageName, status = "Completed", createdAt = System.currentTimeMillis()))
                    return Reply("Found ${matched?.name ?: target} on screen.")
                }
                val result = service.explorer.select(target, expectedPackage = screen.packageName)
                if (result.completed || result.dispatched || service.explorer.awaitingChoice) return result
                if (match.ambiguous) return result
            }

            if (wantsScrollOnly && screen.readableText.any { it.contains(target, ignoreCase = true) }) {
                dao.step(ExecutionStep(requestId = requestId, action = "GoalFoundText", targetPackage = screen.packageName, status = "Completed", createdAt = System.currentTimeMillis()))
                return Reply("Found “$target” on screen.")
            }

            app.orchestrator.phase(ExecutionState.RUNNING, "Scrolling $direction to find $target…")
            val moved = engine.move(direction, scroll = true)
            dao.step(ExecutionStep(
                requestId = requestId,
                action = "GoalScroll($direction)",
                targetPackage = screen.packageName,
                status = if (moved.completed) "Completed" else "Failed",
                createdAt = System.currentTimeMillis()
            ))
            if (!moved.completed && !moved.dispatched) {
                return Reply("Couldn’t scroll further to find “$target”.", false)
            }
            delay(250)
        }
        return Reply("I checked ${goal.maxSteps} screens and couldn’t find “$target”.", false)
    }
}
