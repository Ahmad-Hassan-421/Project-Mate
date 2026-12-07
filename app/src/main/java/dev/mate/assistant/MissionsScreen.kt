package dev.mate.assistant

import android.app.AlarmManager
import android.app.TimePickerDialog
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import dev.mate.commands.AgentCommand
import dev.mate.commands.AgentParser
import dev.mate.commands.ExecutionOutcome
import dev.mate.proactive.MissionStatus
import dev.mate.proactive.TriggerType
import dev.mate.tools.RiskTier
import dev.mate.tools.ScheduledExecutionMode
import kotlinx.coroutines.launch
import java.util.Calendar
import java.util.Locale

/**
 * Dot Destination #2 — Missions (Proactive & Schedule).
 * Unified timeline for Standing Missions, Scheduled Automations, Recurring Routines,
 * and Open Commitments.
 */
@Composable
internal fun MissionsScreen(
    onRunChain: (ScheduledChainEntity) -> Unit,
    onRunRoutine: (String) -> Unit
) {
    val context = LocalContext.current
    val app = context.applicationContext as MateApp
    val dao = app.tasksStore.tasks()
    val chains by dao.observeScheduledChains().collectAsState(emptyList())
    val reminders by dao.observeReminders().collectAsState(emptyList())
    val missions by dao.observeMissions().collectAsState(emptyList())
    val routines by dao.observeRoutines().collectAsState(emptyList())
    val commitments by dao.observeCommitments().collectAsState(emptyList())
    val suggestions by app.missions.suggestions.collectAsState()
    val graphs by dao.observeGraphs().collectAsState(emptyList())
    val approvals by dao.observeApprovals().collectAsState(emptyList())
    val preferenceRevision by app.preferences.revision.collectAsState()
    val privacy = remember(preferenceRevision) { app.preferences.privacyMode }
    val scope = rememberCoroutineScope()

    var section by remember { mutableStateOf(0) } // 0 = Schedule & Automations, 1 = Standing Missions, 2 = Commitments & Routines
    var input by remember { mutableStateOf("") }
    var selectedTime by remember { mutableStateOf("") }
    var feedback by remember { mutableStateOf("") }
    var executionMode by remember { mutableStateOf(ScheduledExecutionMode.RUN_QUIETLY) }
    var deadlineMinutes by remember { mutableStateOf<Int?>(null) }
    var editing by remember { mutableStateOf<ScheduledChainEntity?>(null) }
    var removing by remember { mutableStateOf<ScheduledChainEntity?>(null) }
    var expanded by remember { mutableStateOf<Long?>(null) }
    var removeReminder by remember { mutableStateOf<ReminderEntity?>(null) }
    var dataChange by remember { mutableStateOf<DataChange?>(null) }

    dataChange?.let { change ->
        ConfirmDataChange(change.title, change.description, change.actionLabel, onDismiss = { dataChange = null }, onConfirm = {
            dataChange = null
            scope.launch { change.perform() }
        })
    }

    editing?.let { ScheduledMissionEditDialog(app, it) { editing = null } }
    removing?.let { chain ->
        val delete = chain.status !in ScheduledMissionEditor.cancellable
        ConfirmDataChange(
            if (delete) "Delete saved mission?" else "Cancel scheduled mission?",
            if (delete) "Remove this saved mission from the schedule list. Activity and dispatch records are retained."
            else "Stop future execution and expire any pending approvals. Existing results are retained.",
            if (delete) "Delete mission" else "Cancel mission",
            onDismiss = { removing = null },
            onConfirm = {
                removing = null
                scope.launch { feedback = ScheduledMissionEditor(app).remove(chain, delete).body }
            }
        )
    }
    removeReminder?.let { reminder ->
        ConfirmDataChange("Delete reminder?", "Remove this reminder and its alarm from Mate.", "Delete reminder",
            onDismiss = { removeReminder = null }, onConfirm = {
                removeReminder = null
                scope.launch { dao.deleteReminder(reminder.id); ReminderScheduler.cancel(context, reminder.id) }
            })
    }

    var missionTitle by remember { mutableStateOf("") }
    var missionGoal by remember { mutableStateOf("") }
    var missionTrigger by remember { mutableStateOf(TriggerType.BATTERY_THRESHOLD) }
    var missionRule by remember { mutableStateOf("battery <= 20") }

    var statusTick by remember { mutableStateOf(0) }
    val owner = LocalLifecycleOwner.current
    DisposableEffect(owner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) statusTick++
        }
        owner.lifecycle.addObserver(observer)
        onDispose { owner.lifecycle.removeObserver(observer) }
    }
    val am = remember { context.getSystemService(AlarmManager::class.java) }
    val controlsReady = remember(statusTick) { MateControls.active != null }
    val exactAlarmsReady = remember(statusTick) { Build.VERSION.SDK_INT < 31 || am?.canScheduleExactAlarms() == true }

    fun submitSchedule(timeOverride: String? = null) {
        val rawText = input.trim()
        if (rawText.isBlank()) {
            feedback = "Type what you want Mate to do first."
            return
        }
        val original = AgentParser.parse(rawText)
        val explicitTime = timeOverride ?: selectedTime
        val parsed = if (explicitTime.isBlank() || original is AgentCommand.ScheduledChain ||
            original is AgentCommand.Reminder || original is AgentCommand.Clarify
        ) original else AgentParser.parse("$explicitTime, $rawText")

        scope.launch {
            when (parsed) {
                is AgentCommand.ScheduledBatch -> {
                    val res = TasksExecutor(app).handleScheduledBatch(parsed, executionMode = executionMode, deadlineMinutes = deadlineMinutes)
                    feedback = res.body
                    if (res.outcome == ExecutionOutcome.SCHEDULED) { input = ""; selectedTime = "" }
                }
                is AgentCommand.ScheduledChain -> {
                    val res = TasksExecutor(app).handleScheduledChain(parsed, executionMode = executionMode, deadlineMinutes = deadlineMinutes)
                    feedback = res.body
                    if (res.outcome == ExecutionOutcome.SCHEDULED) { input = ""; selectedTime = "" }
                }
                is AgentCommand.Reminder -> {
                    val res = TasksExecutor(app).handleReminder(parsed)
                    feedback = res.body
                    if (res.completed || res.outcome == ExecutionOutcome.SCHEDULED) { input = ""; selectedTime = "" }
                }
                is AgentCommand.Clarify -> feedback = parsed.question
                else -> {
                    if (parsed !is AgentCommand.Unknown) {
                        feedback = "Pick a time chip below (like +1 min or Pick time) to schedule “$rawText”."
                    } else {
                        val tSpec = timeOverride ?: selectedTime
                        if (tSpec.isNotBlank()) {
                            val res = TasksExecutor(app).handleReminder(AgentCommand.Reminder("add", rawText, tSpec))
                            feedback = res.body
                            if (res.completed || res.outcome == ExecutionOutcome.SCHEDULED) { input = ""; selectedTime = "" }
                        } else {
                            feedback = "Include a time (e.g. ‘at 3:00 pm’ or ‘in 5 minutes’) or tap a time chip below."
                        }
                    }
                }
            }
        }
    }

    Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf(
                "Automations (${chains.size + reminders.size})",
                "Missions (${missions.count { it.status == "ACTIVE" }})",
                "Commitments & Routines (${commitments.count { it.status == "OPEN" } + routines.size})"
            ).forEachIndexed { idx, label ->
                FilterChip(
                    selected = section == idx,
                    onClick = { section = idx },
                    label = { Text(label) },
                    modifier = Modifier.testTag("missions_tab_$idx")
                )
            }
        }

        if (!controlsReady || !exactAlarmsReady) {
            Card(
                Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(14.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer)
            ) {
                Row(
                    Modifier.padding(12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        if (!controlsReady) "Enable Mate Accessibility so scheduled WhatsApp/app tasks can run."
                        else "Without exact-alarm access, Android may deliver scheduled alarms later.",
                        Modifier.weight(1f),
                        style = MaterialTheme.typography.bodySmall
                    )
                    FilledTonalButton(onClick = {
                        val intent = if (!controlsReady) Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)
                        else if (Build.VERSION.SDK_INT >= 31) Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM, Uri.parse("package:${context.packageName}"))
                        else Intent(Settings.ACTION_SETTINGS)
                        runCatching { context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
                    }) { Text(if (!controlsReady) "Enable" else "Allow") }
                }
            }
        }

        when (section) {
            0 -> LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                item("schedule_form") {
                    Card(Modifier.fillMaxWidth(), shape = RoundedCornerShape(16.dp)) {
                    Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text("Schedule a Command or Reminder", style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary)
                        OutlinedTextField(
                            value = input,
                            onValueChange = { input = it.take(300) },
                            label = { Text("e.g. Open WhatsApp and message Mama hello at 3:00 pm") },
                            modifier = Modifier.fillMaxWidth().testTag("schedule_input"),
                            maxLines = 3
                        )
                        Row(
                            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            listOf("in 1 min" to "in 1 minute", "in 5 min" to "in 5 minutes", "in 15 min" to "in 15 minutes").forEach { (chipLabel, spec) ->
                                FilterChip(
                                    selected = selectedTime == spec,
                                    onClick = { selectedTime = if (selectedTime == spec) "" else spec },
                                    label = { Text(chipLabel) }
                                )
                            }
                            FilterChip(
                                selected = selectedTime.startsWith("at "),
                                onClick = {
                                    val cal = Calendar.getInstance()
                                    TimePickerDialog(
                                        context,
                                        { _, hourOfDay, minute ->
                                            val h12 = ((hourOfDay + 11) % 12) + 1
                                            val amPm = if (hourOfDay < 12) "am" else "pm"
                                            selectedTime = String.format(Locale.US, "at %d:%02d %s", h12, minute, amPm)
                                        },
                                        cal.get(Calendar.HOUR_OF_DAY),
                                        cal.get(Calendar.MINUTE),
                                        false
                                    ).show()
                                },
                                label = { Text(if (selectedTime.startsWith("at ")) selectedTime else "Pick time") }
                            )
                        }
                        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            ScheduledExecutionMode.entries.forEach { mode ->
                                FilterChip(
                                    selected = executionMode == mode,
                                    onClick = { executionMode = mode },
                                    label = { Text(mode.label) }
                                )
                            }
                        }
                        Text(
                            if (executionMode == ScheduledExecutionMode.RUN_QUIETLY)
                                "Screen actions wait for you to choose Run now."
                            else "Mate may open apps when the screen is unlocked and Android permits it.",
                            style = MaterialTheme.typography.bodySmall
                        )
                        Text("Execution deadline", style = MaterialTheme.typography.labelMedium)
                        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            listOf(null to "Default", 5 to "+5 min", 15 to "+15 min", 30 to "+30 min", 60 to "+60 min").forEach { (minutes, label) ->
                                FilterChip(
                                    selected = deadlineMinutes == minutes,
                                    onClick = { deadlineMinutes = minutes },
                                    label = { Text(label) }
                                )
                            }
                        }
                        if (deadlineMinutes == null) {
                            Text("Outgoing messages expire 15 minutes after their scheduled time.", style = MaterialTheme.typography.bodySmall)
                        }
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button(
                                onClick = { submitSchedule() },
                                enabled = input.isNotBlank(),
                                modifier = Modifier.testTag("schedule_submit")
                            ) { Text("Schedule") }
                            if (selectedTime.isNotBlank()) {
                                Text("Time: $selectedTime", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                            }
                        }
                        if (feedback.isNotBlank()) Text(feedback, style = MaterialTheme.typography.bodySmall)
                    }
                }
                }
                    items(chains, key = { "chain_${it.id}" }) { chain ->
                        Card(Modifier.fillMaxWidth(), shape = RoundedCornerShape(14.dp)) {
                            Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Text(if (privacy) "Scheduled mission" else chain.title, Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
                                    val status = if (chain.status == "Completed") "Previously marked complete" else chain.status
                                    Text(status, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                                }
                                val mode = ScheduledExecutionMode.entries.firstOrNull { it.name == chain.executionMode }
                                    ?: ScheduledExecutionMode.RUN_QUIETLY
                                Text("${ReminderScheduler.formatTrigger(chain.triggerAtMs)} · ${mode.label}", style = MaterialTheme.typography.bodySmall)
                                val deadline = remember(chain) { ScheduledPayload.deadline(chain) }
                                if (deadline > 0L) {
                                    Text("Expires ${ReminderScheduler.formatTrigger(deadline)}", style = MaterialTheme.typography.bodySmall)
                                }
                                if (!privacy && chain.lastOutput.isNotBlank()) Text(chain.lastOutput, style = MaterialTheme.typography.bodySmall)
                                val graph = graphs.firstOrNull { it.scheduledChainId == chain.id }
                                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    if (chain.status in setOf("Scheduled", "Pending unlock", "Pending controls",
                                            "Waiting for foreground access", "Waiting for network")) {
                                        TextButton(onClick = { onRunChain(chain) }) { Text("Run now") }
                                    }
                                    if (chain.status in ScheduledMissionEditor.editable) TextButton(onClick = { editing = chain }) { Text("Edit") }
                                    if (graph != null) TextButton(onClick = { expanded = if (expanded == chain.id) null else chain.id }) { Text("Details") }
                                    if (chain.status != ExecutionOutcome.RUNNING.label) {
                                        TextButton(onClick = { removing = chain }) { Text(if (chain.status in ScheduledMissionEditor.cancellable) "Cancel" else "Delete") }
                                    }
                                }
                                if (graph != null && expanded == chain.id) ScheduledMissionDetails(app, graph, privacy)
                                if (graph != null) approvals.filter { it.graphId == graph.graphId && it.status == "PENDING" }.forEach { request ->
                                    InlineApprovalCard(
                                        request = request,
                                        onApproveOnce = { scope.launch { app.autonomy.resolveApproval(request.id, "ONCE") } },
                                        onAlwaysAllow = { scope.launch { app.autonomy.resolveApproval(request.id, "RULE") } },
                                        onReject = { scope.launch { app.autonomy.resolveApproval(request.id, "REJECT") } },
                                        privacy = privacy
                                    )
                                }
                            }
                        }
                    }
                    items(reminders, key = { "rem_${it.id}" }) { rem ->
                        Card(Modifier.fillMaxWidth(), shape = RoundedCornerShape(14.dp)) {
                            Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                                Column(Modifier.weight(1f)) {
                                    Text(if (privacy) "Reminder" else rem.title, style = MaterialTheme.typography.titleSmall)
                                    Text(
                                        (if (rem.triggerAtMs > 0L) ReminderScheduler.formatTrigger(rem.triggerAtMs) else "No timer") +
                                            if (rem.completed) " · Done" else "",
                                        style = MaterialTheme.typography.bodySmall
                                    )
                                }
                                if (!rem.completed) {
                                    TextButton(onClick = {
                                        ReminderScheduler.cancel(context, rem.id)
                                        scope.launch { dao.setReminderCompleted(rem.id, true) }
                                    }) { Text("Done") }
                                }
                                TextButton(onClick = { removeReminder = rem }) { Text("Delete") }
                            }
                        }
                    }
            }
            1 -> {
                Card(Modifier.fillMaxWidth(), shape = RoundedCornerShape(16.dp)) {
                    Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("New Standing Mission", style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary)
                        OutlinedTextField(missionTitle, { missionTitle = it.take(80) }, label = { Text("Mission title") }, modifier = Modifier.fillMaxWidth().testTag("mission_title_input"), singleLine = true)
                        OutlinedTextField(missionGoal, { missionGoal = it.take(180) }, label = { Text("Goal / Nudge text") }, modifier = Modifier.fillMaxWidth().testTag("mission_goal_input"), singleLine = true)
                        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            listOf(
                                TriggerType.BATTERY_THRESHOLD to "Battery",
                                TriggerType.NOTIFICATION_POSTED to "Notification",
                                TriggerType.COMMITMENT_DUE to "Commitment",
                                TriggerType.TIME_PERIODIC to "Periodic"
                            ).forEach { (type, label) ->
                                FilterChip(selected = missionTrigger == type, onClick = {
                                    missionTrigger = type
                                    missionRule = when (type) {
                                        TriggerType.BATTERY_THRESHOLD -> "battery <= 20"
                                        TriggerType.NOTIFICATION_POSTED -> "package == com.whatsapp"
                                        TriggerType.COMMITMENT_DUE -> "minutes_left <= 30"
                                        else -> "*"
                                    }
                                }, label = { Text(label) })
                            }
                        }
                        OutlinedTextField(missionRule, { missionRule = it.take(120) }, label = { Text("Condition rule") }, modifier = Modifier.fillMaxWidth(), singleLine = true)
                        Button(
                            enabled = missionTitle.isNotBlank() && missionGoal.isNotBlank(),
                            modifier = Modifier.testTag("mission_create_btn"),
                            onClick = {
                                val t = missionTitle.trim(); val g = missionGoal.trim(); val r = missionRule.trim(); val tr = missionTrigger
                                missionTitle = ""; missionGoal = ""
                                scope.launch {
                                    app.missions.createMission(t, g, tr, r, autonomyTierCap = RiskTier.T1)
                                }
                            }
                        ) { Text("Create Mission") }
                    }
                }
                LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(suggestions, key = { "sug_${it.id}" }) { sug ->
                        ProactiveSuggestionCard(sug) {
                            scope.launch { app.missions.acceptSuggestion(sug) }
                        }
                    }
                    if (missions.isEmpty() && suggestions.isEmpty()) item {
                        Text("No standing missions yet. Create one above to run background triggers automatically.")
                    }
                    items(missions, key = { "mis_${it.id}" }) { m ->
                        Card(Modifier.fillMaxWidth(), shape = RoundedCornerShape(14.dp)) {
                            Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Text(if (privacy) "Standing mission" else m.title, Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
                                    Text(m.status, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
                                }
                                if (!privacy) Text("${m.goalPrompt} · rule: ${m.conditionRule.ifBlank { "always" }}", style = MaterialTheme.typography.bodySmall)
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    val isPaused = m.status == MissionStatus.PAUSED.name
                                    TextButton(onClick = {
                                        val next = if (isPaused) MissionStatus.ACTIVE.name else MissionStatus.PAUSED.name
                                        scope.launch { dao.updateMissionStatus(m.id, next, System.currentTimeMillis()) }
                                    }) { Text(if (isPaused) "Resume" else "Pause") }
                                    TextButton(onClick = { dataChange = DataChange("Delete standing mission?",
                                        "Remove this standing mission and stop evaluating its trigger.", "Delete mission") { dao.deleteMission(m.id) } }) { Text("Delete") }
                                }
                            }
                        }
                    }
                }
            }
            else -> {
                LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    item { Text("Open Commitments", style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary) }
                    if (commitments.isEmpty()) item { Text("No commitments tracked yet.") }
                    items(commitments, key = { "com_${it.id}" }) { c ->
                        Card(Modifier.fillMaxWidth()) {
                            Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                                Column(Modifier.weight(1f)) {
                                    Text(if (privacy) "Commitment" else c.title, style = MaterialTheme.typography.titleSmall)
                                    val due = if (c.dueAt > 0L) " · Due ${ReminderScheduler.formatTrigger(c.dueAt)}" else ""
                                    Text("${c.status}$due", style = MaterialTheme.typography.bodySmall)
                                }
                                if (c.status == "OPEN") {
                                    TextButton(onClick = { scope.launch { dao.updateCommitmentStatus(c.id, "DONE", System.currentTimeMillis()) } }) { Text("Done") }
                                }
                                TextButton(onClick = { dataChange = DataChange("Delete commitment?",
                                    "Remove this saved commitment.", "Delete commitment") { dao.deleteCommitment(c.id) } }) { Text("Delete") }
                            }
                        }
                    }
                    item {
                        Spacer(Modifier.height(6.dp))
                        Text("Reusable Routines", style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
                    }
                    if (routines.isEmpty()) item { Text("No routines yet. Say “Create routine morning as check battery and today's date”.") }
                    items(routines, key = { "rou_${it.id}" }) { r ->
                        Card(Modifier.fillMaxWidth()) {
                            Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Text(if (privacy) "Saved routine" else r.name, style = MaterialTheme.typography.titleSmall)
                                if (!privacy) Text(r.stepsRaw.replace("\n", " → "), style = MaterialTheme.typography.bodySmall)
                                Row {
                                    Button(enabled = !privacy, onClick = { onRunRoutine(r.name) }) { Text("Run") }
                                    TextButton(onClick = { dataChange = DataChange("Delete routine?",
                                        "Remove this saved routine definition.", "Delete routine") { dao.deleteRoutine(r.id) } }) { Text("Delete") }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
