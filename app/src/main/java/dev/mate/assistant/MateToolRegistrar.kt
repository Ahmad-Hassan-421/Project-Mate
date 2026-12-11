package dev.mate.assistant

import android.content.Context
import dev.mate.commands.*
import dev.mate.tools.*
import java.time.Clock
import java.util.Locale

internal interface ToolHostCallbacks {
    fun androidContext(ctx: ToolExecutionContext): Context
    fun engine(): AccessibilityEngine
    fun openSlot(kind: String, pkg: Set<String>, controller: QueryController? = null, verb: String = "click")
    fun stageAppChoices(candidates: List<LaunchableApp>, controls: MateControls)
    fun continueReading(more: Boolean): Reply
    fun handleAlias(context: Context, command: AgentCommand.Alias): Reply
    fun recentApp(nowMs: Long): String?
    suspend fun updatePhase(next: ExecutionState, message: String)
    suspend fun handleUtilityCommand(command: AgentCommand.Utility): Reply
}

private fun Reply.toToolResult(awaitingInput: Boolean = false): ToolResult = ToolResult(
    outcome = if (awaitingInput && !outcome.dispatched && !outcome.waiting) ExecutionOutcome.NEEDS_INPUT else outcome,
    output = body,
    messageEvidence = messageEvidence
)

/**
 * Registers all Mate v0.9.6 native, intent, notification, and accessibility capabilities
 * into [ToolRegistry] following Capability-First ordering.
 */
internal object MateToolRegistrar {

    fun registerAll(
        registry: ToolRegistry,
        app: MateApp,
        host: ToolHostCallbacks,
        communication: CommunicationActions,
        tasksExecutor: TasksExecutor,
        deviceControl: DeviceControlExecutor,
        bannedManager: BannedPeopleManager
    ) {
        registry.registerAll(
            listOf(
                factsTool(app),
                calculatorTool(),
                flashlightTool(app, deviceControl),
                mediaTool(app, deviceControl),
                volumeTool(app, deviceControl),
                clockTool(host, deviceControl),
                reminderTool(tasksExecutor),
                noteTool(tasksExecutor),
                routineTool(host, tasksExecutor),
                scheduleChainTool(host, tasksExecutor),
                banTool(bannedManager),
                notificationReplyTool(),
                notificationsTool(),
                dialTool(host, communication),
                whatsappTool(host, communication),
                appLaunchTool(app, host),
                aliasTool(host),
                utilityTool(host),
                clarifyTool(),
                uiSelectTool(app, host),
                uiElementActionTool(host),
                uiExploreTool(host),
                uiTypeTool(host),
                uiSearchInAppTool(host),
                uiNavigateTool(host),
                uiReadTool(app, host),
                uiGoalTool(app, host),
                externalQueryTool(app, host),
                commsManageTool(app),
                recurringTaskTool(app),
                appUiActionTool(app),
                deviceSystemTool(app),
                agentControlTool(app),
                calendarTool(app),
                checklistTool(app),
                mediaExtendedTool(app),
                webMonitorTool(app),
                financeTool(app),
                wellbeingTool(app)
            )
        )
    }

    private fun factsTool(app: MateApp) = object : AgentTool {
        override val id = "facts.device_info"
        override val name = "Device Info & Time"
        override val description = "Read local time, date, battery status, or command help."
        override val capabilities = setOf("device_info", "read_battery", "read_time")
        override val parameterSchema = ToolSchema(
            listOf(ToolParamSpec("fact", ParamType.STRING, required = false, enumValues = listOf("time", "date", "battery", "help", "hello", "sleep")))
        )
        override val riskTier = RiskTier.T0
        override val executionLayer = ExecutionLayer.NATIVE_API
        override val requiresForeground = false
        override val requiresNetwork = false

        override suspend fun execute(params: ToolParams, ctx: ToolExecutionContext): ToolResult {
            val cmd = params.rawMap()["command"] as? AgentCommand.Facts
                ?: when (params.string("fact")?.lowercase(Locale.ROOT)) {
                    "battery" -> AgentCommand.Facts(Command.BATTERY)
                    "date" -> AgentCommand.Facts(Command.DATE)
                    "help" -> AgentCommand.Facts(Command.HELP)
                    "hello" -> AgentCommand.Facts(Command.HELLO)
                    "sleep" -> AgentCommand.Facts(Command.SLEEP)
                    else -> AgentCommand.Facts(Command.TIME)
                }
            return answer(cmd.command, Clock.systemDefaultZone(), Locale.getDefault()) { CommandRunner(app).readBattery() }.toToolResult()
        }
    }

    private fun calculatorTool() = object : AgentTool {
        override val id = "calc.offline"
        override val name = "Offline Calculator"
        override val description = "Evaluate math expressions, percentages, and unit conversions offline."
        override val capabilities = setOf("calculate", "unit_convert")
        override val parameterSchema = ToolSchema(listOf(ToolParamSpec("expression", ParamType.STRING, required = true)))
        override val riskTier = RiskTier.T0
        override val executionLayer = ExecutionLayer.NATIVE_API
        override val requiresForeground = false
        override val requiresNetwork = false

        override suspend fun execute(params: ToolParams, ctx: ToolExecutionContext): ToolResult {
            val expr = (params.rawMap()["command"] as? AgentCommand.Calculate)?.expression ?: params.requiredString("expression")
            val result = OfflineCalculator.evaluate(expr)
            return if (result != null) ToolResult(true, result)
            else ToolResult(false, "I couldn’t evaluate that calculation.", errorCode = "CALC_PARSE_FAILED")
        }
    }

    private fun flashlightTool(app: MateApp, deviceControl: DeviceControlExecutor) = object : AgentTool {
        override val id = "device.flashlight"
        override val name = "Flashlight"
        override val description = "Turn the device camera flashlight on, off, or toggle it."
        override val capabilities = setOf("flashlight")
        override val parameterSchema = ToolSchema(
            listOf(ToolParamSpec("action", ParamType.STRING, required = true, enumValues = listOf("on", "off", "toggle")))
        )
        override val riskTier = RiskTier.T1
        override val executionLayer = ExecutionLayer.NATIVE_API
        override val requiresForeground = false
        override val requiresNetwork = false

        override suspend fun execute(params: ToolParams, ctx: ToolExecutionContext): ToolResult {
            val cmd = params.rawMap()["command"] as? AgentCommand.DeviceControl
                ?: when (params.requiredString("action").lowercase(Locale.ROOT)) {
                    "off" -> AgentCommand.DeviceControl("flashlight_off")
                    "toggle" -> AgentCommand.DeviceControl("flashlight_toggle")
                    else -> AgentCommand.DeviceControl("flashlight_on")
                }
            return deviceControl.execute(app, cmd).toToolResult()
        }
    }

