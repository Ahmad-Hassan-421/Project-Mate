package dev.mate.assistant

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import dev.mate.commands.ExecutionOutcome
import dev.mate.commands.HistoryPeriod
import dev.mate.commands.InterpretationProvider
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

internal enum class HistorySection(val label: String) {
    CHATS("Saved chats"), ACTIVITY("Activity"), COMMANDS("Commands"), MISSIONS("Scheduled missions")
}

@Composable
internal fun HistoryPanel(
    app: MateApp,
    rows: List<Exchange>,
    chains: List<ScheduledChainEntity>,
    initial: HistorySection,
    onClose: () -> Unit,
    onNewChat: () -> Unit,
    onOpenChat: (String) -> Unit,
    onOpenMissions: () -> Unit
) {
    val scope = rememberCoroutineScope()
    val dao = app.store.exchanges()
    val revision by app.preferences.revision.collectAsState()
    val privacy = remember(revision) { app.preferences.privacyMode }
    val sources by remember(dao) { dao.observeAttribution() }.collectAsState(emptyList())
    val attribution = remember(sources) { sources.associate { it.requestId to it.status } }
    var section by remember(initial) { mutableStateOf(initial) }
    var query by remember { mutableStateOf("") }
    var menu by remember { mutableStateOf(false) }
    var period by remember { mutableStateOf<HistoryPeriod?>(null) }
    var deletion by remember { mutableStateOf<Exchange?>(null) }
    var removeChat by remember { mutableStateOf(false) }
    var notice by remember { mutableStateOf("") }
    val zone = ZoneId.systemDefault()
    val matched = remember(rows, query, privacy) {
        val text = query.trim()
        rows.filter { row -> text.isEmpty() || row.task.contains(text, true) || row.status.contains(text, true) ||
            !privacy && (row.question.contains(text, true) || row.answer.contains(text, true)) }
    }
    fun beginDelete(row: Exchange, wholeChat: Boolean) {
        deletion = row
        removeChat = wholeChat
    }
    Dialog(onDismissRequest = onClose, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxSize().padding(12.dp).testTag("mate_history_panel"), shape = RoundedCornerShape(20.dp)) {
            Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text("History", Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
                    TextButton(onClick = onNewChat) { Text("New chat") }
                    TextButton(onClick = onClose) { Text("Close") }
                }
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    HistorySection.entries.forEach { tab ->
                        FilterChip(selected = section == tab, onClick = { section = tab }, label = { Text(tab.label) })
                    }
                }
                OutlinedTextField(query, { query = it.take(120) }, label = { Text("Search ${section.label.lowercase()}") },
                    singleLine = true, modifier = Modifier.fillMaxWidth())
                if (section != HistorySection.MISSIONS) Box {
                    TextButton(onClick = { menu = true }) { Text("Delete chat history") }
                    DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                        HistoryPeriod.entries.forEach { item ->
                            DropdownMenuItem(text = { Text(item.label) }, onClick = { menu = false; period = item })
                        }
                    }
                }
                if (notice.isNotBlank()) Text(notice, style = MaterialTheme.typography.bodySmall)
                LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(7.dp)) {
                    when (section) {
                        HistorySection.CHATS -> {
                            val chats = matched.groupBy(Exchange::threadId).values.sortedByDescending { it.last().createdAt }
                            if (chats.isEmpty()) item { Text("No saved chats match.") }
                            items(chats, key = { it.first().threadId }) { group ->
                                val first = group.first()
                                Card(Modifier.fillMaxWidth()) {
                                    Row(Modifier.padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
                                        TextButton(onClick = { onOpenChat(first.threadId) }, modifier = Modifier.weight(1f)) {
                                            Text(if (privacy) "Saved chat" else first.question, maxLines = 2, overflow = TextOverflow.Ellipsis,
                                                modifier = Modifier.fillMaxWidth())
                                        }
                                        TextButton(onClick = { beginDelete(first, true) }) { Text("Delete") }
                                    }
                                }
                            }
                        }
                        HistorySection.ACTIVITY, HistorySection.COMMANDS -> {
                            if (matched.isEmpty()) item { Text("No commands match.") }
                            val groups = matched.asReversed().groupBy { Instant.ofEpochMilli(it.createdAt).atZone(zone).toLocalDate() }
                            groups.forEach { (day, exchanges) ->
                                item(key = "day-$day") {
                                    Text(day.format(DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM)), style = MaterialTheme.typography.titleMedium)
                                }
                                items(exchanges, key = { it.requestId }) { row ->
                                    var showSteps by remember(row.requestId) { mutableStateOf(false) }
                                    Card(Modifier.fillMaxWidth()) {
                                        Column(Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                            Text(if (privacy) row.task else row.question, style = MaterialTheme.typography.titleSmall)
                                            val status = when (row.status) {
                                                "Completed" -> "Previously marked complete"
                                                "" -> "Recorded command"
                                                else -> row.status
                                            }
                                            Text("$status · ${Instant.ofEpochMilli(row.createdAt).atZone(zone).toLocalTime().format(DateTimeFormatter.ofLocalizedTime(FormatStyle.SHORT))}",
                                                style = MaterialTheme.typography.labelSmall)
                                            if (!privacy) historyProvider(attribution[row.requestId])?.let {
                                                Text(it, style = MaterialTheme.typography.labelSmall, color = MateCyan)
                                            }
                                            if (!privacy && section == HistorySection.ACTIVITY && row.answer != WAITING) {
                                                Text(row.answer, maxLines = 4, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall)
                                            }
                                            Row {
                                                TextButton(onClick = { onOpenChat(row.threadId) }) { Text("Open chat") }
                                                if (!privacy && section == HistorySection.ACTIVITY) {
                                                    TextButton(onClick = { showSteps = !showSteps }) { Text(if (showSteps) "Hide steps" else "Steps") }
                                                }
                                                TextButton(onClick = { beginDelete(row, false) }) { Text("Delete") }
                                            }
                                            if (showSteps && !privacy && section == HistorySection.ACTIVITY) {
                                                val steps by remember(row.requestId) { dao.steps(row.requestId) }.collectAsState(emptyList())
                                                steps.filterNot { it.action == INTERPRETATION_STEP }.forEach { step ->
                                                    Text("${step.action} · ${step.status}", style = MaterialTheme.typography.labelSmall)
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }
                        HistorySection.MISSIONS -> {
                            val missions = chains.filter {
                                it.status.contains(query, true) || !privacy && it.title.contains(query, true)
                            }
                            if (missions.isEmpty()) item { Text("No scheduled missions match.") }
                            items(missions, key = { it.id }) { chain ->
                                Card(Modifier.fillMaxWidth()) {
                                    Column(Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                        Text(if (privacy) "Scheduled mission" else chain.title, style = MaterialTheme.typography.titleSmall)
                                        val status = if (chain.status == "Completed") "Previously marked complete" else chain.status
                                        Text("${ReminderScheduler.formatTrigger(chain.triggerAtMs)} · $status", style = MaterialTheme.typography.bodySmall)
                                    }
                                }
                            }
                            item { TextButton(onClick = onOpenMissions) { Text("Open Missions") } }
                        }
                    }
                }
            }
        }
    }
    period?.let { selected ->
        val (start, end) = selected.bounds(LocalDate.now(zone), zone)
        val range = if (selected == HistoryPeriod.ALL) "all dates" else
            "${Instant.ofEpochMilli(start).atZone(zone).toLocalDate()} through ${Instant.ofEpochMilli(end - 1).atZone(zone).toLocalDate()}"
        ConfirmDataChange("Delete chat history?", "Remove eligible exchanges and their activity steps for $range. Active requests and exchanges awaiting input or approval are retained.",
            "Delete history", onDismiss = { period = null }, onConfirm = {
                period = null
                scope.launch { notice = "Removed ${dao.deleteRange(start, end)} saved exchanges." }
            })
    }
    deletion?.let { row ->
        ConfirmDataChange(if (removeChat) "Delete this chat?" else "Delete this command?",
            if (removeChat) "Remove the chat's exchanges and activity steps if its actions have finished."
            else "Remove this exchange and its activity steps once the action has finished.",
            "Delete", onDismiss = { deletion = null }, onConfirm = {
                val wholeChat = removeChat
                deletion = null
                scope.launch {
                    val count = if (wholeChat) dao.deleteThread(row.threadId) else dao.deleteExchange(row.requestId)
                    notice = if (count == 0) "No exchanges were deleted. A pending action may still need attention." else "Removed $count saved exchanges."
                }
            })
    }
}

private fun historyProvider(provider: String?): String? = when (provider) {
    InterpretationProvider.GEMINI.name -> "Assisted by Gemini"
    InterpretationProvider.LEARNED_PHRASE.name -> "Understood using a learned phrase"
    InterpretationProvider.RULES.name, InterpretationProvider.HEURISTIC.name -> "Understood by Auton"
    InterpretationProvider.LOCAL_INFERENCE.name -> "Understood using local model inference"
    else -> null
}
