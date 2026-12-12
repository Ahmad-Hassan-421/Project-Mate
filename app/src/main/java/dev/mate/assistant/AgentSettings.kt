package dev.mate.assistant

import android.content.Intent
import android.speech.tts.TextToSpeech
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import dev.mate.commands.CommandRegistry
import kotlinx.coroutines.launch

@Composable
internal fun AgentSettings(onFeatures: () -> Unit, onClose: () -> Unit) {
    val context = LocalContext.current
    val app = context.applicationContext as MateApp
    val prefs = app.preferences
    val dao = app.tasksStore.tasks()
    val voices by app.speaker.voices.collectAsState()
    val speaking by app.speaker.speaking.collectAsState()
    val stages by app.diagnostics.stages.collectAsState()
    val trustRules by dao.observeTrustRules().collectAsState(emptyList())
    val auditEvents by dao.observeAuditEvents().collectAsState(emptyList())
    val prefRevision by prefs.revision.collectAsState()
    val systemTts = prefs.ttsEngine == "system"
    val privacyOn = prefs.privacyMode
    val scope = rememberCoroutineScope()
    var voice by remember(prefRevision) { mutableStateOf(prefs.voice) }
    var diagnostics by remember { mutableStateOf(app.diagnostics.enabled) }
    var notice by remember { mutableStateOf("") }
    var ruleToolDraft by remember { mutableStateOf("comms.whatsapp") }
    var ruleScopeDraft by remember { mutableStateOf("") }
    var hostDraft by remember { mutableStateOf("") }
    var llmUrlDraft by remember(prefRevision) { mutableStateOf(prefs.remoteLlmEndpoint) }
    var llmModelDraft by remember(prefRevision) { mutableStateOf(prefs.remoteLlmModel) }
    var mcpUrlDraft by remember { mutableStateOf("") }
    var mcpStatus by remember { mutableStateOf("") }
    var removeStoredRule by remember { mutableStateOf<Long?>(null) }
    var clearAliases by remember { mutableStateOf(false) }
    removeStoredRule?.let { id ->
        ConfirmDataChange("Revoke trust rule?", "Remove this saved authorization. Future actions use the ordinary approval policy.", "Revoke",
            onDismiss = { removeStoredRule = null }, onConfirm = { removeStoredRule = null; scope.launch { dao.deleteTrustRule(id) } })
    }
    if (clearAliases) ConfirmDataChange("Clear custom aliases?", "Remove custom app nicknames and screen control aliases.", "Clear aliases",
        onDismiss = { clearAliases = false }, onConfirm = {
            clearAliases = false
            ScreenElementAliasResolver(app).clear()
            AppNicknameStore(app).clear()
            MateControls.active?.explorer?.understanding?.invalidate()
        })
    Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        TextButton(onClick = onClose) { Text("‹  Back to chat") }
        SettingsGroup("Voice & listening") {
            VoiceToggle()
            Choice("Command recognizer", prefs.recognizer, listOf("auto" to "Automatic · Android on-device first", "local" to "Mate offline · English", "android" to "Android on-device")) { prefs.recognizer = it }
            Choice("Listening feedback", prefs.listeningFeedback, listOf("silent" to "Silent", "haptic" to "Subtle haptic", "sound" to "Sound")) { prefs.listeningFeedback = it }
            SettingToggle("Show floating transcript", prefs.showFloatingTranscript, "Display recognized words over other apps. The default shows only listening status.") {
                prefs.showFloatingTranscript = it
                MateControls.active?.assistantPanel?.clearTranscript()
            }
            SettingSlider("Command start window", prefs.commandStartMs / 1000f, 5f..20f, 14, { "${it.toInt()} s" }) { prefs.commandStartMs = (it * 1000).toLong() }
            SettingSlider("Clarification listening window", prefs.clarificationStartMs / 1000f, 5f..45f, 7, { "${it.toInt()} s" }) {
                prefs.clarificationStartMs = (it * 1000).toLong()
            }
            SettingSlider("End-of-speech pause", prefs.silenceMs / 1000f, .8f..3f, 10, { "${"%.1f".format(it)} s" }) { prefs.silenceMs = (it * 1000).toLong() }
            Choice("Speech engine", prefs.ttsEngine, listOf("sherpa" to "Mate built-in offline voice", "system" to "Android voice engine"), enabled = !speaking) {
                prefs.ttsEngine = it
                prefs.voice = ""
                voice = ""
                app.speaker.changeEngine()
            }
            Choice("Speech language", prefs.language, listOf("en-GB" to "English (UK)", "en-US" to "English (US)", "en-IN" to "English (India)"), enabled = systemTts) {
                prefs.language = it
                app.speaker.refreshVoices()
            }
            SettingToggle("Prefer offline voices", prefs.offlineVoice, if (systemTts) "Turn this off to allow an installed provider’s network voices." else "Applies to Android voice engine.", enabled = systemTts) {
                prefs.offlineVoice = it
                app.speaker.refreshVoices()
            }
            Choice("Speech voice", voice, listOf("" to "Best installed voice") + voices.map { it to it }, enabled = voices.isNotEmpty()) {
                voice = it
                prefs.voice = it
            }
            SettingSlider("Speech speed", prefs.speed, .70f..1.50f, 15, { "${"%.2f".format(it)}×" }) { prefs.speed = it }
            SettingSlider("Speech pitch", prefs.pitch, .85f..1.15f, 5, { "${"%.2f".format(it)}×" }) { prefs.pitch = it }
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                TextButton(enabled = !speaking && !app.reader.running && voices.isNotEmpty(), onClick = {
                    val preview = "Hello. I’m Mate. This is a preview of your selected voice."
                    val voiceService = BroVoiceService.active
                    if (voiceService != null && !voiceService.isPaused) voiceService.respond(preview, followUp = false)
                    else app.speaker.say(preview)
                }) { Text("Preview voice") }
                TextButton(onClick = {
                    notice = runCatching {
                        context.startActivity(Intent(TextToSpeech.Engine.ACTION_INSTALL_TTS_DATA))
                        ""
                    }.getOrElse { "No installed speech engine exposes voice installation." }
                }) { Text("Install voices") }
            }
            if (voices.isEmpty()) Text("No matching installed voice is available.", style = MaterialTheme.typography.bodySmall)
            if (notice.isNotEmpty()) Text(notice, style = MaterialTheme.typography.bodySmall)
        }
        SettingsGroup("Autonomy, Trust & Security") {
            SettingSlider(
                "Approval expiry timeout",
                prefs.approvalTimeoutMinutes.toFloat(),
                1f..60f,
                11,
                { "${it.toInt()} min" }
            ) { prefs.approvalTimeoutMinutes = it.toInt() }
            SettingToggle("Privacy Mode", prefs.privacyMode, "Hide speech and screen previews and retain only task metadata for future history.") {
                prefs.privacyMode = it
                app.orchestrator.clearSensitiveState()
            }
            SettingToggle("Submit Google and Gemini questions", prefs.autoSubmit, "Turn off to review the prepared question and say Enter.") { prefs.autoSubmit = it }
            SettingToggle("Google browser fallback", prefs.browserFallback, "Use your browser if the Google app is unavailable.") { prefs.browserFallback = it }
            Text("Scoped Trust Rules (T2)", style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = ruleScopeDraft,
                    onValueChange = { ruleScopeDraft = it.take(60) },
                    label = { Text("Scope pattern") },
                    placeholder = { Text("Recipient name or * for any") },
                    modifier = Modifier.weight(1f),
                    singleLine = true
                )
                Button(onClick = {
                    val scopeArg = ruleScopeDraft.trim().let { if (it.isBlank() || it == "*") "*" else "recipient:$it" }
                    ruleScopeDraft = ""
                    scope.launch { app.autonomy.grantTrustRule(ruleToolDraft, scopeArg) }
                }) { Text("Allow T2") }
            }
            if (trustRules.isEmpty()) {
                Text("No T2 trust rules granted. External messages & calls require approval.", style = MaterialTheme.typography.bodySmall)
            } else {
                trustRules.forEach { rule ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(if (privacyOn) "Scoped authorization" else "${rule.toolId} · ${rule.scopePattern}", style = MaterialTheme.typography.bodySmall)
                            Text("Tier ${rule.maxRiskTier} · ${if (rule.enabled) "Active" else "Paused"}", style = MaterialTheme.typography.labelSmall)
                        }
                        Switch(checked = rule.enabled, enabled = !privacyOn, onCheckedChange = { on ->
                            scope.launch { dao.setTrustRuleEnabled(rule.id, on, System.currentTimeMillis()) }
                        })
                        TextButton(onClick = { removeStoredRule = rule.id }) { Text("Revoke") }
                    }
                }
            }
            if (auditEvents.isNotEmpty()) {
                Text("Recent Audit Ledger (${auditEvents.size})", style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
                auditEvents.take(5).forEach { ev ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(if (privacyOn) "${ev.riskTier} · ${ev.outcomeStatus}" else "${ev.riskTier} · ${ev.actionSummary} (${ev.outcomeStatus})", Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
                        if (!privacyOn && !ev.undone && ev.undoPayloadJson.isNotBlank()) {
                            TextButton(onClick = { scope.launch { app.autonomy.undoAuditEvent(ev.id) } }) { Text("Undo") }
                        }
                    }
                }
            }
        }
        SettingsGroup("Accessibility & display") {
            SettingToggle("Fuzzy control-name matching", prefs.fuzzyEnabled) { prefs.fuzzyEnabled = it }
            SettingSlider("Minimum match", prefs.matchThreshold, .75f..1f, 0, { "${(it * 100).toInt()}%" }) { prefs.matchThreshold = it }
            SettingSlider("Contact match score", prefs.contactMatchThreshold, .75f..1f, 24, { "${(it * 100).toInt()}%" }) { prefs.contactMatchThreshold = it }
            Choice("Default messaging app", prefs.defaultMessagingApp, listOf(
                dev.mate.commands.CommunicationPolicy.whatsappPackage to "WhatsApp", "" to "Ask when unspecified"
            )) { prefs.defaultMessagingApp = it }
            SettingSlider("Candidate separation", prefs.matchMargin, .05f..0.30f, 0, { "${(it * 100).toInt()}%" }) { prefs.matchMargin = it }
            SettingToggle("Ask which ambiguous match", prefs.clarifyAmbiguous) { prefs.clarifyAmbiguous = it }
            SettingToggle("Announce selected controls", prefs.announceMatch) { prefs.announceMatch = it }
            SettingToggle("Floating Screen Explorer", prefs.floatingExplorer) { prefs.floatingExplorer = it; MateControls.active?.explorer?.overlay?.entry(it) }
            SettingToggle("Reviewed local screenshot fallback", prefs.screenshotFallback, "Unavailable in Privacy Mode.", enabled = !privacyOn) { prefs.screenshotFallback = it }
            SettingSlider("Preview reading lines", prefs.lines.toFloat(), 1f..10f, 8, { it.toInt().toString() }) { prefs.lines = it.toInt() }
            Text("Say “Show names” or “Show buttons” on a supported screen to label its controls.", style = MaterialTheme.typography.bodySmall)
            TextButton(onClick = { clearAliases = true }) { Text("Clear app and screen aliases") }
            TextButton(onClick = {
                runCatching { context.startActivity(Intent(android.provider.Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)) }
            }) {
                Text(if (MateNotificationListener.active != null) "Notification reader · Connected" else "Notification reader · Enable in Android settings")
            }
            TextButton(enabled = MateControls.active != null, onClick = { MateControls.active?.disableSelf() }) { Text("Disable screen controls") }
        }
        SettingsGroup("Zero-Trust Network & Connectors") {
            Choice(
                "Network Mode",
                prefs.networkMode,
                listOf(
                    "OFFLINE_ONLY" to "Offline Only (Default)",
                    "LOCAL_LAN_ONLY" to "Local LAN Only (Private IP / localhost)",
                    "ALLOWLISTED_CONNECTORS" to "Allowlisted Connectors"
                ),
                enabled = !privacyOn
            ) { prefs.networkMode = it }
            if (privacyOn) {
                Text("Privacy Mode unconditionally blocks all outbound network requests.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
            }
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    hostDraft,
                    { hostDraft = it.take(120) },
                    label = { Text("HTTPS host") },
                    placeholder = { Text("generativelanguage.googleapis.com") },
                    modifier = Modifier.weight(1f),
                    singleLine = true
                )
                Button(enabled = hostDraft.isNotBlank(), onClick = {
                    app.network.addAllowlistedHost(hostDraft)
                    hostDraft = ""
                }) { Text("Add") }
            }
            val hosts = remember(prefRevision) { app.network.allowlistedHosts().toList() }
            hosts.forEach { h ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(h, Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
                    TextButton(onClick = { app.network.removeAllowlistedHost(h) }) { Text("Remove") }
                }
            }
            OutlinedTextField(
                llmUrlDraft,
                { llmUrlDraft = it.take(200); prefs.remoteLlmEndpoint = it.trim() },
                label = { Text("LAN / OpenAI-compatible URL") },
                placeholder = { Text("http://192.168.1.100:11434/v1") },
                modifier = Modifier.fillMaxWidth(),
                singleLine = true
            )
            OutlinedTextField(
                llmModelDraft,
                { llmModelDraft = it.take(80); prefs.remoteLlmModel = it.trim() },
                label = { Text("Model identifier") },
                placeholder = { Text("llama3.2 or gpt-4o-mini") },
                modifier = Modifier.fillMaxWidth(),
                singleLine = true
            )
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    mcpUrlDraft,
                    { mcpUrlDraft = it.take(200) },
                    label = { Text("MCP server endpoint") },
                    placeholder = { Text("http://192.168.1.100:3000/mcp") },
                    modifier = Modifier.weight(1f),
                    singleLine = true
                )
                Button(enabled = mcpUrlDraft.isNotBlank() && !privacyOn, onClick = {
                    val url = mcpUrlDraft.trim()
                    scope.launch {
                        val res = app.network.connectors.connectMcpServer("custom", url)
                        mcpStatus = res.fold(
                            onSuccess = { "Connected MCP (${it.size} tools)" },
                            onFailure = { it.message ?: "MCP connection failed" }
                        )
                    }
                }) { Text("Connect") }
            }
            if (mcpStatus.isNotBlank()) Text(mcpStatus, style = MaterialTheme.typography.bodySmall)
        }
        SettingsGroup("General") {
            OutlinedButton(onClick = onFeatures, modifier = Modifier.fillMaxWidth()) { Text("Features") }
            Text(stringResource(R.string.mate_version, BuildConfig.VERSION_NAME), style = MaterialTheme.typography.bodyMedium)
            val updateState by app.updater.state.collectAsState()
            Text(
                "Build ${BuildConfig.VERSION_CODE} · In-app updates via GitHub Actions",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            when (val u = updateState) {
                AppUpdateState.Idle -> Unit
                AppUpdateState.Checking -> Text("Checking GitHub Releases…", style = MaterialTheme.typography.bodySmall, color = MateCyan)
                is AppUpdateState.UpToDate -> Text("You are on the latest build (v${u.currentVersion} · #${u.currentCode}).", style = MaterialTheme.typography.bodySmall, color = MateMint)
                is AppUpdateState.Available -> {
                    Text("New release available: ${u.release.tagName} (Build ${u.release.versionCode})", style = MaterialTheme.typography.bodySmall, color = MateMint)
                    Button(
                        onClick = { scope.launch { app.updater.downloadAndInstall(u.release) } },
                        modifier = Modifier.fillMaxWidth()
                    ) { Text("Download & Install ${u.release.tagName}") }
                }
                is AppUpdateState.Downloading -> {
                    Text("Downloading ${u.assetName} (${u.progressPct}%)…", style = MaterialTheme.typography.bodySmall, color = MateCyan)
                    LinearProgressIndicator(progress = { u.progressPct / 100f }, modifier = Modifier.fillMaxWidth())
                }
                is AppUpdateState.PermissionRequired -> {
                    Text("Allow 'Install unknown apps' for MATE, then tap Install.", style = MaterialTheme.typography.bodySmall, color = MateAmber)
                    Button(
                        onClick = { app.updater.launchInstall(u.apkFile, u.versionName) },
                        modifier = Modifier.fillMaxWidth()
                    ) { Text("Retry Install v${u.versionName}") }
                }
                is AppUpdateState.ReadyToInstall -> {
                    Text("Installer opened for v${u.versionName}.", style = MaterialTheme.typography.bodySmall, color = MateMint)
                }
                is AppUpdateState.Error -> {
                    Text(u.message, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                }
            }
            FilledTonalButton(
                onClick = { scope.launch { app.updater.checkForUpdates(allowEnableNetwork = true) } },
                enabled = !privacyOn && updateState !is AppUpdateState.Checking && updateState !is AppUpdateState.Downloading,
                modifier = Modifier.fillMaxWidth().semantics { contentDescription = "Check for updates" }
            ) {
                Text(if (privacyOn) "Check for updates (Privacy Mode ON)" else "Check for updates")
            }
            if ((app.applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE) != 0) {
                SettingToggle("Voice diagnostics", diagnostics, "Shows timing and stage names for this process.") { diagnostics = it; app.diagnostics.enabled = it }
                if (diagnostics && !prefs.privacyMode) stages.forEach { Text(it, style = MaterialTheme.typography.bodySmall) }
            }
        }
        Spacer(Modifier.height(10.dp))
    }
}

