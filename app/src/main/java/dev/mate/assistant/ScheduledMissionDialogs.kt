package dev.mate.assistant

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import dev.mate.commands.AgentCommand
import dev.mate.commands.AgentParser
import dev.mate.commands.ExecutionOutcome
import dev.mate.tools.ScheduledExecutionMode
import kotlinx.coroutines.launch

@Composable
internal fun ScheduledMissionEditDialog(app: MateApp, chain: ScheduledChainEntity, dismiss: () -> Unit) {
    val scope = rememberCoroutineScope()
    var time by remember(chain.id) { mutableStateOf("") }
    var replacements by remember(chain.id) { mutableStateOf("") }
    var mode by remember(chain.id) {
        mutableStateOf(ScheduledExecutionMode.entries.firstOrNull { it.name == chain.executionMode } ?: ScheduledExecutionMode.RUN_QUIETLY)
    }
    val originalDeadline = remember(chain) {
        ScheduledPayload.deadline(chain).takeIf { it > chain.triggerAtMs }?.let { ((it - chain.triggerAtMs) / 60_000L).toInt().coerceIn(1, 120) }
    }
    var deadline by remember(chain.id) { mutableStateOf(originalDeadline) }
    var result by remember(chain.id) { mutableStateOf("") }
    var saving by remember { mutableStateOf(false) }
    AlertDialog(
        onDismissRequest = { if (!saving) dismiss() },
        title = { Text("Edit scheduled mission") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(9.dp)) {
                Text("Current time ${ReminderScheduler.formatTrigger(chain.triggerAtMs)}")
                OutlinedTextField(time, { time = it.take(50) }, label = { Text("New time") },
                    placeholder = { Text("In 20 minutes") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(replacements, { replacements = it.take(1600) }, label = { Text("Replacement actions") },
                    supportingText = { Text("Enter one command per line, or leave blank to keep the current actions.") },
                    minLines = 2, maxLines = 4, modifier = Modifier.fillMaxWidth())
                Text("Execution mode", style = MaterialTheme.typography.labelMedium)
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                    ScheduledExecutionMode.entries.forEach { option ->
                        FilterChip(selected = mode == option, onClick = { mode = option }, label = { Text(option.label) })
                    }
                }
                Text("Execution deadline", style = MaterialTheme.typography.labelMedium)
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                    (listOf(null, 5, 15, 30, 60, 120) + listOfNotNull(originalDeadline)).distinct().forEach { option ->
                        FilterChip(selected = deadline == option, onClick = { deadline = option },
                            label = { Text(option?.let { "+$it min" } ?: "Default") })
                    }
                }
                Text("Changing the mission expires pending approvals. Moving it into a foreground mode can open apps when Android permits it.",
                    style = MaterialTheme.typography.bodySmall)
                if (result.isNotBlank()) Text(result, style = MaterialTheme.typography.bodySmall)
            }
        },
        confirmButton = { TextButton(enabled = !saving, onClick = {
            saving = true
            val steps = replacements.lines().filter(String::isNotBlank).flatMap(AgentParser::splitChain)
            val command = AgentCommand.ScheduledChain(steps, time.trim(), "Edited mission")
            scope.launch {
                try {
                    val reply = TasksExecutor(app).handleScheduledChain(command, executionMode = mode, deadlineMinutes = deadline, replacing = chain)
                    if (reply.outcome == ExecutionOutcome.SCHEDULED) dismiss() else result = reply.body
                } finally { saving = false }
            }
        }) { Text(if (saving) "Saving…" else "Save mission") } },
        dismissButton = { TextButton(onClick = dismiss, enabled = !saving) { Text("Cancel") } }
    )
}

@Composable
internal fun ScheduledMissionDetails(app: MateApp, graph: TaskGraphEntity, privacy: Boolean) {
    val dao = app.tasksStore.tasks()
    val nodes by remember(graph.graphId) { dao.observeNodesForGraph(graph.graphId) }.collectAsState(emptyList())
    val completed = nodes.count { it.status == ExecutionOutcome.SUCCEEDED.name }
    Text("$completed of ${nodes.size} steps verified", style = MaterialTheme.typography.labelMedium)
    nodes.forEachIndexed { index, node ->
        val status = ExecutionOutcome.entries.firstOrNull { it.name == node.status }?.label ?: node.status
        Text("${if (privacy) "Step ${index + 1}" else node.title} · $status", style = MaterialTheme.typography.bodySmall)
    }
}

@Composable
internal fun ConfirmDataChange(title: String, description: String, actionLabel: String, onDismiss: () -> Unit, onConfirm: () -> Unit) {
    AlertDialog(onDismissRequest = onDismiss, title = { Text(title) }, text = { Text(description) },
        confirmButton = { TextButton(onClick = onConfirm) { Text(actionLabel) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Keep") } })
}
