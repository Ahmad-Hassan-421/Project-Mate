package dev.mate.assistant

import android.app.KeyguardManager
import android.content.Context
import dev.mate.commands.*
import dev.mate.dag.*
import dev.mate.tools.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.sync.Mutex
import java.util.UUID

enum class ExecutionState {
    IDLE, UNDERSTANDING, LISTENING_FOR_QUERY, LAUNCHING_TARGET_APP, FOCUSING_INPUT,
    ENTERING_TEXT, SUBMITTING, WAITING_FOR_RESPONSE, READING_RESPONSE, RUNNING,
    COMPLETED, CANCELLED, FAILED, AWAITING_INPUT
}
internal data class PendingInput(val kind: String, val pkg: Set<String>, val expires: Long, val controller: QueryController? = null, val owner: String? = null, val verb: String = "click")

class ActionOrchestrator(private val app: MateApp) {
    val state = MutableStateFlow(ExecutionState.IDLE)
    val description = MutableStateFlow("")
    private val lock = Mutex()
    private val communication = CommunicationActions(app)
    internal val memory get() = app.memoryEngine.workingContext.session
    private var memoryThread: String? = null
    private val tasksExecutor by lazy { TasksExecutor(app) }
    private val deviceControl by lazy { DeviceControlExecutor(app) }
    private val bannedManager by lazy { BannedPeopleManager(app) }
    internal val subagentRegistry = SubagentRegistry()
    private val dagStore by lazy { RoomDagStoreAdapter(app) }
    internal val dagEngine by lazy {
        DagExecutionEngine(
            store = dagStore,
            toolRegistry = app.auton.toolRegistry,
            subagentRegistry = subagentRegistry,
            notifyCallback = { title, message ->
                ReminderScheduler.notifyUser(app, (System.currentTimeMillis() % 100_000).toInt(), title, message)
            },
            approvalGate = { node, resolvedParams, ctx ->
                evaluateDagNodeApproval(node, resolvedParams, ctx)
            }
        )
    }
    @Volatile private var toolsRegistered = false
    private val toolCallbacks = object : ToolHostCallbacks {
        override fun androidContext(ctx: ToolExecutionContext): Context =
            (ctx.extras["androidContext"] as? Context) ?: app
        override fun engine(): AccessibilityEngine = this@ActionOrchestrator.engine()
        override fun openSlot(kind: String, pkg: Set<String>, controller: QueryController?, verb: String) =
            slot(kind, pkg, controller, verb)
        override fun stageAppChoices(candidates: List<LaunchableApp>, controls: MateControls) {
            appChoices = candidates.take(12)
            appChoiceUntil = android.os.SystemClock.elapsedRealtime() + 30000
            controls.assistantPanel.choose("Choose an app", appChoices.map { it.label }) { index ->
                controls.runPanelCommand("select " + (index + 1))
            }
        }
        override fun continueReading(more: Boolean): Reply {
            engine().root(setOf(readingPackage))
            check(readingLines.isNotEmpty()) { "There is no current reading to continue." }
            if (more) {
                val next = readingLines.drop(readOffset).take(app.preferences.lines)
                check(next.isNotEmpty()) { "No more captured lines are available." }
                readOffset += next.size
                lastRead = next.joinToString("\n")
            }
            return Reply(lastRead)
        }
        override fun handleAlias(context: Context, command: AgentCommand.Alias): Reply =
            this@ActionOrchestrator.handleAlias(context, command)
        override fun recentApp(nowMs: Long): String? = memory.recentApp(nowMs)
        override suspend fun updatePhase(next: ExecutionState, message: String) = phase(next, message)
        override suspend fun handleUtilityCommand(command: AgentCommand.Utility): Reply = when (command.name) {
            "where" -> engine().service.explorer.where()
            "undo" -> {
                val uiUndo = runCatching { engine().service.contextualTasks.undo() }.getOrNull()
                if (uiUndo != null && uiUndo.completed) uiUndo else app.autonomy.undoLastReversible()
            }
            "bookmark" -> app.reader.savePosition()
            "resume" -> app.reader.resumePosition()
            else -> Reply("That assistant command is unavailable here.", false)
        }
    }
    private fun ensureToolsRegistered() {
        if (toolsRegistered) return
        synchronized(this) {
            if (!toolsRegistered) {
                MateToolRegistrar.registerAll(
                    registry = app.auton.toolRegistry,
                    app = app,
                    host = toolCallbacks,
                    communication = communication,
                    tasksExecutor = tasksExecutor,
                    deviceControl = deviceControl,
                    bannedManager = bannedManager
                )
                MateSubagents.registerAll(app, subagentRegistry, app.auton.toolRegistry)
                app.network.connectors.registerBuiltInNetworkTools()
                toolsRegistered = true
            }
        }
    }
    private var preview = ""
    private var plan = ""
    private val lifetime = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var currentRequest: String? = null
    private var running: Job? = null
    @Volatile private var cancelling = false
    private var pending: PendingInput? = null
    private var pausedDagGraphId: String? = null
    @Volatile private var runningScheduled = false
    private var appChoices = emptyList<LaunchableApp>()
    private var appChoiceUntil = 0L
    private val choosingApp get() = appChoices.isNotEmpty() && android.os.SystemClock.elapsedRealtime() < appChoiceUntil
    internal val reading get() = app.reader.running
    val awaitingInput get() = (pending != null && android.os.SystemClock.elapsedRealtime() < pending!!.expires) || MateControls.active?.explorer?.awaitingChoice == true ||
        MateControls.active?.contextualTasks?.awaitingField == true || app.reader.awaitingChoice || choosingApp
    private var readingPackage = ""
    private var readingSource = ""
    private var readingLines = emptyList<String>()
    private var readOffset = 0
    private var lastRead = ""
    private fun privatePayload(command: AgentCommand): Boolean = when (command) {
        is AgentCommand.Clarify -> true
        is AgentCommand.Communicate, is AgentCommand.Utility, is AgentCommand.Type, is AgentCommand.AppSearch, is AgentCommand.ReadFrom, is AgentCommand.ReadChoice, is AgentCommand.Open, is AgentCommand.Search, is AgentCommand.Gemini, is AgentCommand.Select, is AgentCommand.ElementAction, is AgentCommand.Explore, is AgentCommand.Note, is AgentCommand.Reminder, is AgentCommand.ScheduledChain, is AgentCommand.ScheduledBatch, is AgentCommand.Ban, is AgentCommand.Notifications, is AgentCommand.Alias, is AgentCommand.Goal, is AgentCommand.CloudQuery, is AgentCommand.Unknown -> true
        is AgentCommand.Compound -> command.actions.any(::privatePayload)
        else -> false
    }
    private val dao get() = app.store.exchanges()

