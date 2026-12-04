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
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import dev.mate.commands.AgentCommand
import dev.mate.commands.AgentParser
import kotlinx.coroutines.launch
import java.util.Calendar
import java.util.Locale

/** Clean single-input Schedule & Reminders view (no multi-box confusion). */
@Composable
internal fun ScheduleScreen(onRunChain: (ScheduledChainEntity) -> Unit) {
    val context = LocalContext.current
    val app = context.applicationContext as MateApp
    val dao = app.tasksStore.tasks()
    val chains by dao.observeScheduledChains().collectAsState(emptyList())
    val reminders by dao.observeReminders().collectAsState(emptyList())
    val scope = rememberCoroutineScope()

    var input by remember { mutableStateOf("") }
    var selectedTime by remember { mutableStateOf("") }
    var feedback by remember { mutableStateOf("") }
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
            original is AgentCommand.Reminder || original is AgentCommand.Clarify) original
        else AgentParser.parse("$explicitTime, $rawText")
        scope.launch {
            when (parsed) {
                is AgentCommand.ScheduledBatch -> {
                    val res = TasksExecutor(app).handleScheduledBatch(parsed)
                    feedback = res.body
                    if (res.completed) { input = ""; selectedTime = "" }
                }
                is AgentCommand.ScheduledChain -> {
                    val res = TasksExecutor(app).handleScheduledChain(parsed)
                    feedback = res.body
                    if (res.completed) { input = ""; selectedTime = "" }
                }
                is AgentCommand.Reminder -> {
                    val res = TasksExecutor(app).handleReminder(parsed)
                    feedback = res.body
                    if (res.completed) { input = ""; selectedTime = "" }
                }
                is AgentCommand.Clarify -> feedback = parsed.question
                else -> {
                    // If user typed a valid command/chain without a time yet, prompt them gently
                    if (parsed !is AgentCommand.Unknown) {
                        feedback = "Pick a time chip below (like +1 min or Pick time) to schedule “$rawText”."
                    } else {
                        // Treat plain text + time as a reminder if timeOverride/selectedTime was set
                        val tSpec = timeOverride ?: selectedTime
                        if (tSpec.isNotBlank()) {
                            val res = TasksExecutor(app).handleReminder(AgentCommand.Reminder("add", rawText, tSpec))
                            feedback = res.body
                            if (res.completed) { input = ""; selectedTime = "" }
                        } else {
                            feedback = "Include a time (e.g. ‘at 3:00 pm’ or ‘in 5 minutes’) or tap a time chip below."
                        }
                    }
                }
            }
        }
    }

    Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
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
                        else "Allow exact alarms so schedules fire on the exact minute.",
                        Modifier.weight(1f),
                        style = MaterialTheme.typography.bodySmall
                    )
                    FilledTonalButton(onClick = {
                        val intent = if (!controlsReady) {
                            Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)
                        } else if (Build.VERSION.SDK_INT >= 31) {
                            Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM, Uri.parse("package:${context.packageName}"))
                        } else {
                            Intent(Settings.ACTION_SETTINGS)
                        }
                        runCatching { context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
                    }) { Text(if (!controlsReady) "Enable" else "Allow") }
                }
            }
        }
        Card(Modifier.fillMaxWidth(), shape = RoundedCornerShape(16.dp)) {
            Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("Schedule a Command or Reminder", style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary)
                OutlinedTextField(
                    value = input,
                    onValueChange = { input = it.take(300) },
                    label = { Text("e.g. Open WhatsApp and message Mama hello at 3:00 pm") },
                    modifier = Modifier.fillMaxWidth(),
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
                            TimePickerDialog(context, { _, hour, minute ->
                                selectedTime = String.format(Locale.ROOT, "at %02d:%02d", hour, minute)
                            }, cal.get(Calendar.HOUR_OF_DAY), cal.get(Calendar.MINUTE), false).show()
                        },
                        label = { Text(if (selectedTime.startsWith("at ")) selectedTime else "Pick time") }
                    )
                }
                Button(
                    onClick = { submitSchedule() },
                    enabled = input.isNotBlank(),
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(12.dp)
                ) {
                    Text(if (selectedTime.isNotBlank()) "Schedule ($selectedTime)" else "Schedule")
                }
            }
        }

        if (feedback.isNotBlank()) {
            Text(feedback, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
        }

        LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (chains.isEmpty() && reminders.isEmpty()) {
                item {
                    Card(Modifier.fillMaxWidth()) {
                        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text("Runs automatically in the background", style = MaterialTheme.typography.titleSmall)
                            Text(
                                "Mate can run scheduled commands with voice wake off. App actions wait for an unlocked screen and screen controls.",
                                style = MaterialTheme.typography.bodySmall
                            )
                        }
                    }
                }
            }
            items(chains, key = { "c_${it.id}" }) { chain ->
                Card(Modifier.fillMaxWidth(), shape = RoundedCornerShape(14.dp)) {
                    Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(chain.title, Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
                            AssistChip(onClick = {}, label = { Text(chain.status) })
                        }
                        val zone = runCatching { java.time.ZoneId.of(chain.timeZone) }.getOrDefault(java.time.ZoneId.systemDefault())
                        Text(ReminderScheduler.formatTrigger(chain.triggerAtMs, zone), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
                        if (chain.lastOutput.isNotBlank()) Text(chain.lastOutput, style = MaterialTheme.typography.bodySmall)
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            if (chain.status in setOf("Scheduled", "Pending unlock", "Pending controls")) {
                                TextButton(onClick = { onRunChain(chain) }) { Text("Run now") }
                            }
                            TextButton(onClick = {
                                scope.launch {
                                    if (dao.deleteChain(chain.id) == 1) ReminderScheduler.cancelChain(context, chain.id)
                                }
                            }, enabled = chain.status != "Running") { Text("Delete") }
                        }
                    }
                }
            }
            items(reminders, key = { "r_${it.id}" }) { rem ->
                Card(Modifier.fillMaxWidth(), shape = RoundedCornerShape(14.dp)) {
                    Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(checked = rem.completed, onCheckedChange = { done ->
                            scope.launch {
                                if (done) ReminderScheduler.cancel(context, rem.id)
                                dao.setReminderCompleted(rem.id, done)
                            }
                        })
                        Column(Modifier.weight(1f)) {
                            Text(rem.title, style = MaterialTheme.typography.titleSmall)
                            Text("Reminder · ${ReminderScheduler.formatTrigger(rem.triggerAtMs)}", style = MaterialTheme.typography.bodySmall)
                        }
                        TextButton(onClick = {
                            scope.launch {
                                ReminderScheduler.cancel(context, rem.id)
                                dao.deleteReminder(rem.id)
                            }
                        }) { Text("Delete") }
                    }
                }
            }
        }
    }
}

