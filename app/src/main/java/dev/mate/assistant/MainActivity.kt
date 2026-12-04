package dev.mate.assistant

import android.content.Intent
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import dev.mate.commands.HistoryPeriod
import dev.mate.tools.AutonExecutionState
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.UUID

class MainActivity : ComponentActivity() {
    private companion object { var startedInProcess = false }
    internal val showPreferences = kotlinx.coroutines.flow.MutableStateFlow(false)
    internal val pendingChainId = kotlinx.coroutines.flow.MutableStateFlow<Long?>(null)

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        if (intent.getBooleanExtra("mate_settings", false)) showPreferences.value = true
        intent.getLongExtra("run_chain_id", -1L).takeIf { it > 0L }?.let { pendingChainId.value = it }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        showPreferences.value = intent.getBooleanExtra("mate_settings", false)
        intent.getLongExtra("run_chain_id", -1L).takeIf { it > 0L }?.let { pendingChainId.value = it }
        val cold = savedInstanceState == null && !startedInProcess && !showPreferences.value
        startedInProcess = true
        val preferences = getSharedPreferences("welcome", MODE_PRIVATE)
        setContent {
            val dotColors = darkColorScheme(
                primary = MateCyan,
                secondary = MateMint,
                tertiary = MateAmber,
                background = MateObsidian,
                surface = MateSlate,
                surfaceVariant = MateSurfaceHigh,
                surfaceContainerHighest = Color(0xFF1C2B43),
                onBackground = Color(0xFFEAF2FA),
                onSurface = Color(0xFFEAF2FA),
                onSurfaceVariant = Color(0xFF9FB3C8)
            )
            MaterialTheme(colorScheme = dotColors) {
                Surface(modifier = Modifier.fillMaxSize()) {
                    var welcomed by rememberSaveable { mutableStateOf(preferences.getBoolean("seen", false)) }
                    var splash by rememberSaveable { mutableStateOf(cold) }
                    Crossfade(splash, animationSpec = tween(280), label = "Mate launch") { showing ->
                        if (showing) {
                            MateAnimatedSplashScreen { splash = false }
                        } else if (welcomed) {
                            MateDotShell()
                        } else {
                            Column(Modifier.padding(28.dp), verticalArrangement = Arrangement.Center) {
                                Text("MATE  /  DOT v2.0", style = MaterialTheme.typography.labelLarge, color = MateCyan)
                                Text("Meet Mate", style = MaterialTheme.typography.displayMedium)
                                Spacer(Modifier.height(16.dp))
                                Text("Offline-first Auton 2.0 mobile agent with 3-layer memory, resumable DAG workflows, Quiet Guard, and zero-trust network gating.")
                                Spacer(Modifier.height(24.dp))
                                Button(onClick = {
                                    preferences.edit().putBoolean("seen", true).apply()
                                    welcomed = true
                                }) { Text("Start chatting") }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun MateDotShell(model: MateModel = viewModel()) {
    val rows by model.exchanges.collectAsState()
    val busy by model.busy.collectAsState()
    val activation by BroVoiceService.enabled.collectAsState()
    val voiceStatus by BroVoiceService.status.collectAsState()
    val listening = activation && (voiceStatus.contains("listening", true) || voiceStatus.contains("command", true))
    val error by model.error.collectAsState()

    var destination by rememberSaveable { mutableStateOf("Pulse") } // Pulse | Missions | Mind | Settings | Features
    var thread by rememberSaveable { mutableStateOf(UUID.randomUUID().toString()) }
    var input by rememberSaveable { mutableStateOf("") }

    val activity = LocalContext.current as MainActivity
    val app = activity.application as MateApp
    val dao = app.tasksStore.tasks()
    val showPreferences by activity.showPreferences.collectAsState()
    val pendingChain by activity.pendingChainId.collectAsState()
    val prefRevision by app.preferences.revision.collectAsState()

    val approvals by dao.observeApprovals().collectAsState(emptyList())
    val pendingApprovals = remember(approvals) { approvals.filter { it.status == "PENDING" } }
    val briefings by dao.observeBriefings().collectAsState(emptyList())
    val chainsList by dao.observeScheduledChains().collectAsState(emptyList())
    val missionsList by dao.observeMissions().collectAsState(emptyList())
    val graphsList by dao.observeGraphs().collectAsState(emptyList())
    val suggestions by app.missions.suggestions.collectAsState()
    val execTelemetry by app.auton.executionState.collectAsState()

    LaunchedEffect(showPreferences) {
        if (showPreferences) {
            destination = "Settings"
            activity.showPreferences.value = false
        }
    }
    LaunchedEffect(pendingChain) {
        val cid = pendingChain ?: return@LaunchedEffect
        activity.pendingChainId.value = null
        ReminderScheduler.runChain(app, activity, cid)?.let { app.speak(it.body) }
    }

    val scope = rememberCoroutineScope()
    var menu by remember { mutableStateOf(false) }
    var confirm by remember { mutableStateOf<HistoryPeriod?>(null) }
    var setup by remember { mutableStateOf(false) }

    BackHandler(destination != "Pulse") {
        destination = when (destination) {
            "Features" -> "Settings"
            "Settings" -> "Mind"
            else -> "Pulse"
        }
    }

    confirm?.let { period ->
        val zone = ZoneId.systemDefault()
        val (start, end) = remember(period) { period.bounds(LocalDate.now(zone), zone) }
        val range = if (period == HistoryPeriod.ALL) "all dates" else
            Instant.ofEpochMilli(start).atZone(zone).toLocalDate().toString() + " through " +
                Instant.ofEpochMilli(end - 1).atZone(zone).toLocalDate()
        AlertDialog(
            onDismissRequest = { confirm = null },
            title = { Text("Delete chat history?") },
            text = { Text("Remove exchanges and their activity records for $range? This cannot be undone.") },
            confirmButton = { TextButton(onClick = { model.delete(start, end); confirm = null }) { Text("Delete") } },
            dismissButton = { TextButton(onClick = { confirm = null }) { Text("Cancel") } }
        )
    }
    if (setup) AlertDialog(
        onDismissRequest = { setup = false },
        title = { Text("Screen controls") },
        text = { Text("Enable Mate screen controls in Android Accessibility settings so Mate can open apps, send scheduled WhatsApp messages, and answer banned WhatsApp calls in the background.") },
        confirmButton = { TextButton(onClick = { setup = false; activity.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) }) { Text("Open settings") } },
        dismissButton = { TextButton(onClick = { setup = false }) { Text("Close") } }
    )

    Scaffold(
        bottomBar = {
            if (destination in setOf("Pulse", "Missions", "Mind")) {
                NavigationBar(containerColor = MateSlate) {
                    NavigationBarItem(
                        selected = destination == "Pulse",
                        onClick = { destination = "Pulse" },
                        modifier = Modifier.testTag("nav_pulse"),
                        icon = { Text("◉") },
                        label = { Text(if (pendingApprovals.isNotEmpty()) "Pulse (${pendingApprovals.size})" else "Pulse") }
                    )
                    val activeMissions = missionsList.count { it.status == "ACTIVE" } +
                        chainsList.count { it.status == "Scheduled" || it.status == "Pending unlock" }
                    NavigationBarItem(
                        selected = destination == "Missions",
                        onClick = { destination = "Missions" },
                        modifier = Modifier.testTag("nav_missions"),
                        icon = { Text("◈") },
                        label = { Text(if (activeMissions > 0) "Missions ($activeMissions)" else "Missions") }
                    )
                    NavigationBarItem(
                        selected = destination == "Mind",
                        onClick = { destination = "Mind" },
                        modifier = Modifier.testTag("nav_mind"),
                        icon = { Text("❖") },
                        label = { Text("Mind") }
                    )
                }
            }
        }
    ) { innerPadding ->
        Column(
            Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .imePadding()
                .padding(horizontal = 16.dp, vertical = 10.dp)
        ) {
            if (destination == "Pulse") {
                val netStatus = remember(prefRevision) { app.network.statusBadge() }
                val privacyOn = remember(prefRevision) { app.preferences.privacyMode }
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    MatePresenceOrb(
                        executionState = execTelemetry,
                        listening = listening,
                        pendingApprovals = pendingApprovals.size,
                        modifier = Modifier.weight(1f)
                    )
                    Surface(
                        color = if (privacyOn) MateCoral.copy(alpha = 0.2f) else MateSurfaceHigh,
                        shape = RoundedCornerShape(50),
                        modifier = Modifier.testTag("network_status_badge")
                    ) {
                        Text(
                            if (privacyOn) "Privacy ON" else netStatus,
                            Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                            style = MaterialTheme.typography.labelSmall,
                            color = if (privacyOn) MateCoral else MateCyan
                        )
                    }
                    VoiceToggle()
                    Box {
                        IconButton(onClick = { menu = true }, modifier = Modifier.semantics { contentDescription = "Delete chat history" }) {
                            Text("⋮", style = MaterialTheme.typography.titleLarge)
                        }
                        DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                            DropdownMenuItem(text = { Text("New chat") }, onClick = { menu = false; thread = UUID.randomUUID().toString(); input = "" })
                            DropdownMenuItem(text = { Text("Generate briefing") }, onClick = {
                                menu = false
                                scope.launch { app.missions.generateBriefingIfDue("QUIET_DIGEST") }
                            })
                            HistoryPeriod.values().forEach { p -> DropdownMenuItem(text = { Text(p.label) }, onClick = { menu = false; confirm = p }) }
                        }
                    }
                    IconButton(onClick = { destination = "Settings" }, modifier = Modifier.semantics { contentDescription = "Mate settings" }) {
                        Text("⚙", color = MateCyan, style = MaterialTheme.typography.headlineSmall)
                    }
                }
            } else if (destination in setOf("Missions", "Mind")) {
                Text(
                    if (destination == "Missions") "Missions & Schedule" else "Mind, Guard & Tools",
                    style = MaterialTheme.typography.headlineSmall,
                    color = MateCyan
                )
            } else {
                Text(
                    if (destination == "Settings") "Settings" else "Features",
                    style = MaterialTheme.typography.headlineSmall,
                    color = MateCyan
                )
            }

            val execution by app.orchestrator.description.collectAsState()
            val speaking by app.speaker.speaking.collectAsState()
            if (busy || speaking || app.orchestrator.state.collectAsState().value in listOf(ExecutionState.RUNNING, ExecutionState.WAITING_FOR_RESPONSE)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(if (speaking) "Speaking…" else execution, Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
                    TextButton(onClick = { app.orchestrator.cancel(); app.speaker.stop(); BroVoiceService.active?.respond("Stopped.", false) }) { Text("Stop task") }
                }
            }

            when (destination) {
                "Missions" -> MissionsScreen(
                    onRunChain = { chain ->
                        destination = "Pulse"
                        scope.launch {
                            ReminderScheduler.runChain(app, activity, chain.id, early = true)?.let { app.speak(it.body) }
                        }
                    },
                    onRunRoutine = { name ->
                        destination = "Pulse"
                        model.submit(activity, thread, "run routine $name") {}
                    }
                )
                "Mind" -> MindHubScreen(
                    exchanges = rows,
                    stepsProvider = { model.steps(it) },
                    onOpenThread = { chosenThread -> thread = chosenThread; input = ""; destination = "Pulse" },
                    onOpenSettings = { destination = "Settings" },
                    onOpenFeatures = { destination = "Features" }
                )
                "Settings" -> AgentSettings({ destination = "Features" }, { destination = "Pulse" })
                "Features" -> FeaturesScreen { destination = "Settings" }
                else -> {
                    val messages = rows.filter { it.threadId == thread }
                    val list = rememberLazyListState()
                    LaunchedEffect(messages.size, thread) { if (messages.isNotEmpty()) list.scrollToItem(messages.lastIndex) }

                    DagProgressBanner(graphsList)

                    LazyColumn(
                        Modifier.weight(1f).fillMaxWidth(),
                        state = list,
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                        contentPadding = PaddingValues(vertical = 8.dp)
                    ) {
                        items(briefings.take(1), key = { "br_${it.id}" }) { brief ->
                            BriefingPulseCard(brief) { scope.launch { dao.dismissBriefing(brief.id) } }
                        }
                        items(pendingApprovals, key = { "ap_${it.id}" }) { req ->
                            InlineApprovalCard(
                                request = req,
                                onApproveOnce = { scope.launch { app.autonomy.resolveApproval(req.id, "ONCE") } },
                                onAlwaysAllow = { scope.launch { app.autonomy.resolveApproval(req.id, "RULE") } },
                                onReject = { scope.launch { app.autonomy.resolveApproval(req.id, "REJECT") } }
                            )
                        }
                        items(suggestions.take(1), key = { "ps_${it.id}" }) { sug ->
                            ProactiveSuggestionCard(sug) { scope.launch { app.missions.acceptSuggestion(sug) } }
                        }
                        if (messages.isEmpty()) item {
                            Column(verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 8.dp)) {
                                Text("Pulse", style = MaterialTheme.typography.headlineSmall)
                                Text(
                                    "Auton 2.0 hybrid intelligence — fast reflex tools, deliberative ReAct, resumable DAGs, and Quiet Guard.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                listOf(
                                    "What time is it?",
                                    "Check battery",
                                    "What is 25% of 480?",
                                    "Open WhatsApp and message Mama hello at 3:00 pm"
                                ).forEach { suggestion ->
                                    OutlinedButton(
                                        onClick = { model.submit(activity, thread, suggestion) {} },
                                        enabled = !busy,
                                        shape = RoundedCornerShape(12.dp)
                                    ) { Text(suggestion) }
                                }
                            }
                        }
                        items(messages, key = { it.requestId }) { row ->
                            AutonPulseCard(
                                requestId = row.requestId,
                                question = row.question,
                                answer = row.answer,
                                stepsFlow = model.steps(row.requestId)
                            )
                        }
                    }

                    error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) { VoiceInput(!busy && !activation) { model.submit(activity, thread, it) {} } }
                        TextButton(onClick = { setup = true }) { Text("Screen controls") }
                    }
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedTextField(
                            value = input,
                            onValueChange = { input = it.take(300) },
                            label = { Text("Ask Mate") },
                            modifier = Modifier.weight(1f).testTag("pulse_input"),
                            enabled = !busy,
                            maxLines = 3,
                            shape = RoundedCornerShape(14.dp)
                        )
                        Button(
                            onClick = { model.submit(activity, thread, input) { input = "" } },
                            enabled = !busy && input.isNotBlank(),
                            modifier = Modifier.testTag("pulse_send"),
                            shape = RoundedCornerShape(14.dp)
                        ) { Text(if (busy) "…" else "Send") }
                    }
                }
            }
        }
    }
}