    internal fun clearSensitiveState() {
        cancel()
        app.memoryEngine.workingContext.clear()
        MateNotificationListener.clear()
        readingPackage = ""
        readingLines = emptyList()
        lastRead = ""
        readingSource = ""
        app.reader.clearPrivateState()
        app.diagnostics.clearPrivateState()
        MateControls.active?.clearPendingReview()
        MateControls.active?.contextualTasks?.forgetEdit()
        MateControls.active?.explorer?.hide()
    }

    fun cancel() {
        val waiting = pending
        cancelling = true
        preview = ""
        plan = ""
        pending = null
        pausedDagGraphId = null
        appChoices = emptyList()
        app.reader.stop(resumeVoice = false)
        MateControls.active?.contextualTasks?.clear()
        MateControls.active?.assistantPanel?.dismissTemporary()
        waiting?.owner?.let { id -> lifetime.launch { dao.finish(id, "Cancelled.", false, "Cancelled", "") } }
        running?.cancel(CancellationException("Stopped by user"))
        MateControls.active?.showExecution(null)
        state.value = ExecutionState.CANCELLED
        description.value = "Stopped"
        app.speaker.stop()
        MateControls.active?.explorer?.cancel()
    }
    private fun update(next: ExecutionState, message: String) {
        state.value = next
        description.value = if (app.preferences.privacyMode) next.name.replace('_', ' ').lowercase().replaceFirstChar { it.uppercase() } else message
        if (BroVoiceService.active != null && app.diagnostics.transcript.value.heard.isNotBlank())
            app.diagnostics.display("Command", action = message)
        else MateControls.active?.showExecution(message)
    }
    fun rememberReading(source: String, pkg: String, lines: List<String>) {
        readingSource = source
        readingPackage = pkg
        readingLines = lines.take(50)
        readOffset = app.preferences.lines.coerceAtMost(lines.size)
        lastRead = lines.take(readOffset).joinToString("\n")
    }
    internal suspend fun phase(next: ExecutionState, message: String) {
        update(next, message)
        currentRequest?.let { id ->
            dao.step(ExecutionStep(requestId = id, action = next.name,
                targetPackage = MateControls.active?.currentPackage().orEmpty(),
                status = "Attempted", createdAt = System.currentTimeMillis()))
        }
    }
    private fun engine(): AccessibilityEngine = AccessibilityEngine(MateControls.active ?: error("Enable Mate screen controls first."))
    private fun slot(kind: String, pkg: Set<String>, controller: QueryController? = null, verb: String = "click") {
        preview = when (kind) {
            "submit" -> "I will submit the prepared question and read the available answer."
            "query" -> "I will enter your question in the selected app."
            "dictation" -> "I will type your text into the verified active field."
            else -> "I will select the verified control after you identify it."
        }
        val waiting = PendingInput(kind, pkg, android.os.SystemClock.elapsedRealtime() + 30000, controller, currentRequest,verb)
        pending = waiting
        lifetime.launch {
            delay(30000)
            if (pending === waiting) {
                pending = null
                waiting.owner?.let { dao.finish(it, "Input timed out. Start the command again.", false, "Timed out", "") }
                state.value = ExecutionState.FAILED
                description.value = "Input timed out"
            }
        }
        update(ExecutionState.AWAITING_INPUT, "Waiting for " + if (kind == "select") "an element name" else "dictation")
    }
    suspend fun run(context: Context, thread: String, raw: String, requestId: String = UUID.randomUUID().toString(), fromVoice: Boolean = false): String {
        val preferences = app.preferences
        val quickParsed = AgentParser.parseMatched(raw, preferences.fuzzyEnabled, preferences.matchThreshold.toDouble(), preferences.matchMargin.toDouble())
        if (quickParsed is AgentCommand.Facts && quickParsed.command == Command.SLEEP) {
            BroVoiceService.active?.sleepAfterReply() ?: cancel()
            return "Voice activation off."
        }
        if (quickParsed == AgentCommand.Stop || quickParsed == AgentCommand.StopReading) { cancel(); return "Stopped." }
        if (quickParsed == AgentCommand.Utility("preview")) {
            return when {
                plan.isNotBlank() -> plan
                awaitingInput -> preview.ifBlank { "I’m waiting for you to choose a verified option." }
                else -> "There is no staged action to preview."
            }
        }
        if (quickParsed == AgentCommand.Utility("heard")) return app.diagnostics.previousTranscript.takeIf(String::isNotBlank)?.let { "I heard: $it" }
            ?: "No previous transcript is available."
        if (quickParsed == AgentCommand.Utility("why")) return app.diagnostics.previousFailure.ifBlank { "No recent failure is available." }
        if (quickParsed == AgentCommand.Utility("pause")) {
            val service = BroVoiceService.active
            if (service != null) service.pause() else cancel()
            return if (service == null) "Current tasks stopped. Voice activation is off." else "Paused. Resume from Mate."
        }
        dao.find(requestId)?.let { return it.answer }
        if (!lock.tryLock()) {
            if (!cancelling || withTimeoutOrNull(1500) { lock.lock(); true } != true)
                return "A task is already running. Say stop or use Stop task first."
        }
        cancelling = false
        try {
            return withContext(Dispatchers.Main.immediate) {
                if (app.reader.running) app.reader.stop(resumeVoice = false)
                running = currentCoroutineContext()[Job]
                val currentPkg = MateControls.active?.currentPackage().orEmpty()
                if (memoryThread != thread) {
                    app.memoryEngine.workingContext.switchThread(thread)
                    memoryThread = thread
                }
                if (!preferences.privacyMode) {
                    app.memoryEngine.workingContext.updateScreen(currentPkg)
                }
                ensureToolsRegistered()
                val autonPlan = if (awaitingInput) {
                    AutonV2Plan(
                        command = quickParsed,
                        resolvedInput = raw,
                        thought = AutonThought(
                            model = AutonReasonerV2.MODEL_NAME,
                            intentSummary = quickParsed.javaClass.simpleName,
                            planSteps = listOf("Await input")
                        ),
                        tier = 1
                    )
                } else {
                    app.auton.plan(raw, currentPkg, memory)
                }
                val parsed = autonPlan.command
                val effectiveRaw = autonPlan.resolvedInput
                app.diagnostics.note("${AutonReasonerV2.MODEL_NAME} (Tier ${autonPlan.tier}) parsed " + parsed.javaClass.simpleName)
                currentRequest = requestId
                val isPayload = awaitingInput
                val displayCommand = when {
                    preferences.privacyMode || isPayload -> "User-directed ${parsed.javaClass.simpleName}"
                    parsed is AgentCommand.ScheduledChain -> raw.take(800)
                    privatePayload(parsed) -> "User-directed ${parsed.javaClass.simpleName}"
                    else -> raw.take(300)
                }
                dao.record(Exchange(requestId, thread, System.currentTimeMillis(), displayCommand, "Running…",
                    if (parsed is AgentCommand.Facts) parsed.command.title else parsed.javaClass.simpleName, false, "Running"))
                if (!preferences.privacyMode && !isPayload) {
                    dao.step(ExecutionStep(
                        requestId = requestId,
                        action = AutonReasonerV2.MODEL_NAME,
                        targetPackage = currentPkg,
                        status = autonPlan.thought.summaryText(),
                        createdAt = System.currentTimeMillis()
                    ))
                }
                try {
                    update(ExecutionState.UNDERSTANDING, "Auton 2.0 thinking…")
                    val result = withTimeout(100000) {
                        val waiting = pending
                        val number = when (parsed) {
                            is AgentCommand.Select -> parsed.label?.let(::spokenNumber)
                            is AgentCommand.Unknown -> spokenNumber(raw)
                            else -> null
                        }
                        val controls = MateControls.active
                        val primary = if (number != null && choosingApp) {
                            val selected = appChoices.getOrNull(number - 1)
                            if (selected == null) Reply("Choose a number from the current app list.", false)
                            else {
                                appChoices = emptyList()
                                controls?.assistantPanel?.closeChoice()
                                InstalledApps(context).open(selected.packageName)
                            }
                        } else if (number != null && controls?.contextualTasks?.awaitingField == true) {
                            controls.contextualTasks.type(AgentCommand.Type(null, field = number.toString()))
                        } else if (number != null && app.reader.awaitingChoice) {
                            app.reader.choose(number)
                        } else if(waiting?.kind=="select" && parsed !is AgentCommand.Select && parsed !is AgentCommand.Unknown) {
                            pending=null
                            pausedDagGraphId = null
                            waiting.owner?.let { dao.finish(it,"Selection superseded.",false,"Cancelled","") }
                            MateControls.active?.explorer?.cancel()
                            perform(context,parsed,requestId,fromVoice,thread)
                        } else if (waiting != null && android.os.SystemClock.elapsedRealtime() < waiting.expires &&
                            !(parsed is AgentCommand.Facts && parsed.command == Command.SLEEP)) {
                            consume(waiting, effectiveRaw, parsed)
                        } else {
                            pending = null
                            val resolved = if (parsed is AgentCommand.Unknown && (
                                    (number != null && controls?.explorer?.visibleNumbers == true) ||
                                    controls?.explorer?.awaitingChoice == true ||
                                    (controls?.explorer?.hasContext == true && controls.explorer.canMatch(effectiveRaw.trim()))
                                )) AgentCommand.Select(effectiveRaw.trim()) else parsed
                            if (resolved !== parsed || autonPlan.tier == 1) {
                                perform(context, resolved, requestId, fromVoice, thread)
                            } else {
                                performPlan(context, autonPlan, requestId, fromVoice, thread)
                            }
                        }
                        val pausedId = pausedDagGraphId
                        if (primary.completed && !awaitingInput && pausedId != null) {
                            pausedDagGraphId = null
                            val ctx = buildToolContext(context, requestId, fromVoice, thread)
                            val resumed = dagEngine.resumeGraph(pausedId, ctx) { node ->
                                prepareUiNode(node)
                            }
                            Reply(resumed.summary, resumed.status == DagGraphStatus.SUCCEEDED)
                        } else primary
                    }
                    val status = when { result.body == WAITING -> "Awaiting confirmation"; awaitingInput -> "Awaiting input"; result.completed -> "Completed"; result.dispatched -> "Unverified"; else -> "Failed" }
                    dao.finish(requestId, if(preferences.privacyMode || parsed is AgentCommand.Communicate || parsed is AgentCommand.Utility || parsed is AgentCommand.Select || parsed is AgentCommand.ReadFrom || parsed is AgentCommand.ReadChoice || parsed is AgentCommand.AppSearch || parsed is AgentCommand.ElementAction || parsed is AgentCommand.Explore || parsed is AgentCommand.Unknown || (parsed is AgentCommand.Compound && privatePayload(parsed))) "Screen task: $status." else if (parsed in listOf(AgentCommand.Read, AgentCommand.ReadMore, AgentCommand.Repeat) || (readingLines.isNotEmpty() && result.body.startsWith(readingSource))) "Read available screen response." else result.body,
                        result.completed, status, MateControls.active?.currentPackage().orEmpty())
                    if (!result.completed) app.diagnostics.fail(if (preferences.privacyMode || privatePayload(parsed)) safeFailure(parsed, result.body) else result.body)
                    app.auton.learnOutcome(raw, effectiveRaw, parsed, currentPkg, result.completed, result.body)
                    if (!preferences.privacyMode && !isPayload) {
                        app.memoryEngine.workingContext.recordObservation(parsed.javaClass.simpleName, result.body)
                        app.memoryEngine.captureFromUtterance(raw, result.body, requestId, result.completed)
                    }
                    update(if(awaitingInput) ExecutionState.AWAITING_INPUT else if (result.completed) ExecutionState.COMPLETED else ExecutionState.FAILED, result.body.take(90))
                    result.body
                } catch (cancel: CancellationException) {
                    pending = null
                    withContext(NonCancellable) { dao.finish(requestId, if (cancel is TimeoutCancellationException) "Timed out waiting for a verified result." else "Cancelled. An already-dispatched action may have taken effect.", false, if (cancel is TimeoutCancellationException) "Timed out" else "Cancelled", "") }
                    state.value = if (cancel is TimeoutCancellationException) ExecutionState.FAILED else ExecutionState.CANCELLED
                    if (cancel is TimeoutCancellationException) "The app did not expose a verified result before the timeout." else throw cancel
                } catch (error: Exception) {
                    pending = null
                    val message = error.message?.take(240) ?: "This action is unavailable."
                    app.diagnostics.fail(if (preferences.privacyMode || privatePayload(parsed)) safeFailure(parsed, message) else message)
                    runCatching { app.auton.learnOutcome(raw, effectiveRaw, parsed, currentPkg, false, message) }
                    dao.finish(requestId, if(preferences.privacyMode || privatePayload(parsed)) "Screen task failed." else message, false, "Failed", MateControls.active?.currentPackage().orEmpty())
                    state.value = ExecutionState.FAILED
                    message
                } finally {
                    app.auton.finishThinking()
                    running = null
                    cancelling = false
                    plan = ""
                    currentRequest = null
                    MateControls.active?.showExecution(null)
                }
            }
        } finally { lock.unlock() }
    }
    private suspend fun consume(waiting: PendingInput, raw: String, parsed: AgentCommand): Reply {
        val e = engine()
        e.root(waiting.pkg)
        if (parsed is AgentCommand.Type && parsed.text == null && waiting.controller != null) {
            waiting.owner?.let { dao.finish(it, "Input received.", true, "Completed", waiting.pkg.firstOrNull().orEmpty()) }
            slot("query", waiting.pkg, waiting.controller)
            return Reply("Say your question.")
        }
        if (waiting.kind == "select") {
            pending = null
            waiting.owner?.let { dao.finish(it, "Input received.", true, "Completed", waiting.pkg.firstOrNull().orEmpty()) }
            val result=e.service.explorer.select((parsed as? AgentCommand.Select)?.label ?: raw.trim(),waiting.verb)
            if(e.service.explorer.awaitingChoice) slot("select",setOf(e.pkg()),verb=waiting.verb)
            return result
        }
        if (waiting.kind == "submit") {
            if (parsed != AgentCommand.Submit) return Reply("The query is ready. Say enter or stop.", false)
            pending = null
            waiting.owner?.let { dao.finish(it, "Input received.", true, "Completed", waiting.pkg.firstOrNull().orEmpty()) }
            update(ExecutionState.SUBMITTING, "Submitting query…")
            return waiting.controller!!.submit()
        }
        if (parsed == AgentCommand.Submit) return Reply("There is no completed question to submit yet.", false)
        val text = (parsed as? AgentCommand.Type)?.text ?: raw
        if (waiting.controller != null) {
            update(ExecutionState.ENTERING_TEXT, "Entering question…")
            waiting.controller.enter(text)
            waiting.owner?.let { dao.finish(it, "Input received.", true, "Completed", waiting.pkg.firstOrNull().orEmpty()) }
            if (!app.preferences.autoSubmit) {
                slot("submit", waiting.pkg, waiting.controller)
                return Reply("Question entered. Say enter to submit.")
            }
            pending = null
            update(ExecutionState.WAITING_FOR_RESPONSE, "Waiting for response…")
            return waiting.controller.submit()
        }
        pending = null
        waiting.owner?.let { dao.finish(it, "Input received.", true, "Completed", waiting.pkg.firstOrNull().orEmpty()) }
        update(ExecutionState.ENTERING_TEXT, "Entering dictated text…")
        return e.type(text, false, waiting.pkg)
    }
    private fun safeFailure(command: AgentCommand, detail: String): String = when {
        command is AgentCommand.Unknown -> "The instruction did not match a supported command."
        detail.contains("screen changed", true) || detail.contains("foreground app changed", true) -> "The screen changed before the action could finish."
        detail.contains("no accessible", true) -> "The requested accessible control was unavailable."
        detail.contains("not allowed", true) || detail.contains("protected", true) -> "Android or Mate blocked the action on that screen."
        command is AgentCommand.Communicate -> "The communication action did not complete. Check recipient, permission, and app status."
        else -> "The last ${command.javaClass.simpleName.lowercase()} action did not produce a verified result."
    }

