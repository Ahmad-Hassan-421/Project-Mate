package dev.mate.assistant

import android.app.TimePickerDialog
import androidx.compose.foundation.BorderStroke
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
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import dev.mate.commands.ExecutionOutcome
import dev.mate.proactive.MissionStatus
import dev.mate.proactive.TriggerType
import dev.mate.tools.RiskTier
import dev.mate.tools.ScheduledExecutionMode
import kotlinx.coroutines.launch
import java.util.Calendar
import java.util.Locale
import java.util.TimeZone

/**
 * Tab #2 — Tasks (Web UI Parity: Active | Waiting | Done + Clean Automation Composer).
 * Zero legacy command presets; uses two-dark-shade high-contrast surfaces and neutral placeholders.
 */
@Composable
internal fun TasksHubScreen(
    onRunLocalChain: (ScheduledChainEntity) -> Unit
) {
    val context = LocalContext.current
    val app = context.applicationContext as MateApp
    val dao = app.tasksStore.tasks()
    val scope = rememberCoroutineScope()

    val cloudTasks by app.cloudSync.tasks.collectAsState()
    val cloudState by app.cloudSync.state.collectAsState()
    val chains by dao.observeScheduledChains().collectAsState(emptyList())
    val reminders by dao.observeReminders().collectAsState(emptyList())
    val missions by dao.observeMissions().collectAsState(emptyList())
    val approvals by dao.observeApprovals().collectAsState(emptyList())
    val prefRevision by app.preferences.revision.collectAsState()
    val privacy = remember(prefRevision) { app.preferences.privacyMode }

    var filter by remember { mutableStateOf("Active") } // Active | Waiting | Done | Automation
    var showCreate by remember { mutableStateOf(false) }

    // Clean task / schedule composer state
    var taskDraft by remember { mutableStateOf("") }
    var timeDraft by remember { mutableStateOf("") }
    var createStatus by remember { mutableStateOf<String?>(null) }

    // Clean automation rule composer state
    var autoTitle by remember { mutableStateOf("") }
    var autoAction by remember { mutableStateOf("") }
    var autoTrigger by remember { mutableStateOf(TriggerType.TIME_PERIODIC) }
    var autoRule by remember { mutableStateOf("") }

    var editing by remember { mutableStateOf<ScheduledChainEntity?>(null) }
    editing?.let { ScheduledMissionEditDialog(app, it) { editing = null } }

    LaunchedEffect(Unit) {
        if (app.cloudSync.isConfiguredAndPermitted()) app.cloudSync.refresh()
    }

    Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            listOf("Active", "Waiting", "Done", "Automation").forEachIndexed { idx, tab ->
                FilterChip(
                    selected = filter == tab,
                    onClick = { filter = tab },
                    modifier = Modifier.testTag("tasks_filter_$idx"),
                    label = { Text(tab) }
                )
            }
            Spacer(Modifier.width(4.dp))
            FilledTonalButton(
                onClick = { showCreate = !showCreate },
                shape = RoundedCornerShape(10.dp),
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)
            ) {
                Text(if (showCreate) "Close" else "+ New Task")
            }
        }

        if (showCreate) {
            DotSurfaceCard {
                Text(
                    if (filter == "Automation") "New Automation Rule" else "Create Task or Schedule",
                    style = MaterialTheme.typography.titleSmall,
                    color = MateCyan,
                    fontWeight = FontWeight.SemiBold
                )
                if (filter == "Automation") {
                    OutlinedTextField(
                        value = autoTitle,
                        onValueChange = { autoTitle = it.take(80) },
                        label = { Text("Rule name") },
                        placeholder = { Text("Enter a short rule name") },
                        modifier = Modifier.fillMaxWidth().testTag("mission_title_input"),
                        singleLine = true
                    )
                    OutlinedTextField(
                        value = autoAction,
                        onValueChange = { autoAction = it.take(180) },
                        label = { Text("Instruction") },
                        placeholder = { Text("Describe what should happen when triggered") },
                        modifier = Modifier.fillMaxWidth().testTag("mission_goal_input"),
                        singleLine = true
                    )
                    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        listOf(
                            TriggerType.TIME_PERIODIC to "Periodic",
                            TriggerType.BATTERY_THRESHOLD to "Battery",
                            TriggerType.NOTIFICATION_POSTED to "Notification",
                            TriggerType.COMMITMENT_DUE to "Deadline"
                        ).forEach { (type, label) ->
                            FilterChip(
                                selected = autoTrigger == type,
                                onClick = { autoTrigger = type },
                                label = { Text(label) }
                            )
                        }
                    }
                    OutlinedTextField(
                        value = autoRule,
                        onValueChange = { autoRule = it.take(100) },
                        label = { Text("Condition (optional)") },
                        placeholder = { Text("Enter trigger condition") },
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true
                    )
                    Button(
                        enabled = autoTitle.isNotBlank() && autoAction.isNotBlank(),
                        modifier = Modifier.fillMaxWidth().testTag("mission_create_btn"),
                        shape = RoundedCornerShape(10.dp),
                        onClick = {
                            val t = autoTitle.trim(); val a = autoAction.trim(); val r = autoRule.trim().ifBlank { "*" }
                            autoTitle = ""; autoAction = ""; autoRule = ""
                            scope.launch {
                                app.missions.createMission(t, a, autoTrigger, r, autonomyTierCap = RiskTier.T1)
                                createStatus = "Automation rule created."
                                showCreate = false
                            }
                        }
                    ) { Text("Save Rule") }
                } else {
                    OutlinedTextField(
                        value = taskDraft,
                        onValueChange = { taskDraft = it.take(220) },
                        label = { Text("Task description") },
                        placeholder = { Text("Enter task or reminder details") },
                        modifier = Modifier.fillMaxWidth().testTag("schedule_input"),
                        maxLines = 3
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        OutlinedTextField(
                            value = timeDraft,
                            onValueChange = { timeDraft = it.take(20) },
                            label = { Text("Time (optional)") },
                            placeholder = { Text("HH:MM") },
                            modifier = Modifier.weight(1f),
                            singleLine = true
                        )
                        OutlinedButton(onClick = {
                            val cal = Calendar.getInstance()
                            TimePickerDialog(context, { _, h, m ->
                                timeDraft = String.format(Locale.US, "%02d:%02d", h, m)
                            }, cal.get(Calendar.HOUR_OF_DAY), cal.get(Calendar.MINUTE), true).show()
                        }) { Text("Pick") }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                        if (cloudState.connected) {
                            Button(
                                enabled = taskDraft.isNotBlank(),
                                modifier = Modifier.weight(1f),
                                shape = RoundedCornerShape(10.dp),
                                onClick = {
                                    val desc = taskDraft.trim()
                                    taskDraft = ""
                                    scope.launch {
                                        app.cloudSync.sendCloudMessage("/task $desc")
                                        createStatus = "Synced cloud task."
                                        showCreate = false
                                    }
                                }
                            ) { Text("Create Cloud Task") }
                        }
                        FilledTonalButton(
                            enabled = taskDraft.isNotBlank(),
                            modifier = Modifier.weight(1f).testTag("schedule_submit"),
                            shape = RoundedCornerShape(10.dp),
                            onClick = {
                                val text = taskDraft.trim()
                                val t = timeDraft.trim()
                                taskDraft = ""; timeDraft = ""
                                scope.launch {
                                    if (t.isNotBlank()) {
                                        val now = Calendar.getInstance()
                                        val parts = t.split(":")
                                        val h = parts.getOrNull(0)?.toIntOrNull()
                                        val m = parts.getOrNull(1)?.toIntOrNull()
                                        if (h != null && m != null) {
                                            val target = Calendar.getInstance().apply {
                                                set(Calendar.HOUR_OF_DAY, h.coerceIn(0, 23))
                                                set(Calendar.MINUTE, m.coerceIn(0, 59))
                                                set(Calendar.SECOND, 0)
                                                if (timeInMillis <= now.timeInMillis) add(Calendar.DAY_OF_YEAR, 1)
                                            }
                                            val id = dao.insertChain(
                                                ScheduledChainEntity(
                                                    title = text.take(80),
                                                    stepsRaw = text,
                                                    triggerAtMs = target.timeInMillis,
                                                    timeZone = TimeZone.getDefault().id,
                                                    status = "Scheduled",
                                                    executionMode = ScheduledExecutionMode.RUN_QUIETLY.name
                                                )
                                            )
                                            ReminderScheduler.scheduleChain(app, dao.findChain(id)!!)
                                            createStatus = "Scheduled for $t."
                                        } else {
                                            createStatus = "Use HH:MM format (e.g. 14:30)."
                                        }
                                    } else {
                                        val remEntity = ReminderEntity(
                                            title = text.take(120),
                                            triggerAtMs = System.currentTimeMillis() + 3600_000L,
                                            timeZone = TimeZone.getDefault().id,
                                            completed = false
                                        )
                                        val remId = dao.insertReminder(remEntity)
                                        ReminderScheduler.schedule(app, remEntity.copy(id = remId))
                                        createStatus = "Added task reminder."
                                    }
                                    showCreate = false
                                }
                            }
                        ) { Text(if (timeDraft.isNotBlank()) "Schedule Local" else "Add Reminder") }
                    }
                }
            }
        }

        createStatus?.let {
            Text(it, style = MaterialTheme.typography.bodySmall, color = MateMint)
        }

        LazyColumn(
            modifier = Modifier.weight(1f).fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(10.dp),
            contentPadding = PaddingValues(bottom = 12.dp)
        ) {
            if (filter == "Automation") {
                if (missions.isEmpty()) {
                    item { EmptyTasksState("No automation rules configured.") }
                } else {
                    items(missions, key = { "m_${it.id}" }) { m ->
                        DotSurfaceCard {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Column(Modifier.weight(1f)) {
                                    Text(if (privacy) "Automation rule" else m.title, style = MaterialTheme.typography.titleSmall)
                                    Text(if (privacy) m.status else m.conditionRule.ifBlank { m.goalPrompt }, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                                Switch(
                                    checked = m.status == MissionStatus.ACTIVE.name,
                                    onCheckedChange = { on ->
                                        scope.launch { dao.updateMissionStatus(m.id, if (on) MissionStatus.ACTIVE.name else MissionStatus.PAUSED.name, System.currentTimeMillis()) }
                                    }
                                )
                            }
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                TextButton(onClick = { scope.launch { dao.deleteMission(m.id) } }) { Text("Delete", color = MateCoral) }
                            }
                        }
                    }
                }
            } else {
                // Cloud DAG Tasks
                val matchingCloud = cloudTasks.filter { t ->
                    when (filter) {
                        "Waiting" -> t.status == "waiting_on_user"
                        "Done" -> t.status == "done"
                        else -> t.status in setOf("active", "suggested_done")
                    }
                }
                items(matchingCloud, key = { "cloud_${it.id}" }) { t ->
                    DotSurfaceCard {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                Text(t.title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Medium)
                                Text("Cloud · ${t.status}", style = MaterialTheme.typography.labelSmall, color = MateCyan)
                            }
                            if (t.status != "done") {
                                Button(
                                    shape = RoundedCornerShape(10.dp),
                                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                                    onClick = { scope.launch { app.cloudSync.completeTask(t.id) } }
                                ) { Text("Complete") }
                            }
                        }
                    }
                }

                // Local Pending Approvals on Waiting tab
                if (filter == "Waiting") {
                    val pendingApr = approvals.filter { it.status == "PENDING" }
                    items(pendingApr, key = { "apr_${it.id}" }) { req ->
                        InlineApprovalCard(
                            request = req,
                            onApproveOnce = { scope.launch { app.autonomy.resolveApproval(req.id, "ONCE") } },
                            onAlwaysAllow = { scope.launch { app.autonomy.resolveApproval(req.id, "RULE") } },
                            onReject = { scope.launch { app.autonomy.resolveApproval(req.id, "REJECT") } },
                            privacy = privacy
                        )
                    }
                }

                // Local Scheduled Chains & Reminders
                val matchingChains = chains.filter { c ->
                    when (filter) {
                        "Done" -> c.status in setOf("Completed", "Cancelled", "Done")
                        "Waiting" -> c.status in setOf("Pending unlock", "Pending controls", "Waiting for foreground access", "Awaiting approval")
                        else -> c.status !in setOf("Completed", "Cancelled", "Done")
                    }
                }
                items(matchingChains, key = { "chain_${it.id}" }) { chain ->
                    DotSurfaceCard {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(if (privacy) "Scheduled item" else chain.title, Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
                            Text(chain.status, style = MaterialTheme.typography.labelSmall, color = MateCyan)
                        }
                        Text(ReminderScheduler.formatTrigger(chain.triggerAtMs), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            if (chain.status !in setOf("Completed", "Cancelled")) {
                                TextButton(onClick = { onRunLocalChain(chain) }) { Text("Run Now") }
                                if (chain.status in ScheduledMissionEditor.editable) {
                                    TextButton(onClick = { editing = chain }) { Text("Edit") }
                                }
                            }
                            TextButton(onClick = {
                                scope.launch {
                                    ReminderScheduler.cancelChain(app, chain.id)
                                    dao.deleteChain(chain.id)
                                }
                            }) { Text("Delete", color = MateCoral) }
                        }
                    }
                }

                val matchingReminders = reminders.filter { r -> if (filter == "Done") r.completed else !r.completed }
                items(matchingReminders, key = { "rem_${it.id}" }) { rem ->
                    DotSurfaceCard {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text(if (privacy) "Reminder" else rem.title, style = MaterialTheme.typography.titleSmall)
                                Text(
                                    if (rem.triggerAtMs > 0L) ReminderScheduler.formatTrigger(rem.triggerAtMs) else "Active",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            if (!rem.completed) {
                                TextButton(onClick = {
                                    ReminderScheduler.cancel(context, rem.id)
                                    scope.launch { dao.setReminderCompleted(rem.id, true) }
                                }) { Text("Done") }
                            }
                            TextButton(onClick = {
                                scope.launch {
                                    ReminderScheduler.cancel(context, rem.id)
                                    dao.deleteReminder(rem.id)
                                }
                            }) { Text("Delete", color = MateCoral) }
                        }
                    }
                }

                if (matchingCloud.isEmpty() && matchingChains.isEmpty() && matchingReminders.isEmpty() &&
                    (filter != "Waiting" || approvals.none { it.status == "PENDING" })
                ) {
                    item { EmptyTasksState("No $filter tasks right now.") }
                }
            }
        }
    }
}

@Composable
private fun EmptyTasksState(message: String) {
    Surface(
        color = MateSlate,
        shape = RoundedCornerShape(16.dp),
        border = BorderStroke(1.dp, MateSurfaceHigh),
        modifier = Modifier.fillMaxWidth()
    ) {
        Text(
            message,
            modifier = Modifier.padding(20.dp),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}