    private fun mediaTool(app: MateApp, deviceControl: DeviceControlExecutor) = object : AgentTool {
        override val id = "device.media"
        override val name = "Media Playback"
        override val description = "Play, pause, skip next, or go to previous media track."
        override val capabilities = setOf("media_control")
        override val parameterSchema = ToolSchema(
            listOf(ToolParamSpec("action", ParamType.STRING, required = true, enumValues = listOf("play", "pause", "next", "prev")))
        )
        override val riskTier = RiskTier.T1
        override val executionLayer = ExecutionLayer.NATIVE_API
        override val requiresForeground = false
        override val requiresNetwork = false

        override suspend fun execute(params: ToolParams, ctx: ToolExecutionContext): ToolResult {
            val cmd = params.rawMap()["command"] as? AgentCommand.DeviceControl
                ?: when (params.requiredString("action").lowercase(Locale.ROOT)) {
                    "play" -> AgentCommand.DeviceControl("media_play")
                    "pause" -> AgentCommand.DeviceControl("media_pause")
                    "next" -> AgentCommand.DeviceControl("media_next")
                    else -> AgentCommand.DeviceControl("media_prev")
                }
            return deviceControl.execute(app, cmd).toToolResult()
        }
    }

    private fun volumeTool(app: MateApp, deviceControl: DeviceControlExecutor) = object : AgentTool {
        override val id = "device.volume"
        override val name = "Media Volume"
        override val description = "Increase, decrease, or mute media volume."
        override val capabilities = setOf("volume_control")
        override val parameterSchema = ToolSchema(
            listOf(ToolParamSpec("action", ParamType.STRING, required = true, enumValues = listOf("up", "down", "mute")))
        )
        override val riskTier = RiskTier.T1
        override val executionLayer = ExecutionLayer.NATIVE_API
        override val requiresForeground = false
        override val requiresNetwork = false

        override suspend fun execute(params: ToolParams, ctx: ToolExecutionContext): ToolResult {
            val cmd = params.rawMap()["command"] as? AgentCommand.DeviceControl
                ?: when (params.requiredString("action").lowercase(Locale.ROOT)) {
                    "up" -> AgentCommand.DeviceControl("volume_up")
                    "mute" -> AgentCommand.DeviceControl("volume_mute")
                    else -> AgentCommand.DeviceControl("volume_down")
                }
            return deviceControl.execute(app, cmd, showVolumeUi = ctx.scheduledChainId == null).toToolResult()
        }
    }

    private fun clockTool(host: ToolHostCallbacks, deviceControl: DeviceControlExecutor) = object : AgentTool {
        override val id = "device.clock"
        override val name = "Timer & Alarm"
        override val description = "Set a countdown timer or clock alarm via Android AlarmClock."
        override val capabilities = setOf("set_timer", "set_alarm")
        override val parameterSchema = ToolSchema(
            listOf(
                ToolParamSpec("action", ParamType.STRING, required = false, enumValues = listOf("set_timer", "set_alarm")),
                ToolParamSpec("argument", ParamType.STRING, required = false)
            )
        )
        override val riskTier = RiskTier.T1
        override val executionLayer = ExecutionLayer.INTENT_OR_PROVIDER
        override val requiresForeground = true
        override val requiresNetwork = false

        override suspend fun execute(params: ToolParams, ctx: ToolExecutionContext): ToolResult {
            val cmd = params.rawMap()["command"] as? AgentCommand.DeviceControl
                ?: AgentCommand.DeviceControl(params.string("action") ?: "set_timer", params.string("argument"))
            return deviceControl.execute(host.androidContext(ctx), cmd).toToolResult()
        }
    }

    private fun reminderTool(tasksExecutor: TasksExecutor) = object : AgentTool {
        override val id = "tasks.reminder"
        override val name = "Reminders"
        override val description = "Create, list, complete, or delete offline local reminders."
        override val capabilities = setOf("reminder")
        override val parameterSchema = ToolSchema(
            listOf(
                ToolParamSpec("action", ParamType.STRING, required = false, enumValues = listOf("create", "add", "list", "complete", "delete")),
                ToolParamSpec("text", ParamType.STRING, required = false),
                ToolParamSpec("timeSpec", ParamType.STRING, required = false)
            )
        )
        override val riskTier = RiskTier.T1
        override val executionLayer = ExecutionLayer.NATIVE_API
        override val requiresForeground = false
        override val requiresNetwork = false

        override suspend fun execute(params: ToolParams, ctx: ToolExecutionContext): ToolResult {
            val cmd = params.rawMap()["command"] as? AgentCommand.Reminder
                ?: AgentCommand.Reminder(params.string("action") ?: "list", params.string("text"), params.string("timeSpec"))
            return tasksExecutor.handleReminder(cmd).toToolResult()
        }
    }

    private fun noteTool(tasksExecutor: TasksExecutor) = object : AgentTool {
        override val id = "tasks.note"
        override val name = "Notes"
        override val description = "Save, list, search, or delete private local notes."
        override val capabilities = setOf("note")
        override val parameterSchema = ToolSchema(
            listOf(
                ToolParamSpec("action", ParamType.STRING, required = false, enumValues = listOf("create", "add", "append", "list", "search", "delete")),
                ToolParamSpec("content", ParamType.STRING, required = false),
                ToolParamSpec("query", ParamType.STRING, required = false)
            )
        )
        override val riskTier = RiskTier.T1
        override val executionLayer = ExecutionLayer.NATIVE_API
        override val requiresForeground = false
        override val requiresNetwork = false

        override suspend fun execute(params: ToolParams, ctx: ToolExecutionContext): ToolResult {
            val cmd = params.rawMap()["command"] as? AgentCommand.Note
                ?: AgentCommand.Note(
                    action = params.string("action") ?: if (params.string("content") != null) "create" else "list",
                    content = params.string("content"),
                    query = params.string("query"),
                    title = params.string("title")
                )
            return tasksExecutor.handleNote(cmd).toToolResult()
        }
    }