@Composable
private fun SettingsGroup(title: String, content: @Composable ColumnScope.() -> Unit) {
    DotSurfaceCard {
        Text(title, color = MateCyan, style = MaterialTheme.typography.titleMedium)
        content()
    }
}

@Composable
private fun PreferenceSwitch(title: String, value: Boolean, detail: String, enabled: Boolean = true, onChange: (Boolean) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Column(Modifier.weight(1f)) {
            Text(title)
            if (detail.isNotBlank()) Text(detail, color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
        }
        Switch(value, onChange, enabled = enabled, modifier = Modifier.semantics { contentDescription = "$title toggle" })
    }
}

@Composable
private fun SettingToggle(title: String, initial: Boolean, detail: String = "", enabled: Boolean = true, change: (Boolean) -> Unit) {
    var value by remember(initial) { mutableStateOf(initial) }
    PreferenceSwitch(title, value, detail, enabled) { value = it; change(it) }
}

@Composable
private fun SettingSlider(title: String, initial: Float, range: ClosedFloatingPointRange<Float>, steps: Int,
    format: (Float) -> String, change: (Float) -> Unit) {
    var value by remember(initial) { mutableStateOf(initial.coerceIn(range)) }
    Column {
        Text("$title · ${format(value)}")
        Slider(value = value, onValueChange = { value = it; change(it) }, valueRange = range, steps = steps)
    }
}

