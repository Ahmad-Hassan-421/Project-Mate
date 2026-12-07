package dev.mate.tools

import dev.mate.commands.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

data class AutonV2Plan(
    val command: AgentCommand,
    val resolvedInput: String,
    val thought: AutonThought,
    val tier: Int, // 1 = Reflex Fast-Path, 2 = ReAct Deliberative Loop
    val preferredToolId: String? = null,
    val preferredCapability: String? = null,
    val interpretation: CommandInterpretation? = null
)

data class CommandInterpretation(
    val intent: String?,
    val parameters: Map<String, Any?>,
    val command: AgentCommand,
    val provider: InterpretationProvider,
    val understanding: Understanding,
    val missing: Set<String> = emptySet(),
    val clarification: String? = null,
    val steps: List<CommandInterpretation> = emptyList()
) {
    val requiresClarification get() = understanding != Understanding.UNDERSTOOD
}

data class AutonV2Outcome(
    val output: String,
    val outcome: ExecutionOutcome,
    val tierUsed: Int,
    val modelUsed: String,
    val trace: List<ReActTraceStep> = emptyList(),
    val messageEvidence: MessageEvidence? = null
) {
    val success get() = outcome.verified
}

/**
 * Auton 2.0 Hybrid Reasoning Engine.
 * Tier 1: Deterministic Reflex Fast-Path (<100ms) for unambiguous commands, aliases, math,
 *         device controls, and learned PHRASE_FIX mappings.
 * Tier 2: Deliberative ReAct Loop for ambiguous, multi-part, indirect, or open-ended inputs.
 */
