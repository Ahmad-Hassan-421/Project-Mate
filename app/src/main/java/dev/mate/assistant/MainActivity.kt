package dev.mate.assistant

import android.content.Intent
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import dev.mate.tools.AutonExecutionState
import kotlinx.coroutines.launch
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
                                Text("MATE  /  DOT v${BuildConfig.VERSION_NAME}", style = MaterialTheme.typography.labelLarge, color = MateCyan)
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

@OptIn(ExperimentalLayoutApi::class)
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
    var guardNeedsAttention by remember { mutableStateOf(SystemGuardHealth.evaluate(activity).needsAttention) }
    val lifecycleOwner = androidx.compose.ui.platform.LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = androidx.lifecycle.LifecycleEventObserver { _, event ->
            if (event == androidx.lifecycle.Lifecycle.Event.ON_RESUME) {
                guardNeedsAttention = SystemGuardHealth.evaluate(activity).needsAttention
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    LaunchedEffect(showPreferences) {
        if (showPreferences) {
            destination = "Settings"
            activity.showPreferences.value = false
        }
    }
    LaunchedEffect(pendingChain) {
        if (pendingChain == null) return@LaunchedEffect
        activity.pendingChainId.value = null
        destination = "Missions"
    }

    val scope = rememberCoroutineScope()
    var menu by remember { mutableStateOf(false) }
    var history by remember { mutableStateOf<HistorySection?>(null) }
    var setup by remember { mutableStateOf(false) }
    var cloudHub by remember { mutableStateOf(false) }

    BackHandler(destination != "Pulse") {
        destination = when (destination) {
            "Features" -> "Settings"
            "Settings" -> "Mind"
            else -> "Pulse"
        }
    }

    history?.let { initial ->
        HistoryPanel(app, rows, chainsList, initial,
            onClose = { history = null },
            onNewChat = { history = null; thread = UUID.randomUUID().toString(); input = ""; destination = "Pulse" },
            onOpenChat = { chosen -> history = null; thread = chosen; input = ""; destination = "Pulse" },
            onOpenMissions = { history = null; destination = "Missions" }
        )
    }
    if (cloudHub) {
        CloudWorkspaceSheet(app) { cloudHub = false }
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
                        chainsList.count { it.status in setOf("Scheduled", "Pending unlock", "Pending controls",
                            "Waiting for foreground access", "Waiting for network", "Awaiting approval") }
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
                        label = { Text(if (guardNeedsAttention) "Mind · !" else "Mind") }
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
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        MatePresenceOrb(
                            executionState = execTelemetry,
                            listening = listening,
                            pendingApprovals = pendingApprovals.size,
                            modifier = Modifier.weight(1f)
                        )
                        Surface(
                            color = if (privacyOn) MateCoral.copy(alpha = 0.2f) else MateSurfaceHigh,
                            shape = RoundedCornerShape(50),
                            border = BorderStroke(1.dp, (if (privacyOn) MateCoral else MateCyan).copy(alpha = 0.28f)),
                            modifier = Modifier.testTag("network_status_badge")
                        ) {
                            Text(
                                if (privacyOn) "Privacy ON" else netStatus,
                                Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                                style = MaterialTheme.typography.labelSmall,
                                color = if (privacyOn) MateCoral else MateCyan,
                                maxLines = 1,
                                softWrap = false,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        Box {
                            IconButton(
                                onClick = { menu = true },
                                modifier = Modifier.size(36.dp).semantics { contentDescription = "Pulse actions" }
                            ) {
                                Text("⋮", style = MaterialTheme.typography.titleLarge)
                            }
                            DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                                DropdownMenuItem(text = { Text("Cloud & Failover Hub") }, onClick = { menu = false; cloudHub = true })
                                DropdownMenuItem(text = { Text("History") }, onClick = { menu = false; history = HistorySection.CHATS })
                                DropdownMenuItem(text = { Text("Generate briefing") }, onClick = {
                                    menu = false
                                    scope.launch { app.missions.generateBriefingIfDue("QUIET_DIGEST") }
                                })
                            }
                        }
                        IconButton(
                            onClick = { destination = "Settings" },
                            modifier = Modifier.size(36.dp).semantics { contentDescription = "Mate settings" }
                        ) {
                            Text("⚙", color = MateCyan, style = MaterialTheme.typography.titleLarge)
                        }
                    }
                    Surface(
                        color = MateSlate,
                        shape = RoundedCornerShape(14.dp),
                        border = BorderStroke(1.dp, MateSurfaceHigh),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        VoiceToggle(compact = true)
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
            if (busy || speaking || app.orchestrator.state.collectAsState().value in listOf(ExecutionState.RUNNING, ExecutionState.REQUESTING_GEMINI, ExecutionState.WAITING_FOR_RESPONSE)) {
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
                    onOpenHistory = { history = it },
                    onOpenSettings = { destination = "Settings" },
                    onOpenFeatures = { destination = "Features" }
                )
                "Settings" -> AgentSettings({ destination = "Features" }, { destination = "Pulse" })
                "Features" -> FeaturesScreen { destination = "Settings" }
                else -> {
                    val messages = rows.filter { it.threadId == thread }
                    val pendingGemini by app.orchestrator.pendingGeminiOffer.collectAsState()
                    val commandHabits by app.tasksStore.tasks().observeCommandHabits().collectAsState(emptyList())
                    val autocompleteItems = remember(input, commandHabits) {
                        if (app.preferences.privacyMode) emptyList()
                        else CommandAutocompleteEngine.suggest(input, commandHabits, limit = 5)
                    }
                    val list = rememberLazyListState()
                    LaunchedEffect(messages.size, thread, pendingGemini) { if (messages.isNotEmpty()) list.scrollToItem(messages.lastIndex) }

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
                        pendingGemini?.takeIf { it.thread == thread && !app.preferences.privacyMode }?.let { offer ->
                            item(key = "gem_offer_${offer.expires}") {
                                GeminiProposalCard(
                                    offer = offer,
                                    busy = busy,
                                    onRun = { model.submit(activity, thread, "Run suggested command") {} },
                                    onDismiss = { app.orchestrator.dismissGeminiOffer() }
                                )
                            }
                        }
                        items(pendingApprovals, key = { "ap_${it.id}" }) { req ->
                            InlineApprovalCard(
                                request = req,
                                onApproveOnce = { scope.launch { app.autonomy.resolveApproval(req.id, "ONCE") } },
                                onAlwaysAllow = { scope.launch { app.autonomy.resolveApproval(req.id, "RULE") } },
                                onReject = { scope.launch { app.autonomy.resolveApproval(req.id, "REJECT") } },
                                privacy = app.preferences.privacyMode
                            )
                        }
                        items(suggestions.take(1), key = { "ps_${it.id}" }) { sug ->
                            ProactiveSuggestionCard(sug) { scope.launch { app.missions.acceptSuggestion(sug) } }
                        }
                        if (messages.isEmpty()) item {
                            Column(
                                verticalArrangement = Arrangement.spacedBy(12.dp),
                                modifier = Modifier.fillMaxWidth().padding(top = 6.dp)
                            ) {
                                Surface(
                                    color = MateSlate.copy(alpha = 0.85f),
                                    shape = RoundedCornerShape(20.dp),
                                    border = BorderStroke(1.dp, MateCyan.copy(alpha = 0.16f)),
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Column(
                                        modifier = Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 18.dp),
                                        horizontalAlignment = Alignment.CenterHorizontally,
                                        verticalArrangement = Arrangement.spacedBy(6.dp)
                                    ) {
                                        PulseHeroOrb(
                                            executionState = execTelemetry,
                                            listening = listening,
                                            pendingApprovals = pendingApprovals.size
                                        )
                                        Text(
                                            "What can I handle?",
                                            style = MaterialTheme.typography.titleLarge,
                                            fontWeight = FontWeight.SemiBold,
                                            textAlign = TextAlign.Center
                                        )
                                        Text(
                                            "Private offline intelligence for device tools, workflows, and Quiet Guard.",
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            textAlign = TextAlign.Center
                                        )
                                    }
                                }
                                Text(
                                    "Quick actions",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                FlowRow(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    verticalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    listOf(
                                        "What time is it?" to "What time is it?",
                                        "Check battery" to "Check battery",
                                        "25% of 480" to "What is 25% of 480?",
                                        "Flashlight on" to "Turn on flashlight",
                                        "Show notifications" to "Read notifications",
                                        "Remind in 10m" to "Remind me to check project status in 10 minutes"
                                    ).forEach { (label, prompt) ->
                                        Surface(
                                            onClick = { model.submit(activity, thread, prompt) {} },
                                            enabled = !busy,
                                            shape = RoundedCornerShape(50),
                                            color = MateSurfaceHigh,
                                            border = BorderStroke(1.dp, MateCyan.copy(alpha = 0.22f))
                                        ) {
                                            Text(
                                                label,
                                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                                                style = MaterialTheme.typography.labelLarge,
                                                color = MaterialTheme.colorScheme.onSurface,
                                                maxLines = 1
                                            )
                                        }
                                    }
                                }
                            }
                        }
                        items(messages, key = { it.requestId }) { row ->
                            val privateHistory = remember(prefRevision) { app.preferences.privacyMode }
                            AutonPulseCard(
                                requestId = row.requestId,
                                question = if (privateHistory) row.task else row.question,
                                answer = if (privateHistory) row.status else row.answer,
                                stepsFlow = if (privateHistory) kotlinx.coroutines.flow.flowOf(emptyList()) else model.steps(row.requestId)
                            )
                        }
                    }

                    error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
                    if (autocompleteItems.isNotEmpty() && !busy) {
                        PulseAutocompleteBar(
                            items = autocompleteItems,
                            onSelect = { item ->
                                input = item.fullPrompt.take(1200)
                                scope.launch { CommandAutocompleteEngine.recordHabit(app, item.title, isAutofill = true) }
                            }
                        )
                    }
                    Surface(
                        color = MateSlate,
                        shape = RoundedCornerShape(20.dp),
                        border = BorderStroke(1.dp, MateSurfaceHigh),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(
                            modifier = Modifier.fillMaxWidth().padding(start = 10.dp, end = 10.dp, top = 4.dp, bottom = 8.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            OutlinedTextField(
                                value = input,
                                onValueChange = { input = it.take(1200) },
                                placeholder = { Text("Ask Mate anything, or chain commands with “and”…") },
                                modifier = Modifier.fillMaxWidth().testTag("pulse_input"),
                                enabled = !busy,
                                maxLines = 3,
                                colors = OutlinedTextFieldDefaults.colors(
                                    focusedBorderColor = Color.Transparent,
                                    unfocusedBorderColor = Color.Transparent,
                                    disabledBorderColor = Color.Transparent,
                                    focusedContainerColor = Color.Transparent,
                                    unfocusedContainerColor = Color.Transparent,
                                    disabledContainerColor = Color.Transparent
                                )
                            )
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                VoiceInput(!busy && !activation, compact = true, thread = thread) { model.submit(activity, thread, it, fromVoice = true) {} }
                                FilledTonalButton(
                                    onClick = { setup = true },
                                    shape = RoundedCornerShape(50),
                                    colors = ButtonDefaults.filledTonalButtonColors(
                                        containerColor = MateSurfaceHigh,
                                        contentColor = MaterialTheme.colorScheme.onSurfaceVariant
                                    ),
                                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                                    modifier = Modifier.heightIn(min = 34.dp)
                                ) { Text("Controls", maxLines = 1) }
                                Spacer(Modifier.weight(1f))
                                Button(
                                    onClick = { model.submit(activity, thread, input) { input = "" } },
                                    enabled = !busy && input.isNotBlank(),
                                    modifier = Modifier.testTag("pulse_send").heightIn(min = 36.dp),
                                    shape = RoundedCornerShape(50),
                                    contentPadding = PaddingValues(horizontal = 18.dp, vertical = 8.dp)
                                ) { Text(if (busy) "…" else "Send") }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun PulseAutocompleteBar(
    items: List<dev.mate.commands.CommandAutocompleteItem>,
    onSelect: (dev.mate.commands.CommandAutocompleteItem) -> Unit
) {
    Surface(
        color = MateSlate,
        shape = RoundedCornerShape(16.dp),
        border = BorderStroke(1.dp, MateCyan.copy(alpha = 0.24f)),
        modifier = Modifier.fillMaxWidth().testTag("pulse_autocomplete")
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            items.forEachIndexed { idx, item ->
                Surface(
                    onClick = { onSelect(item) },
                    color = Color.Transparent,
                    modifier = Modifier.fillMaxWidth().testTag("autocomplete_item_$idx")
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 7.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(1.dp)) {
                            Text(
                                item.title,
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurface,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                item.subtitle,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        Text(
                            item.category,
                            style = MaterialTheme.typography.labelSmall,
                            color = if (item.category == "Learned") MateMint else MateCyan
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun GeminiProposalCard(
    offer: ActionOrchestrator.GeminiOffer,
    busy: Boolean,
    onRun: () -> Unit,
    onDismiss: () -> Unit
) {
    Surface(
        color = MateSlate,
        shape = RoundedCornerShape(18.dp),
        border = BorderStroke(1.dp, MateCyan.copy(alpha = 0.32f)),
        modifier = Modifier.fillMaxWidth().testTag("gemini_proposal_card")
    ) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    "GEMINI SUGGESTION · ${offer.review.model.name.replace('_', ' ')}",
                    style = MaterialTheme.typography.labelSmall,
                    color = MateCyan,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.weight(1f)
                )
            }
            Text(
                offer.review.description,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurface
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                Button(
                    onClick = onRun,
                    enabled = !busy,
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.weight(1f).testTag("gemini_run_btn")
                ) { Text("Run Plan", maxLines = 1) }
                OutlinedButton(
                    onClick = onDismiss,
                    enabled = !busy,
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.testTag("gemini_dismiss_btn")
                ) { Text("Dismiss", maxLines = 1) }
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