@Composable
private fun Choice(title: String, initial: String, options: List<Pair<String, String>>, enabled: Boolean = true,
    change: (String) -> Unit) {
    var value by remember(initial) { mutableStateOf(initial) }
    var open by remember { mutableStateOf(false) }
    Box {
        OutlinedButton(enabled = enabled, onClick = { open = true }) {
            Text("$title · " + (options.firstOrNull { it.first == value }?.second ?: "Unavailable"))
        }
        DropdownMenu(open, { open = false }) {
            options.forEach { (key, label) ->
                DropdownMenuItem(text = { Text(label) }, onClick = { value = key; open = false; change(key) })
            }
        }
    }
}

@Composable
internal fun FeaturesScreen(onBack: () -> Unit) {
    var query by rememberSaveable { mutableStateOf("") }
    val matchingTemplates = dev.mate.commands.CommandSuggestionCatalog.templates.filter { tpl ->
        query.isBlank() || (tpl.category + " " + tpl.template + " " + tpl.hint).contains(query.trim(), true)
    }.groupBy { it.category }
    val matching = CommandRegistry.features.filter { feature ->
        query.isBlank() || (feature.category + " " + feature.phrases.joinToString(" ") + " " + feature.description).contains(query.trim(), true)
    }.groupBy { it.category }
    Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        TextButton(onClick = onBack) { Text("‹  Back to settings") }
        OutlinedTextField(
            query,
            { query = it.take(100) },
            label = { Text("Search all commands") },
            placeholder = { Text("Try battery, expense, focus, translate...") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth()
        )
        LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp), contentPadding = PaddingValues(bottom = 16.dp)) {
            if (matching.isEmpty() && matchingTemplates.isEmpty()) item { Text("No commands match that search.", Modifier.padding(vertical = 12.dp)) }
            for ((category, items) in matchingTemplates) {
                item { Text(category, color = MateCyan, style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(top = 8.dp)) }
                items(items) { tpl ->
                    DotSurfaceCard {
                        Text(tpl.template.trim(), style = MaterialTheme.typography.titleSmall)
                        Text(tpl.hint, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
            for ((category, items) in matching) {
                item { Text("$category (Built-in)", color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(top = 8.dp)) }
                items(items) { feature ->
                    DotSurfaceCard {
                        Text(feature.phrases.joinToString(" · "), style = MaterialTheme.typography.titleSmall)
                        Text(feature.description, style = MaterialTheme.typography.bodyMedium)
                        Text(feature.access, color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
        }
    }
}
