package dev.mate.assistant

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import dev.mate.network.NetworkMode
import dev.mate.tools.GroqFailoverClient
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.net.URI

/**
 * Executive Cloud & Groq Failover Hub: connects Mate mobile to the Render FastAPI backend
 * (Tasks + Human-Only Complete Lock, Make Artifacts, Approvals) and configures Groq Failover.
 */
@Composable
internal fun CloudWorkspaceSheet(
    app: MateApp,
    onClose: () -> Unit
) {
    val scope = rememberCoroutineScope()
    val cloudState by app.cloudSync.state.collectAsState()
    val tasks by app.cloudSync.tasks.collectAsState()
    val approvals by app.cloudSync.approvals.collectAsState()
    val artifacts by app.cloudSync.artifacts.collectAsState()
    val prefs = app.preferences
    val prefRevision by prefs.revision.collectAsState()

    var section by remember { mutableStateOf("Chat") } // Chat | Tasks | Make | Approvals | Setup
    var cloudPrompt by remember { mutableStateOf("") }
    var cloudReplies by remember { mutableStateOf<List<Pair<String, String>>>(emptyList()) }
    var cloudBusy by remember { mutableStateOf(false) }
    var backendDraft by remember(prefRevision) { mutableStateOf(prefs.backendUrl) }
    var groqKeyDraft by remember { mutableStateOf("") }
    var groqModelDraft by remember(prefRevision) { mutableStateOf(prefs.groqModel) }
    var statusMsg by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(Unit) {
        app.cloudSync.refresh()
    }

    AlertDialog(
        onDismissRequest = onClose,
        containerColor = MateObsidian,
        modifier = Modifier.fillMaxWidth().testTag("cloud_workspace_dialog"),
        title = {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                Column(Modifier.weight(1f)) {
                    Text("Cloud & Failover Hub", style = MaterialTheme.typography.titleMedium, color = MateCyan)
                    Text(
                        "${cloudState.activeProvider} • $${String.format("%.4f", cloudState.dailySpentUsd)} / $${String.format("%.2f", cloudState.dailyBudgetUsd)}",
                        style = MaterialTheme.typography.labelSmall,
                        color = if (cloudState.connected) MateMint else MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                TextButton(onClick = { scope.launch { app.cloudSync.refresh() } }) { Text("Sync") }
            }
        },
        text = {
            Column(Modifier.fillMaxWidth().heightIn(max = 460.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
                    listOf("Chat", "Tasks", "Make", "Approvals", "Setup").forEach { tab ->
                        FilterChip(
                            selected = section == tab,
                            onClick = { section = tab },
                            label = { Text(tab, maxLines = 1) }
                        )
                    }
                }

                if (!cloudState.connected) {
                    FilledTonalButton(
                        onClick = {
                            prefs.cloudSyncEnabled = true
                            prefs.backendUrl = backendDraft.ifBlank { AgentPreferences.DEFAULT_BACKEND_URL }
                            if (prefs.networkMode == NetworkMode.OFFLINE_ONLY.name) {
                                prefs.networkMode = NetworkMode.ALLOWLISTED_CONNECTORS.name
                            }
                            runCatching { URI(prefs.backendUrl).host?.lowercase() }.getOrNull()?.let(app.network::addAllowlistedHost)
                            scope.launch {
                                val res = app.cloudSync.refresh()
                                statusMsg = res.lastSyncSummary
                            }
                        },
                        enabled = !prefs.privacyMode,
                        modifier = Modifier.fillMaxWidth()
                    ) { Text(if (prefs.privacyMode) "Privacy Mode ON (Offline)" else "One-Tap Connect Cloud API") }
                }

                statusMsg?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MateCyan) }

                LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.weight(1f, fill = false)) {
                    when (section) {
                        "Chat" -> {
                            item {
                                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                    OutlinedTextField(
                                        value = cloudPrompt,
                                        onValueChange = { cloudPrompt = it },
                                        label = { Text("Ask Cloud Agent (Gemini + Groq Failover)") },
                                        placeholder = { Text("/status, /brief, or ask any task...") },
                                        modifier = Modifier.fillMaxWidth(),
                                        maxLines = 3
                                    )
                                    Button(
                                        enabled = cloudPrompt.isNotBlank() && !cloudBusy && cloudState.connected,
                                        onClick = {
                                            val q = cloudPrompt.trim()
                                            cloudPrompt = ""
                                            cloudBusy = true
                                            scope.launch {
                                                try {
                                                    val ans = app.cloudSync.sendCloudMessage(q) ?: "No reply (check connection)."
                                                    cloudReplies = listOf(q to ans) + cloudReplies
                                                } finally { cloudBusy = false }
                                            }
                                        },
                                        modifier = Modifier.fillMaxWidth()
                                    ) { Text(if (cloudBusy) "Sending…" else "Send to Cloud") }
                                }
                            }
                            items(cloudReplies) { (q, a) ->
                                Surface(
                                    color = MateSlate,
                                    shape = RoundedCornerShape(14.dp),
                                    border = BorderStroke(1.dp, MateSurfaceHigh),
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                        Text("You: $q", style = MaterialTheme.typography.labelMedium, color = MateCyan)
                                        Text(a, style = MaterialTheme.typography.bodySmall)
                                    }
                                }
                            }
                        }
                        "Tasks" -> {
                            if (tasks.isEmpty()) {
                                item {
                                    Text(
                                        cloudState.lastSyncSummary,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            } else {
                                items(tasks, key = { it.id }) { t ->
                                    Surface(
                                        color = MateSlate,
                                        shape = RoundedCornerShape(14.dp),
                                        border = BorderStroke(1.dp, MateSurfaceHigh),
                                        modifier = Modifier.fillMaxWidth()
                                    ) {
                                        Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                                            Column(Modifier.weight(1f)) {
                                                Text(t.title, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
                                                Text("${t.id} • ${t.status}", style = MaterialTheme.typography.labelSmall, color = MateCyan)
                                            }
                                            if (t.status != "done") {
                                                FilledTonalButton(onClick = {
                                                    scope.launch { app.cloudSync.completeTask(t.id) }
                                                }) { Text("Done") }
                                            }
                                        }
                                    }
                                }
                            }
                        }
                        "Make" -> {
                            if (artifacts.isEmpty()) {
                                item { Text("No synced Make artifacts yet.", style = MaterialTheme.typography.bodySmall) }
                            } else {
                                items(artifacts, key = { it.id }) { art ->
                                    Surface(
                                        color = MateSlate,
                                        shape = RoundedCornerShape(14.dp),
                                        border = BorderStroke(1.dp, MateSurfaceHigh),
                                        modifier = Modifier.fillMaxWidth()
                                    ) {
                                        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                            Text("${art.title} (v${art.version})", style = MaterialTheme.typography.titleSmall, color = MateCyan)
                                            Text(art.content.take(260), style = MaterialTheme.typography.bodySmall)
                                        }
                                    }
                                }
                            }
                        }
                        "Approvals" -> {
                            if (approvals.isEmpty()) {
                                item { Text("No pending cloud approvals.", style = MaterialTheme.typography.bodySmall) }
                            } else {
                                items(approvals, key = { it.id }) { apr ->
                                    Surface(
                                        color = MateSlate,
                                        shape = RoundedCornerShape(14.dp),
                                        border = BorderStroke(1.dp, MateAmber.copy(alpha = 0.4f)),
                                        modifier = Modifier.fillMaxWidth()
                                    ) {
                                        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                            Text("${apr.actionType} -> ${apr.destination}", style = MaterialTheme.typography.labelLarge, color = MateAmber)
                                            Text(apr.payloadPreview, style = MaterialTheme.typography.bodySmall)
                                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                                Button(onClick = { scope.launch { app.cloudSync.decideApproval(apr.id, true) } }) {
                                                    Text("Approve")
                                                }
                                                OutlinedButton(onClick = { scope.launch { app.cloudSync.decideApproval(apr.id, false) } }) {
                                                    Text("Reject")
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }
                        else -> {
                            item {
                                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                    Text("Cloud Backend Sync (Render API)", style = MaterialTheme.typography.labelLarge, color = MateCyan)
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Text("Enable Cloud Sync", Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
                                        Switch(checked = prefs.cloudSyncEnabled, onCheckedChange = { prefs.cloudSyncEnabled = it })
                                    }
                                    OutlinedTextField(
                                        value = backendDraft,
                                        onValueChange = { backendDraft = it },
                                        label = { Text("Backend URL") },
                                        placeholder = { Text("https://mate-agent-api.onrender.com") },
                                        singleLine = true,
                                        modifier = Modifier.fillMaxWidth()
                                    )
                                    FilledTonalButton(
                                        onClick = {
                                            prefs.backendUrl = backendDraft
                                            runCatching { URI(backendDraft.trim()).host?.lowercase() }.getOrNull()?.let { host ->
                                                if (prefs.networkMode == NetworkMode.OFFLINE_ONLY.name) {
                                                    prefs.networkMode = NetworkMode.ALLOWLISTED_CONNECTORS.name
                                                }
                                                app.network.addAllowlistedHost(host)
                                            }
                                            scope.launch {
                                                val res = app.cloudSync.refresh()
                                                statusMsg = res.lastSyncSummary
                                            }
                                        },
                                        modifier = Modifier.fillMaxWidth()
                                    ) { Text("Allowlist Host & Test Cloud Sync") }

                                    HorizontalDivider()
                                    Text("Groq Automatic Failover", style = MaterialTheme.typography.labelLarge, color = MateMint)
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Text("Auto-switch on Gemini 429/timeout", Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
                                        Switch(checked = prefs.groqFailoverEnabled, onCheckedChange = { prefs.groqFailoverEnabled = it })
                                    }
                                    OutlinedTextField(
                                        value = groqModelDraft,
                                        onValueChange = { groqModelDraft = it },
                                        label = { Text("Groq Failover Model") },
                                        placeholder = { Text(GroqFailoverClient.DEFAULT_MODEL) },
                                        singleLine = true,
                                        modifier = Modifier.fillMaxWidth()
                                    )
                                    OutlinedTextField(
                                        value = groqKeyDraft,
                                        onValueChange = { groqKeyDraft = it.take(160) },
                                        label = { Text("Groq API Key (${prefs.groqCredentialStatus.name})") },
                                        placeholder = { Text("gsk_...") },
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
                                                statusMsg = if (ok) "Groq failover configured & allowlisted." else "Failed to store Groq key."
                                            }
                                        },
                                        modifier = Modifier.fillMaxWidth()
                                    ) { Text("Save Groq Failover") }
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onClose) { Text("Close") } }
    )
}