    internal suspend fun executeScheduledChain(context: Context, chain: ScheduledChainEntity): Reply {
        val parsed = ScheduledPayload.decode(chain.stepsRaw)
        if (parsed.isEmpty() || parsed.any { !ScheduledPayload.isSupported(it) }) {
            return Reply("Scheduled chain contains an unsupported step.", false)
        }
        val needsUi = parsed.any { cmd ->
            cmd !is AgentCommand.Facts && cmd !is AgentCommand.Calculate &&
                cmd !is AgentCommand.Note && cmd !is AgentCommand.Ban &&
                cmd !is AgentCommand.DeviceControl && cmd !is AgentCommand.Notifications
        }
        if (needsUi && MateControls.active == null) {
            return Reply("Turn on Mate Accessibility Controls in Android Settings so scheduled app tasks can run.", false)
        }
        if (!lock.tryLock()) {
            if (withTimeoutOrNull(2500) { lock.lock(); true } != true)
                return Reply("Another task was busy when scheduled chain fired.", false)
        }
        try {
            return withContext(Dispatchers.Main.immediate) {
                val reqId = UUID.randomUUID().toString()
                currentRequest = reqId
                dao.record(
                    Exchange(
                        reqId,
                        "scheduled-chains",
                        System.currentTimeMillis(),
                        if (app.preferences.privacyMode) "Scheduled chain" else chain.title.take(300),
                        "Running…",
                        "ScheduledChain",
                        false,
                        "Running"
                    )
                )
                val returnPkg = if (needsUi && context !is android.app.Activity) {
                    MateControls.active?.captureForegroundAppBeforeSchedule()
                } else {
                    null
                }
                runningScheduled = true
                val ctx = buildToolContext(context, reqId, false, "scheduled-chains")
                val existingGraph = dagStore.loadGraph("chain-${chain.id}")
                val dagRes = if (existingGraph != null && existingGraph.status != DagGraphStatus.SUCCEEDED) {
                    dagEngine.resumeGraph(existingGraph.graphId, ctx) { node -> prepareUiNode(node) }
                } else {
                    val graph = DagBuilder.fromCommands(
                        graphId = "chain-${chain.id}-${System.currentTimeMillis()}",
                        title = chain.title,
                        commands = parsed,
                        reasonerV2 = app.auton.reasonerV2,
                        registry = app.auton.toolRegistry
                    )
                    dagEngine.submitAndRun(graph, ctx) { node -> prepareUiNode(node) }
                }
                enqueueApprovalIfNeeded(dagRes)
                if (dagRes.needsUnlock || dagRes.awaitingApprovalNodeId != null) {
                    ReminderScheduler.hasWaitingChains = true
                }
                val reply = Reply(dagRes.summary, dagRes.status == DagGraphStatus.SUCCEEDED)
                runningScheduled = false
                if (needsUi && context !is android.app.Activity && MateControls.active != null) {
                    delay(300)
                    MateControls.active?.returnToPreviousApp(returnPkg)
                }
                dao.finish(
                    reqId,
                    if (app.preferences.privacyMode) "Scheduled chain completed=${reply.completed}" else reply.body,
                    reply.completed,
                    if (reply.completed) "Completed" else "Failed",
                    MateControls.active?.currentPackage().orEmpty()
                )
                app.auton.learnOutcome(chain.title, chain.title, AgentCommand.Compound(parsed), MateControls.active?.currentPackage().orEmpty(), reply.completed, reply.body)
                reply
            }
        } finally {
            runningScheduled = false
            currentRequest = null
            lock.unlock()
        }
    }

