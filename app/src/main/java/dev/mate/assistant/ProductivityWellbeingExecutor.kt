package dev.mate.assistant

import android.Manifest
import android.app.AppOpsManager
import android.app.usage.UsageStatsManager
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.location.LocationManager
import android.net.Uri
import android.os.Process
import android.provider.AlarmClock
import android.provider.CalendarContract
import android.provider.Settings
import androidx.core.content.ContextCompat
import androidx.room.withTransaction
import dev.mate.commands.*
import dev.mate.dag.DagBuilder
import dev.mate.network.HttpRequestSpec
import dev.mate.proactive.MissionStatus
import dev.mate.proactive.TriggerType
import dev.mate.tools.JsonCodec
import dev.mate.tools.LlmMessage
import dev.mate.tools.RiskTier
import dev.mate.tools.ScheduledExecutionMode
import dev.mate.tools.ToolExecutionContext
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.temporal.TemporalAdjusters
import java.util.Locale

/**
 * Executes Messaging Rules, Recurring Automations, App UI Ops, Agent Control,
 * Calendar/Lists, Finance Ledger, Web Monitoring, and Focus/Wellbeing capabilities.
 */
internal class ProductivityWellbeingExecutor(private val app: MateApp) {
    private val dao get() = app.tasksStore.tasks()

    suspend fun executeMessagingRule(context: Context, cmd: AgentCommand.MessagingRule, ctx: ToolExecutionContext): Reply {
        return when (cmd.kind) {
            "summarize_unread" -> {
                if (app.preferences.privacyMode) return Reply("Notification summary is unavailable in Privacy Mode.", false)
                MateNotificationListener.active?.refreshSnapshot()
                val filterKey = CommunicationPolicy.recipientKey(cmd.target)
                val list = MateNotificationListener.recent.value.filter { n ->
                    val appLabel = runCatching {
                        val pm = context.packageManager
                        pm.getApplicationLabel(pm.getApplicationInfo(n.pkg, 0)).toString()
                    }.getOrDefault("")
                    filterKey == "all" || filterKey.isBlank() ||
                        n.sender.contains(cmd.target, true) ||
                        appLabel.contains(cmd.target, true) ||
                        n.pkg.contains(cmd.target, true)
                }
                if (list.isEmpty()) Reply("No unread notifications matched “${cmd.target}”.")
                else Reply("Unread from ${cmd.target} (${list.size}): " + list.take(5).joinToString("; ") { "${it.sender}: ${it.text}" })
            }
            "auto_reply" -> {
                val replyText = cmd.text?.trim().orEmpty()
                if (replyText.isBlank()) return Reply("Specify what text to auto-reply with.", false)
                val now = System.currentTimeMillis()
                val untilMs = cmd.timeSpec?.let { spec ->
                    TimeScheduleParser.parseTimeSpec("at $spec", now, ZoneId.systemDefault())
                        .takeIf { it > now } ?: TimeScheduleParser.parseTimeSpec(spec, now, ZoneId.systemDefault())
                } ?: (now + 2 * 3_600_000L)
                dao.disableAutomationRulesForTarget("AUTO_REPLY", cmd.target)
                dao.insertAutomationRule(
                    AutomationRuleEntity(
                        ruleKind = "AUTO_REPLY",
                        target = cmd.target,
                        appPackage = cmd.app?.let { CommunicationPolicy.appPackage(it) ?: it }.orEmpty(),
                        payload = replyText,
                        untilMs = untilMs
                    )
                )
                Reply("Enabled auto-reply to ${cmd.target} (“$replyText”) until ${ReminderScheduler.formatTrigger(untilMs)}.")
            }
            "mute" -> {
                val now = System.currentTimeMillis()
                val durMs = DeviceControlExecutor.parseDurationMillis(cmd.timeSpec) ?: 3_600_000L
                val untilMs = now + durMs
                val appPkg = cmd.app?.let { CommunicationPolicy.appPackage(it) ?: InstalledApps(context).resolve(it).firstOrNull()?.packageName ?: it }.orEmpty()
                dao.insertAutomationRule(
                    AutomationRuleEntity(
                        ruleKind = "MUTE",
                        target = cmd.target,
                        appPackage = appPkg,
                        untilMs = untilMs
                    )
                )
                Reply("Muted ${cmd.target}${cmd.app?.let { " on $it" }.orEmpty()} until ${ReminderScheduler.formatTrigger(untilMs)}.")
            }
            "forward" -> {
                if (app.preferences.privacyMode) return Reply("Forwarding notification content is disabled in Privacy Mode.", false)
                val fromKey = CommunicationPolicy.recipientKey(cmd.target)
                val dest = cmd.secondTarget?.trim().orEmpty()
                if (dest.isBlank()) return Reply("Specify who should receive the forwarded message.", false)
                val msg = MateNotificationListener.recent.value.firstOrNull {
                    CommunicationPolicy.recipientKey(it.sender).contains(fromKey)
                }?.text ?: return Reply("No recent message from ${cmd.target} was found.", false)
                val forwardCmd = AgentCommand.Communicate(CommunicationKind.Message, dest, "Forwarded from ${cmd.target}: $msg", CommunicationPolicy.whatsappPackage)
                CommunicationActions(app).perform(context, forwardCmd, ctx)
            }
            else -> Reply("Unsupported messaging rule: ${cmd.kind}.", false)
        }
    }