    private fun routineTool(host: ToolHostCallbacks, tasksExecutor: TasksExecutor) = object : AgentTool {
        override val id = "tasks.routine"
        override val name = "Routines"
        override val description = "Create, list, delete, or run reusable multi-step local routines."
        override val capabilities = setOf("routine")
        override val parameterSchema = ToolSchema(
            listOf(
                ToolParamSpec("action", ParamType.STRING, required = false),
                ToolParamSpec("name", ParamType.STRING, required = false),
                ToolParamSpec("stepsRaw", ParamType.STRING, required = false)
            )
        )
        override val riskTier = RiskTier.T1
        override val executionLayer = ExecutionLayer.NATIVE_API
        override val requiresForeground = false
        override val requiresNetwork = false

        override suspend fun execute(params: ToolParams, ctx: ToolExecutionContext): ToolResult {
            val cmd = params.rawMap()["command"] as? AgentCommand.Routine
                ?: AgentCommand.Routine(params.string("action") ?: "list", params.string("name"), params.string("stepsRaw"))
            return tasksExecutor.handleRoutine(host.androidContext(ctx), cmd, ctx.threadId).toToolResult()
        }
    }

    private fun scheduleChainTool(host: ToolHostCallbacks, tasksExecutor: TasksExecutor) = object : AgentTool {
        override val id = "tasks.schedule_chain"
        override val name = "Schedule Automation"
        override val description = "Schedule future single or batched commands using AlarmManager."
        override val capabilities = setOf("schedule")
        override val parameterSchema = ToolSchema()
        override val riskTier = RiskTier.T2
        override val executionLayer = ExecutionLayer.NATIVE_API
        override val requiresForeground = false
        override val requiresNetwork = false

        override suspend fun execute(params: ToolParams, ctx: ToolExecutionContext): ToolResult {
            val now = ctx.extras["requestCreatedAt"] as? Long ?: System.currentTimeMillis()
            val recent = host.recentApp(now)
            return when (val cmd = params.rawMap()["command"]) {
                is AgentCommand.ScheduledChain -> tasksExecutor.handleScheduledChain(cmd, recent, now).toToolResult()
                is AgentCommand.ScheduledBatch -> tasksExecutor.handleScheduledBatch(cmd, recent, now).toToolResult()
                else -> ToolResult(false, "Provide a valid scheduled command.", errorCode = "INVALID_SCHEDULE")
            }
        }
    }

    private fun banTool(bannedManager: BannedPeopleManager) = object : AgentTool {
        override val id = "guard.ban"
        override val name = "Quiet Guard (Banned People)"
        override val description = "Ban, unban, list banned contacts/numbers, or view intercepted call records."
        override val capabilities = setOf("ban_guard", "call_screening")
        override val parameterSchema = ToolSchema(
            listOf(
                ToolParamSpec("action", ParamType.STRING, required = false, enumValues = listOf("add", "remove", "list", "records")),
                ToolParamSpec("kind", ParamType.STRING, required = false, enumValues = listOf("all", "phone", "whatsapp")),
                ToolParamSpec("target", ParamType.STRING, required = false)
            )
        )
        override val riskTier = RiskTier.T2
        override val executionLayer = ExecutionLayer.NATIVE_API
        override val requiresForeground = false
        override val requiresNetwork = false

        override suspend fun execute(params: ToolParams, ctx: ToolExecutionContext): ToolResult {
            val cmd = params.rawMap()["command"] as? AgentCommand.Ban
                ?: AgentCommand.Ban(
                    action = params.string("action") ?: "list",
                    kind = params.string("kind") ?: "all",
                    target = params.string("target").orEmpty()
                )
            return bannedManager.handleCommand(cmd).toToolResult()
        }
    }

    private fun notificationReplyTool() = object : AgentTool {
        override val id = "comms.notification_reply"
        override val name = "Notification Quick Reply"
        override val description = "Reply to an incoming message directly via Android Notification RemoteInput without opening the app UI."
        override val capabilities = setOf("reply_message", "send_message")
        override val parameterSchema = ToolSchema(
            listOf(
                ToolParamSpec("recipient", ParamType.STRING, required = true),
                ToolParamSpec("message", ParamType.STRING, required = true)
            )
        )
        override val riskTier = RiskTier.T2
        override val executionLayer = ExecutionLayer.NOTIFICATION_ACTION
        override val requiresForeground = false
        override val requiresNetwork = false

        override fun canExecute(params: ToolParams, ctx: ToolExecutionContext): Boolean {
            if (ctx.privacyMode) return false
            val cmd = params.rawMap()["command"] as? AgentCommand.Communicate
            if (cmd != null && cmd.kind != CommunicationKind.Message) return false
            if (cmd?.app != null || params.string("app")?.isNotBlank() == true) return false
            val recipient = cmd?.recipient ?: params.string("recipient").orEmpty()
            return MateNotificationListener.hasReplyableNotificationFor(recipient)
        }

        override suspend fun execute(params: ToolParams, ctx: ToolExecutionContext): ToolResult {
            val listener = MateNotificationListener.active
                ?: return ToolResult(ExecutionOutcome.WAITING_PERMISSIONS, "Enable Mate notification reader in Android Notification access settings first.", errorCode = "NO_NOTIFICATION_ACCESS")
            val cmd = params.rawMap()["command"] as? AgentCommand.Notifications
                ?: AgentCommand.Notifications("reply", params.string("recipient"), params.string("message"))
            return listener.handle(cmd, ctx).toToolResult()
        }
    }