    internal suspend fun executeRoutineSteps(context: Context, steps: List<AgentCommand>, thread: String): Reply {
        ensureToolsRegistered()
        val stepId = currentRequest ?: UUID.randomUUID().toString()
        val graph = DagBuilder.fromCommands(
            graphId = "routine-$stepId-${System.currentTimeMillis()}",
            title = "Routine",
            commands = steps,
            reasonerV2 = app.auton.reasonerV2,
            registry = app.auton.toolRegistry
        )
        val ctx = buildToolContext(context, stepId, false, thread)
        val res = dagEngine.submitAndRun(graph, ctx) { node -> prepareUiNode(node) }
        enqueueApprovalIfNeeded(res)
        if (res.awaitingInput) pausedDagGraphId = graph.graphId
        return Reply(res.summary, res.status == DagGraphStatus.SUCCEEDED)
    }

    private suspend fun evaluateDagNodeApproval(
        node: DagNodeSpec,
        resolvedParams: Map<String, Any?>,
        ctx: ToolExecutionContext
    ): Boolean {
        val rawId = node.toolOrSubagentId
        val tool = if (rawId.startsWith("cap:")) {
            app.auton.toolRegistry.findByCapability(rawId.removePrefix("cap:"), allowUiFallback = true, allowNetwork = ctx.allowNetwork).firstOrNull()
        } else {
            app.auton.toolRegistry.get(rawId)
        } ?: return true
        val tier = tool.riskTier
        if (tier == RiskTier.T0 || tier == RiskTier.T1) return true
        if (ctx.scheduledRunId != null && tier == RiskTier.T2) return true
        val recipient = resolvedParams["recipient"]?.toString()?.takeIf { it.isNotBlank() }
        val scope = if (recipient != null) "recipient:$recipient" else "*"
        return app.autonomy.evaluateTool(tool.id, tier, scope).canAutoExecute
    }

