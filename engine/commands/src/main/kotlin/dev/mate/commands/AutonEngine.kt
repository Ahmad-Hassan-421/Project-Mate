package dev.mate.commands

import java.util.Locale

data class AutonLesson(
    val id: Long = 0,
    val kind: String, // PHRASE_FIX | STRATEGY_AVOID | CHAIN_OK
    val patternKey: String,
    val contextPkg: String,
    val resolution: String,
    val failureReason: String,
    val failCount: Int,
    val successCount: Int,
    val updatedAt: Long
)

data class AutonThought(
    val model: String = AutonReasoner.MODEL_NAME,
    val intentSummary: String,
    val planSteps: List<String>,
    val appliedLesson: String? = null,
    val riskLevel: String = "Low",
    val strategy: String = "DIRECT",
    val provider: InterpretationProvider = InterpretationProvider.RULES
) {
    fun summaryText(): String = buildString {
        append("$model · ${provider.label} · $strategy · Risk: $riskLevel")
        if (!appliedLesson.isNullOrBlank()) append("\nLesson: $appliedLesson")
        if (planSteps.isNotEmpty()) append("\nPlan: ${planSteps.joinToString(" → ")}")
    }
}

data class AutonPlan(
    val command: AgentCommand,
    val resolvedInput: String,
    val thought: AutonThought
)

/**
 * Auton 1.0: deterministic, low-RAM on-device reasoning and self-learning planner.
 * Learns from failed phrasings and repeated UI/execution failures so mistakes are not repeated.
 */
object AutonReasoner {
    const val MODEL_NAME = "Auton 1.0"
    const val KIND_PHRASE_FIX = "PHRASE_FIX"
    const val KIND_GEMINI_PHRASE = "GEMINI_PHRASE"
    const val KIND_STRATEGY_AVOID = "STRATEGY_AVOID"

    fun normalizePattern(raw: String): String = raw.trim()
        .lowercase(Locale.ROOT)
        .replace(Regex("[.!?]+$"), "")
        .replace(Regex("\\s+"), " ")
        .take(160)

    fun intentKey(command: AgentCommand): String = when (command) {
        is AgentCommand.Select -> "select:${command.label.orEmpty().lowercase(Locale.ROOT).trim()}"
        is AgentCommand.Open -> "open:${command.name.lowercase(Locale.ROOT).trim()}"
        is AgentCommand.Communicate -> "comm:${command.kind}:${command.recipient.lowercase(Locale.ROOT).trim()}"
        is AgentCommand.ElementAction -> "el:${command.verb}:${command.label.lowercase(Locale.ROOT).trim()}"
        is AgentCommand.ScheduledChain -> "schedule:${command.timeSpec}:${command.stepsRaw.size}"
        is AgentCommand.Goal -> "goal:${command.targetLabel.orEmpty().lowercase(Locale.ROOT).trim()}"
        is AgentCommand.Compound -> "compound:${command.actions.size}"
        else -> command.javaClass.simpleName.lowercase(Locale.ROOT)
    }