    private fun notificationsTool() = object : AgentTool {
        override val id = "comms.notifications"
        override val name = "Read Notifications"
        override val description = "Read active Android notifications or reply via notification access."
        override val capabilities = setOf("read_notifications")
        override val parameterSchema = ToolSchema(
            listOf(
                ToolParamSpec("action", ParamType.STRING, required = false, enumValues = listOf("read", "reply")),
                ToolParamSpec("recipient", ParamType.STRING, required = false),
                ToolParamSpec("message", ParamType.STRING, required = false)
            )
        )
        override val riskTier = RiskTier.T0
        override val executionLayer = ExecutionLayer.NOTIFICATION_ACTION
        override val requiresForeground = false
        override val requiresNetwork = false

        override suspend fun execute(params: ToolParams, ctx: ToolExecutionContext): ToolResult {
            val listener = MateNotificationListener.active
                ?: return ToolResult(ExecutionOutcome.WAITING_PERMISSIONS, "Enable Mate notification reader in Android Notification access settings first.", errorCode = "NO_NOTIFICATION_ACCESS")
            val cmd = params.rawMap()["command"] as? AgentCommand.Notifications
                ?: AgentCommand.Notifications(params.string("action") ?: "read", params.string("recipient"), params.string("message"))
            return listener.handle(cmd, ctx).toToolResult()
        }
    }

    private fun dialTool(host: ToolHostCallbacks, communication: CommunicationActions) = object : AgentTool {
        override val id = "comms.dial"
        override val name = "Phone Dialer"
        override val description = "Open a phone number in the system dialer."
        override val capabilities = setOf("dial_phone")
        override val parameterSchema = ToolSchema(listOf(ToolParamSpec("recipient", ParamType.STRING, required = true)))
        override val riskTier = RiskTier.T2
        override val executionLayer = ExecutionLayer.INTENT_OR_PROVIDER
        override val requiresForeground = true
        override val requiresNetwork = false

        override suspend fun execute(params: ToolParams, ctx: ToolExecutionContext): ToolResult {
            val cmd = params.rawMap()["command"] as? AgentCommand.Communicate
                ?: AgentCommand.Communicate(CommunicationKind.Dial, params.requiredString("recipient"))
            return communication.perform(host.androidContext(ctx), cmd, ctx).toToolResult()
        }
    }

    private fun whatsappTool(host: ToolHostCallbacks, communication: CommunicationActions) = object : AgentTool {
        override val id = "comms.whatsapp"
        override val name = "WhatsApp Communication"
        override val description = "Send a WhatsApp message, start a WhatsApp voice call, or open a WhatsApp contact."
        override val capabilities = setOf("send_message", "whatsapp_call", "open_contact")
        override val parameterSchema = ToolSchema(
            listOf(
                ToolParamSpec("recipient", ParamType.STRING, required = true),
                ToolParamSpec("message", ParamType.STRING, required = false),
                ToolParamSpec("kind", ParamType.STRING, required = false)
            )
        )
        override val riskTier = RiskTier.T2
        override val executionLayer = ExecutionLayer.ACCESSIBILITY_UI_FALLBACK
        override val requiresForeground = true
        override val requiresNetwork = false

        override suspend fun execute(params: ToolParams, ctx: ToolExecutionContext): ToolResult {
            val cmd = params.rawMap()["command"] as? AgentCommand.Communicate
                ?: AgentCommand.Communicate(
                    kind = when (params.string("kind")?.lowercase(Locale.ROOT)) {
                        "voicecall", "call" -> CommunicationKind.VoiceCall
                        "opencontact" -> CommunicationKind.OpenContact
                        else -> CommunicationKind.Message
                    },
                    recipient = params.requiredString("recipient"),
                    message = params.string("message"),
                    app = params.string("app")
                )
            return communication.perform(host.androidContext(ctx), cmd, ctx).toToolResult()
        }
    }

    private fun appLaunchTool(app: MateApp, host: ToolHostCallbacks) = object : AgentTool {
        override val id = "app.launch"
        override val name = "Open / Close App"
        override val description = "Open or close an installed Android app respecting access policies."
        override val capabilities = setOf("open_app", "close_app")
        override val parameterSchema = ToolSchema(
            listOf(
                ToolParamSpec("action", ParamType.STRING, required = false, enumValues = listOf("open", "close")),
                ToolParamSpec("name", ParamType.STRING, required = true)
            )
        )
        override val riskTier = RiskTier.T1
        override val executionLayer = ExecutionLayer.INTENT_OR_PROVIDER
        override val requiresForeground = false
        override val requiresNetwork = false

        override suspend fun execute(params: ToolParams, ctx: ToolExecutionContext): ToolResult {
            val context = host.androidContext(ctx)
            val rawCmd = params.rawMap()["command"]
            if (rawCmd is AgentCommand.Close || params.string("action") == "close") {
                val targetName = (rawCmd as? AgentCommand.Close)?.name ?: params.requiredString("name")
                return InstalledApps(context).close(targetName).toToolResult()
            }
            val targetName = (rawCmd as? AgentCommand.Open)?.name ?: params.requiredString("name")
            val apps = InstalledApps(context)
            val controls = MateControls.active
            if (apps.blocked(targetName)) return ToolResult(false, AppAccessPolicy.denial)
            val candidates = apps.resolve(targetName)
            return if (candidates.size > 1 && controls != null) {
                host.stageAppChoices(candidates, controls)
                val choicesMsg = candidates.take(4).mapIndexed { index, a -> "${index + 1}. ${a.label}" }
                    .joinToString(" ", prefix = "Choose an app. ")
                ToolResult(success = true, output = choicesMsg, awaitingInput = true)
            } else if (candidates.isEmpty() && controls != null && controls.currentPackage() != app.packageName) {
                host.engine().select(targetName).toToolResult()
            } else {
                host.updatePhase(ExecutionState.LAUNCHING_TARGET_APP, "Opening $targetName…")
                apps.open(targetName).toToolResult()
            }
        }
    }