    private suspend fun enqueueApprovalIfNeeded(res: DagExecutionResult) {
        val pendingId = res.awaitingApprovalNodeId ?: return
        val pendingNode = dagStore.loadGraph(res.graphId)?.nodes?.firstOrNull { it.id == pendingId } ?: return
        val resolvedId = if (pendingNode.toolOrSubagentId.startsWith("cap:")) {
            app.auton.toolRegistry.findByCapability(pendingNode.toolOrSubagentId.removePrefix("cap:")).firstOrNull()?.id
                ?: pendingNode.toolOrSubagentId
        } else pendingNode.toolOrSubagentId
        val tool = app.auton.toolRegistry.get(resolvedId)
        val tier = tool?.riskTier ?: RiskTier.T2
        val paramsMap = JsonCodec.parseObject(pendingNode.inputTemplateJson).getOrNull().orEmpty()
        val recipient = paramsMap["recipient"]?.toString()?.takeIf { it.isNotBlank() }
        val scopeSuggestion = if (recipient != null) "recipient:$recipient" else "*"
        app.autonomy.enqueueApproval(
            graphId = res.graphId,
            nodeId = pendingNode.id,
            toolId = resolvedId,
            riskTier = tier,
            title = pendingNode.title,
            summary = res.summary,
            paramsJson = pendingNode.inputTemplateJson,
            scopeSuggestion = scopeSuggestion
        )
    }

