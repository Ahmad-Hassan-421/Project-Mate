package dev.mate.assistant

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import dev.mate.commands.AutonReasoner
import dev.mate.network.NetworkMode
import dev.mate.tools.GeminiModel
import dev.mate.tools.GeminiReasoningMode
import dev.mate.tools.GeminiRestClient
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.DateFormat
import java.util.Date

@Composable
internal fun GeminiBrainSettings(app: MateApp, learnedCount: Int) {
    val prefs = app.preferences
    val manager = app.geminiBrain
    val revision by prefs.revision.collectAsState()
    val check by manager.connection.collectAsState()
    val active by manager.activeRequests.collectAsState()
    val usage by manager.usage.summary.collectAsState()
    val status = remember(revision, check, usage) { manager.status(check) }
    val scope = rememberCoroutineScope()
    val uriHandler = LocalUriHandler.current
    var consentDialog by remember { mutableStateOf(false) }
    var keyDialog by remember { mutableStateOf(false) }
    var removeKey by remember { mutableStateOf(false) }
    var resetLearning by remember { mutableStateOf(false) }
    var keyFeedback by remember { mutableStateOf("") }
    var savingKey by remember { mutableStateOf(false) }

    Card(
        Modifier.fillMaxWidth().testTag("gemini_brain_settings"),
        shape = RoundedCornerShape(18.dp),
        colors = CardDefaults.cardColors(containerColor = MateSlate),
        border = BorderStroke(1.dp, MateCyan.copy(alpha = 0.16f))
    ) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    Text("Gemini Brain", style = MaterialTheme.typography.titleMedium, color = MateCyan)
                    Text(
                        "Command middleman · runs only when Mate needs clarification",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Text(status.label, style = MaterialTheme.typography.bodyMedium,
                        color = if (status == GeminiConnectionStatus.VERIFIED) MateMint else MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.testTag("gemini_connection_status"))
                }
                Switch(checked = prefs.geminiConsent, onCheckedChange = {
                    if (it) consentDialog = true else prefs.setGeminiConsent(false)
                }, modifier = Modifier.testTag("gemini_enable"))
            }

            GeminiHeading("Connection")
            val credential = remember(revision) { prefs.geminiCredentialStatus }
            Text(when (credential) {
                ApiKeyVault.Status.EMPTY -> "API key required"
                ApiKeyVault.Status.STORED -> "API key stored  ••••••••"
                ApiKeyVault.Status.UNAVAILABLE -> "Enter a new API key when secure storage is available"
            }, style = MaterialTheme.typography.bodyMedium)
            if (keyFeedback.isNotBlank()) Text(keyFeedback, style = MaterialTheme.typography.bodySmall)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = { keyDialog = true }, enabled = !savingKey,
                    modifier = Modifier.testTag("gemini_edit_key")) {
                    Text(if (credential == ApiKeyVault.Status.EMPTY) "Enter API key" else "Replace API key")
                }
                TextButton(onClick = { removeKey = true }, enabled = !savingKey && credential != ApiKeyVault.Status.EMPTY) {
                    Text("Remove key")
                }
            }
            Text("Primary model", style = MaterialTheme.typography.labelMedium)
            GeminiChips {
                GeminiModel.entries.forEach { model ->
                    FilterChip(selected = prefs.geminiModel == model, onClick = { prefs.setGeminiModel(model) },
                        label = { Text(if (model == GeminiModel.HYDROGEN) "Hydrogen" else "Flash-Lite") })
                }
            }
            if (prefs.geminiModel == GeminiModel.HYDROGEN) {
                Text("Fallback model", style = MaterialTheme.typography.labelMedium)
                GeminiChips {
                    FilterChip(selected = !prefs.geminiFallbackEnabled, onClick = { prefs.setGeminiFallback(false) }, label = { Text("Off") })
                    FilterChip(selected = prefs.geminiFallbackEnabled, onClick = { prefs.setGeminiFallback(true) }, label = { Text("Flash-Lite") })
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(enabled = app.network.geminiPermitted() && credential == ApiKeyVault.Status.STORED &&
                    status !in setOf(GeminiConnectionStatus.CONNECTING, GeminiConnectionStatus.LIMIT) && active == 0,
                    onClick = { scope.launch { manager.testConnection() } }, modifier = Modifier.testTag("gemini_test_connection")) {
                    Text(if (status == GeminiConnectionStatus.CONNECTING) "Testing…" else "Test connection")
                }
                if (active > 0 || status == GeminiConnectionStatus.CONNECTING) {
                    TextButton(onClick = manager::cancel) { Text("Cancel Gemini") }
                }
            }
            val lastConnection = remember(usage.lastSuccessfulConnectionMs) {
                usage.lastSuccessfulConnectionMs.takeIf { it > 0 }?.let { DateFormat.getDateTimeInstance().format(Date(it)) }
            }
            Text(lastConnection?.let { "Last successful test $it" } ?: "No verified connection test yet", style = MaterialTheme.typography.bodySmall)

            HorizontalDivider()
            GeminiHeading("Intelligence")
            Text("Mate runs local Tier-1/Tier-2 rules first and only asks Gemini when a command isn’t recognized.", style = MaterialTheme.typography.bodySmall)
            GeminiChips {
                FilterChip(selected = !prefs.geminiOffline, onClick = { prefs.setGeminiOffline(false) },
                    label = { Text("Smart assistance · Recommended") })
                FilterChip(selected = prefs.geminiOffline, onClick = { prefs.setGeminiOffline(true) }, label = { Text("Offline only") })
            }
            Text("Reasoning level", style = MaterialTheme.typography.labelMedium)
            GeminiChips {
                GeminiReasoningMode.entries.forEach { mode ->
                    FilterChip(selected = prefs.geminiReasoning == mode, onClick = { prefs.setGeminiReasoning(mode) }, label = { Text(mode.label) })
                }
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Learn reviewed phrases", style = MaterialTheme.typography.bodyMedium)
                    Text("Reuse eligible phrases after verified execution.", style = MaterialTheme.typography.bodySmall)
                }
                Switch(checked = prefs.geminiLearningEnabled, onCheckedChange = prefs::setGeminiLearning)
            }
            TextButton(enabled = learnedCount > 0, onClick = { resetLearning = true }) { Text("Clear learned patterns ($learnedCount)") }

            HorizontalDivider()
            GeminiHeading("Privacy")
            Text("Google receives limited command words and placeholders. Mate keeps quoted text, contact identities and conversation history on your device. Privacy Mode blocks Gemini requests.",
                style = MaterialTheme.typography.bodySmall)
            Text("Network policy ${app.network.statusBadge()} · ${if (GeminiRestClient.HOST in app.network.allowlistedHosts()) "Gemini host allowed" else "Gemini host requires approval"}",
                style = MaterialTheme.typography.bodySmall)
            if (prefs.geminiConsent && !prefs.privacyMode && !prefs.geminiOffline) {
                val needMode = app.network.currentMode() != NetworkMode.ALLOWLISTED_CONNECTORS
                val needHost = GeminiRestClient.HOST !in app.network.allowlistedHosts()
                if (needMode || needHost) {
                    Text(
                        "Gemini requires Allowlisted Connectors network mode with generativelanguage.googleapis.com approved.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MateAmber
                    )
                    FilledTonalButton(
                        onClick = {
                            if (needMode) prefs.networkMode = NetworkMode.ALLOWLISTED_CONNECTORS.name
                            if (needHost) app.network.addAllowlistedHost(GeminiRestClient.HOST)
                        },
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.fillMaxWidth().testTag("gemini_quick_allow")
                    ) {
                        Text("Enable Allowlisted Mode & Allow Gemini")
                    }
                }
            }
            TextButton(onClick = { uriHandler.openUri(GEMINI_TERMS) }) { Text("Google Gemini API terms") }

            HorizontalDivider()
            GeminiHeading("Usage and diagnostics")
            GeminiMetric("Locally interpreted commands", usage.localCommands.toString())
            GeminiMetric("Gemini-assisted commands", usage.assistedCommands.toString())
            GeminiMetric("Successful interpretations", usage.interpretations.toString())
            GeminiMetric("Clarifications requested", usage.clarifications.toString())
            GeminiMetric("Failed requests", usage.failedRequests.toString())
            GeminiMetric("Last model used", usage.lastModel.ifEmpty { "—" })
            GeminiMetric("Last request latency", usage.latencyMs?.let { "$it ms" } ?: "—")
            Text("Last provider-reported tokens", style = MaterialTheme.typography.labelMedium)
            GeminiMetric("Input / output / thinking", "${usage.inputTokens ?: "—"} / ${usage.outputTokens ?: "—"} / ${usage.thinkingTokens ?: "—"}")
            Text("Daily request limit · ${manager.usage.attemptsToday(usage)} of ${prefs.geminiDailyLimit} used", style = MaterialTheme.typography.labelMedium)
            GeminiChips {
                listOf(5, 10, 20, 50, 100).forEach { limit ->
                    FilterChip(selected = prefs.geminiDailyLimit == limit, onClick = { prefs.setGeminiDailyLimit(limit) }, label = { Text(limit.toString()) })
                }
            }
            Text("The limit includes connection tests and fallback attempts. Check Google billing for charges.",
                style = MaterialTheme.typography.bodySmall)
        }
    }

    if (consentDialog) AlertDialog(
        onDismissRequest = { consentDialog = false },
        title = { Text("Enable Gemini Brain?") },
        text = { Text("If Mate needs help with a command, its limited command words and placeholders may be processed by Google under the Gemini API terms. Review each proposal before Mate runs it. Privacy Mode and Offline Only block this access.") },
        confirmButton = { TextButton(onClick = { prefs.setGeminiConsent(true); consentDialog = false }) { Text("Enable Gemini") } },
        dismissButton = { TextButton(onClick = { consentDialog = false }) { Text("Cancel") } }
    )
    if (keyDialog) {
        var draft by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { keyDialog = false },
            title = { Text("Gemini API key") },
            text = {
                OutlinedTextField(
                    value = draft,
                    onValueChange = { draft = it.take(160) },
                    label = { Text("Google AI Studio API Key") },
                    placeholder = { Text("AIzaSy... (encrypted locally on device)") },
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth().testTag("gemini_key_input")
                )
            },
            confirmButton = {
                TextButton(enabled = draft.isNotBlank() && !savingKey, onClick = {
                    val value = draft
                    draft = ""
                    keyDialog = false
                    savingKey = true
                    scope.launch {
                        try {
                            val saved = withContext(Dispatchers.IO) { prefs.saveGeminiApiKey(value) }
                            keyFeedback = if (saved) "API key saved securely." else "Couldn’t save this API key securely. Check the key and try again."
                        } finally { savingKey = false }
                    }
                }) { Text("Save key") }
            },
            dismissButton = { TextButton(onClick = { keyDialog = false }) { Text("Cancel") } }
        )
    }
    if (removeKey) AlertDialog(
        onDismissRequest = { removeKey = false },
        title = { Text("Remove the Gemini API key?") },
        text = { Text("Gemini Brain will need a new key before it can connect.") },
        confirmButton = { TextButton(onClick = {
            removeKey = false
            savingKey = true
            scope.launch {
                try {
                    val removed = withContext(Dispatchers.IO) { prefs.saveGeminiApiKey("") }
                    keyFeedback = if (removed) "API key removed." else "Couldn’t verify key removal."
                } finally { savingKey = false }
            }
        }) { Text("Remove key") } },
        dismissButton = { TextButton(onClick = { removeKey = false }) { Text("Cancel") } }
    )
    if (resetLearning) AlertDialog(
        onDismissRequest = { resetLearning = false },
        title = { Text("Clear Gemini learned patterns?") },
        text = { Text("Mate will forget $learnedCount Gemini phrase mappings.") },
        confirmButton = { TextButton(onClick = {
            resetLearning = false
            scope.launch { app.tasksStore.tasks().clearLessonsOfKind(AutonReasoner.KIND_GEMINI_PHRASE) }
        }) { Text("Clear patterns") } },
        dismissButton = { TextButton(onClick = { resetLearning = false }) { Text("Cancel") } }
    )
}

@Composable
private fun GeminiHeading(text: String) = Text(text, color = MateCyan, style = MaterialTheme.typography.titleSmall)

@Composable
private fun GeminiChips(content: @Composable RowScope.() -> Unit) =
    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(7.dp), content = content)

@Composable
private fun GeminiMetric(label: String, value: String) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(label, Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
        Text(value, style = MaterialTheme.typography.labelMedium)
    }
}

private const val GEMINI_TERMS = "https://aistudio.google.com/docs/terms"
