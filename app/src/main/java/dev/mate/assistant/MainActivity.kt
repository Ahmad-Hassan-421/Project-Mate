package dev.mate.assistant

import android.os.Bundle
import android.content.Intent
import android.provider.Settings
import androidx.compose.ui.Alignment
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import dev.mate.commands.HistoryPeriod
import java.time.*
import java.time.format.DateTimeFormatter
import kotlinx.coroutines.launch
import androidx.activity.ComponentActivity
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.tween
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.activity.compose.setContent
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import java.text.DateFormat
import java.util.Date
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
            val colors = if (isSystemInDarkTheme()) darkColorScheme(primary = Color(0xff71dbed),
                background = MateObsidian, surface = Color(0xff101a2b), surfaceVariant = Color(0xff19273c),
                surfaceContainerHighest = Color(0xff1c2b43)) else lightColorScheme(primary = Color(0xff005e73),
                background = Color(0xfff6f9fc), surface = Color(0xfff6f9fc), surfaceVariant = Color(0xffe5edf5))
            MaterialTheme(colorScheme = colors) {
                Surface(modifier = Modifier.fillMaxSize()) {
                    var welcomed by rememberSaveable { mutableStateOf(preferences.getBoolean("seen", false)) }
                    var splash by rememberSaveable { mutableStateOf(cold) }
                    Crossfade(splash, animationSpec = tween(280), label = "Mate launch") { showing ->
                    if (showing) MateAnimatedSplashScreen { splash = false }
                    else if (welcomed) MateScreen() else Column(Modifier.padding(28.dp), verticalArrangement = Arrangement.Center) {
                        Text("MATE  /  AUTON 2.0", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                        Text("Meet Mate", style = MaterialTheme.typography.displayMedium)
                        Spacer(Modifier.height(16.dp))
                        Text("Private on-device reasoning, capability-first tools, and call/message protection powered by Auton 2.0.")
                        Spacer(Modifier.height(24.dp))
                        Button(onClick = { preferences.edit().putBoolean("seen", true).apply(); welcomed = true }) { Text("Start chatting") }
                    }
                    }
                }
            }
        }
    }
}