    internal suspend fun resolveDagApproval(graphId: String, nodeId: String, approved: Boolean): DagExecutionResult? {
        ensureToolsRegistered()
        val ctx = buildToolContext(app, graphId, false, "approval-resume")
        return if (approved) {
            dagEngine.resumeGraph(graphId, ctx, approvedNodeIds = setOf(nodeId)) { node -> prepareUiNode(node) }
        } else {
            dagEngine.resumeGraph(graphId, ctx, rejectedNodeIds = setOf(nodeId)) { node -> prepareUiNode(node) }
        }
    }

    internal suspend fun resumePendingDagGraphs(context: Context) {
        ensureToolsRegistered()
        val locked = app.getSystemService(KeyguardManager::class.java)?.isDeviceLocked == true
        if (locked) return
        val pendingGraphs = app.tasksStore.tasks().incompleteGraphs()
            .filter { it.scheduledChainId == null && it.status == DagGraphStatus.PAUSED_UNLOCK.name }
        for (g in pendingGraphs) {
            val ctx = buildToolContext(context, g.graphId, false, "dag-resume")
            dagEngine.resumeGraph(g.graphId, ctx) { node -> prepareUiNode(node) }
        }
    }

    private suspend fun prepareUiNode(node: DagNodeSpec) {
        if (node.toolOrSubagentId != "app.launch") {
            delay(300)
            MateControls.active?.explorer?.understanding?.invalidate()
        }
        update(ExecutionState.RUNNING, node.title)
    }