    fun plan(
        raw: String,
        currentPkg: String,
        memory: SessionMemory,
        lessons: List<AutonLesson>,
        fuzzy: Boolean,
        threshold: Double,
        margin: Double,
        nowMs: Long = System.currentTimeMillis()
    ): AutonPlan {
        val prepared = AgentParser.prepare(raw).ifBlank { raw }
        val coref = memory.resolveCoreference(prepared, nowMs)
        val repeat = memory.resolveReplay(coref.trimEnd('.', '!', '?', '؟'), nowMs)
        val local = if (repeat != null) LocalParse(repeat, InterpretationProvider.HEURISTIC)
            else AgentParser.interpretMatched(coref, fuzzy, threshold, margin)
        var parsed = local.command
        var provider = if (coref != prepared) InterpretationProvider.HEURISTIC else local.provider
        var effectiveInput = if (coref == prepared) raw else coref
        var appliedLesson: String? = null

        // 1. Apply learned PHRASE_FIX if parser returned Unknown or user previously corrected this exact phrase
        val key = normalizePattern(coref)
        val learned = lessons
            .filter { it.kind in setOf(KIND_PHRASE_FIX, KIND_GEMINI_PHRASE) && it.patternKey == key && it.successCount >= 1 }
            .maxByOrNull { it.successCount * 10 - it.failCount }
        if (learned != null && CommunicationPolicy.permitsLearnedCommand(parsed) && !CommunicationPolicy.looksLikeDirectInstruction(coref)) {
            val candidate = AgentParser.parseMatched(learned.resolution, fuzzy, threshold, margin)
            if (candidate !is AgentCommand.Unknown && CommunicationPolicy.permitsLearnedCommand(candidate)) {
                parsed = candidate
                effectiveInput = learned.resolution
                provider = InterpretationProvider.LEARNED_PHRASE
                appliedLesson = "Mapped from previous learning to “${learned.resolution}”."
            }
        }

        // 2. Check STRATEGY_AVOID lessons so Auton 1.0 does not repeat prior failures
        var strategy = "DIRECT"
        val iKey = intentKey(parsed)
        val priorFailure = lessons.firstOrNull {
            it.kind == KIND_STRATEGY_AVOID &&
                it.patternKey == iKey &&
                (it.contextPkg == currentPkg || it.contextPkg.isBlank()) &&
                it.failCount >= 1
        }
        if (priorFailure != null && parsed is AgentCommand.Select && !parsed.label.isNullOrBlank()) {
            // Avoid repeating the failed direct select; upgrade to closed-loop scroll + OCR search
            val target = parsed.label!!
            parsed = AgentCommand.Goal("find and click $target", targetLabel = target, scrollDirection = "up", maxSteps = 5)
            strategy = "ADAPTIVE_SCROLL_AND_OCR"
            appliedLesson = "Avoided repeated direct-click failure (${priorFailure.failureReason}); switched to scroll + visual search."
        } else if (priorFailure != null) {
            strategy = "CAUTIOUS_RETRY"
            appliedLesson = "Prior failure noted (${priorFailure.failureReason}); verifying preconditions carefully."
        }

        val steps = describeSteps(parsed)
        val risk = assessRisk(parsed)
        val thought = AutonThought(
            model = MODEL_NAME,
            intentSummary = parsed.javaClass.simpleName,
            planSteps = steps,
            appliedLesson = appliedLesson,
            riskLevel = risk,
            strategy = strategy,
            provider = provider
        )
        return AutonPlan(parsed, effectiveInput, thought)
    }

    private fun describeSteps(command: AgentCommand): List<String> = when (command) {
        is AgentCommand.Compound -> command.actions.flatMap(::describeSteps)
        is AgentCommand.ScheduledChain -> listOf("Schedule (${command.timeSpec})") +
            AgentParser.parseChainSteps(command.stepsRaw).flatMap(::describeSteps)
        is AgentCommand.ScheduledBatch -> command.chains.flatMap(::describeSteps)
        is AgentCommand.Open -> listOf("Launch ${command.name}")
        is AgentCommand.Communicate -> if (command.kind == CommunicationKind.Message)
            listOf("Find and verify ${command.recipient}", "Open the chat", "Enter the exact message", "Send once")
            else listOf("${command.kind.name} ${command.recipient}")
        is AgentCommand.Select -> listOf("Select ${command.label ?: "target"}")
        is AgentCommand.Goal -> listOf("Find ${command.targetLabel ?: command.objective} via adaptive scan")
        is AgentCommand.Ban -> listOf("${command.action} ${command.kind} ${command.target}")
        else -> listOf(command.javaClass.simpleName)
    }

    private fun assessRisk(command: AgentCommand): String = when (command) {
        is AgentCommand.Communicate, is AgentCommand.Notifications, is AgentCommand.Ban -> "Guarded"
        is AgentCommand.ScheduledChain, is AgentCommand.ScheduledBatch -> "Scheduled"
        is AgentCommand.Compound -> if (command.actions.any { it is AgentCommand.Communicate }) "Guarded" else "Normal"
        else -> "Low"
    }
}