@Composable
private fun MateScreen(model: MateModel = viewModel()) {
    val rows by model.exchanges.collectAsState()
    val busy by model.busy.collectAsState()
    val activation by BroVoiceService.enabled.collectAsState()
    val error by model.error.collectAsState()
    var page by rememberSaveable { mutableStateOf("Chat") }
    var thread by rememberSaveable { mutableStateOf(UUID.randomUUID().toString()) }
    var input by rememberSaveable { mutableStateOf("") }
    var search by rememberSaveable { mutableStateOf("") }
    val activity = LocalContext.current as MainActivity
    val app = activity.application as MateApp
    val showPreferences by activity.showPreferences.collectAsState()
    val pendingChain by activity.pendingChainId.collectAsState()
    val bannedList by app.tasksStore.tasks().observeBannedPeople().collectAsState(emptyList())
    val lessonsList by app.tasksStore.tasks().observeLessons().collectAsState(emptyList())
    val chainsList by app.tasksStore.tasks().observeScheduledChains().collectAsState(emptyList())
    val autonState by app.auton.stateLabel.collectAsState()
    val execTelemetry by app.auton.executionState.collectAsState()
    LaunchedEffect(showPreferences) { if (showPreferences) { page = "Settings"; activity.showPreferences.value = false } }
    LaunchedEffect(pendingChain) {
        val cid = pendingChain ?: return@LaunchedEffect
        activity.pendingChainId.value = null
        ReminderScheduler.runChain(app, activity, cid)?.let { app.speak(it.body) }
    }
    val scope = rememberCoroutineScope()
    var menu by remember { mutableStateOf(false) }
    var confirm by remember { mutableStateOf<HistoryPeriod?>(null) }
    var setup by remember { mutableStateOf(false) }
    BackHandler(page != "Chat") {
        page = when (page) {
            "Features" -> "Settings"
            "Activity", "Explorer", "Memory", "Chats", "Settings" -> if (page == "Settings") "Chat" else "More"
            else -> "Chat"
        }
    }
    confirm?.let { period ->
        val zone = ZoneId.systemDefault()
        val (start, end) = remember(period) { period.bounds(LocalDate.now(zone), zone) }
        val range = if (period == HistoryPeriod.ALL) "all dates" else
            Instant.ofEpochMilli(start).atZone(zone).toLocalDate().toString() + " through " +
                Instant.ofEpochMilli(end - 1).atZone(zone).toLocalDate()
        AlertDialog(onDismissRequest = { confirm = null }, title = { Text("Delete chat history?") },
            text = { Text("Remove exchanges and their activity records for $range? This cannot be undone.") },
            confirmButton = { TextButton(onClick = { model.delete(start, end); confirm = null }) { Text("Delete") } },
            dismissButton = { TextButton(onClick = { confirm = null }) { Text("Cancel") } })
    }
    if (setup) AlertDialog(onDismissRequest = { setup = false }, title = { Text("Screen controls") },
        text = { Text("Enable Mate screen controls in Android Accessibility settings so Mate can open apps, send scheduled WhatsApp messages, and answer banned WhatsApp calls in the background.") },
        confirmButton = { TextButton(onClick = { setup = false; activity.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) }) { Text("Open settings") } },
        dismissButton = { TextButton(onClick = { setup = false }) { Text("Close") } })

    Scaffold(
        bottomBar = {
            if (page in listOf("Chat", "Schedule", "Banned", "More")) {
                NavigationBar {
                    NavigationBarItem(
                        selected = page == "Chat",
                        onClick = { page = "Chat" },
                        icon = { Text("✦") },
                        label = { Text("Chat") }
                    )
                    val activeSchedules = chainsList.count { it.status == "Scheduled" || it.status == "Pending unlock" }
                    NavigationBarItem(
                        selected = page == "Schedule",
                        onClick = { page = "Schedule" },
                        icon = { Text("⏱") },
                        label = { Text(if (activeSchedules > 0) "Schedule ($activeSchedules)" else "Schedule") }
                    )
                    NavigationBarItem(
                        selected = page == "Banned",
                        onClick = { page = "Banned" },
                        icon = { Text("⊘") },
                        label = { Text(if (bannedList.isNotEmpty()) "Banned (${bannedList.size})" else "Banned") }
                    )
                    NavigationBarItem(
                        selected = page == "More",
                        onClick = { page = "More" },
                        icon = { Text("☰") },
                        label = { Text("More") }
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
            if (page == "Chat") Row(verticalAlignment = Alignment.CenterVertically) {
                Surface(
                    color = MaterialTheme.colorScheme.primary.copy(alpha = 0.14f),
                    shape = RoundedCornerShape(50)
                ) {
                    Text(
                        "Auton 2.0 · ${if (execTelemetry !is dev.mate.tools.AutonExecutionState.Idle) execTelemetry.shortLabel() else autonState}",
                        Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.primary
                    )
                }
                Box(Modifier.weight(1f), contentAlignment = Alignment.Center) { VoiceToggle() }
                Box {
                    IconButton(onClick = { menu = true }, modifier = Modifier.semantics { contentDescription = "Delete chat history" }) {
                        Text("⋮", style = MaterialTheme.typography.titleLarge)
                    }
                    DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                        DropdownMenuItem(text = { Text("New chat") }, onClick = { menu = false; thread = UUID.randomUUID().toString(); input = "" })
                        HistoryPeriod.values().forEach { p -> DropdownMenuItem(text = { Text(p.label) }, onClick = { menu = false; confirm = p }) }
                    }
                }
                IconButton(onClick = { page = "Settings" }, modifier = Modifier.semantics { contentDescription = "Mate settings" }) {
                    Text("⚙", color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.headlineSmall)
                }
            } else {
                Text(
                    when (page) {
                        "Schedule" -> "Schedule"
                        "Banned" -> "Banned People"
                        "More" -> "Workspace"
                        "Memory" -> "Auton 2.0 Memory"
                        "Chats" -> "Saved Chats"
                        "Activity" -> "Activity Log"
                        "Explorer" -> "Screen Explorer"
                        "Settings" -> "Settings"
                        "Features" -> "Features"
                        else -> "Talk to Mate"
                    },
                    style = MaterialTheme.typography.headlineMedium,
                    color = MaterialTheme.colorScheme.primary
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

            when (page) {
                "Schedule" -> ScheduleScreen { chain ->
                    page = "Chat"
                    scope.launch {
                        ReminderScheduler.runChain(app, activity, chain.id, early = true)?.let { app.speak(it.body) }
                    }
                }
                "Banned" -> BannedPeopleScreen()
                "Memory" -> AutonMemoryAndNotesScreen(
                    onRunRoutine = { name -> page = "Chat"; model.submit(activity, thread, "run routine $name") {} },
                    onClose = { page = "More" }
                )
                "More" -> LazyColumn(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(10.dp), contentPadding = PaddingValues(vertical = 8.dp)) {
                    item {
                        MoreTile("Auton 2.0 Memory, Notes & Routines", "${lessonsList.size} learned rules · Notes & reusable routines") { page = "Memory" }
                    }
                    item {
                        MoreTile("Saved Chats", "Search or switch between past conversations") { page = "Chats" }
                    }
                    item {
                        MoreTile("Activity Log", "Inspect execution steps and task outcomes") { page = "Activity" }
                    }
                    item {
                        MoreTile("Screen Explorer", "Inspect accessible controls on your active app") { page = "Explorer" }
                    }
                    item {
                        MoreTile("Settings & Command Guide", "Voice, TTS, Privacy Mode, and supported commands") { page = "Settings" }
                    }
                }
                "Chats" -> Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    TextButton(onClick = { page = "More" }) { Text("‹  Back") }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedTextField(search, { search = it }, label = { Text("Search chats") }, modifier = Modifier.weight(1f), singleLine = true)
                        Button(onClick = { thread = UUID.randomUUID().toString(); input = ""; page = "Chat" }) { Text("New") }
                    }
                    val threads = rows.groupBy { it.threadId }.values.filter { group ->
                        group.any { it.question.contains(search, true) || it.answer.contains(search, true) }
                    }.sortedByDescending { it.last().createdAt }
                    LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        items(threads, key = { it.first().threadId }) { group ->
                            Card(Modifier.fillMaxWidth()) {
                                TextButton(onClick = { thread = group.first().threadId; input = ""; page = "Chat" }, modifier = Modifier.fillMaxWidth()) {
                                    Text(group.first().question, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.fillMaxWidth())
                                }
                            }
                        }
                    }
                }
                "Explorer" -> ScreenExplorerPanel({ page = "Settings" }, { page = "More" })
                "Settings" -> AgentSettings({ page = "Features" }, { page = "Chat" })
                "Features" -> FeaturesScreen { page = "Settings" }
                "Chat" -> {
                    val messages = rows.filter { it.threadId == thread }
                    val list = rememberLazyListState()
                    LaunchedEffect(messages.size, thread) { if (messages.isNotEmpty()) list.scrollToItem(messages.lastIndex) }
                    LazyColumn(
                        Modifier.weight(1f).fillMaxWidth(),
                        state = list,
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                        contentPadding = PaddingValues(vertical = 8.dp)
                    ) {
                        if (messages.isEmpty()) item {
                            Column(verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 12.dp)) {
                                Text("Talk to Mate", style = MaterialTheme.typography.headlineSmall)
                                Text(
                                    "Powered by Auton 2.0 — fast reflex routing, ReAct reasoning, and scheduled & banned caller protection.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                Spacer(Modifier.height(4.dp))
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
                            AutonChatCard(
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
                            modifier = Modifier.weight(1f),
                            enabled = !busy,
                            maxLines = 3,
                            shape = RoundedCornerShape(14.dp)
                        )
                        Button(
                            onClick = { model.submit(activity, thread, input) { input = "" } },
                            enabled = !busy && input.isNotBlank(),
                            shape = RoundedCornerShape(14.dp)
                        ) { Text(if (busy) "…" else "Send") }
                    }
                }
                else -> Column(Modifier.fillMaxSize()) {
                    TextButton(onClick = { page = "More" }) { Text("‹  Back") }
                    LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp), contentPadding = PaddingValues(vertical = 8.dp)) {
                        if (rows.isEmpty()) item { Text("Send your first command to see its result here.") }
                        val zone = ZoneId.systemDefault()
                        val today = LocalDate.now(zone)
                        rows.asReversed().groupBy { Instant.ofEpochMilli(it.createdAt).atZone(zone).toLocalDate() }.forEach { (day, records) ->
                            val date = day.format(DateTimeFormatter.ofLocalizedDate(java.time.format.FormatStyle.MEDIUM))
                            item {
                                Text(
                                    when (day) { today -> "Today · $date"; today.minusDays(1) -> "Yesterday · $date"; else -> date },
                                    style = MaterialTheme.typography.titleMedium
                                )
                            }
                            items(records, key = { it.requestId }) { row ->
                                val state = row.status.ifBlank { if (row.completed) "Completed" else "Failed" }
                                MateCard(row.task, row.answer, "$state · ${row.targetPackage} · ${stamp(row.createdAt)}")
                                var expanded by rememberSaveable(row.requestId) { mutableStateOf(false) }
                                TextButton(onClick = { expanded = !expanded }) { Text(if (expanded) "Hide steps" else "Execution steps") }
                                if (expanded) {
                                    val steps by model.steps(row.requestId).collectAsState(emptyList())
                                    steps.forEach { step -> Text("${step.action} · ${step.status} · ${step.targetPackage}", style = MaterialTheme.typography.labelSmall) }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun MoreTile(title: String, subtitle: String, onClick: () -> Unit) {
    Card(onClick = onClick, modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(16.dp)) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary)
            Text(subtitle, style = MaterialTheme.typography.bodySmall)
        }
    }
}

@Composable
private fun AutonChatCard(
    requestId: String,
    question: String,
    answer: String,
    stepsFlow: kotlinx.coroutines.flow.Flow<List<ExecutionStep>>
) {
    var expanded by rememberSaveable(requestId) { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
            Surface(
                color = MaterialTheme.colorScheme.primary.copy(alpha = 0.16f),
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
                    Text("Auton 2.0", Modifier.weight(1f), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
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

@Composable
private fun MateCard(title: String, body: String, detail: String) {
    Card(modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(14.dp)) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            Text(body)
            Text(detail, style = MaterialTheme.typography.labelSmall)
        }
    }
}

private fun stamp(time: Long): String = DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date(time))