@Composable
internal fun AutonMemoryAndNotesScreen(
    onRunRoutine: (String) -> Unit,
    onClose: () -> Unit
) {
    val context = LocalContext.current
    val app = context.applicationContext as MateApp
    val dao = app.tasksStore.tasks()
    val notes by dao.observeNotes().collectAsState(emptyList())
    val routines by dao.observeRoutines().collectAsState(emptyList())
    val lessons by dao.observeLessons().collectAsState(emptyList())
    val memories by dao.observeMemoryChunks().collectAsState(emptyList())
    val commitments by dao.observeCommitments().collectAsState(emptyList())
    val scope = rememberCoroutineScope()
    var section by remember { mutableStateOf(0) }
    var noteDraft by remember { mutableStateOf("") }

    Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        TextButton(onClick = onClose) { Text("‹  Back") }
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf(
                "Memory (${lessons.size + memories.size})",
                "Commitments (${commitments.count { it.status == "OPEN" }})",
                "Notes (${notes.size})",
                "Routines (${routines.size})"
            ).forEachIndexed { i, label ->
                FilterChip(selected = section == i, onClick = { section = i }, label = { Text(label) })
            }
        }
        when (section) {
            0 -> {
                if (lessons.isNotEmpty() || memories.isNotEmpty()) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (lessons.isNotEmpty()) TextButton(onClick = { scope.launch { dao.clearLessons() } }) { Text("Reset lessons") }
                        if (memories.isNotEmpty()) TextButton(onClick = { scope.launch { dao.clearMemoryChunks() } }) { Text("Clear vector memory") }
                    }
                }
                LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (lessons.isEmpty() && memories.isEmpty()) item {
                        Text("Auton 2.0 stores vector facts, preferences, notes, and adaptive lessons locally.")
                    }
                    items(memories, key = { "mem_${it.id}" }) { mem ->
                        Card(Modifier.fillMaxWidth()) {
                            Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                                Column(Modifier.weight(1f)) {
                                    Text("${mem.type} · importance ${"%.2f".format(mem.importanceScore)}", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                                    Text(mem.content, style = MaterialTheme.typography.bodySmall)
                                }
                                TextButton(onClick = { scope.launch { dao.deleteMemoryChunk(mem.id) } }) { Text("Forget") }
                            }
                        }
                    }
                    items(lessons, key = { "les_${it.id}" }) { lesson ->
                        Card(Modifier.fillMaxWidth()) {
                            Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                                Column(Modifier.weight(1f)) {
                                    Text("${lesson.kind} · ${lesson.patternKey}", style = MaterialTheme.typography.titleSmall)
                                    Text(
                                        if (lesson.kind == "PHRASE_FIX") "Maps to: ${lesson.resolution}" else "Avoids repeat after: ${lesson.failureReason}",
                                        style = MaterialTheme.typography.bodySmall
                                    )
                                }
                                TextButton(onClick = { scope.launch { dao.deleteLesson(lesson.id) } }) { Text("Forget") }
                            }
                        }
                    }
                }
            }
            1 -> {
                LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (commitments.isEmpty()) item { Text("No tracked commitments yet.") }
                    items(commitments, key = { it.id }) { item ->
                        Card(Modifier.fillMaxWidth()) {
                            Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                                Column(Modifier.weight(1f)) {
                                    Text(item.title, style = MaterialTheme.typography.titleSmall)
                                    val due = if (item.dueAt > 0L) " · Due ${ReminderScheduler.formatTrigger(item.dueAt)}" else ""
                                    Text("${item.status}$due", style = MaterialTheme.typography.bodySmall)
                                }
                                if (item.status == "OPEN") {
                                    TextButton(onClick = { scope.launch { dao.updateCommitmentStatus(item.id, "DONE", System.currentTimeMillis()) } }) { Text("Done") }
                                }
                                TextButton(onClick = { scope.launch { dao.deleteCommitment(item.id) } }) { Text("Delete") }
                            }
                        }
                    }
                }
            }
            2 -> {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(noteDraft, { noteDraft = it.take(300) }, label = { Text("Quick note") }, modifier = Modifier.weight(1f))
                    Button(enabled = noteDraft.isNotBlank(), onClick = {
                        val txt = noteDraft.trim(); noteDraft = ""
                        scope.launch {
                            dao.insertNote(NoteEntity(content = txt))
                            app.memoryEngine.remember("NOTE", txt, importanceScore = 0.8f)
                        }
                    }) { Text("Save") }
                }
                LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (notes.isEmpty()) item { Text("No notes yet.") }
                    items(notes, key = { it.id }) { n ->
                        Card(Modifier.fillMaxWidth()) {
                            Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                                Text(n.content, Modifier.weight(1f))
                                TextButton(onClick = {
                                    scope.launch {
                                        dao.deleteNote(n.id)
                                        app.memoryEngine.removeNoteMemory(n.content)
                                    }
                                }) { Text("Delete") }
                            }
                        }
                    }
                }
            }
            else -> {
                LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (routines.isEmpty()) item { Text("No saved routines yet. Say “Create routine morning as check battery and today's date”.") }
                    items(routines, key = { it.id }) { r ->
                        Card(Modifier.fillMaxWidth()) {
                            Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Text(r.name, style = MaterialTheme.typography.titleSmall)
                                Text(r.stepsRaw.replace("\n", " → "), style = MaterialTheme.typography.bodySmall)
                                Row {
                                    Button(onClick = { onRunRoutine(r.name) }) { Text("Run") }
                                    TextButton(onClick = { scope.launch { dao.deleteRoutine(r.id) } }) { Text("Delete") }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