class AutonReasonerV2(
    private val registry: ToolRegistry,
    private val llmEngine: LocalLlmEngine,
    private val reactEngine: AutonReActEngine = AutonReActEngine(registry, llmEngine)
) {
    companion object {
        const val MODEL_NAME = "Auton 2.0"
    }

    private val _executionState = MutableStateFlow<AutonExecutionState>(AutonExecutionState.Idle)
    val executionState: StateFlow<AutonExecutionState> = _executionState.asStateFlow()

    fun resetToIdle() {
        _executionState.value = AutonExecutionState.Idle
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
    ): AutonV2Plan {
        val base = AutonReasoner.plan(
            raw = raw,
            currentPkg = currentPkg,
            memory = memory,
            lessons = lessons,
            fuzzy = fuzzy,
            threshold = threshold,
            margin = margin,
            nowMs = nowMs
        )

        val shouldUseReAct = base.command is AgentCommand.Unknown || base.command is AgentCommand.CloudQuery
        val tier = if (shouldUseReAct) 2 else 1
        val (toolId, capability) = mapCommandToTarget(base.command)

        val thought = base.thought.copy(
            model = if (tier == 1) "$MODEL_NAME · Reflex" else "$MODEL_NAME · ReAct",
            strategy = if (tier == 1) base.thought.strategy else "REACT_DELIBERATIVE"
        )
        return AutonV2Plan(
            command = base.command,
            resolvedInput = base.resolvedInput,
            thought = thought,
            tier = tier,
            preferredToolId = toolId,
            preferredCapability = capability,
            interpretation = interpretCommand(base.command, base.thought.provider)
        )
    }

    fun interpretCommand(command: AgentCommand, provider: InterpretationProvider): CommandInterpretation {
        val children = when (command) {
            is AgentCommand.Compound -> command.actions
            is AgentCommand.ScheduledChain -> AgentParser.parseChainSteps(command.stepsRaw)
            is AgentCommand.ScheduledBatch -> command.chains
            else -> emptyList()
        }.map { interpretCommand(it, provider) }
        val missing = when (command) {
            is AgentCommand.Clarify -> command.missing
            is AgentCommand.Select -> if (command.label.isNullOrBlank()) setOf("label") else emptySet()
            is AgentCommand.Type -> if (command.text.isNullOrBlank()) setOf("text") else emptySet()
            is AgentCommand.Search -> if (command.query.isNullOrBlank()) setOf("query") else emptySet()
            is AgentCommand.Gemini -> if (command.query.isNullOrBlank()) setOf("query") else emptySet()
            else -> emptySet()
        } + children.flatMap { it.missing }
        val understanding = when {
            command is AgentCommand.Unknown -> Understanding.UNRECOGNIZED
            missing.isNotEmpty() -> Understanding.MISSING_INFORMATION
            command is AgentCommand.Clarify || children.any { it.requiresClarification } -> Understanding.AMBIGUOUS
            else -> Understanding.UNDERSTOOD
        }
        val parameters = when (command) {
            is AgentCommand.ScheduledChain -> mapOf("timeSpec" to command.timeSpec)
            is AgentCommand.CloudQuery -> mapOf("query" to command.prompt)
            is AgentCommand.Routine -> mapOf("action" to command.action, "name" to command.name, "steps" to command.stepsRaw)
            is AgentCommand.Clarify, is AgentCommand.Unknown -> emptyMap()
            else -> paramsForCommand(command, "").filterKeys { it != "command" && it != "raw" }
        }
        return CommandInterpretation(
            intent = if (command is AgentCommand.Clarify || command is AgentCommand.Unknown) null else command.javaClass.simpleName,
            parameters = parameters,
            command = command,
            provider = provider,
            understanding = understanding,
            missing = missing,
            clarification = (command as? AgentCommand.Clarify)?.question ?: children.firstNotNullOfOrNull { it.clarification },
            steps = children
        )
    }

    suspend fun executePlan(
        plan: AutonV2Plan,
        ctx: ToolExecutionContext,
        snapshotProvider: suspend () -> DeviceStateSnapshot
    ): AutonV2Outcome {
        if (plan.tier == 1) {
            _executionState.value = AutonExecutionState.ReflexRouting(plan.thought.intentSummary)

            // Prefer capability-first routing when command declares a multi-layer capability
            val capability = plan.preferredCapability
            if (capability != null) {
                val rawParams = paramsForCommand(plan.command, plan.resolvedInput)
                val (selectedTool, res) = registry.executeCapability(
                    capability = capability,
                    rawParams = rawParams,
                    ctx = ctx,
                    allowUiFallback = true
                )
                updateTerminalState(res)
                return AutonV2Outcome(
                    output = res.output,
                    outcome = res.outcome,
                    messageEvidence = res.messageEvidence,
                    tierUsed = 1,
                    modelUsed = "$MODEL_NAME · Reflex",
                    trace = listOf(
                        ReActTraceStep(
                            stepIndex = 1,
                            thought = plan.thought.summaryText(),
                            toolId = selectedTool?.id,
                            params = rawParams,
                            observation = res.output,
                            isFinal = true
                        )
                    )
                )
            }

            val toolId = plan.preferredToolId
            val tool = toolId?.let(registry::get)
            if (tool != null) {
                _executionState.value = AutonExecutionState.ExecutingTool(tool.name, tool.executionLayer)
                val rawParams = paramsForCommand(plan.command, plan.resolvedInput)
                val validated = tool.parameterSchema.validate(rawParams)
                val res = if (validated.isFailure) {
                    ToolResult(
                        success = false,
                        output = validated.exceptionOrNull()?.message ?: "Invalid tool parameters.",
                        errorCode = "INVALID_PARAMS"
                    )
                } else if (tool.requiresForeground && ctx.isDeviceLocked) {
                    ToolResult(
                        success = false,
                        output = "Unlock your phone before running ${tool.name}.",
                        needsUnlock = true,
                        errorCode = "DEVICE_LOCKED"
                    )
                } else {
                    tool.execute(validated.getOrThrow(), ctx)
                }
                updateTerminalState(res)
                return AutonV2Outcome(
                    output = res.output,
                    outcome = res.outcome,
                    messageEvidence = res.messageEvidence,
                    tierUsed = 1,
                    modelUsed = "$MODEL_NAME · Reflex",
                    trace = listOf(
                        ReActTraceStep(
                            stepIndex = 1,
                            thought = plan.thought.summaryText(),
                            toolId = tool.id,
                            params = rawParams,
                            observation = res.output,
                            isFinal = true
                        )
                    )
                )
            }
        }

        // Tier 2: Deliberative ReAct Loop
        val snapshot = snapshotProvider()
        val outcome = reactEngine.run(plan.resolvedInput, snapshot, ctx, _executionState)
        return AutonV2Outcome(
            output = outcome.finalResponse,
            outcome = outcome.outcome,
            messageEvidence = outcome.messageEvidence,
            tierUsed = 2,
            modelUsed = outcome.usedModel,
            trace = outcome.steps
        )
    }

    private fun updateTerminalState(res: ToolResult) {
        _executionState.value = AutonExecutionState.fromTool(res.outcome, res.output)
    }

    fun mapCommandToTarget(command: AgentCommand): Pair<String?, String?> = when (command) {
        is AgentCommand.Facts -> "facts.device_info" to null
        is AgentCommand.Calculate -> "calc.offline" to null
        is AgentCommand.DeviceControl -> when (command.kind) {
            "flashlight_on", "flashlight_off", "flashlight_toggle" -> "device.flashlight" to null
            "media_play", "media_pause", "media_next", "media_prev" -> "device.media" to null
            "volume_up", "volume_down", "volume_mute" -> "device.volume" to null
            "set_timer", "set_alarm" -> "device.clock" to null
            else -> "device.flashlight" to null
        }
        is AgentCommand.Reminder -> "tasks.reminder" to null
        is AgentCommand.Note -> "tasks.note" to null
        is AgentCommand.Routine -> "tasks.routine" to null
        is AgentCommand.ScheduledChain, is AgentCommand.ScheduledBatch -> "tasks.schedule_chain" to null
        is AgentCommand.Ban -> "guard.ban" to null
        is AgentCommand.Notifications -> if (command.action.equals("reply", true)) null to "reply_message"
        else "comms.notifications" to null
        is AgentCommand.Communicate -> when (command.kind) {
            CommunicationKind.Dial -> "comms.dial" to null
            CommunicationKind.Message -> if (command.app == null) null to "send_message" else "comms.whatsapp" to null
            CommunicationKind.OpenContact, CommunicationKind.VoiceCall -> "comms.whatsapp" to null
        }
        is AgentCommand.Open, is AgentCommand.Close -> "app.launch" to null
        is AgentCommand.Alias -> "app.alias" to null
        is AgentCommand.Select -> "ui.select" to null
        is AgentCommand.ElementAction -> "ui.element_action" to null
        is AgentCommand.Explore -> "ui.explore" to null
        is AgentCommand.Type -> "ui.type" to null
        is AgentCommand.AppSearch -> "ui.search_in_app" to null
        AgentCommand.Submit, AgentCommand.Back, AgentCommand.Home,
        is AgentCommand.Scroll, is AgentCommand.Swipe -> "ui.navigate" to null
        AgentCommand.Read, AgentCommand.ReadMore, AgentCommand.Repeat,
        is AgentCommand.ReadFrom, is AgentCommand.ReadChoice -> "ui.read" to null
        is AgentCommand.Goal -> "ui.goal" to null
        is AgentCommand.Search, is AgentCommand.Gemini -> "query.external" to null
        is AgentCommand.Utility -> "assistant.utility" to null
        is AgentCommand.Clarify -> "assistant.clarify" to null
        is AgentCommand.MessagingRule -> "comms.manage" to null
        is AgentCommand.RecurringTask -> "tasks.recurring" to null
        is AgentCommand.AppUiOp -> "ui.app_action" to null
        is AgentCommand.SystemSetting -> "device.system" to null
        is AgentCommand.AgentControlOp -> "agent.control" to null
        is AgentCommand.CalendarOp -> "tasks.calendar" to null
        is AgentCommand.ListOp -> "tasks.list" to null
        is AgentCommand.MediaOp -> "media.control" to null
        is AgentCommand.WebMonitorOp -> "web.monitor" to null
        is AgentCommand.FinanceOp -> "tasks.finance" to null
        is AgentCommand.WellbeingOp -> "wellbeing.control" to null
        else -> null to null
    }

    fun paramsForCommand(command: AgentCommand, resolvedInput: String): Map<String, Any?> {
        val base = mutableMapOf<String, Any?>("command" to command, "raw" to resolvedInput)
        when (command) {
            is AgentCommand.Facts -> base["fact"] = command.command.name.lowercase()
            is AgentCommand.Calculate -> base["expression"] = command.expression
            is AgentCommand.DeviceControl -> {
                base["action"] = when (command.kind) {
                    "flashlight_on" -> "on"
                    "flashlight_off" -> "off"
                    "flashlight_toggle" -> "toggle"
                    "media_play" -> "play"
                    "media_pause" -> "pause"
                    "media_next" -> "next"
                    "media_prev" -> "prev"
                    "volume_up" -> "up"
                    "volume_down" -> "down"
                    "volume_mute" -> "mute"
                    else -> command.kind
                }
                command.argument?.let { base["argument"] = it }
            }
            is AgentCommand.Reminder -> {
                base["action"] = command.action
                command.text?.let { base["text"] = it }
                command.timeSpec?.let { base["timeSpec"] = it }
            }
            is AgentCommand.Note -> {
                base["action"] = command.action
                command.content?.let { base["content"] = it }
                command.query?.let { base["query"] = it }
                command.title?.let { base["title"] = it }
            }
            is AgentCommand.Ban -> {
                base["action"] = command.action
                base["kind"] = command.kind
                base["target"] = command.target
            }
            is AgentCommand.Communicate -> {
                base["recipient"] = command.recipient
                command.message?.let { base["message"] = it }
                command.app?.let { base["app"] = it }
                base["kind"] = command.kind.name
            }
            is AgentCommand.Notifications -> {
                base["action"] = command.action
                command.target?.let { base["recipient"] = it }
                command.replyText?.let { base["message"] = it }
            }
            is AgentCommand.Open -> {
                base["action"] = "open"
                base["name"] = command.name
            }
            is AgentCommand.Close -> {
                base["action"] = "close"
                base["name"] = command.name
            }
            is AgentCommand.Explore -> base["mode"] = command.mode
            is AgentCommand.Select -> command.label?.let { base["label"] = it }
            is AgentCommand.ElementAction -> {
                base["verb"] = command.verb
                base["label"] = command.label
            }
            is AgentCommand.Type -> {
                command.text?.let { base["text"] = it }
                base["replace"] = command.replace
                command.field?.let { base["field"] = it }
            }
            is AgentCommand.AppSearch -> base["query"] = command.query
            is AgentCommand.Swipe -> {
                base["navKind"] = "swipe"
                base["direction"] = command.direction
            }
            is AgentCommand.Scroll -> {
                base["navKind"] = "scroll"
                base["direction"] = command.direction
                base["small"] = command.small
            }
            AgentCommand.Submit -> base["navKind"] = "submit"
            AgentCommand.Back -> base["navKind"] = "back"
            AgentCommand.Home -> base["navKind"] = "home"
            is AgentCommand.Search -> {
                base["queryKind"] = "search"
                command.query?.let { base["query"] = it }
            }
            is AgentCommand.Gemini -> {
                base["queryKind"] = "gemini"
                command.query?.let { base["query"] = it }
            }
            is AgentCommand.ReadFrom -> {
                base["readKind"] = "from"
                base["target"] = command.target
            }
            is AgentCommand.ReadChoice -> {
                base["readKind"] = "choice"
                base["number"] = command.number
            }
            AgentCommand.Read -> base["readKind"] = "read"
            AgentCommand.ReadMore -> base["readKind"] = "more"
            AgentCommand.Repeat -> base["readKind"] = "repeat"
            is AgentCommand.Goal -> {
                base["objective"] = command.objective
                command.targetLabel?.let { base["targetLabel"] = it }
                command.scrollDirection?.let { base["scrollDirection"] = it }
                base["maxSteps"] = command.maxSteps
            }
            is AgentCommand.Alias -> {
                base["action"] = command.action
                base["alias"] = command.alias
                command.target?.let { base["target"] = it }
            }
            is AgentCommand.Utility -> base["name"] = command.name
            is AgentCommand.Clarify -> base["question"] = command.question
            is AgentCommand.MessagingRule -> {
                base["kind"] = command.kind; base["target"] = command.target
                command.app?.let { base["app"] = it }; command.text?.let { base["text"] = it }
                command.timeSpec?.let { base["timeSpec"] = it }; command.secondTarget?.let { base["secondTarget"] = it }
            }
            is AgentCommand.RecurringTask -> {
                base["action"] = command.action; base["task"] = command.task
                command.schedule?.let { base["schedule"] = it }; command.trigger?.let { base["trigger"] = it }
            }
            is AgentCommand.AppUiOp -> {
                base["action"] = command.action
                command.target?.let { base["target"] = it }; command.app?.let { base["app"] = it }
                command.content?.let { base["content"] = it }; command.field?.let { base["field"] = it }
            }
            is AgentCommand.SystemSetting -> {
                base["action"] = command.action; base["target"] = command.target
                command.state?.let { base["state"] = it }; command.value?.let { base["value"] = it }
                command.until?.let { base["until"] = it }
            }
            is AgentCommand.AgentControlOp -> {
                base["action"] = command.action
                command.target?.let { base["target"] = it }; command.detail?.let { base["detail"] = it }
            }
            is AgentCommand.CalendarOp -> {
                base["action"] = command.action
                command.title?.let { base["title"] = it }; command.dateSpec?.let { base["dateSpec"] = it }
                command.timeSpec?.let { base["timeSpec"] = it }
            }
            is AgentCommand.ListOp -> {
                base["action"] = command.action; base["listName"] = command.listName
                command.item?.let { base["item"] = it }
            }
            is AgentCommand.MediaOp -> {
                base["action"] = command.action
                command.target?.let { base["target"] = it }; command.app?.let { base["app"] = it }
                command.detail?.let { base["detail"] = it }; command.count?.let { base["count"] = it }
            }
            is AgentCommand.WebMonitorOp -> {
                base["action"] = command.action; base["queryOrUrl"] = command.queryOrUrl
                command.target?.let { base["target"] = it }; command.detail?.let { base["detail"] = it }
            }
            is AgentCommand.FinanceOp -> {
                base["action"] = command.action
                command.amount?.let { base["amount"] = it }; command.categoryOrSource?.let { base["categoryOrSource"] = it }
                command.timeframe?.let { base["timeframe"] = it }
            }
            is AgentCommand.WellbeingOp -> {
                base["action"] = command.action
                command.target?.let { base["target"] = it }; command.durationOrTime?.let { base["durationOrTime"] = it }
            }
            else -> {}
        }
        return base
    }
}
