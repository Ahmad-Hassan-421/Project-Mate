package dev.mate.assistant

import android.content.Intent
import android.provider.Settings
import android.speech.tts.TextToSpeech
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import dev.mate.network.NetworkMode
import kotlinx.coroutines.launch
import java.net.URI

/**
 * Organized, minimal Settings matching the executive dark Web UI aesthetic.
 * Zero legacy command lists or redundant clutter.
 */
@Composable
internal fun AgentSettings(onClose: () -> Unit) {
    val context = LocalContext.current
    val app = context.applicationContext as MateApp
    val prefs = app.preferences
    val scope = rememberCoroutineScope()

    val voices by app.speaker.voices.collectAsState()
    val speaking by app.speaker.speaking.collectAsState()
    val cloudState by app.cloudSync.state.collectAsState()
    val updateState by app.updater.state.collectAsState()
    val prefRevision by prefs.revision.collectAsState()
    val privacyOn = remember(prefRevision) { prefs.privacyMode }
    val systemTts = prefs.ttsEngine == "system"

    var backendUrlDraft by remember(prefRevision) { mutableStateOf(prefs.backendUrl) }
    var voice by remember(prefRevision) { mutableStateOf(prefs.voice) }
    var voiceNotice by remember { mutableStateOf("") }
    var syncNotice by remember { mutableStateOf<String?>(null) }

    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
            TextButton(onClick = onClose) { Text("‹  Back") }
            Text("Settings", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold, color = MateCyan)
        }

        // 1. Account & Cloud Workspace
        SettingsCard("Cloud & Privacy") {
            PreferenceSwitch(
                title = "Privacy Mode",
                value = prefs.privacyMode,
                detail = "Blocks all external requests and redacts stored transcripts."
            ) {
                prefs.privacyMode = it
                app.orchestrator.clearSensitiveState()
            }
            PreferenceSwitch(
                title = "Cloud Sync",
                value = prefs.cloudSyncEnabled,
                detail = if (cloudState.connected) "Connected · ${cloudState.activeProvider}" else "Sync tasks, deliverables, and chat with Cloud API",
                enabled = !privacyOn
            ) {
                prefs.cloudSyncEnabled = it
            }
            OutlinedTextField(
                value = backendUrlDraft,
                onValueChange = { backendUrlDraft = it.take(180) },
                label = { Text("Cloud Backend URL") },
                placeholder = { Text("https://service.onrender.com") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )
            Button(
                enabled = !privacyOn && backendUrlDraft.isNotBlank(),
                shape = RoundedCornerShape(10.dp),
                modifier = Modifier.fillMaxWidth(),
                onClick = {
                    prefs.cloudSyncEnabled = true
                    prefs.backendUrl = backendUrlDraft
                    if (prefs.networkMode == NetworkMode.OFFLINE_ONLY.name) {
                        prefs.networkMode = NetworkMode.ALLOWLISTED_CONNECTORS.name
                    }
                    runCatching { URI(prefs.backendUrl).host?.lowercase() }.getOrNull()?.let(app.network::addAllowlistedHost)
                    scope.launch {
                        val res = app.cloudSync.refresh()
                        syncNotice = res.lastSyncSummary
                    }
                }
            ) { Text("Connect Cloud API") }
            syncNotice?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MateMint) }
        }

        // 2. Voice & Audio
        SettingsCard("Voice & Speech") {
            VoiceToggle()
            Choice(
                "Speech engine",
                prefs.ttsEngine,
                listOf("sherpa" to "Built-in offline voice", "system" to "Android system voice"),
                enabled = !speaking
            ) {
                prefs.ttsEngine = it
                prefs.voice = ""
                voice = ""
                app.speaker.changeEngine()
            }
            if (systemTts) {
                Choice(
                    "Voice selection",
                    voice,
                    listOf("" to "Default voice") + voices.map { it to it },
                    enabled = voices.isNotEmpty()
                ) {
                    voice = it
                    prefs.voice = it
                }
            }
            SettingSlider("Speech speed", prefs.speed, .70f..1.50f, 15, { "${"%.2f".format(it)}×" }) { prefs.speed = it }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TextButton(enabled = !speaking && !app.reader.running, onClick = {
                    app.speaker.say("Audio output is configured cleanly.")
                }) { Text("Test Voice") }
                TextButton(onClick = {
                    voiceNotice = runCatching {
                        context.startActivity(Intent(TextToSpeech.Engine.ACTION_INSTALL_TTS_DATA))
                        ""
                    }.getOrElse { "No TTS installer available." }
                }) { Text("Voice Data") }
            }
            if (voiceNotice.isNotBlank()) Text(voiceNotice, style = MaterialTheme.typography.bodySmall)
        }

        // 3. System & Access
        SettingsCard("System & Permissions") {
            SettingSlider(
                "Approval expiry timeout",
                prefs.approvalTimeoutMinutes.toFloat(),
                1f..60f,
                11,
                { "${it.toInt()} min" }
            ) { prefs.approvalTimeoutMinutes = it.toInt() }
            PreferenceSwitch(
                title = "Auto-submit queries",
                value = prefs.autoSubmit,
                detail = "Automatically submit search inputs cleanly."
            ) { prefs.autoSubmit = it }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(
                    onClick = { runCatching { context.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) } },
                    modifier = Modifier.weight(1f)
                ) { Text(if (MateControls.active != null) "Accessibility: On" else "Accessibility") }
                OutlinedButton(
                    onClick = { runCatching { context.startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)) } },
                    modifier = Modifier.weight(1f)
                ) { Text(if (MateNotificationListener.active != null) "Notifications: On" else "Notifications") }
            }
        }

        // 4. App Updates (GitHub Actions Releases)
        SettingsCard("App Updates") {
            Text(
                stringResource(R.string.mate_version, BuildConfig.VERSION_NAME),
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.Medium
            )
            Text(
                "Build ${BuildConfig.VERSION_CODE} · Updates via GitHub Actions Releases",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            when (val u = updateState) {
                AppUpdateState.Idle -> Unit
                AppUpdateState.Checking -> Text("Checking GitHub Releases…", style = MaterialTheme.typography.bodySmall, color = MateCyan)
                is AppUpdateState.UpToDate -> Text("Up to date (v${u.currentVersion} · #${u.currentCode}).", style = MaterialTheme.typography.bodySmall, color = MateMint)
                is AppUpdateState.Available -> {
                    Text("Update ready: ${u.release.tagName} (Build ${u.release.versionCode})", style = MaterialTheme.typography.bodySmall, color = MateMint)
                    Button(
                        onClick = { scope.launch { app.updater.downloadAndInstall(u.release) } },
                        shape = RoundedCornerShape(10.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) { Text("Download & Install ${u.release.tagName}") }
                }
                is AppUpdateState.Downloading -> {
                    Text("Downloading ${u.assetName} (${u.progressPct}%)…", style = MaterialTheme.typography.bodySmall, color = MateCyan)
                    LinearProgressIndicator(progress = { u.progressPct / 100f }, modifier = Modifier.fillMaxWidth())
                }
                is AppUpdateState.PermissionRequired -> {
                    Text("Allow 'Install unknown apps' for MATE, then retry.", style = MaterialTheme.typography.bodySmall, color = MateAmber)
                    Button(
                        onClick = { app.updater.launchInstall(u.apkFile, u.versionName) },
                        shape = RoundedCornerShape(10.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) { Text("Install v${u.versionName}") }
                }
                is AppUpdateState.ReadyToInstall -> Text("Package installer opened for v${u.versionName}.", style = MaterialTheme.typography.bodySmall, color = MateMint)
                is AppUpdateState.Error -> Text(u.message, style = MaterialTheme.typography.bodySmall, color = MateCoral)
            }
            FilledTonalButton(
                onClick = { scope.launch { app.updater.checkForUpdates(allowEnableNetwork = true) } },
                enabled = !privacyOn && updateState !is AppUpdateState.Checking && updateState !is AppUpdateState.Downloading,
                shape = RoundedCornerShape(10.dp),
                modifier = Modifier.fillMaxWidth().testTag("check_app_updates_btn").semantics { contentDescription = "Check for updates" }
            ) {
                Text(if (privacyOn) "Check for updates (Privacy Mode ON)" else "Check for updates")
            }
        }
        Spacer(Modifier.height(12.dp))
    }
}

@Composable
private fun SettingsCard(title: String, content: @Composable ColumnScope.() -> Unit) {
    DotSurfaceCard {
        Text(title, color = MateCyan, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
        content()
    }
}

@Composable
private fun PreferenceSwitch(title: String, value: Boolean, detail: String, enabled: Boolean = true, onChange: (Boolean) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyMedium)
            if (detail.isNotBlank()) Text(detail, color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
        }
        Switch(value, onChange, enabled = enabled, modifier = Modifier.semantics { contentDescription = "$title toggle" })
    }
}

@Composable
private fun SettingSlider(
    title: String,
    initial: Float,
    range: ClosedFloatingPointRange<Float>,
    steps: Int,
    format: (Float) -> String,
    change: (Float) -> Unit
) {
    var value by remember(initial) { mutableStateOf(initial.coerceIn(range)) }
    Column {
        Text("$title · ${format(value)}", style = MaterialTheme.typography.bodySmall)
        Slider(value = value, onValueChange = { value = it; change(it) }, valueRange = range, steps = steps)
    }
}

@Composable
private fun Choice(
    title: String,
    initial: String,
    options: List<Pair<String, String>>,
    enabled: Boolean = true,
    change: (String) -> Unit
) {
    var value by remember(initial) { mutableStateOf(initial) }
    var open by remember { mutableStateOf(false) }
    Box {
        OutlinedButton(enabled = enabled, onClick = { open = true }) {
            Text("$title · " + (options.firstOrNull { it.first == value }?.second ?: "Select"))
        }
        DropdownMenu(open, { open = false }) {
            options.forEach { (key, label) ->
                DropdownMenuItem(text = { Text(label) }, onClick = { value = key; open = false; change(key) })
            }
        }
    }
}