    private suspend fun executeDagCommands(
        context: Context,
        actions: List<AgentCommand>,
        id: String,
        fromVoice: Boolean,
        thread: String
    ): Reply {
        ensureToolsRegistered()
        val graph = DagBuilder.fromCommands(
            graphId = "cmd-$id",
            title = "Workflow (${actions.size} steps)",
            commands = actions,
            reasonerV2 = app.auton.reasonerV2,
            registry = app.auton.toolRegistry
        )
        val ctx = buildToolContext(context, id, fromVoice, thread)
        val res = dagEngine.submitAndRun(graph, ctx) { node -> prepareUiNode(node) }
        enqueueApprovalIfNeeded(res)
        if (res.awaitingInput) pausedDagGraphId = graph.graphId
        return Reply(res.summary, res.status == DagGraphStatus.SUCCEEDED)
    }

    private val selfAuditingTools = setOf(
        "tasks.note", "tasks.reminder", "guard.ban", "comms.notification_reply", "comms.whatsapp"
    )

    private suspend fun recordUnifiedToolAudit(outcome: AutonV2Outcome, fallbackToolId: String?, ctx: ToolExecutionContext) {
        val usedToolId = outcome.trace.lastOrNull { !it.toolId.isNullOrBlank() }?.toolId ?: fallbackToolId ?: return
        if (usedToolId in selfAuditingTools || usedToolId.startsWith("mcp.")) return
        val tool = app.auton.toolRegistry.get(usedToolId) ?: return
        app.autonomy.recordAudit(
            toolId = tool.id,
            actionSummary = "${tool.name}: ${outcome.output.take(120)}",
            riskTier = tool.riskTier.name,
            policyDecision = if (ctx.extras["dagApproved"] == true) "APPROVED_ONCE" else "AUTO_ALLOW",
            outcomeStatus = if (outcome.success) "Completed" else "Failed"
        )
    }

    private suspend fun performPlan(
        context: Context,
        plan: AutonV2Plan,
        id: String,
        fromVoice: Boolean,
        thread: String
    ): Reply {
        ensureToolsRegistered()
        val ctx = buildToolContext(context, id, fromVoice, thread)
        val outcome = app.auton.executePlan(plan, ctx, memory)
        outcome.trace.forEach { step ->
            if (!app.preferences.privacyMode) {
                dao.step(
                    ExecutionStep(
                        requestId = id,
                        action = step.toolId ?: "Auton2.ReAct#${step.stepIndex}",
                        targetPackage = MateControls.active?.currentPackage().orEmpty(),
                        status = step.observation?.take(120) ?: step.thought.take(120),
                        createdAt = System.currentTimeMillis()
                    )
                )
            }
        }
        if (plan.command is AgentCommand.CloudQuery && !outcome.success && !ctx.allowNetwork) {
            return Reply(
                "Network access is disabled (${app.network.statusBadge()}). Enable Local LAN or Allowlisted Connectors in Settings, or say “tell me …” to use Gemini on your phone.",
                false
            )
        }
        recordUnifiedToolAudit(outcome, plan.preferredToolId, ctx)
        return Reply(outcome.output, outcome.success, outcome.dispatched)
    }