@Composable
private fun AutonPulseCard(
    requestId: String,
    question: String,
    answer: String,
    stepsFlow: kotlinx.coroutines.flow.Flow<List<ExecutionStep>>
) {
    var expanded by rememberSaveable(requestId) { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
            Surface(
                color = MateCyan.copy(alpha = 0.16f),
                shape = RoundedCornerShape(16.dp),
                modifier = Modifier.widthIn(max = 310.dp)
            ) {
                Text(question, Modifier.padding(horizontal = 14.dp, vertical = 10.dp), style = MaterialTheme.typography.bodyMedium)
            }
        }
        Card(modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(16.dp)) {
            Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(answer, style = MaterialTheme.typography.bodyMedium)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Auton 2.0", Modifier.weight(1f), style = MaterialTheme.typography.labelSmall, color = MateCyan)
                    TextButton(onClick = { expanded = !expanded }, contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp)) {
                        Text(if (expanded) "Hide thought" else "Reasoning", style = MaterialTheme.typography.labelSmall)
                    }
                }
                if (expanded) {
                    val steps by stepsFlow.collectAsState(emptyList())
                    if (steps.isEmpty()) {
                        Text("Direct reply.", style = MaterialTheme.typography.labelSmall)
                    } else {
                        steps.forEach { step ->
                            Text("• ${step.action}: ${step.status}", style = MaterialTheme.typography.labelSmall)
                        }
                    }
                }
            }
        }
    }
}
