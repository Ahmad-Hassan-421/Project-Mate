package dev.mate.assistant

import android.content.Intent
import android.os.Bundle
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
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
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
            // Executive Two-Dark-Shade Palette (Obsidian Canvas + Deep Slate Surface)
            val executiveDark = darkColorScheme(
                primary = MateCyan,
                onPrimary = MateObsidian,
                secondary = MateMint,
                tertiary = MateAmber,
                background = MateObsidian,
                surface = MateObsidian,
                surfaceVariant = MateSlate,
                surfaceContainer = MateSlate,
                surfaceContainerHigh = MateSlate,
                surfaceContainerHighest = MateSurfaceHigh,
                outline = MateSurfaceHigh,
                outlineVariant = MateSurfaceHigh,
                onBackground = Color(0xFFF1F5F9),
                onSurface = Color(0xFFF1F5F9),
                onSurfaceVariant = Color(0xFF94A3B8)
            )
            MaterialTheme(colorScheme = executiveDark) {
                Surface(color = MateObsidian, modifier = Modifier.fillMaxSize()) {
                    var welcomed by rememberSaveable { mutableStateOf(preferences.getBoolean("seen", false)) }
                    var splash by rememberSaveable { mutableStateOf(cold) }
                    Crossfade(splash, animationSpec = tween(220), label = "Mate launch") { showing ->
                        if (showing) {
                            MateAnimatedSplashScreen { splash = false }
                        } else if (welcomed) {
                            MateWorkspaceShell()
                        } else {
                            Column(
                                Modifier.fillMaxSize().padding(28.dp),
                                verticalArrangement = Arrangement.Center
                            ) {
                                Text("MATE AGENT", style = MaterialTheme.typography.labelLarge, color = MateCyan)
                                Spacer(Modifier.height(8.dp))
                                Text("Personal Proactive Workspace", style = MaterialTheme.typography.headlineLarge, fontWeight = FontWeight.SemiBold)
                                Spacer(Modifier.height(12.dp))
                                Text(
                                    "Unified Feed, Non-Blocking Tasks, Make Studio, and Zero-Trust Controls — synced with your Cloud API and built for mobile.",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                Spacer(Modifier.height(24.dp))
                                Button(
                                    shape = RoundedCornerShape(12.dp),
                                    onClick = {
                                        preferences.edit().putBoolean("seen", true).apply()
                                        welcomed = true
                                    }
                                ) { Text("Open Workspace") }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun MateWorkspaceShell(model: MateModel = viewModel()) {
    val rows by model.exchanges.collectAsState()
    val busy by model.busy.collectAsState()
    val error by model.error.collectAsState()

    var destination by rememberSaveable { mutableStateOf("Feed") } // Feed | Tasks | Make | Control | Settings
    var thread by rememberSaveable { mutableStateOf(UUID.randomUUID().toString()) }
    var input by rememberSaveable { mutableStateOf("") }

    val activity = LocalContext.current as MainActivity
    val app = activity.application as MateApp
    val dao = app.tasksStore.tasks()
    val showPreferences by activity.showPreferences.collectAsState()
    val pendingChain by activity.pendingChainId.collectAsState()
    val prefRevision by app.preferences.revision.collectAsState()

    val cloudState by app.cloudSync.state.collectAsState()
    val cloudApprovals by app.cloudSync.approvals.collectAsState()
    val approvals by dao.observeApprovals().collectAsState(emptyList())
    val pendingApprovals = remember(approvals) { approvals.filter { it.status == "PENDING" } }
    val briefings by dao.observeBriefings().collectAsState(emptyList())
    val chainsList by dao.observeScheduledChains().collectAsState(emptyList())
    val scope = rememberCoroutineScope()

    var history by remember { mutableStateOf<HistorySection?>(null) }
    var sendToCloud by rememberSaveable { mutableStateOf(false) }

    LaunchedEffect(showPreferences) {
        if (showPreferences) {
            destination = "Settings"
            activity.showPreferences.value = false
        }
    }
    LaunchedEffect(pendingChain) {
        pendingChain?.let { id ->
            activity.pendingChainId.value = null
            destination = "Feed"
            ReminderScheduler.runChain(app, activity, id, early = true)?.let { app.speak(it.body) }
        }
    }
    LaunchedEffect(Unit) {
        if (app.cloudSync.isConfiguredAndPermitted()) {
            app.cloudSync.refresh()
        }
    }

    BackHandler(destination != "Feed") {
        destination = if (destination == "Settings") "Control" else "Feed"
    }

    history?.let { initial ->
        HistoryPanel(
            app, rows, chainsList, initial,
            onClose = { history = null },
            onNewChat = { history = null; thread = UUID.randomUUID().toString(); input = ""; destination = "Feed" },
            onOpenChat = { chosen -> history = null; thread = chosen; input = ""; destination = "Feed" },
            onOpenMissions = { history = null; destination = "Tasks" }
        )
    }

    Scaffold(
        containerColor = MateObsidian,
        bottomBar = {
            if (destination in setOf("Feed", "Tasks", "Make", "Control")) {
                NavigationBar(containerColor = MateSlate, tonalElevation = 0.dp) {
                    NavigationBarItem(
                        selected = destination == "Feed",
                        onClick = { destination = "Feed" },
                        modifier = Modifier.testTag("nav_feed"),
                        icon = { Text("◉") },
                        label = { Text(if (pendingApprovals.isNotEmpty() || cloudApprovals.isNotEmpty()) "Feed (${pendingApprovals.size + cloudApprovals.size})" else "Feed") }
                    )
                    NavigationBarItem(
                        selected = destination == "Tasks",
                        onClick = { destination = "Tasks" },
                        modifier = Modifier.testTag("nav_tasks"),
                        icon = { Text("☑") },
                        label = { Text("Tasks") }
                    )
                    NavigationBarItem(
                        selected = destination == "Make",
                        onClick = { destination = "Make" },
                        modifier = Modifier.testTag("nav_make"),
                        icon = { Text("▤") },
                        label = { Text("Make") }
                    )
                    NavigationBarItem(
                        selected = destination == "Control",
                        onClick = { destination = "Control" },
                        modifier = Modifier.testTag("nav_control"),
                        icon = { Text("⚙") },
                        label = { Text("Control") }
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
                .padding(horizontal = 16.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            if (destination != "Settings") {
                val netStatus = remember(prefRevision, cloudState.connected) {
                    when {
                        app.preferences.privacyMode -> "Privacy ON"
                        cloudState.connected -> "Cloud · ${cloudState.activeProvider}"
                        else -> app.network.statusBadge()
                    }
                }
                val privacyOn = remember(prefRevision) { app.preferences.privacyMode }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        when (destination) {
                            "Tasks" -> "Tasks"
                            "Make" -> "Make Studio"
                            "Control" -> "Control & Vault"
                            else -> "Mate Agent"
                        },
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.weight(1f)
                    )
                    Surface(
                        color = MateSlate,
                        shape = RoundedCornerShape(50),
                        border = BorderStroke(1.dp, if (privacyOn) MateCoral else if (cloudState.connected) MateMint else MateSurfaceHigh),
                        modifier = Modifier.testTag("network_status_badge")
                    ) {
                        Text(
                            netStatus,
                            Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                            style = MaterialTheme.typography.labelSmall,
                            color = if (privacyOn) MateCoral else if (cloudState.connected) MateMint else MateCyan,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    IconButton(
                        onClick = { thread = UUID.randomUUID().toString(); input = ""; destination = "Feed" },
                        modifier = Modifier.size(34.dp).semantics { contentDescription = "New thread" }
                    ) { Text("+", style = MaterialTheme.typography.titleLarge, color = MateCyan) }
                    IconButton(
                        onClick = { destination = "Settings" },
                        modifier = Modifier.size(34.dp).testTag("open_settings_btn").semantics { contentDescription = "Mate settings" }
                    ) { Text("⋮", style = MaterialTheme.typography.titleLarge, color = MateCyan) }
                }
            }

            when (destination) {
                "Tasks" -> TasksHubScreen(
                    onRunLocalChain = { chain ->
                        destination = "Feed"
                        scope.launch {
                            ReminderScheduler.runChain(app, activity, chain.id, early = true)?.let { app.speak(it.body) }
                        }
                    }
                )
                "Make" -> MakeHubScreen()
                "Control" -> ControlHubScreen(onOpenSettings = { destination = "Settings" })
                "Settings" -> AgentSettings(onClose = { destination = "Feed" })
                else -> {
                    val messages = rows.filter { it.threadId == thread }
                    val commandHabits by app.tasksStore.tasks().observeCommandHabits().collectAsState(emptyList())
                    val trainedMatches = remember(input, commandHabits) {
                        if (app.preferences.privacyMode || input.length < 2) emptyList()
                        else CommandAutocompleteEngine.suggest(input, commandHabits, limit = 4)
                    }
                    val list = rememberLazyListState()
                    LaunchedEffect(messages.size, thread) { if (messages.isNotEmpty()) list.scrollToItem(messages.lastIndex) }

                    LazyColumn(
                        Modifier.weight(1f).fillMaxWidth(),
                        state = list,
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                        contentPadding = PaddingValues(vertical = 6.dp)
                    ) {
                        items(briefings.take(1), key = { "br_${it.id}" }) { brief ->
                            BriefingPulseCard(brief) { scope.launch { dao.dismissBriefing(brief.id) } }
                        }
                        items(cloudApprovals, key = { "cap_${it.id}" }) { cap ->
                            DotSurfaceCard {
                                Text("Cloud Approval · ${cap.actionType} -> ${cap.destination}", style = MaterialTheme.typography.labelLarge, color = MateAmber)
                                Text(cap.payloadPreview, style = MaterialTheme.typography.bodySmall)
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    Button(onClick = { scope.launch { app.cloudSync.decideApproval(cap.id, true) } }) { Text("Approve") }
                                    OutlinedButton(onClick = { scope.launch { app.cloudSync.decideApproval(cap.id, false) } }) { Text("Reject") }
                                }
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
                        if (messages.isEmpty()) {
                            item {
                                Surface(
                                    color = MateSlate,
                                    shape = RoundedCornerShape(16.dp),
                                    border = BorderStroke(1.dp, MateSurfaceHigh),
                                    modifier = Modifier.fillMaxWidth().padding(top = 12.dp).testTag("home_ready_card")
                                ) {
                                    Column(
                                        Modifier.fillMaxWidth().padding(22.dp),
                                        verticalArrangement = Arrangement.spacedBy(6.dp)
                                    ) {
                                        Text("Workspace ready", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                                        Text(
                                            "Send a message, task, or voice request below.",
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                }
                            }
                        }
                        items(messages, key = { it.requestId }) { row ->
                            val privateHistory = remember(prefRevision) { app.preferences.privacyMode }
                            CleanFeedCard(
                                requestId = row.requestId,
                                question = if (privateHistory) row.task else row.question,
                                answer = if (privateHistory) row.status else row.answer
                            )
                        }
                    }

                    error?.let { Text(it, color = MateCoral, style = MaterialTheme.typography.bodySmall) }

                    if (trainedMatches.isNotEmpty() && !busy) {
                        Surface(
                            color = MateSlate,
                            shape = RoundedCornerShape(12.dp),
                            border = BorderStroke(1.dp, MateSurfaceHigh),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(Modifier.padding(vertical = 4.dp)) {
                                trainedMatches.forEach { item ->
                                    Surface(
                                        onClick = {
                                            input = item.fullPrompt.take(1200)
                                            scope.launch { CommandAutocompleteEngine.recordHabit(app, item.title, isAutofill = true) }
                                        },
                                        color = Color.Transparent,
                                        modifier = Modifier.fillMaxWidth()
                                    ) {
                                        Text(
                                            item.title,
                                            Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MateCyan
                                        )
                                    }
                                }
                            }
                        }
                    }

                    Surface(
                        color = MateSlate,
                        shape = RoundedCornerShape(16.dp),
                        border = BorderStroke(1.dp, MateSurfaceHigh),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(
                            Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 8.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            OutlinedTextField(
                                value = input,
                                onValueChange = { input = it.take(1200) },
                                placeholder = { Text("Ask Mate anything...") },
                                modifier = Modifier.fillMaxWidth().testTag("pulse_input"),
                                enabled = !busy,
                                maxLines = 4,
                                colors = OutlinedTextFieldDefaults.colors(
                                    focusedBorderColor = Color.Transparent,
                                    unfocusedBorderColor = Color.Transparent,
                                    disabledBorderColor = Color.Transparent,
                                    focusedContainerColor = MateObsidian,
                                    unfocusedContainerColor = MateObsidian
                                )
                            )
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                VoiceInput(!busy, compact = true, thread = thread) {
                                    model.submit(activity, thread, it, fromVoice = true) {}
                                }
                                if (cloudState.connected) {
                                    FilterChip(
                                        selected = sendToCloud,
                                        onClick = { sendToCloud = !sendToCloud },
                                        label = { Text("Cloud", maxLines = 1) }
                                    )
                                }
                                TextButton(onClick = { history = HistorySection.CHATS }) {
                                    Text("History", style = MaterialTheme.typography.labelMedium)
                                }
                                Spacer(Modifier.weight(1f))
                                Button(
                                    onClick = {
                                        val txt = input.trim()
                                        if (sendToCloud && cloudState.connected) {
                                            input = ""
                                            scope.launch {
                                                val cloudAns = app.cloudSync.sendCloudMessage(txt)
                                                if (cloudAns != null) {
                                                    app.store.exchanges().record(
                                                        Exchange(
                                                            requestId = UUID.randomUUID().toString(),
                                                            threadId = thread,
                                                            createdAt = System.currentTimeMillis(),
                                                            question = txt,
                                                            answer = cloudAns,
                                                            task = txt,
                                                            completed = true,
                                                            status = "Cloud"
                                                        )
                                                    )
                                                }
                                            }
                                        } else {
                                            model.submit(activity, thread, txt) { input = "" }
                                        }
                                    },
                                    enabled = !busy && input.isNotBlank(),
                                    shape = RoundedCornerShape(10.dp),
                                    modifier = Modifier.testTag("pulse_send")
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
private fun CleanFeedCard(
    requestId: String,
    question: String,
    answer: String
) {
    Column(Modifier.fillMaxWidth().testTag("feed_$requestId"), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
            Surface(
                color = MateSlate,
                shape = RoundedCornerShape(14.dp),
                border = BorderStroke(1.dp, MateCyan.copy(alpha = 0.3f)),
                modifier = Modifier.widthIn(max = 310.dp)
            ) {
                Text(question, Modifier.padding(horizontal = 14.dp, vertical = 10.dp), style = MaterialTheme.typography.bodyMedium)
            }
        }
        Surface(
            color = MateSlate,
            shape = RoundedCornerShape(14.dp),
            border = BorderStroke(1.dp, MateSurfaceHigh),
            modifier = Modifier.fillMaxWidth()
        ) {
            Text(answer, Modifier.padding(14.dp), style = MaterialTheme.typography.bodyMedium)
        }
    }
}