    suspend fun executeRecurring(context: Context, cmd: AgentCommand.RecurringTask): Reply {
        return when (cmd.action) {
            "daily", "weekly", "interval" -> {
                val parsed = AgentParser.parseChainSteps(AgentParser.splitChain(cmd.task))
                if (parsed.isEmpty() || parsed.any { it is AgentCommand.Unknown || it is AgentCommand.Clarify }) {
                    return Reply("Unsupported recurring task step: “${cmd.task}”.", false)
                }
                val zone = ZoneId.systemDefault()
                val now = System.currentTimeMillis()
                val (triggerAt, ruleTag) = computeNextOccurrence(cmd.action, cmd.schedule.orEmpty(), now, zone)
                    ?: return Reply("Specify a valid time or interval (e.g. 'daily at 8:00 am', 'every Monday at 9:00 pm', 'every 2 hours').", false)
                val title = "Recurring: ${cmd.task.take(64)}"
                val entity = ScheduledChainEntity(
                    title = title,
                    stepsRaw = ScheduledPayload.encode(listOf(cmd.task), parsed),
                    triggerAtMs = triggerAt,
                    timeZone = zone.id,
                    status = "Scheduled",
                    createdAt = now,
                    executionMode = ScheduledExecutionMode.ALLOW_FOREGROUND.name,
                    recurrenceRule = ruleTag
                )
                app.orchestrator.ensureToolsRegistered()
                val id = app.tasksStore.withTransaction {
                    val cid = dao.insertChain(entity)
                    val dag = DagBuilder.fromCommands("chain-$cid", title, parsed, app.auton.reasonerV2, app.auton.toolRegistry)
                    RoomDagStoreAdapter(app).saveGraphWithChain(dag, scheduledChainId = cid)
                    cid
                }
                ReminderScheduler.scheduleChain(app, entity.copy(id = id))
                Reply("Scheduled recurring task ($ruleTag) starting ${ReminderScheduler.formatTrigger(triggerAt, zone)}.", ExecutionOutcome.SCHEDULED)
            }
            "pause", "resume", "delete" -> {
                val list = dao.recurringChains()
                val match = list.firstOrNull { it.title.contains(cmd.task, true) }
                    ?: return Reply("No recurring task matched “${cmd.task}”.", false)
                when (cmd.action) {
                    "pause" -> {
                        dao.setChainPaused(match.id, true, "Paused")
                        ReminderScheduler.cancelChain(context, match.id)
                        Reply("Paused recurring task: ${match.title}.")
                    }
                    "resume" -> {
                        val zone = ZoneId.of(match.timeZone.ifBlank { ZoneId.systemDefault().id })
                        val nextAt = computeNextFromRule(match.recurrenceRule, System.currentTimeMillis(), zone)
                            ?: (System.currentTimeMillis() + 3_600_000L)
                        val updated = match.copy(triggerAtMs = nextAt, paused = false, status = "Scheduled", lastOutput = "Resumed")
                        dao.updateChain(updated)
                        ReminderScheduler.scheduleChain(app, updated)
                        Reply("Resumed recurring task: ${match.title} (next run ${ReminderScheduler.formatTrigger(nextAt, zone)}).")
                    }
                    else -> {
                        ReminderScheduler.cancelChain(context, match.id)
                        dao.deleteChain(match.id)
                        Reply("Deleted recurring task: ${match.title}.")
                    }
                }
            }
            "when_battery", "when_location", "when_connectivity", "when_trigger" -> {
                val triggerType = when (cmd.action) {
                    "when_battery" -> TriggerType.BATTERY_THRESHOLD
                    else -> TriggerType.TIME_PERIODIC
                }
                val rule = cmd.trigger ?: "*"
                val title = "Trigger: ${cmd.task.take(55)}"
                app.missions.createMission(title, cmd.task, triggerType, rule, autonomyTierCap = RiskTier.T1)
                Reply("Created trigger mission “$title” on rule ($rule).")
            }
            else -> Reply("Unsupported recurring action.", false)
        }
    }