    private fun aliasTool(host: ToolHostCallbacks) = object : AgentTool {
        override val id = "app.alias"
        override val name = "App & Control Alias"
        override val description = "Save custom spoken aliases for apps or screen controls."
        override val capabilities = setOf("alias")
        override val parameterSchema = ToolSchema()
        override val riskTier = RiskTier.T1
        override val executionLayer = ExecutionLayer.NATIVE_API
        override val requiresForeground = false
        override val requiresNetwork = false

        override suspend fun execute(params: ToolParams, ctx: ToolExecutionContext): ToolResult {
            val cmd = params.rawMap()["command"] as? AgentCommand.Alias
                ?: params.string("alias")?.let { alias ->
                    AgentCommand.Alias(params.string("action") ?: "control", alias, params.string("target"))
                }
                ?: return ToolResult(false, "Specify the alias details.", errorCode = "INVALID_ALIAS")
            return host.handleAlias(host.androidContext(ctx), cmd).toToolResult()
        }
    }

    private fun utilityTool(host: ToolHostCallbacks) = object : AgentTool {
        override val id = "assistant.utility"
        override val name = "Assistant Utilities"
        override val description = "Run where-am-i, undo, bookmark, resume reading, preview, or diagnostics."
        override val capabilities = setOf("utility")
        override val parameterSchema = ToolSchema(listOf(ToolParamSpec("name", ParamType.STRING, required = false)))
        override val riskTier = RiskTier.T0
        override val executionLayer = ExecutionLayer.NATIVE_API
        override val requiresForeground = false
        override val requiresNetwork = false

        override suspend fun execute(params: ToolParams, ctx: ToolExecutionContext): ToolResult {
            val cmd = params.rawMap()["command"] as? AgentCommand.Utility
                ?: AgentCommand.Utility(params.string("name") ?: "where")
            return host.handleUtilityCommand(cmd).toToolResult()
        }
    }

    private fun clarifyTool() = object : AgentTool {
        override val id = "assistant.clarify"
        override val name = "Clarification"
        override val description = "Ask the user for missing details before proceeding."
        override val parameterSchema = ToolSchema()
        override val riskTier = RiskTier.T0
        override val executionLayer = ExecutionLayer.NATIVE_API
        override val requiresForeground = false
        override val requiresNetwork = false

        override suspend fun execute(params: ToolParams, ctx: ToolExecutionContext): ToolResult {
            val cmd = params.rawMap()["command"] as? AgentCommand.Clarify
            return ToolResult(ExecutionOutcome.NEEDS_CLARIFICATION, cmd?.question ?: "Could you clarify what you need?")
        }
    }

    private fun uiSelectTool(app: MateApp, host: ToolHostCallbacks) = object : AgentTool {
        override val id = "ui.select"
        override val name = "Select Control"
        override val description = "Click or select a named or numbered control on the active screen."
        override val capabilities = setOf("ui_select")
        override val parameterSchema = ToolSchema(listOf(ToolParamSpec("label", ParamType.STRING, required = false)))
        override val riskTier = RiskTier.T1
        override val executionLayer = ExecutionLayer.ACCESSIBILITY_UI_FALLBACK
        override val requiresForeground = true
        override val requiresNetwork = false

        override suspend fun execute(params: ToolParams, ctx: ToolExecutionContext): ToolResult {
            val e = host.engine()
            val label = (params.rawMap()["command"] as? AgentCommand.Select)?.label ?: params.string("label")
            if (label == null) {
                host.openSlot("select", setOf(e.pkg()))
                return ToolResult(true, "Which element should I select?", awaitingInput = true)
            }
            val result = e.select(label)
            if (e.service.explorer.awaitingChoice) host.openSlot("select", setOf(e.pkg()))
            if (!result.completed && !result.dispatched && result.body.startsWith("No accessible element") &&
                app.preferences.screenshotFallback && !app.preferences.privacyMode
            ) {
                e.service.stage(ctx.requestId, PhoneAction("click", label), ctx.workflowId, ctx.workflowNodeId)
                return ToolResult(ExecutionOutcome.AWAITING_APPROVAL, WAITING)
            }
            return result.toToolResult(awaitingInput = e.service.explorer.awaitingChoice)
        }
    }

    private fun uiElementActionTool(host: ToolHostCallbacks) = object : AgentTool {
        override val id = "ui.element_action"
        override val name = "Element State Action"
        override val description = "Enable, disable, check, uncheck, expand, or collapse a named UI element."
        override val capabilities = setOf("ui_element_action")
        override val parameterSchema = ToolSchema()
        override val riskTier = RiskTier.T1
        override val executionLayer = ExecutionLayer.ACCESSIBILITY_UI_FALLBACK
        override val requiresForeground = true
        override val requiresNetwork = false

        override suspend fun execute(params: ToolParams, ctx: ToolExecutionContext): ToolResult {
            val cmd = params.rawMap()["command"] as? AgentCommand.ElementAction
                ?: params.string("label")?.let { AgentCommand.ElementAction(params.string("verb") ?: "click", it) }
                ?: return ToolResult(false, "Specify the action and element label.")
            val res = host.engine().service.explorer.select(cmd.label, cmd.verb)
            val awaiting = MateControls.active?.explorer?.awaitingChoice == true
            if (awaiting) host.openSlot("select", setOf(host.engine().pkg()), verb = cmd.verb)
            return res.toToolResult(awaitingInput = awaiting)
        }
    }

    private fun uiExploreTool(host: ToolHostCallbacks) = object : AgentTool {
        override val id = "ui.explore"
        override val name = "Screen Explorer"
        override val description = "Inspect accessible controls, labels, or numbered overlays on the current screen."
        override val capabilities = setOf("screen_explore")
        override val parameterSchema = ToolSchema(listOf(ToolParamSpec("mode", ParamType.STRING, required = false)))
        override val riskTier = RiskTier.T0
        override val executionLayer = ExecutionLayer.ACCESSIBILITY_UI_FALLBACK
        override val requiresForeground = true
        override val requiresNetwork = false

        override suspend fun execute(params: ToolParams, ctx: ToolExecutionContext): ToolResult {
            val mode = (params.rawMap()["command"] as? AgentCommand.Explore)?.mode ?: params.string("mode") ?: "read"
            return host.engine().service.explorer.describe(mode).toToolResult()
        }
    }

