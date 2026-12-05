package dev.mate.assistant

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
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
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import java.text.DateFormat
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Date

/**
 * Dot Destination #3 — Mind (Memory, Guard & Tools).
 * 3-segment hub:
 * 0 = Memory & Commitments (Vector memory, Commitments, Auton 2.0 lessons, Notes)
 * 1 = Quiet Guard (Phone, WhatsApp, Call Records)
 * 2 = Tools, Connectors & Privacy (Network mode, SLM/RAM meter, Trust Rules, Audit, Explorer, Chats, Activity, Settings)
 */
@Composable
internal fun MindHubScreen(
    exchanges: List<Exchange>,
    stepsProvider: (String) -> kotlinx.coroutines.flow.Flow<List<ExecutionStep>>,
    onOpenThread: (String) -> Unit,
    onOpenSettings: () -> Unit,
    onOpenFeatures: () -> Unit
) {
    val context = LocalContext.current
    val app = context.applicationContext as MateApp
    val dao = app.tasksStore.tasks()

    val notes by dao.observeNotes().collectAsState(emptyList())
    val lessons by dao.observeLessons().collectAsState(emptyList())
    val memories by dao.observeMemoryChunks().collectAsState(emptyList())
    val commitments by dao.observeCommitments().collectAsState(emptyList())
    val trustRules by dao.observeTrustRules().collectAsState(emptyList())
    val auditEvents by dao.observeAuditEvents().collectAsState(emptyList())
    val prefRevision by app.preferences.revision.collectAsState()
    val scope = rememberCoroutineScope()

    var segment by remember { mutableStateOf(0) } // 0 = Memory, 1 = Quiet Guard, 2 = Tools & Privacy
    var toolsSubPage by remember { mutableStateOf("Overview") } // Overview | Explorer | Chats | Activity
    var noteDraft by remember { mutableStateOf("") }
    var chatSearch by remember { mutableStateOf("") }
    var backupMode by remember { mutableStateOf<String?>(null) } // "EXPORT" | "IMPORT"
    var pendingUri by remember { mutableStateOf<Uri?>(null) }
    var passphrase by remember { mutableStateOf("") }
    var includeRedacted by remember { mutableStateOf(false) }
    var backupStatus by remember { mutableStateOf<String?>(null) }
    var lanUrlDraft by remember { mutableStateOf(app.preferences.remoteLlmEndpoint) }
    var lanModelDraft by remember { mutableStateOf(app.preferences.remoteLlmModel) }
    var lanKeyDraft by remember { mutableStateOf(app.preferences.remoteLlmApiKey) }
    var lanTimeoutSec by remember { mutableStateOf(app.preferences.remoteLlmTimeoutSec) }
    var lanHealth by remember { mutableStateOf<dev.mate.network.LanHealthResult?>(null) }
    var lanTesting by remember { mutableStateOf(false) }

    val exportLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { uri ->
        if (uri != null) {
            pendingUri = uri
            passphrase = ""
            backupMode = "EXPORT"
        }
    }
    val importLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            pendingUri = uri
            passphrase = ""
            backupMode = "IMPORT"
        }
    }

    Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf(
                "Memory (${memories.size + lessons.size})",
                "Quiet Guard",
                "Tools & Privacy"
            ).forEachIndexed { i, label ->
                FilterChip(
                    selected = segment == i,
                    onClick = { segment = i; if (i != 2) toolsSubPage = "Overview" },
                    label = { Text(label) },
                    modifier = Modifier.testTag("mind_segment_$i")
                )
            }
        }

        when (segment) {
            0 -> {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(noteDraft, { noteDraft = it.take(300) }, label = { Text("Quick note / memory") }, modifier = Modifier.weight(1f), singleLine = true)
                    Button(enabled = noteDraft.isNotBlank(), onClick = {
                        val txt = noteDraft.trim(); noteDraft = ""
                        scope.launch {
                            dao.insertNote(NoteEntity(content = txt))
                            app.memoryEngine.remember("NOTE", txt, importanceScore = 0.8f)
                        }
                    }) { Text("Save") }
                }
                if (lessons.isNotEmpty() || memories.isNotEmpty()) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (lessons.isNotEmpty()) TextButton(onClick = { scope.launch { dao.clearLessons() } }) { Text("Reset lessons") }
                        if (memories.isNotEmpty()) TextButton(onClick = { scope.launch { dao.clearMemoryChunks() } }) { Text("Clear vector memory") }
                    }
                }
                LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (commitments.isNotEmpty()) {
                        item { Text("Commitments (${commitments.size})", style = MaterialTheme.typography.titleSmall, color = MateCyan) }
                        items(commitments, key = { "m_com_${it.id}" }) { c ->
                            Card(Modifier.fillMaxWidth()) {
                                Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                                    Column(Modifier.weight(1f)) {
                                        Text(c.title, style = MaterialTheme.typography.titleSmall)
                                        Text(c.status, style = MaterialTheme.typography.labelSmall)
                                    }
                                    if (c.status == "OPEN") {
                                        TextButton(onClick = { scope.launch { dao.updateCommitmentStatus(c.id, "DONE", System.currentTimeMillis()) } }) { Text("Done") }
                                    }
                                    TextButton(onClick = { scope.launch { dao.deleteCommitment(c.id) } }) { Text("Delete") }
                                }
                            }
                        }
                    }
                    if (memories.isNotEmpty()) {
                        item { Text("Vector Memory (${memories.size})", style = MaterialTheme.typography.titleSmall, color = MateCyan) }
                        items(memories, key = { "m_vec_${it.id}" }) { mem ->
                            Card(Modifier.fillMaxWidth()) {
                                Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                                    Column(Modifier.weight(1f)) {
                                        Text("${mem.type} · ${"%.2f".format(mem.importanceScore)}", style = MaterialTheme.typography.labelMedium, color = MateCyan)
                                        Text(mem.content, style = MaterialTheme.typography.bodySmall)
                                    }
                                    TextButton(onClick = { scope.launch { dao.deleteMemoryChunk(mem.id) } }) { Text("Forget") }
                                }
                            }
                        }
                    }
                    if (notes.isNotEmpty()) {
                        item { Text("Notes (${notes.size})", style = MaterialTheme.typography.titleSmall, color = MateCyan) }
                        items(notes, key = { "m_note_${it.id}" }) { n ->
                            Card(Modifier.fillMaxWidth()) {
                                Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                                    Text(n.content, Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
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
                    if (lessons.isNotEmpty()) {
                        item { Text("Auton 2.0 Lessons (${lessons.size})", style = MaterialTheme.typography.titleSmall, color = MateCyan) }
                        items(lessons, key = { "m_les_${it.id}" }) { lesson ->
                            Card(Modifier.fillMaxWidth()) {
                                Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                                    Column(Modifier.weight(1f)) {
                                        Text("${lesson.kind} · ${lesson.patternKey}", style = MaterialTheme.typography.titleSmall)
                                        Text(
                                            if (lesson.kind == "PHRASE_FIX") "Maps to: ${lesson.resolution}" else "Avoids repeat: ${lesson.failureReason}",
                                            style = MaterialTheme.typography.bodySmall
                                        )
                                    }
                                    TextButton(onClick = { scope.launch { dao.deleteLesson(lesson.id) } }) { Text("Forget") }
                                }
                            }
                        }
                    }
                    if (commitments.isEmpty() && memories.isEmpty() && notes.isEmpty() && lessons.isEmpty()) {
                        item { Text("Mate learns vector memories, commitments, notes, and lessons privately on-device.") }
                    }
                }
            }
            1 -> BannedPeopleScreen()
            else -> when (toolsSubPage) {
                "Explorer" -> ScreenExplorerPanel(onOpenSettings) { toolsSubPage = "Overview" }
                "Chats" -> Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    TextButton(onClick = { toolsSubPage = "Overview" }) { Text("‹  Back to Tools") }
                    OutlinedTextField(chatSearch, { chatSearch = it }, label = { Text("Search saved chats") }, modifier = Modifier.fillMaxWidth(), singleLine = true)
                    val threads = exchanges.groupBy { it.threadId }.values.filter { group ->
                        group.any { it.question.contains(chatSearch, true) || it.answer.contains(chatSearch, true) }
                    }.sortedByDescending { it.last().createdAt }
                    LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        items(threads, key = { it.first().threadId }) { group ->
                            Card(Modifier.fillMaxWidth()) {
                                TextButton(onClick = { onOpenThread(group.first().threadId) }, modifier = Modifier.fillMaxWidth()) {
                                    Text(group.first().question, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.fillMaxWidth())
                                }
                            }
                        }
                    }
                }
                "Activity" -> Column(Modifier.fillMaxSize()) {
                    TextButton(onClick = { toolsSubPage = "Overview" }) { Text("‹  Back to Tools") }
                    LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (exchanges.isEmpty()) item { Text("Send your first command to see activity history here.") }
                        val zone = ZoneId.systemDefault()
                        val today = LocalDate.now(zone)
                        exchanges.asReversed().groupBy { Instant.ofEpochMilli(it.createdAt).atZone(zone).toLocalDate() }.forEach { (day, records) ->
                            val date = day.format(DateTimeFormatter.ofLocalizedDate(java.time.format.FormatStyle.MEDIUM))
                            item {
                                Text(
                                    when (day) { today -> "Today · $date"; today.minusDays(1) -> "Yesterday · $date"; else -> date },
                                    style = MaterialTheme.typography.titleMedium
                                )
                            }
                            items(records, key = { it.requestId }) { row ->
                                val state = row.status.ifBlank { if (row.completed) "Completed" else "Failed" }
                                val stamp = DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date(row.createdAt))
                                Card(Modifier.fillMaxWidth(), shape = RoundedCornerShape(14.dp)) {
                                    Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                        Text(row.task, style = MaterialTheme.typography.titleSmall)
                                        Text(row.answer, style = MaterialTheme.typography.bodySmall)
                                        Text("$state · ${row.targetPackage} · $stamp", style = MaterialTheme.typography.labelSmall)
                                        val steps by stepsProvider(row.requestId).collectAsState(emptyList())
                                        steps.take(4).forEach { s ->
                                            Text("• ${s.action}: ${s.status}", style = MaterialTheme.typography.labelSmall)
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
                else -> {
                    val netBadge = remember(prefRevision) { app.network.statusBadge() }
                    val slmStatus = remember(prefRevision) { app.auton.slmProvider.statusSummary() }
                    val resHealth = remember(prefRevision) { app.resources.healthSummary() }
                    val toolCount = app.auton.toolRegistry.all().size
                    LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        item {
                            Card(Modifier.fillMaxWidth(), shape = RoundedCornerShape(16.dp)) {
                                Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween, modifier = Modifier.fillMaxWidth()) {
                                        Text("LAN / OpenAI-Compat LLM", style = MaterialTheme.typography.titleSmall, color = MateCyan)
                                        Text(
                                            if (lanHealth?.ok == true) "LAN LLM Active" else "On-Device Fallback",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = if (lanHealth?.ok == true) MateMint else MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                        AssistChip(
                                            onClick = {
                                                lanUrlDraft = "http://192.168.1.100:11434/v1"
                                                lanModelDraft = "llama3.2"
                                                app.preferences.remoteLlmEndpoint = lanUrlDraft
                                                app.preferences.remoteLlmModel = lanModelDraft
                                            },
                                            label = { Text("Ollama (:11434)") }
                                        )
                                        AssistChip(
                                            onClick = {
                                                lanUrlDraft = "http://192.168.1.100:20128/v1"
                                                lanModelDraft = "default"
                                                app.preferences.remoteLlmEndpoint = lanUrlDraft
                                                app.preferences.remoteLlmModel = lanModelDraft
                                            },
                                            label = { Text("OmniRoute (:20128)") }
                                        )
                                        AssistChip(
                                            onClick = {
                                                if (!app.preferences.privacyMode) {
                                                    app.preferences.networkMode = "LOCAL_LAN_ONLY"
                                                }
                                            },
                                            label = { Text(if (app.network.currentMode() == dev.mate.network.NetworkMode.LOCAL_LAN_ONLY) "LAN Gate: ON" else "Enable LAN Gate") }
                                        )
                                    }
                                    OutlinedTextField(
                                        value = lanUrlDraft,
                                        onValueChange = { lanUrlDraft = it.take(200); app.preferences.remoteLlmEndpoint = it.trim() },
                                        label = { Text("Base URL (e.g. http://192.168.x.x:11434/v1)") },
                                        singleLine = true,
                                        modifier = Modifier.fillMaxWidth().testTag("lan_llm_url")
                                    )
                                    OutlinedTextField(
                                        value = lanModelDraft,
                                        onValueChange = { lanModelDraft = it.take(80); app.preferences.remoteLlmModel = it.trim() },
                                        label = { Text("Model ID (e.g. llama3.2)") },
                                        singleLine = true,
                                        modifier = Modifier.fillMaxWidth()
                                    )
                                    OutlinedTextField(
                                        value = lanKeyDraft,
                                        onValueChange = { lanKeyDraft = it.take(200); app.preferences.remoteLlmApiKey = it.trim() },
                                        label = { Text("API Key (optional · Keystore protected)") },
                                        visualTransformation = PasswordVisualTransformation(),
                                        singleLine = true,
                                        modifier = Modifier.fillMaxWidth()
                                    )
                                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                        Text("Timeout:", style = MaterialTheme.typography.labelMedium)
                                        listOf(10, 15, 30).forEach { sec ->
                                            FilterChip(
                                                selected = lanTimeoutSec == sec,
                                                onClick = { lanTimeoutSec = sec; app.preferences.remoteLlmTimeoutSec = sec },
                                                label = { Text("${sec}s") }
                                            )
                                        }
                                        Spacer(Modifier.weight(1f))
                                        Button(
                                            enabled = !lanTesting,
                                            onClick = {
                                                lanTesting = true
                                                scope.launch {
                                                    lanHealth = app.network.remoteLlmProvider.testConnection()
                                                    lanTesting = false
                                                }
                                            },
                                            modifier = Modifier.testTag("lan_test_btn")
                                        ) { Text(if (lanTesting) "Testing…" else "Test Connection") }
                                    }
                                    lanHealth?.let { h ->
                                        Text(
                                            "${h.statusLabel} · ${h.detail}",
                                            style = MaterialTheme.typography.labelMedium,
                                            color = if (h.ok) MateMint else MateAmber
                                        )
                                    }
                                }
                            }
                        }
                        item {
                            Card(Modifier.fillMaxWidth(), shape = RoundedCornerShape(16.dp)) {
                                Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                    Text("Runtime & Model Health", style = MaterialTheme.typography.titleSmall, color = MateCyan)
                                    Text("Device: $resHealth", style = MaterialTheme.typography.bodySmall)
                                    Text("Network Gate: $netBadge", style = MaterialTheme.typography.bodySmall)
                                    Text("Local SLM: $slmStatus", style = MaterialTheme.typography.bodySmall)
                                    Text("Registered Capabilities: $toolCount tools · Trust Rules: ${trustRules.size}", style = MaterialTheme.typography.bodySmall)
                                }
                            }
                        }
                        item {
                            Card(Modifier.fillMaxWidth(), shape = RoundedCornerShape(16.dp)) {
                                Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween, modifier = Modifier.fillMaxWidth()) {
                                        Text("LAN / OpenAI-Compat LLM", style = MaterialTheme.typography.titleSmall, color = MateCyan)
                                        Text(
                                            if (lanHealth?.ok == true) "LAN LLM Active" else "On-Device Fallback",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = if (lanHealth?.ok == true) MateMint else MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                        AssistChip(
                                            onClick = {
                                                lanUrlDraft = "http://192.168.1.100:11434/v1"
                                                lanModelDraft = "llama3.2"
                                                app.preferences.remoteLlmEndpoint = lanUrlDraft
                                                app.preferences.remoteLlmModel = lanModelDraft
                                            },
                                            label = { Text("Ollama (:11434)") }
                                        )
                                        AssistChip(
                                            onClick = {
                                                lanUrlDraft = "http://192.168.1.100:20128/v1"
                                                lanModelDraft = "default"
                                                app.preferences.remoteLlmEndpoint = lanUrlDraft
                                                app.preferences.remoteLlmModel = lanModelDraft
                                            },
                                            label = { Text("OmniRoute (:20128)") }
                                        )
                                        AssistChip(
                                            onClick = {
                                                if (!app.preferences.privacyMode) {
                                                    app.preferences.networkMode = "LOCAL_LAN_ONLY"
                                                }
                                            },
                                            label = { Text(if (app.network.currentMode() == dev.mate.network.NetworkMode.LOCAL_LAN_ONLY) "LAN Gate: ON" else "Enable LAN Gate") }
                                        )
                                    }
                                    OutlinedTextField(
                                        value = lanUrlDraft,
                                        onValueChange = { lanUrlDraft = it.take(200); app.preferences.remoteLlmEndpoint = it.trim() },
                                        label = { Text("Base URL (e.g. http://192.168.x.x:11434/v1)") },
                                        singleLine = true,
                                        modifier = Modifier.fillMaxWidth().testTag("lan_llm_url")
                                    )
                                    OutlinedTextField(
                                        value = lanModelDraft,
                                        onValueChange = { lanModelDraft = it.take(80); app.preferences.remoteLlmModel = it.trim() },
                                        label = { Text("Model ID (e.g. llama3.2)") },
                                        singleLine = true,
                                        modifier = Modifier.fillMaxWidth()
                                    )
                                    OutlinedTextField(
                                        value = lanKeyDraft,
                                        onValueChange = { lanKeyDraft = it.take(200); app.preferences.remoteLlmApiKey = it.trim() },
                                        label = { Text("API Key (optional · Keystore protected)") },
                                        visualTransformation = PasswordVisualTransformation(),
                                        singleLine = true,
                                        modifier = Modifier.fillMaxWidth()
                                    )
                                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                        Text("Timeout:", style = MaterialTheme.typography.labelMedium)
                                        listOf(10, 15, 30).forEach { sec ->
                                            FilterChip(
                                                selected = lanTimeoutSec == sec,
                                                onClick = { lanTimeoutSec = sec; app.preferences.remoteLlmTimeoutSec = sec },
                                                label = { Text("${sec}s") }
                                            )
                                        }
                                        Spacer(Modifier.weight(1f))
                                        Button(
                                            enabled = !lanTesting,
                                            onClick = {
                                                lanTesting = true
                                                scope.launch {
                                                    lanHealth = app.network.remoteLlmProvider.testConnection()
                                                    lanTesting = false
                                                }
                                            },
                                            modifier = Modifier.testTag("lan_test_btn")
                                        ) { Text(if (lanTesting) "Testing…" else "Test Connection") }
                                    }
                                    lanHealth?.let { h ->
                                        Text(
                                            "${h.statusLabel} · ${h.detail}",
                                            style = MaterialTheme.typography.labelMedium,
                                            color = if (h.ok) MateMint else MateAmber
                                        )
                                    }
                                }
                            }
                        }
                        item {
                            Card(Modifier.fillMaxWidth(), shape = RoundedCornerShape(16.dp)) {
                                Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                    Text("Encrypted Brain Backup (.matebackup)", style = MaterialTheme.typography.titleSmall, color = MateCyan)
                                    Text(
                                        "Export or restore memories, commitments, missions, trust rules, notes, routines, aliases, and Quiet Guard with AES-256-GCM.",
                                        style = MaterialTheme.typography.bodySmall
                                    )
                                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                        Button(
                                            onClick = { exportLauncher.launch("mate-brain-backup.matebackup") },
                                            modifier = Modifier.testTag("brain_export_btn")
                                        ) { Text("Export") }
                                        OutlinedButton(
                                            onClick = { importLauncher.launch(arrayOf("*/*")) },
                                            modifier = Modifier.testTag("brain_import_btn")
                                        ) { Text("Restore") }
                                    }
                                    backupStatus?.let { msg ->
                                        Text(msg, style = MaterialTheme.typography.labelMedium, color = MateMint)
                                    }
                                }
                            }
                        }
                        item {
                            MindTile("Settings, Trust Rules & Network", "Voice, Privacy Mode, T2 Rules, LAN LLM & MCP", onOpenSettings)
                        }
                        item {
                            MindTile("Supported Commands & Features", "Search all offline voice & screen commands", onOpenFeatures)
                        }
                        item {
                            MindTile("Screen Explorer", "Inspect accessible controls on the active app") { toolsSubPage = "Explorer" }
                        }
                        item {
                            MindTile("Saved Chats", "Search or switch between conversation threads") { toolsSubPage = "Chats" }
                        }
                        item {
                            MindTile("Activity & Execution Log", "Inspect DAG & ReAct execution steps") { toolsSubPage = "Activity" }
                        }
                        if (auditEvents.isNotEmpty()) {
                            item { Text("Recent Audit Trail", style = MaterialTheme.typography.titleSmall, color = MateCyan) }
                            items(auditEvents.take(8), key = { "au_${it.id}" }) { ev ->
                                Card(Modifier.fillMaxWidth()) {
                                    Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                                        Column(Modifier.weight(1f)) {
                                            Text("${ev.riskTier} · ${ev.actionSummary}", style = MaterialTheme.typography.bodySmall)
                                            Text("${ev.policyDecision} · ${ev.outcomeStatus}", style = MaterialTheme.typography.labelSmall)
                                        }
                                        if (!ev.undone && ev.undoPayloadJson.isNotBlank()) {
                                            TextButton(onClick = { scope.launch { app.autonomy.undoAuditEvent(ev.id) } }) { Text("Undo") }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        if (backupMode != null && pendingUri != null) {
            val isExport = backupMode == "EXPORT"
            AlertDialog(
                onDismissRequest = { backupMode = null; pendingUri = null },
                title = { Text(if (isExport) "Encrypt Brain Backup" else "Restore Brain Backup") },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(
                            if (isExport) "Enter a passphrase (at least 6 characters) to encrypt this snapshot with AES-256-GCM."
                            else "Enter the passphrase used to encrypt this .matebackup file.",
                            style = MaterialTheme.typography.bodySmall
                        )
                        OutlinedTextField(
                            value = passphrase,
                            onValueChange = { passphrase = it },
                            label = { Text("Passphrase") },
                            visualTransformation = PasswordVisualTransformation(),
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )
                        if (isExport) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Checkbox(checked = includeRedacted, onCheckedChange = { includeRedacted = it })
                                Text("Include privacy-redacted entries", style = MaterialTheme.typography.bodySmall)
                            }
                        }
                    }
                },
                confirmButton = {
                    Button(
                        enabled = passphrase.length >= 6,
                        onClick = {
                            val targetUri = pendingUri ?: return@Button
                            val secret = passphrase
                            val exportMode = isExport
                            val withRedacted = includeRedacted
                            backupMode = null
                            pendingUri = null
                            passphrase = ""
                            scope.launch {
                                val manager = BrainBackupManager(app)
                                val res = runCatching {
                                    if (exportMode) manager.exportToUri(targetUri, secret, withRedacted)
                                    else manager.importFromUri(targetUri, secret)
                                }
                                backupStatus = res.fold(
                                    onSuccess = { st ->
                                        if (exportMode) "Exported ${st.total} items safely (.matebackup)."
                                        else "Restored ${st.total} items transactionally."
                                    },
                                    onFailure = { e -> e.message ?: "Backup operation failed." }
                                )
                            }
                        }
                    ) { Text(if (isExport) "Encrypt & Save" else "Decrypt & Restore") }
                },
                dismissButton = {
                    TextButton(onClick = { backupMode = null; pendingUri = null; passphrase = "" }) {
                        Text("Cancel")
                    }
                }
            )
        }
    }
}

@Composable
private fun MindTile(title: String, subtitle: String, onClick: () -> Unit) {
    Card(onClick = onClick, modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(16.dp)) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary)
            Text(subtitle, style = MaterialTheme.typography.bodySmall)
        }
    }
}