    suspend fun executeAppUi(context: Context, cmd: AgentCommand.AppUiOp): Reply {
        return when (cmd.action) {
            "find_product_under" -> {
                val appName = cmd.app ?: return Reply("Specify which shopping app to search.", false)
                val pkg = InstalledApps(context).resolve(appName).firstOrNull()?.packageName
                    ?: return Reply("Could not find app “$appName”.", false)
                val q = "${cmd.target.orEmpty()} under ${cmd.content.orEmpty()}".trim()
                InstalledApps(context).open(pkg)
                val controls = MateControls.active
                if (controls != null && q.isNotBlank()) {
                    controls.contextualTasks.search(q)
                }
                Reply("Opened $appName to search for “$q”.", ExecutionOutcome.DISPATCH_REQUESTED)
            }
            "share_screen" -> {
                if (app.preferences.privacyMode) return Reply("Screen sharing is disabled in Privacy Mode.", false)
                val lines = MateControls.active?.explorer?.understanding?.capture(true)?.elements
                    ?.mapNotNull { it.displayName ?: it.name.takeIf(String::isNotBlank) }
                    ?.take(12).orEmpty()
                val text = if (lines.isNotEmpty()) lines.joinToString("\n") else "Shared from Mate"
                val intent = Intent(Intent.ACTION_SEND).apply {
                    type = "text/plain"
                    putExtra(Intent.EXTRA_TEXT, "For ${cmd.target ?: "contact"}:\n$text")
                    cmd.app?.let { CommunicationPolicy.appPackage(it) ?: InstalledApps(context).resolve(it).firstOrNull()?.packageName }
                        ?.let { setPackage(it) }
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                runCatching { context.startActivity(intent) }
                Reply("Opened share sheet with current screen text for ${cmd.target ?: "recipient"}.", ExecutionOutcome.DISPATCH_REQUESTED)
            }
            "copy_data" -> {
                if (app.preferences.privacyMode) return Reply("Clipboard capture is disabled in Privacy Mode.", false)
                val targetQ = cmd.target
                val text = MateControls.active?.explorer?.understanding?.capture(true)?.elements
                    ?.firstOrNull { el ->
                        val label = (el.displayName ?: el.name)
                        targetQ.isNullOrBlank() || label.contains(targetQ, true)
                    }?.let { it.displayName ?: it.name } ?: targetQ.orEmpty()
                if (text.isBlank()) return Reply("No matching on-screen text found to copy.", false)
                val cb = context.getSystemService(ClipboardManager::class.java)
                cb?.setPrimaryClip(ClipData.newPlainText("Mate Copy", text))
                Reply("Copied “${text.take(80)}” to clipboard.")
            }
            "fill_form" -> {
                val controls = MateControls.active ?: return Reply("Enable Mate screen controls to fill form fields.", ExecutionOutcome.WAITING_PERMISSIONS)
                controls.contextualTasks.type(AgentCommand.Type(cmd.content, field = cmd.field))
            }
            "watch_app" -> {
                val appName = cmd.app ?: return Reply("Specify which app to watch.", false)
                val kw = cmd.target?.trim().orEmpty()
                if (kw.isBlank()) return Reply("Specify a keyword or event to watch for.", false)
                val pkg = InstalledApps(context).resolve(appName).firstOrNull()?.packageName ?: appName
                dao.insertAutomationRule(
                    AutomationRuleEntity(ruleKind = "WATCH_APP", target = kw, appPackage = pkg, payload = appName)
                )
                Reply("Watching $appName notifications for “$kw”.")
            }
            "post", "react", "save_item" -> {
                val appName = cmd.app ?: return Reply("Specify which app to open.", false)
                val pkg = InstalledApps(context).resolve(appName).firstOrNull()?.packageName
                    ?: return Reply("Could not find app “$appName”.", false)
                val openRes = InstalledApps(context).open(pkg)
                if (!openRes.completed) return openRes
                val controls = MateControls.active
                if (controls != null) {
                    val label = cmd.target ?: when (cmd.action) {
                        "react" -> "Like"
                        "save_item" -> "Save"
                        else -> "Post"
                    }
                    controls.explorer.select(label)
                }
                Reply("Opened $appName and looked for ${cmd.target ?: cmd.action}.", ExecutionOutcome.DISPATCH_REQUESTED)
            }
            else -> Reply("Unsupported app UI action.", false)
        }
    }

    suspend fun executeAgentControl(cmd: AgentCommand.AgentControlOp): Reply {
        return when (cmd.action) {
            "report_actions" -> {
                val now = System.currentTimeMillis()
                val since = when (cmd.detail?.lowercase(Locale.ROOT)) {
                    "this week", "week" -> now - 7 * 86_400_000L
                    "last hour", "hour" -> now - 3_600_000L
                    else -> LocalDate.now().atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli()
                }
                val events = dao.recentAuditEvents(60).filter { it.createdAt >= since }
                if (events.isEmpty()) Reply("No recorded agent actions found for ${cmd.detail ?: "today"}.")
                else Reply("Actions (${events.size}): " + events.take(8).joinToString("; ") { "${it.riskTier} ${it.actionSummary} [${it.outcomeStatus}]" })
            }
            "summarize_missions" -> {
                val chains = dao.allChains()
                val missions = dao.allMissions()
                val completed = chains.count { it.status == ExecutionOutcome.SUCCEEDED.label || it.status == "Completed" }
                val failed = chains.count { it.status == ExecutionOutcome.FAILED.label || it.status == ExecutionOutcome.EXPIRED.label }
                val activeM = missions.count { it.status == MissionStatus.ACTIVE.name }
                Reply("Missions & workflows: $completed completed, $failed failed/expired, ${chains.count { it.status == "Scheduled" }} scheduled, $activeM active standing mission(s).")
            }
            "active_tasks" -> {
                val graphs = dao.incompleteGraphs().size
                val missions = dao.activeMissions().size
                val recurring = dao.recurringChains().count { !it.paused }
                val rules = dao.activeAutomationRules().size
                val pausedNote = if (app.preferences.agentPaused) " Agent is currently PAUSED." else ""
                Reply("Active background state: $graphs workflow(s), $missions mission(s), $recurring recurring schedule(s), $rules active automation rule(s).$pausedNote")
            }
            "recall" -> {
                val topic = cmd.target.orEmpty()
                val chunks = app.memoryEngine.recallSemantic(topic, topK = 5)
                val notes = dao.allNotes().filter { it.content.contains(topic, true) || it.title.contains(topic, true) }
                val parts = (chunks.map { it.record.content }.filterNot { it.startsWith("recall ", true) || it.startsWith("forget ", true) || it.contains("Recalled for") } + notes.map { it.content }).distinct().take(5)
                if (parts.isEmpty()) Reply("Nothing matched “$topic” in memory or notes.")
                else Reply("Recalled for “$topic”: " + parts.joinToString(" | "))
            }
            "forget" -> {
                val topic = cmd.target?.trim().orEmpty()
                if (topic.isBlank()) return Reply("Specify what topic to forget.", false)
                val chunks = dao.allMemoryChunks().filter { it.content.contains(topic, true) }
                val notes = dao.allNotes().filter { it.content.contains(topic, true) || it.title.contains(topic, true) }
                chunks.forEach { dao.deleteMemoryChunk(it.id) }
                notes.forEach {
                    dao.deleteNote(it.id)
                    app.memoryEngine.removeNoteMemory(it.content)
                }
                Reply("Removed ${chunks.size} memory item(s) and ${notes.size} note(s) matching “$topic”.")
            }
            "set_autonomy" -> {
                val raw = cmd.target?.uppercase(Locale.ROOT).orEmpty()
                val tier = when {
                    "T0" in raw || "READ" in raw -> "T0"
                    "T2" in raw || "FAST" in raw || "TRUST" in raw -> "T2"
                    else -> "T1"
                }
                app.preferences.defaultAutonomyTier = tier
                Reply("Set default autonomy policy to $tier.")
            }
            "pause_all" -> {
                app.preferences.agentPaused = true
                app.orchestrator.cancel(includeRunning = false)
                BroVoiceService.active?.pause()
                Reply("Paused all agent background nudges, voice listening, and active tasks.")
            }
            "resume_all" -> {
                app.preferences.agentPaused = false
                Reply("Resumed normal agent execution and triggers.")
            }
            "confirm_before" -> {
                val actionScope = cmd.target?.trim().orEmpty().ifBlank { "*" }
                dao.insertAutomationRule(AutomationRuleEntity(ruleKind = "CONFIRM_ACTION", target = actionScope))
                dao.allTrustRules().filter { actionScope == "*" || it.toolId.contains(actionScope, true) }
                    .forEach { dao.setTrustRuleEnabled(it.id, false, System.currentTimeMillis()) }
                Reply("Mate will require explicit confirmation before “$actionScope”.")
            }
            "summarize_text" -> {
                val detail = cmd.detail?.trim().orEmpty()
                if (detail.equals("notifications", true) || detail.equals("active notifications", true) || detail.equals("notification", true)) {
                    val items = MateNotificationListener.recent.value
                    return if (items.isEmpty()) Reply("No recent notifications to summarize.")
                    else Reply("Notifications summary: " + items.take(5).joinToString("; ") { "${it.sender}: ${it.text}" })
                }
                val sentences = detail.split(Regex("(?<=[.!?])\\s+")).filter(String::isNotBlank)
                val summary = if (sentences.size <= 2) detail else sentences.take(2).joinToString(" ")
                Reply("Summary: $summary")
            }
            else -> Reply("Unsupported agent control command.", false)
        }
    }

    suspend fun executeCalendar(context: Context, cmd: AgentCommand.CalendarOp): Reply {
        return when (cmd.action) {
            "set_alarm_labeled" -> {
                val spec = cmd.timeSpec.orEmpty()
                val targetMs = TimeScheduleParser.parseTimeSpec("at $spec", System.currentTimeMillis(), ZoneId.systemDefault())
                if (targetMs <= 0L) return Reply("Specify a valid alarm time like 6:30 am.", false)
                val zdt = ZonedDateTime.ofInstant(Instant.ofEpochMilli(targetMs), ZoneId.systemDefault())
                val intent = Intent(AlarmClock.ACTION_SET_ALARM).apply {
                    putExtra(AlarmClock.EXTRA_HOUR, zdt.hour)
                    putExtra(AlarmClock.EXTRA_MINUTES, zdt.minute)
                    putExtra(AlarmClock.EXTRA_MESSAGE, cmd.title.orEmpty())
                    putExtra(AlarmClock.EXTRA_SKIP_UI, false)
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                runCatching { context.startActivity(intent) }.fold(
                    onSuccess = { Reply("Prepared alarm for ${zdt.toLocalTime()} labeled “${cmd.title}”.", ExecutionOutcome.DISPATCH_REQUESTED) },
                    onFailure = { Reply("Clock app could not create that alarm.", false) }
                )
            }
            "add_event" -> {
                val now = System.currentTimeMillis()
                val datePart = if (cmd.dateSpec.equals("tomorrow", true)) "tomorrow " else ""
                val startMs = TimeScheduleParser.parseTimeSpec("${datePart}at ${cmd.timeSpec.orEmpty()}", now, ZoneId.systemDefault())
                    .takeIf { it > 0L } ?: (now + 3_600_000L)
                val intent = Intent(Intent.ACTION_INSERT).apply {
                    data = CalendarContract.Events.CONTENT_URI
                    putExtra(CalendarContract.Events.TITLE, cmd.title ?: "Event")
                    putExtra(CalendarContract.EXTRA_EVENT_BEGIN_TIME, startMs)
                    putExtra(CalendarContract.EXTRA_EVENT_END_TIME, startMs + 3_600_000L)
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                runCatching { context.startActivity(intent) }.fold(
                    onSuccess = { Reply("Opened Calendar to add “${cmd.title}” on ${ReminderScheduler.formatTrigger(startMs)}.", ExecutionOutcome.DISPATCH_REQUESTED) },
                    onFailure = { Reply("No Calendar app handled adding the event.", false) }
                )
            }
            "read_schedule" -> {
                val chains = dao.allChains().filter { it.status == "Scheduled" }
                val rems = dao.allReminders().filter { !it.completed }
                val commits = dao.allCommitments().filter { it.status == "OPEN" }
                val parts = chains.map { "${it.title} (${ReminderScheduler.formatTrigger(it.triggerAtMs)})" } +
                    rems.map { "Reminder: ${it.title}" + if (it.triggerAtMs > 0) " (${ReminderScheduler.formatTrigger(it.triggerAtMs)})" else "" } +
                    commits.map { "Commitment: ${it.title}" }
                if (parts.isEmpty()) Reply("Your schedule is clear for ${cmd.dateSpec ?: "today"}.")
                else Reply("Upcoming schedule (${parts.size}): " + parts.take(8).joinToString("; "))
            }
            "reschedule" -> {
                val titleQ = cmd.title?.trim().orEmpty()
                val newTime = TimeScheduleParser.parseTimeSpec("at ${cmd.timeSpec.orEmpty()}", System.currentTimeMillis(), ZoneId.systemDefault())
                if (newTime <= 0L) return Reply("Specify a valid new date or time.", false)
                val rem = dao.allReminders().firstOrNull { !it.completed && it.title.contains(titleQ, true) }
                if (rem != null) {
                    val updated = rem.copy(triggerAtMs = newTime)
                    dao.deleteReminder(rem.id)
                    val id = dao.insertReminder(updated)
                    ReminderScheduler.schedule(app, updated.copy(id = id))
                    return Reply("Rescheduled reminder “${rem.title}” to ${ReminderScheduler.formatTrigger(newTime)}.")
                }
                val chain = dao.allChains().firstOrNull { it.status == "Scheduled" && it.title.contains(titleQ, true) }
                if (chain != null) {
                    val updated = chain.copy(triggerAtMs = newTime, status = "Scheduled", lastOutput = "Rescheduled")
                    dao.updateChain(updated)
                    ReminderScheduler.scheduleChain(app, updated)
                    return Reply("Rescheduled “${chain.title}” to ${ReminderScheduler.formatTrigger(newTime)}.")
                }
                Reply("No matching scheduled item found for “$titleQ”.", false)
            }
            else -> Reply("Unsupported calendar command.", false)
        }
    }

    suspend fun executeList(cmd: AgentCommand.ListOp): Reply {
        val list = cmd.listName.trim().ifBlank { "shopping list" }
        return when (cmd.action) {
            "add_item" -> {
                val text = cmd.item?.trim().orEmpty()
                if (text.isBlank()) return Reply("Specify what item to add.", false)
                dao.insertChecklistItem(ChecklistItemEntity(listName = list, itemText = text))
                Reply("Added “$text” to $list.")
            }
            "show_list" -> {
                val items = dao.listItems(list)
                if (items.isEmpty()) Reply("Your $list is empty.")
                else Reply("$list: " + items.joinToString(", ") { (if (it.completed) "✓ " else "") + it.itemText })
            }
            "check_item" -> {
                val q = cmd.item?.trim().orEmpty()
                val hit = dao.listItems(list).firstOrNull { !it.completed && it.itemText.contains(q, true) }
                    ?: return Reply("Item “$q” was not found on $list.", false)
                dao.setChecklistItemDone(hit.id, true)
                Reply("Checked off “${hit.itemText}” on $list.")
            }
            else -> Reply("Unsupported list action.", false)
        }
    }

    suspend fun executeFinance(cmd: AgentCommand.FinanceOp): Reply {
        return when (cmd.action) {
            "log_expense", "log_income" -> {
                val rawAmt = cmd.amount.orEmpty()
                val num = Regex("-?\\d+(?:\\.\\d+)?").find(rawAmt)?.value?.toDoubleOrNull()
                    ?: return Reply("Specify a valid numeric amount.", false)
                val currency = rawAmt.replace(Regex("[0-9.,\\s-]"), "").take(6)
                val isExpense = cmd.action == "log_expense"
                val label = cmd.categoryOrSource?.trim().orEmpty().ifBlank { if (isExpense) "general" else "other" }
                dao.insertFinanceEntry(FinanceEntryEntity(kind = if (isExpense) "EXPENSE" else "INCOME", amount = num, currency = currency, categoryOrSource = label))
                var extra = ""
                val cap = app.preferences.spendingAlertThreshold
                if (isExpense && cap > 0f) {
                    val monthStart = LocalDate.now().withDayOfMonth(1).atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli()
                    val monthSpent = dao.financeEntriesSince(monthStart).filter { it.kind == "EXPENSE" }.sumOf { it.amount }
                    if (monthSpent > cap) {
                        extra = " Budget alert: monthly spending (${String.format(Locale.US, "%.2f", monthSpent)}) exceeded ${String.format(Locale.US, "%.2f", cap)}!"
                    }
                }
                Reply("Logged ${if (isExpense) "expense" else "income"} $rawAmt for $label.$extra")
            }
            "summarize_spending" -> {
                val now = System.currentTimeMillis()
                val tf = cmd.timeframe?.lowercase(Locale.ROOT).orEmpty()
                val since = when {
                    "today" in tf -> LocalDate.now().atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli()
                    "week" in tf -> now - 7 * 86_400_000L
                    else -> LocalDate.now().withDayOfMonth(1).atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli()
                }
                val rows = dao.financeEntriesSince(since)
                val exp = rows.filter { it.kind == "EXPENSE" }.sumOf { it.amount }
                val inc = rows.filter { it.kind == "INCOME" }.sumOf { it.amount }
                val topCats = rows.filter { it.kind == "EXPENSE" }
                    .groupBy { it.categoryOrSource.lowercase(Locale.ROOT) }
                    .mapValues { (_, v) -> v.sumOf { it.amount } }
                    .entries.sortedByDescending { it.value }.take(3)
                    .joinToString(", ") { "${it.key}: ${String.format(Locale.US, "%.2f", it.value)}" }
                Reply(
                    String.format(Locale.US, "Summary (%s): Spent %.2f, Income %.2f across %d entries.%s",
                        cmd.timeframe ?: "this month", exp, inc, rows.size, if (topCats.isNotBlank()) " Top: $topCats." else "")
                )
            }
            "bill_reminder" -> {
                val utility = cmd.categoryOrSource ?: "bill"
                val timeStr = cmd.timeframe ?: "tomorrow at 9:00 am"
                TasksExecutor(app).handleReminder(AgentCommand.Reminder("add", "Pay $utility bill", if (timeStr.startsWith("at ")) timeStr else "tomorrow at 9:00 am"))
            }
            "alert_limit" -> {
                val num = Regex("\\d+(?:\\.\\d+)?").find(cmd.amount.orEmpty())?.value?.toFloatOrNull()
                    ?: return Reply("Specify a valid spending alert amount.", false)
                app.preferences.spendingAlertThreshold = num
                Reply("Set monthly spending alert threshold to ${String.format(Locale.US, "%.2f", num)}.")
            }
            else -> Reply("Unsupported finance command.", false)
        }
    }

    suspend fun executeWebMonitor(context: Context, cmd: AgentCommand.WebMonitorOp): Reply {
        return when (cmd.action) {
            "directions", "travel_time" -> {
                val uri = Uri.parse("google.navigation:q=${Uri.encode(cmd.queryOrUrl)}")
                val intent = Intent(Intent.ACTION_VIEW, uri).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                val started = runCatching { context.startActivity(intent); true }.getOrDefault(false)
                if (started) Reply("Opened Maps directions & travel estimate to ${cmd.queryOrUrl}.", ExecutionOutcome.DISPATCH_REQUESTED)
                else {
                    val webGeo = Intent(Intent.ACTION_VIEW, Uri.parse("geo:0,0?q=${Uri.encode(cmd.queryOrUrl)}")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    runCatching { context.startActivity(webGeo) }
                    Reply("Opened location lookup for ${cmd.queryOrUrl}.", ExecutionOutcome.DISPATCH_REQUESTED)
                }
            }
            "track_order" -> {
                val store = cmd.queryOrUrl
                val hit = MateNotificationListener.recent.value.firstOrNull {
                    it.sender.contains(store, true) || it.text.contains("order", true) || it.text.contains("deliver", true)
                }
                if (hit != null) Reply("Latest from ${hit.sender}: ${hit.text}")
                else {
                    InstalledApps(context).resolve(store).firstOrNull()?.packageName?.let { InstalledApps(context).open(it) }
                    Reply("Opened $store so you can check order tracking.", ExecutionOutcome.DISPATCH_REQUESTED)
                }
            }
            "track_monitor", "alert_topic" -> {
                val title = "${cmd.target ?: "Alert"}: ${cmd.queryOrUrl.take(40)}"
                app.missions.createMission(title, "Check updates for ${cmd.queryOrUrl}", TriggerType.TIME_PERIODIC, "*")
                Reply("Registered monitoring mission for “${cmd.queryOrUrl}”.")
            }
            "summarize_url" -> {
                val url = cmd.queryOrUrl.trim()
                if (!app.network.isNetworkEnabled()) {
                    return Reply("Network gate is Offline Only. Enable Allowlisted Connectors and allow this host in Mind -> Tools to fetch webpages.", ExecutionOutcome.WAITING_NETWORK)
                }
                val resp = runCatching { app.network.httpClient.execute(HttpRequestSpec(url = url, toolId = "web.monitor")) }.getOrNull()
                    ?: return Reply("Blocked or failed to fetch URL under Zero-Trust Network policy.", ExecutionOutcome.WAITING_NETWORK)
                if (resp.statusCode !in 200..299) return Reply("Webpage returned HTTP ${resp.statusCode}.", false)
                val plain = resp.body.orEmpty().replace(Regex("<script[^>]*>.*?</script>", RegexOption.DOT_MATCHES_ALL), " ")
                    .replace(Regex("<style[^>]*>.*?</style>", RegexOption.DOT_MATCHES_ALL), " ")
                    .replace(Regex("<[^>]+>"), " ")
                    .replace(Regex("\\s+"), " ").trim().take(600)
                Reply("Summary of $url: $plain")
            }
            "translate", "define", "weather" -> {
                val prompt = when (cmd.action) {
                    "translate" -> "Translate \"${cmd.queryOrUrl}\" into ${cmd.target ?: "English"} concisely."
                    "define" -> "Give a concise definition of \"${cmd.queryOrUrl}\"."
                    else -> "Summarize weather outlook for ${cmd.queryOrUrl}."
                }
                val cloud = app.network.remoteLlmProvider
                if (cloud.isAvailable && app.network.isNetworkEnabled()) {
                    val res = cloud.generate(
                        dev.mate.tools.LlmCompletionRequest(
                            messages = listOf(LlmMessage("system", "You are concise and accurate."), LlmMessage("user", prompt)),
                            maxTokens = 120
                        )
                    )
                    if (res.isSuccess) return Reply(res.getOrThrow())
                }
                Reply("Offline Only mode: Enable LAN LLM or Google/Gemini Search to ${cmd.action} “${cmd.queryOrUrl}”.", ExecutionOutcome.WAITING_NETWORK)
            }
            else -> Reply("Unsupported web action.", false)
        }
    }

    suspend fun executeWellbeing(context: Context, cmd: AgentCommand.WellbeingOp, ctx: ToolExecutionContext): Reply {
        return when (cmd.action) {
            "focus_start" -> {
                val durMs = DeviceControlExecutor.parseDurationMillis(cmd.durationOrTime) ?: 1_800_000L
                val untilMs = System.currentTimeMillis() + durMs
                app.preferences.focusUntilMs = untilMs
                val muted = DndRestorer.begin(context, app, untilMs)
                val note = if (muted) "" else " Grant Do Not Disturb access in Android Settings so Focus Mode can also silence notifications."
                Reply("Started Focus Mode until ${ReminderScheduler.formatTrigger(untilMs)}.$note")
            }
            "app_block_until", "app_limit_daily", "app_lock_auth" -> {
                val appName = cmd.target ?: return Reply("Specify which app to manage.", false)
                val pkg = InstalledApps(context).resolve(appName).firstOrNull()?.packageName ?: appName
                val kind = when (cmd.action) {
                    "app_block_until" -> "APP_BLOCK"
                    "app_limit_daily" -> "APP_LIMIT"
                    else -> "APP_LOCK"
                }
                val now = System.currentTimeMillis()
                val untilMs = if (kind == "APP_BLOCK") {
                    TimeScheduleParser.parseTimeSpec("at ${cmd.durationOrTime.orEmpty()}", now, ZoneId.systemDefault())
                        .takeIf { it > now } ?: (now + (DeviceControlExecutor.parseDurationMillis(cmd.durationOrTime) ?: 3_600_000L))
                } else 0L
                val limitMins = (DeviceControlExecutor.parseDurationMillis(cmd.durationOrTime)?.div(60_000L) ?: 30L).toString()
                dao.disableAutomationRulesForTarget(kind, pkg)
                dao.insertAutomationRule(
                    AutomationRuleEntity(ruleKind = kind, target = appName, appPackage = pkg, payload = limitMins, untilMs = untilMs)
                )
                val note = if (MateControls.active == null) " Enable Mate screen controls to enforce foreground locks/blocks automatically." else ""
                when (kind) {
                    "APP_BLOCK" -> Reply("Blocked $appName until ${ReminderScheduler.formatTrigger(untilMs)}.$note")
                    "APP_LIMIT" -> Reply("Limited $appName daily usage to $limitMins min.$note")
                    else -> Reply("Marked $appName as authentication-locked.$note")
                }
            }
            "screen_time_report" -> {
                val appOps = context.getSystemService(AppOpsManager::class.java)
                val mode = appOps?.checkOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), context.packageName)
                if (mode != AppOpsManager.MODE_ALLOWED) {
                    runCatching { context.startActivity(Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
                    return Reply("Grant Usage Access in Android Settings to read screen time stats.", ExecutionOutcome.WAITING_PERMISSIONS)
                }
                val usm = context.getSystemService(UsageStatsManager::class.java)
                    ?: return Reply("Usage stats service unavailable.", false)
                val now = System.currentTimeMillis()
                val since = if (cmd.durationOrTime?.contains("week", true) == true) now - 7 * 86_400_000L
                    else LocalDate.now().atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli()
                val stats = usm.queryUsageStats(UsageStatsManager.INTERVAL_DAILY, since, now).orEmpty()
                    .filter { it.totalTimeInForeground >= 60_000L }
                    .groupBy { it.packageName }
                    .mapValues { (_, list) -> list.sumOf { it.totalTimeInForeground } / 60_000L }
                    .entries.sortedByDescending { it.value }.take(5)
                if (stats.isEmpty()) Reply("No app screen time above 1 minute recorded yet.")
                else Reply("Screen time (${cmd.durationOrTime ?: "today"}): " + stats.joinToString(", ") { (pkg, mins) ->
                    val label = runCatching { context.packageManager.getApplicationLabel(context.packageManager.getApplicationInfo(pkg, 0)).toString() }.getOrDefault(pkg)
                    "$label ${mins}m"
                })
            }
            "dismiss_app_notifications" -> {
                val listener = MateNotificationListener.active
                    ?: return Reply("Enable Notification Reader access first.", ExecutionOutcome.WAITING_PERMISSIONS)
                val target = cmd.target.orEmpty()
                val count = listener.dismissForApp(context, target)
                Reply("Dismissed $count notification(s) from $target.")
            }
            "hide_lockscreen_sensitive" -> {
                val lockscreenSettings = if (android.os.Build.VERSION.SDK_INT >= 29) Settings.ACTION_NOTIFICATION_ASSISTANT_SETTINGS
                    else Settings.ACTION_SECURITY_SETTINGS
                runCatching { context.startActivity(Intent(lockscreenSettings).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
                    .onFailure { runCatching { context.startActivity(Intent(Settings.ACTION_SECURITY_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) } }
                Reply("Opened Android lock-screen notification privacy settings. Mate Privacy Mode also hides transcripts & payloads.")
            }
            "clear_app_cache" -> {
                val target = cmd.target ?: return Reply("Specify which app's cache to clear.", false)
                val pkg = InstalledApps(context).resolve(target).firstOrNull()?.packageName
                    ?: return Reply("Could not find installed app “$target”.", false)
                val intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$pkg")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                runCatching { context.startActivity(intent) }
                Reply("Opened App Info for $target — tap Storage & cache -> Clear cache.", ExecutionOutcome.DISPATCH_REQUESTED)
            }
            "live_location_share", "emergency_protocol" -> {
                val contact = cmd.target?.takeIf { it.isNotBlank() } ?: return Reply("Specify an emergency/location contact.", false)
                val hasLoc = ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
                val lm = context.getSystemService(LocationManager::class.java)
                val loc = if (hasLoc && lm != null) {
                    runCatching {
                        lm.getLastKnownLocation(LocationManager.GPS_PROVIDER)
                            ?: lm.getLastKnownLocation(LocationManager.NETWORK_PROVIDER)
                    }.getOrNull()
                } else null
                val locText = if (loc != null) "https://maps.google.com/?q=${loc.latitude},${loc.longitude}"
                    else "(location unavailable — grant Location access)"
                val msg = if (cmd.action == "emergency_protocol") {
                    "EMERGENCY SOS from Mate user. Current location: $locText"
                } else {
                    app.preferences.liveLocationContact = contact
                    app.preferences.liveLocationUntilMs = System.currentTimeMillis() + (DeviceControlExecutor.parseDurationMillis(cmd.durationOrTime) ?: 1_800_000L)
                    "Sharing live location (${cmd.durationOrTime ?: "30m"}): $locText"
                }
                val eval = app.autonomy.evaluateTool("wellbeing.control", RiskTier.T2, "recipient:$contact")
                if (!eval.canAutoExecute && ctx.extras["dagApproved"] != true) {
                    return Reply("Confirm before sending $msg to $contact.", ExecutionOutcome.AWAITING_APPROVAL)
                }
                CommunicationActions(app).perform(context, AgentCommand.Communicate(CommunicationKind.Message, contact, msg, CommunicationPolicy.whatsappPackage), ctx)
            }
            else -> Reply("Unsupported wellbeing action.", false)
        }
    }

    private fun computeNextOccurrence(action: String, schedule: String, nowMs: Long, zone: ZoneId): Pair<Long, String>? {
        val nowZdt = ZonedDateTime.ofInstant(Instant.ofEpochMilli(nowMs), zone)
        return when (action) {
            "daily" -> {
                val t = parseTime(schedule.removePrefix("daily at").trim()) ?: return null
                var target = ZonedDateTime.of(nowZdt.toLocalDate(), t, zone)
                if (target.toInstant().toEpochMilli() <= nowMs) target = target.plusDays(1)
                target.toInstant().toEpochMilli() to "DAILY@${t}"
            }
            "weekly" -> {
                val m = Regex("every\\s+(monday|tuesday|wednesday|thursday|friday|saturday|sunday)\\s+at\\s+(.+)", RegexOption.IGNORE_CASE).matchEntire(schedule) ?: return null
                val dow = DayOfWeek.valueOf(m.groupValues[1].uppercase(Locale.ROOT))
                val t = parseTime(m.groupValues[2].trim()) ?: return null
                var target = ZonedDateTime.of(nowZdt.toLocalDate().with(TemporalAdjusters.nextOrSame(dow)), t, zone)
                if (target.toInstant().toEpochMilli() <= nowMs) target = target.plusWeeks(1)
                target.toInstant().toEpochMilli() to "WEEKLY:${dow.name}@$t"
            }
            else -> {
                val ms = DeviceControlExecutor.parseDurationMillis(schedule.removePrefix("every").trim()) ?: return null
                (nowMs + ms) to "INTERVAL:$ms"
            }
        }
    }

    fun computeNextFromRule(rule: String, nowMs: Long, zone: ZoneId): Long? {
        val nowZdt = ZonedDateTime.ofInstant(Instant.ofEpochMilli(nowMs), zone)
        return when {
            rule.startsWith("DAILY@") -> {
                val t = runCatching { LocalTime.parse(rule.removePrefix("DAILY@")) }.getOrNull() ?: return null
                var target = ZonedDateTime.of(nowZdt.toLocalDate(), t, zone)
                if (target.toInstant().toEpochMilli() <= nowMs) target = target.plusDays(1)
                target.toInstant().toEpochMilli()
            }
            rule.startsWith("WEEKLY:") -> {
                val parts = rule.removePrefix("WEEKLY:").split('@')
                val dow = runCatching { DayOfWeek.valueOf(parts.getOrNull(0).orEmpty()) }.getOrNull() ?: return null
                val t = runCatching { LocalTime.parse(parts.getOrNull(1).orEmpty()) }.getOrNull() ?: return null
                var target = ZonedDateTime.of(nowZdt.toLocalDate().with(TemporalAdjusters.nextOrSame(dow)), t, zone)
                if (target.toInstant().toEpochMilli() <= nowMs) target = target.plusWeeks(1)
                target.toInstant().toEpochMilli()
            }
            rule.startsWith("INTERVAL:") -> {
                val ms = rule.removePrefix("INTERVAL:").toLongOrNull() ?: return null
                nowMs + ms
            }
            else -> null
        }
    }

    private fun parseTime(raw: String): LocalTime? {
        val ms = TimeScheduleParser.parseTimeSpec("at $raw", 0L, ZoneId.systemDefault())
        if (ms <= 0L) return null
        return ZonedDateTime.ofInstant(Instant.ofEpochMilli(ms), ZoneId.systemDefault()).toLocalTime()
    }
}
