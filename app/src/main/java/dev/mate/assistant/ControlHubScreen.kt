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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import dev.mate.memory.BrainCrypto
import dev.mate.network.NetworkMode
import dev.mate.tools.GroqFailoverClient
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.net.URI

/**
 * Tab #4 — Control (Web UI Parity: Cloud & AI | Guard & Rules | Memory | Backup & Audit).
 */
@Composable
internal fun ControlHubScreen(
    onOpenSettings: () -> Unit
) {
    val context = LocalContext.current
    val app = context.applicationContext as MateApp
    val dao = app.tasksStore.tasks()
    val prefs = app.preferences
    val scope = rememberCoroutineScope()

    val cloudState by app.cloudSync.state.collectAsState()
    val memories by dao.observeMemoryChunks().collectAsState(emptyList())
    val commitments by dao.observeCommitments().collectAsState(emptyList())
    val lessons by dao.observeLessons().collectAsState(emptyList())
    val trustRules by dao.observeTrustRules().collectAsState(emptyList())
    val auditEvents by dao.observeAuditEvents().collectAsState(emptyList())
    val prefRevision by prefs.revision.collectAsState()
    val privacy = remember(prefRevision) { prefs.privacyMode }

    var segment by remember { mutableStateOf(0) } // 0 = Cloud & AI, 1 = Guard & Rules, 2 = Memory, 3 = Backup & Audit
    var backendDraft by remember(prefRevision) { mutableStateOf(prefs.backendUrl) }
    var groqKeyDraft by remember { mutableStateOf("") }
    var groqModelDraft by remember(prefRevision) { mutableStateOf(prefs.groqModel) }
    var cloudNotice by remember { mutableStateOf<String?>(null) }

    var lanUrlDraft by remember(prefRevision) { mutableStateOf(prefs.remoteLlmEndpoint) }
    var lanModelDraft by remember(prefRevision) { mutableStateOf(prefs.remoteLlmModel) }
    var lanHealth by remember { mutableStateOf<dev.mate.network.LanHealthResult?>(null) }
    var lanTesting by remember { mutableStateOf(false) }

    var ruleScopeDraft by remember { mutableStateOf("") }
    var memoryDraft by remember { mutableStateOf("") }
    var hostDraft by remember { mutableStateOf("") }

    var backupMode by remember { mutableStateOf<String?>(null) }
    var pendingUri by remember { mutableStateOf<Uri?>(null) }
    var passphrase by remember { mutableStateOf("") }
    var includeRedacted by remember { mutableStateOf(false) }
    var backupStatus by remember { mutableStateOf<String?>(null) }
    var backupBusy by remember { mutableStateOf(false) }
    var backupPreview by remember { mutableStateOf<BrainBackupPreview?>(null) }
    val backupManager = remember(app) { BrainBackupManager(app) }

    var guardHealth by remember { mutableStateOf(SystemGuardHealth.evaluate(context)) }
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) guardHealth = SystemGuardHealth.evaluate(context)
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
    val roleLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        guardHealth = SystemGuardHealth.evaluate(context)
    }
    val exportLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { uri ->
        if (uri != null) { pendingUri = uri; backupMode = "EXPORT" }
    }
    val importLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) { pendingUri = uri; backupMode = "IMPORT" }
    }

    Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            listOf("Cloud & AI", "Guard & Rules", "Memory", "Backup & Audit").forEachIndexed { idx, label ->
                FilterChip(
                    selected = segment == idx,
                    onClick = { segment = idx },
                    modifier = Modifier.testTag("control_segment_$idx"),
                    label = { Text(label) }
                )
            }
        }

        when (segment) {
            0 -> {
                LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(10.dp), contentPadding = PaddingValues(bottom = 12.dp)) {
                    item {
                        DotSurfaceCard {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Column(Modifier.weight(1f)) {
                                    Text("Cloud Workspace Sync", style = MaterialTheme.typography.titleSmall, color = MateCyan, fontWeight = FontWeight.SemiBold)
                                    Text(
                                        "${cloudState.activeProvider} · $${String.format("%.4f", cloudState.dailySpentUsd)} / $${String.format("%.2f", cloudState.dailyBudgetUsd)}",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = if (cloudState.connected) MateMint else MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                                Switch(
                                    checked = prefs.cloudSyncEnabled,
                                    enabled = !privacy,
                                    onCheckedChange = { prefs.cloudSyncEnabled = it }
                                )
                            }
                            OutlinedTextField(
                                value = backendDraft,
                                onValueChange = { backendDraft = it.take(180) },
                                label = { Text("Cloud API URL") },
                                placeholder = { Text("https://service.onrender.com") },
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth()
                            )
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                                Button(
                                    enabled = !privacy && backendDraft.isNotBlank(),
                                    modifier = Modifier.weight(1f),
                                    shape = RoundedCornerShape(10.dp),
                                    onClick = {
                                        prefs.cloudSyncEnabled = true
                                        prefs.backendUrl = backendDraft
                                        if (prefs.networkMode == NetworkMode.OFFLINE_ONLY.name) {
                                            prefs.networkMode = NetworkMode.ALLOWLISTED_CONNECTORS.name
                                        }
                                        runCatching { URI(prefs.backendUrl).host?.lowercase() }.getOrNull()?.let(app.network::addAllowlistedHost)
                                        scope.launch {
                                            val res = app.cloudSync.refresh()
                                            cloudNotice = res.lastSyncSummary
                                        }
                                    }
                                ) { Text("Connect & Sync") }
                                OutlinedButton(
                                    onClick = onOpenSettings,
                                    shape = RoundedCornerShape(10.dp)
                                ) { Text("App Settings") }
                            }
                            cloudNotice?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MateMint) }
                        }
                    }

                    item {
                        GeminiBrainSettings(app, learnedCount = lessons.size)
                    }

                    item {
                        DotSurfaceCard {
                            Text("Groq Failover & LAN Model", style = MaterialTheme.typography.titleSmall, color = MateCyan, fontWeight = FontWeight.SemiBold)
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text("Automatic Groq failover on Gemini quota", Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
                                Switch(checked = prefs.groqFailoverEnabled, onCheckedChange = { prefs.groqFailoverEnabled = it })
                            }
                            OutlinedTextField(
                                value = groqModelDraft,
                                onValueChange = { groqModelDraft = it.take(80) },
                                label = { Text("Groq Model") },
                                placeholder = { Text("Model ID") },
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth()
                            )
                            OutlinedTextField(
                                value = groqKeyDraft,
                                onValueChange = { groqKeyDraft = it.take(160) },
                                label = { Text("Groq API Key (${prefs.groqCredentialStatus.name})") },
                                placeholder = { Text("Enter API key") },
                                visualTransformation = PasswordVisualTransformation(),
                                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth()
                            )
                            Button(
                                onClick = {
                                    prefs.groqModel = groqModelDraft
                                    scope.launch {
                                        val ok = withContext(Dispatchers.IO) {
                                            if (groqKeyDraft.isNotBlank()) prefs.saveGroqApiKey(groqKeyDraft) else true
                                        }
                                        if (prefs.networkMode == NetworkMode.OFFLINE_ONLY.name) {
                                            prefs.networkMode = NetworkMode.ALLOWLISTED_CONNECTORS.name
                                        }
                                        app.network.addAllowlistedHost(GroqFailoverClient.HOST)
                                        groqKeyDraft = ""
                                        cloudNotice = if (ok) "Groq failover saved cleanly." else "Could not store Groq API key."
                                    }
                                },
                                shape = RoundedCornerShape(10.dp),
                                modifier = Modifier.fillMaxWidth()
                            ) { Text("Save Groq Failover") }

                            HorizontalDivider(color = MateSurfaceHigh)
                            OutlinedTextField(
                                value = lanUrlDraft,
                                onValueChange = { lanUrlDraft = it.take(200) },
                                label = { Text("LAN OpenAI-Compatible URL") },
                                placeholder = { Text("http://192.168.x.x:port/v1") },
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth()
                            )
                            OutlinedTextField(
                                value = lanModelDraft,
                                onValueChange = { lanModelDraft = it.take(80) },
                                label = { Text("LAN Model") },
                                placeholder = { Text("Model identifier") },
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth()
                            )
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                OutlinedButton(
                                    enabled = !lanTesting && lanUrlDraft.isNotBlank(),
                                    onClick = {
                                        prefs.remoteLlmEndpoint = lanUrlDraft.trim()
                                        prefs.remoteLlmModel = lanModelDraft.trim()
                                        lanTesting = true
                                        scope.launch {
                                            try {
                                                lanHealth = app.network.remoteLlmProvider.testConnection()
                                            } finally { lanTesting = false }
                                        }
                                    },
                                    modifier = Modifier.weight(1f)
                                ) { Text(if (lanTesting) "Testing…" else "Test LAN") }
                            }
                            lanHealth?.let { res ->
                                Text(res.detail, style = MaterialTheme.typography.bodySmall, color = if (res.ok) MateMint else MateCoral)
                            }
                        }
                    }

                    item {
                        DotSurfaceCard {
                            Text("Zero-Trust Network Policy", style = MaterialTheme.typography.titleSmall, color = MateCyan, fontWeight = FontWeight.SemiBold)
                            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                listOf(
                                    NetworkMode.OFFLINE_ONLY to "Offline Only",
                                    NetworkMode.LOCAL_LAN_ONLY to "LAN Only",
                                    NetworkMode.ALLOWLISTED_CONNECTORS to "Allowlisted"
                                ).forEach { (mode, lbl) ->
                                    FilterChip(
                                        selected = prefs.networkMode == mode.name,
                                        enabled = !privacy,
                                        onClick = { prefs.networkMode = mode.name },
                                        label = { Text(lbl) }
                                    )
                                }
                            }
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                                OutlinedTextField(
                                    value = hostDraft,
                                    onValueChange = { hostDraft = it.take(120) },
                                    label = { Text("Allowlist HTTPS Host") },
                                    placeholder = { Text("api.example.com") },
                                    singleLine = true,
                                    modifier = Modifier.weight(1f)
                                )
                                Button(
                                    enabled = hostDraft.isNotBlank(),
                                    onClick = { app.network.addAllowlistedHost(hostDraft); hostDraft = "" }
                                ) { Text("Add") }
                            }
                            app.network.allowlistedHosts().forEach { h ->
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Text(h, Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
                                    TextButton(onClick = { app.network.removeAllowlistedHost(h) }) { Text("Remove") }
                                }
                            }
                        }
                    }
                }
            }

            1 -> {
                var guardSubTab by remember { mutableStateOf(0) } // 0 = Quiet Guard (Calls/WhatsApp), 1 = Trust Rules & System Health
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(selected = guardSubTab == 0, onClick = { guardSubTab = 0 }, label = { Text("Quiet Guard") })
                    FilterChip(selected = guardSubTab == 1, onClick = { guardSubTab = 1 }, label = { Text("Trust & Health") })
                }
                if (guardSubTab == 0) {
                    Box(Modifier.weight(1f)) { BannedPeopleScreen() }
                } else {
                    LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(10.dp), contentPadding = PaddingValues(bottom = 12.dp)) {
                        item {
                            DotSurfaceCard {
                                Text("System Permissions & Battery", style = MaterialTheme.typography.titleSmall, color = MateCyan, fontWeight = FontWeight.SemiBold)
                                guardHealth.items.forEach { item ->
                                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                        Column(Modifier.weight(1f)) {
                                            Text(item.label, style = MaterialTheme.typography.bodyMedium)
                                            Text(item.detail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                        }
                                        if (item.healthy) {
                                            Text("OK", style = MaterialTheme.typography.labelMedium, color = MateMint)
                                        } else {
                                            TextButton(onClick = {
                                                roleLauncher.launch(SystemGuardHealth.fixIntent(context, item.id))
                                            }) { Text("Fix") }
                                        }
                                    }
                                }
                            }
                        }
                        item {
                            DotSurfaceCard {
                                Text("Scoped Trust Rules (T2)", style = MaterialTheme.typography.titleSmall, color = MateCyan, fontWeight = FontWeight.SemiBold)
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                                    OutlinedTextField(
                                        value = ruleScopeDraft,
                                        onValueChange = { ruleScopeDraft = it.take(60) },
                                        label = { Text("Rule scope") },
                                        placeholder = { Text("Contact name or *") },
                                        singleLine = true,
                                        modifier = Modifier.weight(1f)
                                    )
                                    Button(onClick = {
                                        val arg = ruleScopeDraft.trim().let { if (it.isBlank() || it == "*") "*" else "recipient:$it" }
                                        ruleScopeDraft = ""
                                        scope.launch { app.autonomy.grantTrustRule("comms.whatsapp", arg) }
                                    }) { Text("Allow") }
                                }
                                trustRules.forEach { rule ->
                                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                        Text(
                                            if (privacy) "Trust rule #${rule.id}" else "${rule.toolId} · ${rule.scopePattern}",
                                            Modifier.weight(1f),
                                            style = MaterialTheme.typography.bodySmall
                                        )
                                        TextButton(onClick = { scope.launch { dao.deleteTrustRule(rule.id) } }) { Text("Revoke", color = MateCoral) }
                                    }
                                }
                            }
                        }
                    }
                }
            }

            2 -> {
                LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(10.dp), contentPadding = PaddingValues(bottom = 12.dp)) {
                    item {
                        DotSurfaceCard {
                            Text("On-Device Memory", style = MaterialTheme.typography.titleSmall, color = MateCyan, fontWeight = FontWeight.SemiBold)
                            OutlinedTextField(
                                value = memoryDraft,
                                onValueChange = { memoryDraft = it.take(240) },
                                label = { Text("Fact or preference") },
                                placeholder = { Text("Enter detail to remember") },
                                modifier = Modifier.fillMaxWidth()
                            )
                            Button(
                                enabled = memoryDraft.isNotBlank(),
                                onClick = {
                                    val txt = memoryDraft.trim(); memoryDraft = ""
                                    scope.launch { app.memoryEngine.remember("PREFERENCE", txt) }
                                },
                                shape = RoundedCornerShape(10.dp)
                            ) { Text("Save Memory") }
                        }
                    }
                    if (commitments.isNotEmpty()) {
                        item { Text("Commitments (${commitments.size})", style = MaterialTheme.typography.labelLarge, color = MateCyan) }
                        items(commitments, key = { "c_${it.id}" }) { c ->
                            DotSurfaceCard {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Text(if (privacy) "Open item" else c.title, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                                    TextButton(onClick = { scope.launch { dao.updateCommitmentStatus(c.id, "DONE", System.currentTimeMillis()) } }) { Text("Done") }
                                }
                            }
                        }
                    }
                    if (memories.isNotEmpty()) {
                        item { Text("Stored Facts (${memories.size})", style = MaterialTheme.typography.labelLarge, color = MateCyan) }
                        items(memories.take(20), key = { "mem_${it.id}" }) { mem ->
                            DotSurfaceCard {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Text(if (privacy) "Redacted memory" else mem.content, Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
                                    TextButton(onClick = { scope.launch { dao.deleteMemoryChunk(mem.id) } }) { Text("Forget", color = MateCoral) }
                                }
                            }
                        }
                    }
                }
            }

            else -> {
                LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(10.dp), contentPadding = PaddingValues(bottom = 12.dp)) {
                    item {
                        DotSurfaceCard {
                            Text("Encrypted Backup (.matebackup)", style = MaterialTheme.typography.titleSmall, color = MateCyan, fontWeight = FontWeight.SemiBold)
                            Text("Export or restore encrypted memories, rules, and Quiet Guard settings.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                OutlinedButton(enabled = !backupBusy, onClick = { exportLauncher.launch("mate-brain.matebackup") }, modifier = Modifier.weight(1f)) { Text("Export") }
                                OutlinedButton(enabled = !backupBusy, onClick = { importLauncher.launch(arrayOf("application/octet-stream", "*/*")) }, modifier = Modifier.weight(1f)) { Text("Restore") }
                            }
                            backupStatus?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MateMint) }
                        }
                    }
                    item { Text("Recent Audit Log (${auditEvents.size})", style = MaterialTheme.typography.labelLarge, color = MateCyan) }
                    items(auditEvents.take(20), key = { "aud_${it.id}" }) { ev ->
                        Surface(
                            color = MateSlate,
                            shape = RoundedCornerShape(12.dp),
                            border = BorderStroke(1.dp, MateSurfaceHigh),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                                Text(
                                    if (privacy) "${ev.riskTier} · ${ev.outcomeStatus}" else "${ev.toolId} · ${ev.actionSummary}",
                                    Modifier.weight(1f),
                                    style = MaterialTheme.typography.bodySmall
                                )
                                Text(ev.outcomeStatus, style = MaterialTheme.typography.labelSmall, color = MateMint)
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
            containerColor = MateObsidian,
            title = { Text(if (isExport) "Encrypt Backup" else "Restore Backup") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = passphrase,
                        onValueChange = { passphrase = it.take(BrainCrypto.MAX_PASSPHRASE) },
                        label = { Text("Passphrase") },
                        placeholder = { Text("Enter passphrase") },
                        visualTransformation = PasswordVisualTransformation(),
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    if (isExport) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Checkbox(checked = includeRedacted, onCheckedChange = { includeRedacted = it })
                            Text("Include redacted items", style = MaterialTheme.typography.bodySmall)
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
                        backupMode = null; pendingUri = null; passphrase = ""; backupBusy = true
                        scope.launch {
                            try {
                                if (exportMode) {
                                    val stats = backupManager.exportToUri(targetUri, secret, withRedacted)
                                    backupStatus = "Exported ${stats.total} items."
                                } else {
                                    backupPreview = backupManager.previewFromUri(targetUri, secret)
                                }
                            } catch (err: Exception) {
                                backupStatus = err.message ?: "Backup operation failed."
                            } finally { backupBusy = false }
                        }
                    }
                ) { Text(if (isExport) "Encrypt" else "Review") }
            },
            dismissButton = { TextButton(onClick = { backupMode = null; pendingUri = null; passphrase = "" }) { Text("Cancel") } }
        )
    }

    backupPreview?.let { preview ->
        BrainBackupPreviewDialog(preview, onCancel = { backupPreview = null }, onApply = { selected, confirmed ->
            backupPreview = null; backupBusy = true
            scope.launch {
                try {
                    val res = backupManager.restore(preview, selected, confirmed)
                    backupStatus = "Restored ${res.stats.total} items."
                } catch (err: Exception) {
                    backupStatus = err.message ?: "Restore failed."
                } finally { backupBusy = false }
            }
        })
    }
}