    private fun uiTypeTool(host: ToolHostCallbacks) = object : AgentTool {
        override val id = "ui.type"
        override val name = "Type Into Active Field"
        override val description = "Enter or replace text inside an active or labeled screen input field."
        override val capabilities = setOf("ui_type")
        override val parameterSchema = ToolSchema(listOf(ToolParamSpec("text", ParamType.STRING, required = false)))
        override val riskTier = RiskTier.T1
        override val executionLayer = ExecutionLayer.ACCESSIBILITY_UI_FALLBACK
        override val requiresForeground = true
        override val requiresNetwork = false

        override suspend fun execute(params: ToolParams, ctx: ToolExecutionContext): ToolResult {
            val e = host.engine()
            val cmd = params.rawMap()["command"] as? AgentCommand.Type ?: AgentCommand.Type(
                text = params.string("text"),
                replace = params.boolean("replace") ?: false,
                field = params.string("field")
            )
            return if (cmd.text == null) {
                e.focus()
                host.openSlot("dictation", setOf(e.pkg()))
                ToolResult(true, "Say the text to enter.", awaitingInput = true)
            } else {
                e.service.contextualTasks.type(cmd).toToolResult()
            }
        }
    }

    private fun uiSearchInAppTool(host: ToolHostCallbacks) = object : AgentTool {
        override val id = "ui.search_in_app"
        override val name = "In-App Search"
        override val description = "Search inside the current foreground app's search input."
        override val capabilities = setOf("in_app_search")
        override val parameterSchema = ToolSchema(listOf(ToolParamSpec("query", ParamType.STRING, required = true)))
        override val riskTier = RiskTier.T1
        override val executionLayer = ExecutionLayer.ACCESSIBILITY_UI_FALLBACK
        override val requiresForeground = true
        override val requiresNetwork = false

        override suspend fun execute(params: ToolParams, ctx: ToolExecutionContext): ToolResult {
            val q = (params.rawMap()["command"] as? AgentCommand.AppSearch)?.query ?: params.requiredString("query")
            return host.engine().service.contextualTasks.search(q).toToolResult()
        }
    }

    private fun uiNavigateTool(host: ToolHostCallbacks) = object : AgentTool {
        override val id = "ui.navigate"
        override val name = "Screen Navigation"
        override val description = "Navigate Back, Home, Submit, Scroll, or Swipe on the current screen."
        override val capabilities = setOf("ui_navigate")
        override val parameterSchema = ToolSchema()
        override val riskTier = RiskTier.T1
        override val executionLayer = ExecutionLayer.ACCESSIBILITY_UI_FALLBACK
        override val requiresForeground = true
        override val requiresNetwork = false

        override suspend fun execute(params: ToolParams, ctx: ToolExecutionContext): ToolResult {
            val e = host.engine()
            return when (val cmd = params.rawMap()["command"]) {
                is AgentCommand.Swipe -> e.move(cmd.direction, false).toToolResult()
                is AgentCommand.Scroll -> e.move(cmd.direction, true, cmd.small).toToolResult()
                AgentCommand.Submit -> e.submit(null, false).toToolResult()
                AgentCommand.Back -> e.navigate(false).toToolResult()
                AgentCommand.Home -> e.navigate(true).toToolResult()
                else -> when (params.string("navKind")) {
                    "swipe" -> e.move(params.string("direction") ?: "left", false).toToolResult()
                    "scroll" -> e.move(params.string("direction") ?: "down", true, params.boolean("small") ?: false).toToolResult()
                    "submit" -> e.submit(null, false).toToolResult()
                    "back" -> e.navigate(false).toToolResult()
                    "home" -> e.navigate(true).toToolResult()
                    else -> ToolResult(false, "Unsupported navigation command.")
                }
            }
        }
    }

    private fun uiReadTool(app: MateApp, host: ToolHostCallbacks) = object : AgentTool {
        override val id = "ui.read"
        override val name = "Screen Reader"
        override val description = "Read visible screen text aloud, continue reading, or jump to a section."
        override val capabilities = setOf("screen_read")
        override val parameterSchema = ToolSchema()
        override val riskTier = RiskTier.T0
        override val executionLayer = ExecutionLayer.ACCESSIBILITY_UI_FALLBACK
        override val requiresForeground = true
        override val requiresNetwork = false

        override suspend fun execute(params: ToolParams, ctx: ToolExecutionContext): ToolResult {
            return when (val cmd = params.rawMap()["command"]) {
                AgentCommand.Read -> app.reader.read(host.engine().service).toToolResult()
                AgentCommand.ReadMore -> host.continueReading(more = true).toToolResult()
                AgentCommand.Repeat -> host.continueReading(more = false).toToolResult()
                is AgentCommand.ReadFrom -> app.reader.read(host.engine().service, cmd.target).toToolResult()
                is AgentCommand.ReadChoice -> app.reader.choose(cmd.number).toToolResult()
                else -> when (params.string("readKind")) {
                    "more" -> host.continueReading(more = true).toToolResult()
                    "repeat" -> host.continueReading(more = false).toToolResult()
                    "from" -> app.reader.read(host.engine().service, params.requiredString("target")).toToolResult()
                    "choice" -> app.reader.choose(params.int("number") ?: 1).toToolResult()
                    else -> app.reader.read(host.engine().service).toToolResult()
                }
            }
        }
    }

    private fun uiGoalTool(app: MateApp, host: ToolHostCallbacks) = object : AgentTool {
        override val id = "ui.goal"
        override val name = "Adaptive Screen Goal"
        override val description = "Use closed-loop scroll + OCR search to locate and act on off-screen targets."
        override val capabilities = setOf("ui_goal")
        override val parameterSchema = ToolSchema()
        override val riskTier = RiskTier.T1
        override val executionLayer = ExecutionLayer.ACCESSIBILITY_UI_FALLBACK
        override val requiresForeground = true
        override val requiresNetwork = false

        override suspend fun execute(params: ToolParams, ctx: ToolExecutionContext): ToolResult {
            val goal = params.rawMap()["command"] as? AgentCommand.Goal
                ?: AgentCommand.Goal(
                    objective = params.string("objective") ?: "find",
                    targetLabel = params.string("targetLabel"),
                    scrollDirection = params.string("scrollDirection"),
                    maxSteps = params.int("maxSteps") ?: 6
                )
            return GoalPlanner(app, host.engine().service).execute(goal, ctx.requestId).toToolResult()
        }
    }

