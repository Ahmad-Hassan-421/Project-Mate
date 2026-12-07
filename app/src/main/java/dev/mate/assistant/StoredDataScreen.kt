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
import androidx.compose.ui.unit.dp
import dev.mate.commands.ExecutionOutcome
import kotlinx.coroutines.launch

internal data class DataChange(val title: String, val description: String, val actionLabel: String, val perform: suspend () -> Unit)

@Composable
internal fun StoredDataScreen(app: MateApp, onBack: () -> Unit, onHistory: () -> Unit, onMemory: () -> Unit, onQuietGuard: () -> Unit) {
    val dao = app.tasksStore.tasks()
    val lessons by dao.observeLessons().collectAsState(emptyList())
    val memories by dao.observeMemoryChunks().collectAsState(emptyList())
    val chains by dao.observeScheduledChains().collectAsState(emptyList())
    val audits by dao.observeAuditEvents().collectAsState(emptyList())
    val trust by dao.observeTrustRules().collectAsState(emptyList())
    val guardEntries by dao.observeBannedPeople().collectAsState(emptyList())
    val guardActivity by dao.observeBannedCallRecords().collectAsState(emptyList())
    val revision by app.preferences.revision.collectAsState()
    val privacy = remember(revision) { app.preferences.privacyMode }
    val scope = rememberCoroutineScope()
    val apps = remember(app) { AppNicknameStore(app) }
    val controls = remember(app) { ScreenElementAliasResolver(app) }
    var aliasesRevision by remember { mutableIntStateOf(0) }
    val appAliases = remember(aliasesRevision) { apps.exportAll() }
    val controlAliases = remember(aliasesRevision) { controls.storedAliases() }
    var pending by remember { mutableStateOf<DataChange?>(null) }
    var notice by remember { mutableStateOf("") }
    var showAliases by remember { mutableStateOf(false) }
    var showAudits by remember { mutableStateOf(false) }
    fun aliasesChanged() {
        aliasesRevision++
        MateControls.active?.explorer?.understanding?.invalidate()
    }
    fun confirm(title: String, text: String, action: String, block: suspend () -> Unit) {
        pending = DataChange(title, text, action, block)
    }

    pending?.let { selected ->
        ConfirmDataChange(selected.title, selected.description, selected.actionLabel,
            onDismiss = { pending = null }, onConfirm = {
                pending = null
                scope.launch { selected.perform() }
            })
    }

    Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text("Stored data", Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
            TextButton(onClick = onBack) { Text("Close") }
        }
        if (notice.isNotBlank()) Text(notice, style = MaterialTheme.typography.bodySmall)
        LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            item {
                DataCard("Chat history", "Saved exchanges, original command text where saved, and execution steps.") {
                    TextButton(onClick = onHistory) { Text("Open history") }
                }
            }
            item {
                val count = lessons.count { it.kind in setOf("PHRASE_FIX", "GEMINI_PHRASE") }
                DataCard("Learned phrases", "$count phrase mappings used during local interpretation.") {
                    TextButton(onClick = onMemory) { Text("View") }
                    TextButton(enabled = count > 0, onClick = {
                        confirm("Clear learned phrases?", "Remove all saved phrase mappings. Strategy observations and saved notes are retained.", "Clear phrases") {
                            dao.clearPhraseLessons()
                            notice = "Learned phrases cleared."
                        }
                    }) { Text("Clear") }
                }
            }
            item {
                DataCard("Local memory", "Indexed memory items help Mate recall context. Saved notes can be indexed again.") {
                    TextButton(onClick = onMemory) { Text("View") }
                    TextButton(enabled = memories.isNotEmpty(), onClick = {
                        confirm("Clear indexed memory?", "Remove all indexed memory items. Saved notes, commitments and chat history are retained.", "Clear indexed memory") {
                            dao.clearMemoryChunks()
                            notice = "Indexed memory cleared."
                        }
                    }) { Text("Clear indexed memory") }
                }
            }
            item {
                val pendingMissions = chains.filter { it.status in ScheduledMissionEditor.cancellable }
                val finished = chains.filter { it.status !in ScheduledMissionEditor.cancellable && it.status != ExecutionOutcome.RUNNING.label }
                DataCard("Scheduled tasks", "Manage future execution and finished mission records. Reminders are managed in Missions.") {
                    TextButton(enabled = pendingMissions.isNotEmpty(), onClick = {
                        confirm("Cancel pending missions?", "Cancel future execution of ${pendingMissions.size} pending missions and expire their pending approvals. Active actions and past results are retained.", "Cancel missions") {
                            val editor = ScheduledMissionEditor(app)
                            val count = pendingMissions.count { editor.remove(it, delete = false).outcome == ExecutionOutcome.CANCELLED }
                            notice = "Cancelled $count of ${pendingMissions.size} pending missions."
                        }
                    }) { Text("Cancel pending") }
                    TextButton(enabled = finished.isNotEmpty(), onClick = {
                        confirm("Delete finished missions?", "Remove ${finished.size} finished mission entries. Activity and dispatch records are retained.", "Delete finished") {
                            val editor = ScheduledMissionEditor(app)
                            val count = finished.count { editor.remove(it, delete = true).completed }
                            notice = "Removed $count of ${finished.size} finished missions."
                        }
                    }) { Text("Delete finished") }
                }
            }
            item {
                DataCard("Audit history", "Tool decisions and outcomes, including recorded undo information.") {
                    TextButton(enabled = audits.isNotEmpty(), onClick = { showAudits = !showAudits }) { Text(if (showAudits) "Hide" else "View") }
                    TextButton(enabled = audits.isNotEmpty(), onClick = {
                        confirm("Clear audit history?", "Remove tool audit events and their undo information. Dispatch evidence and chat history are retained.", "Clear audit history") {
                            dao.clearAuditEvents()
                            notice = "Audit history cleared."
                        }
                    }) { Text("Clear audit history") }
                }
            }
            if (showAudits) items(audits, key = { "audit-${it.id}" }) { entry ->
                DataCard(if (privacy) "Audit event" else entry.actionSummary, entry.outcomeStatus) {
                    TextButton(onClick = {
                        confirm("Delete this audit event?", "Remove this audit record and any undo information it contains.", "Delete audit event") {
                            dao.deleteAuditEvent(entry.id)
                        }
                    }) { Text("Delete") }
                }
            }
            item {
                val aliasCount = appAliases.values.sumOf { it.size } + controlAliases.values.sumOf { it.size }
                DataCard("Aliases", "$aliasCount nicknames for apps and screen controls.") {
                    TextButton(enabled = aliasCount > 0, onClick = { showAliases = !showAliases }) { Text(if (showAliases) "Hide" else "View") }
                    TextButton(enabled = aliasCount > 0, onClick = {
                        confirm("Clear all aliases?", "Remove all custom app nicknames and screen control aliases.", "Clear aliases") {
                            apps.clear()
                            controls.clear()
                            aliasesChanged()
                        }
                    }) { Text("Clear") }
                }
            }
            if (showAliases) {
                items(appAliases.flatMap { (key, values) -> values.map { key to it } }, key = { (appId, alias) -> "app-$appId-$alias" }) { (packageName, alias) ->
                    DataCard(if (privacy) "App nickname" else alias, if (privacy) "Custom alias" else packageName) {
                        TextButton(onClick = {
                            confirm("Remove app nickname?", "Remove this custom app nickname.", "Remove nickname") {
                                apps.remove(packageName, alias)
                                aliasesChanged()
                            }
                        }) { Text("Remove") }
                    }
                }
                items(controlAliases.flatMap { (key, values) -> values.map { key to it } }, key = { (id, alias) -> "control-$id-$alias" }) { (aliasId, alias) ->
                    DataCard(if (privacy) "Screen control alias" else alias, "Custom screen control alias") {
                        TextButton(onClick = {
                            confirm("Remove screen control alias?", "Remove this custom screen control alias.", "Remove alias") {
                                controls.removeStoredAlias(aliasId, alias)
                                aliasesChanged()
                            }
                        }) { Text("Remove") }
                    }
                }
            }
            item {
                DataCard("Trust rules", "Scoped authorizations used by Mate’s tool policy.") {
                    TextButton(enabled = trust.isNotEmpty(), onClick = {
                        confirm("Revoke all trust rules?", "Remove all saved authorizations. Future actions will use their ordinary approval policy.", "Revoke all") {
                            dao.clearTrustRules()
                        }
                    }) { Text("Revoke all") }
                }
            }
            items(trust, key = { "rule-${it.id}" }) { rule ->
                DataCard(if (privacy) "Trust rule" else rule.toolId, if (privacy) "Scoped authorization" else rule.scopePattern) {
                    TextButton(onClick = {
                        confirm("Revoke this trust rule?", "Remove this saved authorization.", "Revoke rule") { dao.deleteTrustRule(rule.id) }
                    }) { Text("Revoke") }
                }
            }
            item {
                DataCard("Quiet Guard", "Blocked people and intercepted-call or message records.") {
                    TextButton(onClick = onQuietGuard) { Text("View") }
                    TextButton(enabled = guardEntries.isNotEmpty(), onClick = {
                        confirm("Remove all Quiet Guard entries?", "Unban all saved people in Quiet Guard. Recorded activity is retained.", "Remove entries") {
                            dao.clearBannedPeople()
                        }
                    }) { Text("Remove entries") }
                    TextButton(enabled = guardActivity.isNotEmpty(), onClick = {
                        confirm("Clear Quiet Guard activity?", "Delete recorded Quiet Guard calls and messages. The configured entries remain active.", "Clear activity") {
                            dao.clearBannedCallRecords()
                        }
                    }) { Text("Clear activity") }
                }
            }
        }
    }
}

@Composable
private fun DataCard(title: String, description: String, actions: @Composable RowScope.() -> Unit) {
    Card(Modifier.fillMaxWidth(), shape = RoundedCornerShape(14.dp)) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(title, style = MaterialTheme.typography.titleSmall)
            Text(description, style = MaterialTheme.typography.bodySmall)
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(4.dp), content = actions)
        }
    }
}
