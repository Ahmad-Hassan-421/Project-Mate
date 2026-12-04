package dev.mate.assistant

import android.content.Context
import dev.mate.commands.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.sync.Mutex
import java.time.Clock
import java.util.Locale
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
    internal val memory = SessionMemory()
    private var memoryThread: String? = null
    private val tasksExecutor by lazy { TasksExecutor(app) }
    private val deviceControl by lazy { DeviceControlExecutor(app) }
    private val bannedManager by lazy { BannedPeopleManager(app) }
    private val cloudGateway by lazy { OfflineCloudGateway(app) }
    private var preview = ""
    private var plan = ""
    private val lifetime = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var currentRequest: String? = null
    private var running: Job? = null
    @Volatile private var cancelling = false
    private var pending: PendingInput? = null
    private var remainingCompound: List<AgentCommand> = emptyList()
    private var compoundExpectedApp: String? = null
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
        memory.clear()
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
        remainingCompound = emptyList()
        compoundExpectedApp = null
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
                    memory.clear()
                    memoryThread = thread
                }
                val autonPlan = if (awaitingInput) {
                    AutonPlan(quickParsed, raw, AutonThought(intentSummary = quickParsed.javaClass.simpleName, planSteps = listOf("Await input")))
                } else {
                    app.auton.plan(raw, currentPkg, memory)
                }
                val parsed = autonPlan.command
                val effectiveRaw = autonPlan.resolvedInput
                app.diagnostics.note("Auton 1.0 parsed " + parsed.javaClass.simpleName)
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
                        action = AutonReasoner.MODEL_NAME,
                        targetPackage = currentPkg,
                        status = autonPlan.thought.summaryText(),
                        createdAt = System.currentTimeMillis()
                    ))
                }
                try {
                    update(ExecutionState.UNDERSTANDING, "Auton 1.0 thinking…")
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
                            remainingCompound = emptyList()
                            compoundExpectedApp = null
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
                            perform(context, resolved, requestId, fromVoice, thread)
                        }
                        if (primary.completed && !awaitingInput && remainingCompound.isNotEmpty()) {
                            val continuation = remainingCompound
                            val priorExpected = compoundExpectedApp
                            remainingCompound = emptyList()
                            compoundExpectedApp = null
                            runCompoundSteps(context, continuation, requestId, fromVoice, thread, priorExpected, primary)
                        } else primary
                    }
                    val status = when { result.body == WAITING -> "Awaiting confirmation"; awaitingInput -> "Awaiting input"; result.completed -> "Completed"; result.dispatched -> "Unverified"; else -> "Failed" }
                    dao.finish(requestId, if(preferences.privacyMode || parsed is AgentCommand.Communicate || parsed is AgentCommand.Utility || parsed is AgentCommand.Select || parsed is AgentCommand.ReadFrom || parsed is AgentCommand.ReadChoice || parsed is AgentCommand.AppSearch || parsed is AgentCommand.ElementAction || parsed is AgentCommand.Explore || parsed is AgentCommand.Unknown || (parsed is AgentCommand.Compound && privatePayload(parsed))) "Screen task: $status." else if (parsed in listOf(AgentCommand.Read, AgentCommand.ReadMore, AgentCommand.Repeat) || (readingLines.isNotEmpty() && result.body.startsWith(readingSource))) "Read available screen response." else result.body,
                        result.completed, status, MateControls.active?.currentPackage().orEmpty())
                    if (!result.completed) app.diagnostics.fail(if (preferences.privacyMode || privatePayload(parsed)) safeFailure(parsed, result.body) else result.body)
                    app.auton.learnOutcome(raw, effectiveRaw, parsed, currentPkg, result.completed, result.body)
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
                val reply = runCompoundSteps(context, parsed, reqId, false, "scheduled-chains")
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
        val stepId = currentRequest ?: UUID.randomUUID().toString()
        return runCompoundSteps(context, steps, stepId, false, thread)
    }

    private suspend fun runCompoundSteps(
        context: Context,
        actions: List<AgentCommand>,
        id: String,
        fromVoice: Boolean,
        thread: String,
        initialExpectedApp: String? = null,
        initialResult: Reply = Reply("No action.")
    ): Reply {
        var result = initialResult
        var expectedApp = initialExpectedApp
        for ((index, step) in actions.withIndex()) {
            plan = "Remaining actions: " + actions.drop(index).joinToString(", ") {
                when (it) {
                    is AgentCommand.Open -> if (app.preferences.privacyMode) "open the requested app" else "open ${it.name.take(80)}"
                    is AgentCommand.Type -> "enter the specified text"
                    is AgentCommand.Select -> "select the specified control"
                    is AgentCommand.AppSearch -> "use the current app’s search"
                    else -> it.javaClass.simpleName.lowercase()
                }
            } + "."
            if (step is AgentCommand.Open) {
                val apps = InstalledApps(context)
                expectedApp = if (apps.blocked(step.name)) null else apps.resolve(step.name).singleOrNull()?.packageName
            }
            if (step !is AgentCommand.Open && step !is AgentCommand.Close) {
                delay(300)
                MateControls.active?.explorer?.understanding?.invalidate()
                expectedApp?.let { engine().root(setOf(it)) }
            }
            val boundStep = if (step is AgentCommand.Communicate && step.app == null && expectedApp != null)
                step.copy(app = expectedApp) else step
            result = perform(context, boundStep, id, fromVoice, thread)
            if (awaitingInput) {
                remainingCompound = actions.drop(index + 1)
                compoundExpectedApp = expectedApp
                return result
            }
            if (!result.completed) return result
            if (step is AgentCommand.Close || step == AgentCommand.Home || step == AgentCommand.Back) expectedApp = null
            else if (step is AgentCommand.Select) {
                val livePkg = MateControls.active?.currentPackage()
                if (livePkg != null && livePkg != app.packageName && !AppAccessPolicy.blocksPackage(livePkg)) {
                    expectedApp = livePkg
                }
            }
            if (step is AgentCommand.Open && index < actions.lastIndex && expectedApp != null &&
                MateControls.active?.explorer?.awaitReady(expectedApp) == false)
                return Reply("The requested app screen did not become stable. Try after it finishes loading.", false)
        }
        return result
    }

    private suspend fun perform(context: Context, command: AgentCommand, id: String, fromVoice: Boolean, thread: String = ""): Reply {
        if (command is AgentCommand.Compound) return runCompoundSteps(context, command.actions, id, fromVoice, thread)
        update(ExecutionState.RUNNING, if (command is AgentCommand.ScheduledChain) "Preparing scheduled command" else command.javaClass.simpleName)
        if (command !is AgentCommand.Utility && command !is AgentCommand.Explore)
            MateControls.active?.contextualTasks?.forgetEdit()
        val result = when (command) {
            is AgentCommand.Facts -> answer(command.command, Clock.systemDefaultZone(), Locale.getDefault()) { CommandRunner(app).readBattery() }
            is AgentCommand.Open -> {
                val apps = InstalledApps(context)
                val controls = MateControls.active
                if (apps.blocked(command.name)) Reply(AppAccessPolicy.denial, false)
                else {
                    val candidates = apps.resolve(command.name)
                    if (candidates.size > 1 && controls != null) {
                        appChoices = candidates.take(12)
                        appChoiceUntil = android.os.SystemClock.elapsedRealtime() + 30000
                        controls.assistantPanel.choose("Choose an app", appChoices.map { it.label }) { index ->
                            controls.runPanelCommand("select " + (index + 1))
                        }
                        Reply(appChoices.take(4).mapIndexed { index, app -> "${index + 1}. ${app.label}" }
                            .joinToString(" ", prefix = "Choose an app. "))
                    } else if (candidates.isEmpty() && controls != null && controls.currentPackage() != app.packageName) {
                        engine().select(command.name)
                    } else {
                        update(ExecutionState.LAUNCHING_TARGET_APP, "Opening ${command.name}…")
                        apps.open(command.name)
                    }
                }
            }
            is AgentCommand.Communicate -> communication.perform(context, command, fromVoice, scheduledRunId = id.takeIf { runningScheduled },
                conversationApp = if (runningScheduled) null else memory.recentApp(System.currentTimeMillis()))
            is AgentCommand.Utility -> when (command.name) {
                "where" -> engine().service.explorer.where()
                "undo" -> engine().service.contextualTasks.undo()
                "bookmark" -> app.reader.savePosition()
                "resume" -> app.reader.resumePosition()
                else -> Reply("That assistant command is unavailable here.", false)
            }
            is AgentCommand.Close -> InstalledApps(context).close(command.name)
            is AgentCommand.Swipe -> engine().move(command.direction, false)
            is AgentCommand.Scroll -> engine().move(command.direction, true, command.small)
            is AgentCommand.Select -> {
                val e = engine()
                if (command.label == null) { slot("select", setOf(e.pkg())); Reply("Which element should I select?") }
                else {
                    val result = e.select(command.label!!)
                    if(e.service.explorer.awaitingChoice) slot("select",setOf(e.pkg()))
                    if (!result.completed && !result.dispatched && result.body.startsWith("No accessible element") && app.preferences.screenshotFallback && !app.preferences.privacyMode) {
                        e.service.stage(id, PhoneAction("click", command.label!!))
                        Reply(WAITING, false, true)
                    } else result
                }
            }
            is AgentCommand.ElementAction -> engine().service.explorer.select(command.label, command.verb)
            is AgentCommand.Explore -> engine().service.explorer.describe(command.mode)
            is AgentCommand.Type -> {
                val e = engine()
                if (command.text == null) { e.focus(); slot("dictation", setOf(e.pkg())); Reply("Say the text to enter.") }
                else e.service.contextualTasks.type(command)
            }
            is AgentCommand.AppSearch -> engine().service.contextualTasks.search(command.query)
            is AgentCommand.ReadFrom -> app.reader.read(engine().service, command.target)
            is AgentCommand.ReadChoice -> app.reader.choose(command.number)
            is AgentCommand.Search, is AgentCommand.Gemini -> {
                val e = engine()
                val controller: QueryController = if (command is AgentCommand.Search) GoogleSearchController(app, e) else GeminiAppController(app, e)
                update(ExecutionState.LAUNCHING_TARGET_APP, "Opening ${controller.name}…")
                controller.prepare(context)
                val query = if (command is AgentCommand.Search) command.query else (command as AgentCommand.Gemini).query
                if (query == null) { slot("query", controller.packages, controller); Reply("Say your question, or say type and then dictate.") }
                else {
                    update(ExecutionState.ENTERING_TEXT, "Entering question…")
                    controller.enter(query)
                    if (app.preferences.autoSubmit) {
                        update(ExecutionState.WAITING_FOR_RESPONSE, "Waiting for ${controller.name}…")
                        controller.submit()
                    } else { slot("submit", controller.packages, controller); Reply("Question entered. Say enter to submit.") }
                }
            }
            AgentCommand.Submit -> engine().submit(null, false)
            AgentCommand.Back -> engine().navigate(false)
            AgentCommand.Home -> engine().navigate(true)
            AgentCommand.Read -> app.reader.read(engine().service)
            AgentCommand.ReadMore, AgentCommand.Repeat -> {
                engine().root(setOf(readingPackage))
                check(readingLines.isNotEmpty()) { "There is no current reading to continue." }
                if (command == AgentCommand.ReadMore) {
                    val next = readingLines.drop(readOffset).take(app.preferences.lines)
                    check(next.isNotEmpty()) { "No more captured lines are available." }
                    readOffset += next.size
                    lastRead = next.joinToString("\n")
                }
                Reply(lastRead)
            }
            is AgentCommand.Calculate -> OfflineCalculator.evaluate(command.expression)?.let { Reply(it) }
                ?: Reply("I couldn’t evaluate that calculation.", false)
            is AgentCommand.ScheduledChain -> tasksExecutor.handleScheduledChain(command, memory.recentApp(System.currentTimeMillis()),
                dao.find(id)?.createdAt ?: System.currentTimeMillis())
            is AgentCommand.ScheduledBatch -> tasksExecutor.handleScheduledBatch(command, memory.recentApp(System.currentTimeMillis()),
                dao.find(id)?.createdAt ?: System.currentTimeMillis())
            is AgentCommand.Clarify -> Reply(command.question, false)
            is AgentCommand.Ban -> bannedManager.handleCommand(command)
            is AgentCommand.Reminder -> tasksExecutor.handleReminder(command)
            is AgentCommand.Note -> tasksExecutor.handleNote(command)
            is AgentCommand.Routine -> tasksExecutor.handleRoutine(context, command, thread)
            is AgentCommand.DeviceControl -> deviceControl.execute(context, command)
            is AgentCommand.Notifications -> MateNotificationListener.active?.handle(command)
                ?: Reply("Enable Mate notification reader in Android Notification access settings first.", false)
            is AgentCommand.Alias -> handleAlias(context, command)
            is AgentCommand.Goal -> GoalPlanner(app, engine().service).execute(command, id)
            is AgentCommand.CloudQuery -> Reply(cloudGateway.ask(command.prompt, emptyList()).answer ?: "Cloud AI is unavailable.", false)
            is AgentCommand.Unknown -> Reply(command.explanation, false)
            else -> Reply("Stopped.", false)
        }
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