    private fun externalQueryTool(app: MateApp, host: ToolHostCallbacks) = object : AgentTool {
        override val id = "query.external"
        override val name = "Google / Gemini Query"
        override val description = "Query Google or Gemini app on the phone and read the answer."
        override val capabilities = setOf("external_query")
        override val parameterSchema = ToolSchema()
        override val riskTier = RiskTier.T1
        override val executionLayer = ExecutionLayer.ACCESSIBILITY_UI_FALLBACK
        override val requiresForeground = true
        override val requiresNetwork = false

        override suspend fun execute(params: ToolParams, ctx: ToolExecutionContext): ToolResult {
            val cmd = params.rawMap()["command"]
            val e = host.engine()
            val isGoogle = cmd is AgentCommand.Search || params.string("queryKind") == "search"
            val controller: QueryController = if (isGoogle) GoogleSearchController(app, e) else GeminiAppController(app, e)
            host.updatePhase(ExecutionState.LAUNCHING_TARGET_APP, "Opening ${controller.name}…")
            controller.prepare(host.androidContext(ctx))
            val query = when (cmd) {
                is AgentCommand.Search -> cmd.query
                is AgentCommand.Gemini -> cmd.query
                else -> params.string("query")
            }
            if (query == null) {
                host.openSlot("query", controller.packages, controller)
                return ToolResult(true, "Say your question, or say type and then dictate.", awaitingInput = true)
            }
            host.updatePhase(ExecutionState.ENTERING_TEXT, "Entering question…")
            controller.enter(query)
            return if (app.preferences.autoSubmit) {
                host.updatePhase(ExecutionState.WAITING_FOR_RESPONSE, "Waiting for ${controller.name}…")
                controller.submit().toToolResult()
            } else {
                host.openSlot("submit", controller.packages, controller)
                ToolResult(true, "Question entered. Say enter to submit.", awaitingInput = true)
            }
        }
    }

    private fun commsManageTool(app: MateApp) = object : AgentTool {
        override val id = "comms.manage"
        override val name = "Messaging Rules"
        override val description = "Summarize unread messages, set auto-reply/mute rules, or forward messages."
        override val capabilities = setOf("messaging_rules")
        override val parameterSchema = ToolSchema()
        override val riskTier = RiskTier.T1
        override val executionLayer = ExecutionLayer.NATIVE_API
        override val requiresForeground = false
        override val requiresNetwork = false
        override suspend fun execute(params: ToolParams, ctx: ToolExecutionContext): ToolResult {
            val cmd = params.rawMap()["command"] as? AgentCommand.MessagingRule
                ?: AgentCommand.MessagingRule(params.string("kind") ?: "summarize_unread", params.string("target") ?: "all", params.string("app"), params.string("text"), params.string("timeSpec"), params.string("secondTarget"))
            return ProductivityWellbeingExecutor(app).executeMessagingRule(app, cmd, ctx).toToolResult()
        }
    }

    private fun recurringTaskTool(app: MateApp) = object : AgentTool {
        override val id = "tasks.recurring"
        override val name = "Recurring Automations"
        override val description = "Schedule daily, weekly, interval, or conditional triggers."
        override val capabilities = setOf("recurring")
        override val parameterSchema = ToolSchema()
        override val riskTier = RiskTier.T1
        override val executionLayer = ExecutionLayer.NATIVE_API
        override val requiresForeground = false
        override val requiresNetwork = false
        override suspend fun execute(params: ToolParams, ctx: ToolExecutionContext): ToolResult {
            val cmd = params.rawMap()["command"] as? AgentCommand.RecurringTask
                ?: AgentCommand.RecurringTask(params.string("action") ?: "daily", params.string("task").orEmpty(), params.string("schedule"), params.string("trigger"))
            return ProductivityWellbeingExecutor(app).executeRecurring(app, cmd).toToolResult()
        }
    }

    private fun appUiActionTool(app: MateApp) = object : AgentTool {
        override val id = "ui.app_action"
        override val name = "App UI Actions"
        override val description = "Post, react, save, copy, fill, share screen, or watch notifications."
        override val capabilities = setOf("app_ui_action")
        override val parameterSchema = ToolSchema()
        override val riskTier = RiskTier.T1
        override val executionLayer = ExecutionLayer.ACCESSIBILITY_UI_FALLBACK
        override val requiresForeground = true
        override val requiresNetwork = false
        override suspend fun execute(params: ToolParams, ctx: ToolExecutionContext): ToolResult {
            val cmd = params.rawMap()["command"] as? AgentCommand.AppUiOp
                ?: AgentCommand.AppUiOp(params.string("action") ?: "post", params.string("target"), params.string("app"), params.string("content"), params.string("field"))
            return ProductivityWellbeingExecutor(app).executeAppUi(app, cmd).toToolResult()
        }
    }

    private fun deviceSystemTool(app: MateApp) = object : AgentTool {
        override val id = "device.system"
        override val name = "System Controls & Telemetry"
        override val description = "Toggle settings, volume channels, brightness, DND, sound profile, battery runtime, storage and RAM."
        override val capabilities = setOf("system_controls")
        override val parameterSchema = ToolSchema()
        override val riskTier = RiskTier.T1
        override val executionLayer = ExecutionLayer.NATIVE_API
        override val requiresForeground = false
        override val requiresNetwork = false
        override suspend fun execute(params: ToolParams, ctx: ToolExecutionContext): ToolResult {
            val cmd = params.rawMap()["command"] as? AgentCommand.SystemSetting
                ?: AgentCommand.SystemSetting(params.string("action") ?: "storage_ram", params.string("target") ?: "memory", params.string("state"), params.string("value"), params.string("until"))
            return SystemAndMediaExecutor(app).executeSystem(app, cmd).toToolResult()
        }
    }