    private suspend fun buildToolContext(context: Context, id: String, fromVoice: Boolean, thread: String): ToolExecutionContext {
        val locked = app.getSystemService(KeyguardManager::class.java)?.isDeviceLocked == true
        val createdAt = dao.find(id)?.createdAt ?: System.currentTimeMillis()
        return ToolExecutionContext(
            threadId = thread,
            requestId = id,
            currentPackage = MateControls.active?.currentPackage().orEmpty(),
            privacyMode = app.preferences.privacyMode,
            isDeviceLocked = locked,
            fromVoice = fromVoice,
            recentApp = if (runningScheduled) null else memory.recentApp(System.currentTimeMillis()),
            scheduledRunId = id.takeIf { runningScheduled },
            allowNetwork = app.network.isNetworkEnabled(),
            extras = mapOf("androidContext" to context, "requestCreatedAt" to createdAt)
        )
    }

    private suspend fun perform(context: Context, command: AgentCommand, id: String, fromVoice: Boolean, thread: String = ""): Reply {
        ensureToolsRegistered()
        if (command is AgentCommand.Compound) return executeDagCommands(context, command.actions, id, fromVoice, thread)
        update(ExecutionState.RUNNING, if (command is AgentCommand.ScheduledChain) "Preparing scheduled command" else command.javaClass.simpleName)
        if (command !is AgentCommand.Utility && command !is AgentCommand.Explore)
            MateControls.active?.contextualTasks?.forgetEdit()
        val (toolId, capability) = app.auton.reasonerV2.mapCommandToTarget(command)
        val plan = AutonV2Plan(
            command = command,
            resolvedInput = command.javaClass.simpleName,
            thought = AutonThought(model = AutonReasonerV2.MODEL_NAME, intentSummary = command.javaClass.simpleName, planSteps = emptyList()),
            tier = 1,
            preferredToolId = toolId,
            preferredCapability = capability
        )
        val ctx = buildToolContext(context, id, fromVoice, thread)
        val outcome = app.auton.executePlan(plan, ctx, memory)
        recordUnifiedToolAudit(outcome, toolId, ctx)
        val result = Reply(outcome.output, outcome.success, outcome.dispatched)
        recordMemory(command, result)
        if(MateControls.active?.explorer?.awaitingChoice==true && pending==null) slot("select",setOf(engine().pkg()),verb=(command as? AgentCommand.ElementAction)?.verb ?: "click")
        dao.step(ExecutionStep(requestId = id, action = command.javaClass.simpleName,
            targetPackage = MateControls.active?.currentPackage().orEmpty(),
            status = if (result.completed) "Completed" else if (result.dispatched) "Unverified" else "Failed",
            createdAt = System.currentTimeMillis()))
        return result
    }

    private fun recordMemory(command: AgentCommand, result: Reply) {
        if (app.preferences.privacyMode || !result.completed) return
        val now = System.currentTimeMillis()
        when (command) {
            is AgentCommand.Open -> memory.recordApp(command.name, now)
            is AgentCommand.Communicate -> memory.recordContact(command.recipient, now)
            is AgentCommand.Search -> command.query?.let { memory.recordQuery(it, now) }
            is AgentCommand.Gemini -> command.query?.let { memory.recordQuery(it, now) }
            is AgentCommand.Select -> command.label?.let { memory.recordSelection(it, now) }
            is AgentCommand.Explore -> {
                val items = MateControls.active?.explorer?.understanding?.snapshot?.value?.elements
                    ?.filter { it.actionable && it.displayName != null }?.map { it.name }.orEmpty()
                if (items.isNotEmpty()) memory.recordScreenItems(items, now)
            }
            else -> {}
        }
    }

    private fun handleAlias(context: Context, command: AgentCommand.Alias): Reply {
        if (command.action == "app") {
            val targetName = command.target?.trim().orEmpty()
            val apps = InstalledApps(context)
            if (apps.blocked(targetName)) return Reply(AppAccessPolicy.denial, false)
            val matched = apps.resolve(targetName).singleOrNull()
                ?: return Reply("Specify one unique installed app to nickname.", false)
            return if (AppNicknameStore(context).save(matched.packageName, command.alias)) {
                Reply("Saved nickname “${command.alias}” for ${matched.label}.")
            } else {
                Reply("Could not save that app nickname.", false)
            }
        }
        val service = engine().service
        val screen = service.explorer.understanding.capture(true)
        val targetLabel = command.target ?: memory.lastSelectedLabel
            ?: return Reply("Name the button or control to alias.", false)
        val candidates = screen.elements.filter { it.actionable }.map { MatchCandidate(it.id, it.aliases, it.enabled, it.actionable) }
        val match = FuzzyMatchEngine.rank(targetLabel, candidates, app.preferences.fuzzyEnabled,
            app.preferences.matchThreshold.toDouble(), app.preferences.matchMargin.toDouble()).selected
            ?: return Reply("No unique control named “$targetLabel” was found on this screen.", false)
        val element = screen.elements.single { it.id == match.candidate.id }
        val saved = ScreenElementAliasResolver(context).save(element, command.alias)
        service.explorer.understanding.invalidate()
        return if (saved) Reply("Saved spoken alias “${command.alias}” for ${element.name}.")
        else Reply("This control has no stable ID to save an alias.", false)
    }
}
