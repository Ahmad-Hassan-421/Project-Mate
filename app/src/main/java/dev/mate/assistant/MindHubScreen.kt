package dev.mate.assistant

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import dev.mate.commands.AutonReasoner
import dev.mate.memory.BrainCrypto
import kotlinx.coroutines.launch

/**
 * Dot Destination #3 — Mind (Memory, Guard & Tools).
 * 3-segment hub:
 * 0 = Memory & Commitments (Vector memory, Commitments, Auton 2.0 lessons, Notes)
 * 1 = Quiet Guard (Phone, WhatsApp, Call Records)
 * 2 = Tools, Connectors & Privacy (Network mode, SLM/RAM meter, Trust Rules, Audit, Explorer, Chats, Activity, Settings)
 */
@Composable
internal fun MindHubScreen(
    onOpenHistory: (HistorySection) -> Unit,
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
    var toolsSubPage by remember { mutableStateOf("Overview") }
    var noteDraft by remember { mutableStateOf("") }
    val privacy = remember(prefRevision) { app.preferences.privacyMode }
    var dataChange by remember { mutableStateOf<DataChange?>(null) }
    fun confirmData(title: String, text: String, action: String, block: suspend () -> Unit) {
        dataChange = DataChange(title, text, action, block)
    }
    dataChange?.let { change ->
        ConfirmDataChange(change.title, change.description, change.actionLabel, onDismiss = { dataChange = null }, onConfirm = {
            dataChange = null
            scope.launch { change.perform() }
        })
    }
    var backupMode by remember { mutableStateOf<String?>(null) } // "EXPORT" | "IMPORT"
    var pendingUri by remember { mutableStateOf<Uri?>(null) }
    var passphrase by remember { mutableStateOf("") }
    var includeRedacted by remember { mutableStateOf(false) }
    var backupStatus by remember { mutableStateOf<String?>(null) }
    var backupBusy by remember { mutableStateOf(false) }
    var backupPreview by remember { mutableStateOf<BrainBackupPreview?>(null) }
    val backupManager = remember(app) { BrainBackupManager(app) }
    val pendingAliases by dao.observePendingBackupAliases().collectAsState(false)
    var lanUrlDraft by remember { mutableStateOf(app.preferences.remoteLlmEndpoint) }
    var lanModelDraft by remember { mutableStateOf(app.preferences.remoteLlmModel) }
    var lanKeyDraft by remember { mutableStateOf("") }
    var lanKeyFeedback by remember { mutableStateOf("") }
    var lanTimeoutSec by remember { mutableStateOf(app.preferences.remoteLlmTimeoutSec) }
    var lanHealth by remember { mutableStateOf<dev.mate.network.LanHealthResult?>(null) }
    var lanTesting by remember { mutableStateOf(false) }
    var guardHealth by remember { mutableStateOf(SystemGuardHealth.evaluate(context)) }
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                guardHealth = SystemGuardHealth.evaluate(context)
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
    val roleLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        guardHealth = SystemGuardHealth.evaluate(context)
    }

    val exportLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { uri ->
        if (uri != null) {
            pendingUri = uri
            passphrase = ""
            includeRedacted = false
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

    Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        DotSegmentedBar(
            labels = listOf("Memory", "Quiet Guard", "Tools"),
            selectedIndex = segment,
            onSelect = { segment = it; if (it != 2) toolsSubPage = "Overview" },
            tagPrefix = "mind_segment"
        )

        when (segment) {
            0 -> {
                DotSurfaceCard {
                    Text("Add Memory Note", style = MaterialTheme.typography.titleSmall, color = MateCyan)
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedTextField(
                            value = noteDraft,
                            onValueChange = { noteDraft = it.take(300) },
                            label = { Text("Note or memory") },
                            placeholder = { Text("Capture a detail, preference, or reminder...") },
                            modifier = Modifier.weight(1f),
                            singleLine = true
                        )
                        Button(
                            enabled = noteDraft.isNotBlank(),
                            shape = RoundedCornerShape(12.dp),
                            onClick = {
                                val txt = noteDraft.trim(); noteDraft = ""
                                scope.launch {
                                    dao.insertNote(NoteEntity(content = txt))
                                    app.memoryEngine.remember("NOTE", txt, importanceScore = 0.8f)
                                }
                            }
                        ) { Text("Save") }
                    }
                }
                if (lessons.isNotEmpty() || memories.isNotEmpty()) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (lessons.isNotEmpty()) TextButton(onClick = {
                            confirmData("Reset Auton lessons?", "Remove phrase mappings and strategy observations. Notes and schedules are retained.", "Reset lessons") { dao.clearLessons() }
                        }) { Text("Reset lessons") }
                        if (memories.isNotEmpty()) TextButton(onClick = {
                            confirmData("Clear indexed memory?", "Remove indexed memory items. Saved notes remain and can be indexed again.", "Clear memory") { dao.clearMemoryChunks() }
                        }) { Text("Clear indexed memory") }
                    }
                }
                LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (commitments.isNotEmpty()) {
                        item { Text("Commitments (${commitments.size})", style = MaterialTheme.typography.titleSmall, color = MateCyan) }
                        items(commitments, key = { "m_com_${it.id}" }) { c ->
                            DotSurfaceCard {
                                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                    Column(Modifier.weight(1f)) {
                                        Text(if (privacy) "Commitment" else c.title, style = MaterialTheme.typography.titleSmall)
                                        Text(c.status, style = MaterialTheme.typography.labelSmall)
                                    }
                                    if (c.status == "OPEN") {
                                        TextButton(onClick = { scope.launch { dao.updateCommitmentStatus(c.id, "DONE", System.currentTimeMillis()) } }) { Text("Done") }
                                    }
                                    TextButton(onClick = {
                                        confirmData("Delete commitment?", "Remove this saved commitment.", "Delete commitment") { dao.deleteCommitment(c.id) }
                                    }) { Text("Delete") }
                                }
                            }
                        }
                    }
                    if (memories.isNotEmpty()) {
                        item { Text("Vector Memory (${memories.size})", style = MaterialTheme.typography.titleSmall, color = MateCyan) }
                        items(memories, key = { "m_vec_${it.id}" }) { mem ->
                            DotSurfaceCard {
                                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                    Column(Modifier.weight(1f)) {
                                        Text("${mem.type} · ${"%.2f".format(mem.importanceScore)}", style = MaterialTheme.typography.labelMedium, color = MateCyan)
                                        if (!privacy) Text(mem.content, style = MaterialTheme.typography.bodySmall)
                                    }
                                    TextButton(onClick = {
                                        confirmData("Forget indexed memory?", "Remove this indexed item. Any original saved note is retained.", "Forget item") { dao.deleteMemoryChunk(mem.id) }
                                    }) { Text("Forget") }
                                }
                            }
                        }
                    }
                    if (notes.isNotEmpty()) {
                        item { Text("Notes (${notes.size})", style = MaterialTheme.typography.titleSmall, color = MateCyan) }
                        items(notes, key = { "m_note_${it.id}" }) { n ->
                            DotSurfaceCard {
                                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                    Text(if (privacy) "Saved note" else n.content, Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
                                    TextButton(onClick = {
                                        confirmData("Delete saved note?", "Remove this note and its indexed memory copy.", "Delete note") {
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
                            DotSurfaceCard {
                                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                    Column(Modifier.weight(1f)) {
                                        Text(if (privacy) "Auton lesson" else "${lesson.kind} · ${lesson.patternKey}", style = MaterialTheme.typography.titleSmall)
                                        if (!privacy) Text(
                                            when (lesson.kind) {
                                                AutonReasoner.KIND_GEMINI_PHRASE -> "Reviewed phrase for ${lesson.resolution} · ${lesson.successCount} verified uses"
                                                AutonReasoner.KIND_PHRASE_FIX -> "Maps to ${lesson.resolution}"
                                                else -> "Avoids repeating ${lesson.failureReason}"
                                            },
                                            style = MaterialTheme.typography.bodySmall
                                        )
                                    }
                                    TextButton(onClick = {
                                        confirmData("Forget lesson?", "Remove this saved phrase or strategy lesson.", "Forget lesson") { dao.deleteLesson(lesson.id) }
                                    }) { Text("Forget") }
                                }
                            }
                        }
                    }
                    if (commitments.isEmpty() && memories.isEmpty() && notes.isEmpty() && lessons.isEmpty()) {
                        item {
                            DotSurfaceCard {
                                Text("Memory is clear", style = MaterialTheme.typography.titleSmall)
                                Text("Mate learns vector memories, commitments, notes, and lessons privately on this device.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                    }
                }
            }
            1 -> BannedPeopleScreen()
            else -> when (toolsSubPage) {
                "Explorer" -> ScreenExplorerPanel(onOpenSettings) { toolsSubPage = "Overview" }
                "Data" -> StoredDataScreen(app, onBack = { toolsSubPage = "Overview" }, onHistory = { onOpenHistory(HistorySection.CHATS) },
                    onMemory = { segment = 0; toolsSubPage = "Overview" }, onQuietGuard = { segment = 1; toolsSubPage = "Overview" })
                else -> {
                    val netBadge = remember(prefRevision) { app.network.statusBadge() }
                    val slmStatus = remember(prefRevision) { app.auton.slmProvider.statusSummary() }
                    val embStatus = remember(prefRevision) { app.memoryEngine.embedderStatusSummary() }
                    val resHealth = remember(prefRevision) { app.resources.healthSummary() }
                    val toolCount = app.auton.toolRegistry.all().size
                    LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        item {
                            DotSurfaceCard {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Text("System Guard Health", style = MaterialTheme.typography.titleSmall, color = MateCyan)
                                        Text(
                                            if (guardHealth.needsAttention) "${guardHealth.issueCount} need setup" else "All active",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = if (guardHealth.needsAttention) MateAmber else MateMint
                                        )
                                    }
                                    guardHealth.items.forEach { item ->
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                                        ) {
                                            Column(Modifier.weight(1f)) {
                                                Text(item.label, style = MaterialTheme.typography.labelLarge)
                                                Text(item.detail, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                            }
                                            if (item.healthy) {
                                                Text("OK", style = MaterialTheme.typography.labelMedium, color = MateMint)
                                            } else {
                                                OutlinedButton(
                                                    onClick = {
                                                        val fix = SystemGuardHealth.fixIntent(context, item.id)
                                                        if (item.id == HealthFixAction.CALL_SCREENING_ROLE) {
                                                            runCatching { roleLauncher.launch(fix) }
                                                        } else {
                                                            runCatching { context.startActivity(fix) }
                                                        }
                                                    },
                                                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                                                    modifier = Modifier.testTag("guard_fix_${item.id.name}")
                                                ) { Text("Fix") }
                                            }
                                        }
                                    }
                            }
                        }
                        item {
                            DotSurfaceCard {
                                    Text("Runtime & Model Health", style = MaterialTheme.typography.titleSmall, color = MateCyan)
                                    Text("Device: $resHealth", style = MaterialTheme.typography.bodySmall)
                                    Text("Network Gate: $netBadge", style = MaterialTheme.typography.bodySmall)
                                    Text("Local SLM: $slmStatus", style = MaterialTheme.typography.bodySmall)
                                    Text("Embedder: $embStatus", style = MaterialTheme.typography.bodySmall)
                                    Text("Registered Capabilities: $toolCount tools · Trust Rules: ${trustRules.size}", style = MaterialTheme.typography.bodySmall)
                            }
                        }
                        item {
                            GeminiBrainSettings(app, lessons.count { it.kind == AutonReasoner.KIND_GEMINI_PHRASE })
                        }
                        item {
                            DotSurfaceCard {
                                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween, modifier = Modifier.fillMaxWidth()) {
                                        Text("LAN / OpenAI-Compat LLM", style = MaterialTheme.typography.titleSmall, color = MateCyan)
                                        Text(
                                            if (lanHealth?.ok == true) "LAN LLM Active" else "On-Device Fallback",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = if (lanHealth?.ok == true) MateMint else MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                    Text(
                                        "Private inference endpoint for “Ask cloud AI” queries. Command middleman uses Gemini Brain above.",
                                        style = MaterialTheme.typography.bodySmall
                                    )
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
                                        label = { Text("Server Base URL") },
                                        placeholder = { Text("http://192.168.1.100:11434/v1") },
                                        singleLine = true,
                                        modifier = Modifier.fillMaxWidth().testTag("lan_llm_url")
                                    )
                                    OutlinedTextField(
                                        value = lanModelDraft,
                                        onValueChange = { lanModelDraft = it.take(80); app.preferences.remoteLlmModel = it.trim() },
                                        label = { Text("Model identifier") },
                                        placeholder = { Text("llama3.2 or gpt-4o-mini") },
                                        singleLine = true,
                                        modifier = Modifier.fillMaxWidth()
                                    )
                                    OutlinedTextField(
                                        value = lanKeyDraft,
                                        onValueChange = { lanKeyDraft = it.take(512) },
                                        label = { Text("Bearer API key (optional)") },
                                        placeholder = { Text("sk-... for authenticated endpoints") },
                                        visualTransformation = PasswordVisualTransformation(),
                                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                                        singleLine = true,
                                        modifier = Modifier.fillMaxWidth()
                                    )
                                    val credential = remember(prefRevision) { app.preferences.remoteLlmCredentialStatus }
                                    val credentialLabel = when (credential) {
                                        ApiKeyVault.Status.EMPTY -> "Optional for servers without authentication."
                                        ApiKeyVault.Status.STORED -> "API key stored. Sending it requires HTTPS."
                                        ApiKeyVault.Status.UNAVAILABLE -> "Credential unavailable. Enter the key again."
                                    }
                                    Text(lanKeyFeedback.ifBlank { credentialLabel }, style = MaterialTheme.typography.bodySmall)
                                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                        TextButton(
                                            enabled = lanKeyDraft.isNotBlank(),
                                            onClick = {
                                                lanKeyFeedback = if (app.preferences.saveRemoteLlmApiKey(lanKeyDraft)) {
                                                    "API key saved securely."
                                                } else "Use a valid HTTPS endpoint and try saving the key again."
                                                lanKeyDraft = ""
                                                lanHealth = null
                                            }
                                        ) { Text("Save key") }
                                        TextButton(
                                            enabled = credential != ApiKeyVault.Status.EMPTY,
                                            onClick = {
                                                lanKeyFeedback = if (app.preferences.saveRemoteLlmApiKey("")) {
                                                    "API key removed."
                                                } else "Secure storage is unavailable."
                                                lanKeyDraft = ""
                                                lanHealth = null
                                            }
                                        ) { Text("Remove key") }
                                    }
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
                                                    try {
                                                        lanHealth = app.network.remoteLlmProvider.testConnection()
                                                    } finally {
                                                        lanTesting = false
                                                    }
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
                        item {
                            DotSurfaceCard {
                                    Text("Encrypted Brain Backup (.matebackup)", style = MaterialTheme.typography.titleSmall, color = MateCyan)
                                    Text(
                                        "Export or restore memories, commitments, missions, trust rules, notes, routines, aliases, and Quiet Guard with AES-256-GCM.",
                                        style = MaterialTheme.typography.bodySmall
                                    )
                                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                        Button(
                                            enabled = !backupBusy,
                                            onClick = { exportLauncher.launch("mate-brain-backup.matebackup") },
                                            modifier = Modifier.testTag("brain_export_btn")
                                        ) { Text("Export") }
                                        OutlinedButton(
                                            enabled = !backupBusy,
                                            onClick = { importLauncher.launch(arrayOf("*/*")) },
                                            modifier = Modifier.testTag("brain_import_btn")
                                        ) { Text("Restore") }
                                    }
                                    backupStatus?.let { msg ->
                                        Text(msg, style = MaterialTheme.typography.labelMedium, color = MateMint)
                                    }
                                    if (pendingAliases) {
                                        Text("An app nickname restore is pending.", style = MaterialTheme.typography.bodySmall)
                                        Row {
                                            TextButton(enabled = !backupBusy, onClick = { scope.launch {
                                                backupStatus = if (backupManager.recoverAliasRestore()) "App nickname restore finished."
                                                else "App nicknames changed or storage is unavailable. You can keep the current nicknames."
                                            } }) { Text("Retry nicknames") }
                                            TextButton(enabled = !backupBusy, onClick = {
                                                confirmData("Keep current app nicknames?", "Discard only the pending nickname replacement. Completed restore groups are retained.", "Keep current nicknames") {
                                                    backupManager.discardPendingAliases()
                                                    backupStatus = "Pending nickname restore discarded."
                                                }
                                            }) { Text("Discard pending") }
                                        }
                                    }
                                    Text("Cross-device sync and remote compute are planned for a future version.", style = MaterialTheme.typography.bodySmall)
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
                            MindTile("Saved Chats", "Search or switch between conversation threads") { onOpenHistory(HistorySection.CHATS) }
                        }
                        item {
                            MindTile("Activity history", "Browse prior commands and outcomes") { onOpenHistory(HistorySection.ACTIVITY) }
                        }
                        item {
                            MindTile("Stored data", "Manage local history, memory, permissions and saved records") { toolsSubPage = "Data" }
                        }
                        if (auditEvents.isNotEmpty()) {
                            item { Text("Recent Audit Trail", style = MaterialTheme.typography.titleSmall, color = MateCyan) }
                            items(auditEvents.take(8), key = { "au_${it.id}" }) { ev ->
                                Card(Modifier.fillMaxWidth()) {
                                    Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                                        Column(Modifier.weight(1f)) {
                                            Text(if (privacy) "${ev.riskTier} · Audit event" else "${ev.riskTier} · ${ev.actionSummary}", style = MaterialTheme.typography.bodySmall)
                                            Text("${ev.policyDecision} · ${ev.outcomeStatus}", style = MaterialTheme.typography.labelSmall)
                                        }
                                        if (!privacy && !ev.undone && ev.undoPayloadJson.isNotBlank()) {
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
                            if (isExport) "Use a passphrase of at least ${BrainCrypto.MIN_NEW_PASSPHRASE} characters to encrypt this backup with AES-256-GCM."
                            else "Enter the passphrase used to encrypt this .matebackup file.",
                            style = MaterialTheme.typography.bodySmall
                        )
                        OutlinedTextField(
                            value = passphrase,
                            onValueChange = { passphrase = it.take(BrainCrypto.MAX_PASSPHRASE) },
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
                        enabled = !backupBusy && if (isExport) passphrase.length >= BrainCrypto.MIN_NEW_PASSPHRASE else passphrase.isNotEmpty(),
                        onClick = {
                            val targetUri = pendingUri ?: return@Button
                            val secret = passphrase
                            val exportMode = isExport
                            val withRedacted = includeRedacted
                            backupMode = null
                            pendingUri = null
                            passphrase = ""
                            backupBusy = true
                            scope.launch {
                                try {
                                    if (exportMode) {
                                        val stats = backupManager.exportToUri(targetUri, secret, withRedacted)
                                        backupStatus = "Exported ${stats.total} items to the encrypted backup."
                                    } else {
                                        backupPreview = backupManager.previewFromUri(targetUri, secret)
                                        backupStatus = null
                                    }
                                } catch (cancel: kotlinx.coroutines.CancellationException) {
                                    throw cancel
                                } catch (error: Exception) {
                                    backupStatus = safeBackupError(error)
                                } finally { backupBusy = false }
                            }
                        }
                    ) { Text(if (isExport) "Encrypt & Save" else "Review backup") }
                },
                dismissButton = {
                    TextButton(onClick = { backupMode = null; pendingUri = null; passphrase = "" }) {
                        Text("Cancel")
                    }
                }
            )
        }
        backupPreview?.let { preview ->
            BrainBackupPreviewDialog(preview, onCancel = { backupPreview = null }, onApply = { selected, confirmed ->
                backupPreview = null
                backupBusy = true
                scope.launch {
                    try {
                        val restored = backupManager.restore(preview, selected, confirmed)
                        backupStatus = if (restored.pendingAliases) "Selected database groups were restored. App nicknames are pending."
                        else "Restored ${restored.stats.total} items from the selected groups."
                    } catch (cancel: kotlinx.coroutines.CancellationException) {
                        throw cancel
                    } catch (error: Exception) {
                        backupStatus = safeBackupError(error)
                    } finally { backupBusy = false }
                }
            })
        }
    }
}

private fun safeBackupError(error: Exception): String = when (error) {
    is IllegalArgumentException, is SecurityException -> error.message ?: "Mate could not verify the backup."
    else -> "Mate couldn’t complete the backup operation. Check the file and try again."
}

@Composable
private fun MindTile(title: String, subtitle: String, onClick: () -> Unit) {
    Card(
        onClick = onClick,
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(18.dp),
        colors = CardDefaults.cardColors(containerColor = MateSlate),
        border = BorderStroke(1.dp, MateCyan.copy(alpha = 0.14f))
    ) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium, color = MateCyan)
            Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}