    private fun agentControlTool(app: MateApp) = object : AgentTool {
        override val id = "agent.control"
        override val name = "Agent Reporting & Memory"
        override val description = "Audit reports, mission summaries, recall/forget memory, pause/resume all, confirmation rules."
        override val capabilities = setOf("agent_control")
        override val parameterSchema = ToolSchema()
        override val riskTier = RiskTier.T1
        override val executionLayer = ExecutionLayer.NATIVE_API
        override val requiresForeground = false
        override val requiresNetwork = false
        override suspend fun execute(params: ToolParams, ctx: ToolExecutionContext): ToolResult {
            val cmd = params.rawMap()["command"] as? AgentCommand.AgentControlOp
                ?: AgentCommand.AgentControlOp(params.string("action") ?: "active_tasks", params.string("target"), params.string("detail"))
            return ProductivityWellbeingExecutor(app).executeAgentControl(cmd).toToolResult()
        }
    }

    private fun calendarTool(app: MateApp) = object : AgentTool {
        override val id = "tasks.calendar"
        override val name = "Calendar & Labeled Alarms"
        override val description = "Add calendar events, read agenda, reschedule tasks, or set labeled alarms."
        override val capabilities = setOf("calendar")
        override val parameterSchema = ToolSchema()
        override val riskTier = RiskTier.T1
        override val executionLayer = ExecutionLayer.INTENT_OR_PROVIDER
        override val requiresForeground = false
        override val requiresNetwork = false
        override suspend fun execute(params: ToolParams, ctx: ToolExecutionContext): ToolResult {
            val cmd = params.rawMap()["command"] as? AgentCommand.CalendarOp
                ?: AgentCommand.CalendarOp(params.string("action") ?: "read_schedule", params.string("title"), params.string("dateSpec"), params.string("timeSpec"))
            return ProductivityWellbeingExecutor(app).executeCalendar(app, cmd).toToolResult()
        }
    }

    private fun checklistTool(app: MateApp) = object : AgentTool {
        override val id = "tasks.list"
        override val name = "Checklists"
        override val description = "Manage named shopping and todo checklists."
        override val capabilities = setOf("checklist")
        override val parameterSchema = ToolSchema()
        override val riskTier = RiskTier.T1
        override val executionLayer = ExecutionLayer.NATIVE_API
        override val requiresForeground = false
        override val requiresNetwork = false
        override suspend fun execute(params: ToolParams, ctx: ToolExecutionContext): ToolResult {
            val cmd = params.rawMap()["command"] as? AgentCommand.ListOp
                ?: AgentCommand.ListOp(params.string("action") ?: "show_list", params.string("listName") ?: "shopping list", params.string("item"))
            return ProductivityWellbeingExecutor(app).executeList(cmd).toToolResult()
        }
    }

    private fun mediaExtendedTool(app: MateApp) = object : AgentTool {
        override val id = "media.control"
        override val name = "Media & Camera"
        override val description = "Play specific media, capture screenshots, open camera, find/clean photos, or read aloud."
        override val capabilities = setOf("media_extended")
        override val parameterSchema = ToolSchema()
        override val riskTier = RiskTier.T1
        override val executionLayer = ExecutionLayer.INTENT_OR_PROVIDER
        override val requiresForeground = false
        override val requiresNetwork = false
        override suspend fun execute(params: ToolParams, ctx: ToolExecutionContext): ToolResult {
            val cmd = params.rawMap()["command"] as? AgentCommand.MediaOp
                ?: AgentCommand.MediaOp(params.string("action") ?: "toggle_playback", params.string("target"), params.string("app"), params.string("detail"), params.int("count"))
            return SystemAndMediaExecutor(app).executeMedia(app, cmd, ctx).toToolResult()
        }
    }

    private fun webMonitorTool(app: MateApp) = object : AgentTool {
        override val id = "web.monitor"
        override val name = "Web, Navigation & Monitoring"
        override val description = "Navigation directions, URL summarization, translation, definitions, weather, and order tracking."
        override val capabilities = setOf("web_monitor")
        override val parameterSchema = ToolSchema()
        override val riskTier = RiskTier.T1
        override val executionLayer = ExecutionLayer.NATIVE_API
        override val requiresForeground = false
        override val requiresNetwork = false
        override suspend fun execute(params: ToolParams, ctx: ToolExecutionContext): ToolResult {
            val cmd = params.rawMap()["command"] as? AgentCommand.WebMonitorOp
                ?: AgentCommand.WebMonitorOp(params.string("action") ?: "directions", params.string("queryOrUrl").orEmpty(), params.string("target"), params.string("detail"))
            return ProductivityWellbeingExecutor(app).executeWebMonitor(app, cmd).toToolResult()
        }
    }

    private fun financeTool(app: MateApp) = object : AgentTool {
        override val id = "tasks.finance"
        override val name = "Finance & Budgeting"
        override val description = "Log expenses/income, summarize spending, set bill reminders and budget thresholds."
        override val capabilities = setOf("finance")
        override val parameterSchema = ToolSchema()
        override val riskTier = RiskTier.T1
        override val executionLayer = ExecutionLayer.NATIVE_API
        override val requiresForeground = false
        override val requiresNetwork = false
        override suspend fun execute(params: ToolParams, ctx: ToolExecutionContext): ToolResult {
            val cmd = params.rawMap()["command"] as? AgentCommand.FinanceOp
                ?: AgentCommand.FinanceOp(params.string("action") ?: "summarize_spending", params.string("amount"), params.string("categoryOrSource"), params.string("timeframe"))
            return ProductivityWellbeingExecutor(app).executeFinance(cmd).toToolResult()
        }
    }

    private fun wellbeingTool(app: MateApp) = object : AgentTool {
        override val id = "wellbeing.control"
        override val name = "Focus, Wellbeing & Safety"
        override val description = "Focus timers, app block/limit/lock rules, screen time reports, live location share, and SOS."
        override val capabilities = setOf("wellbeing")
        override val parameterSchema = ToolSchema()
        override val riskTier = RiskTier.T1
        override val executionLayer = ExecutionLayer.NATIVE_API
        override val requiresForeground = false
        override val requiresNetwork = false
        override suspend fun execute(params: ToolParams, ctx: ToolExecutionContext): ToolResult {
            val cmd = params.rawMap()["command"] as? AgentCommand.WellbeingOp
                ?: AgentCommand.WellbeingOp(params.string("action") ?: "screen_time_report", params.string("target"), params.string("durationOrTime"))
            return ProductivityWellbeingExecutor(app).executeWellbeing(app, cmd, ctx).toToolResult()
        }
    }
}
