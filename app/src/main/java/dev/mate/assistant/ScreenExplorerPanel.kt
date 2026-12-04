package dev.mate.assistant

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp

@Composable
fun ScreenExplorerPanel(onSettings: ()->Unit,onClose: ()->Unit) {
    val context=LocalContext.current
    val app=context.applicationContext as MateApp
    val controls=MateControls.active
    if(controls==null) { Text("Enable Mate screen controls to use Screen Explorer."); TextButton(onClick=onClose) { Text("Close") }; return }
    val explorer=controls.explorer
    val screen by explorer.understanding.snapshot.collectAsState()
    val status by explorer.understanding.status.collectAsState()
    val feedback by explorer.feedback.collectAsState()
    val recent by explorer.recent.collectAsState()
    val prefRevision by app.preferences.revision.collectAsState()
    var floating by remember(prefRevision) { mutableStateOf(app.preferences.floatingExplorer) }
    var notice by remember { mutableStateOf("") }
    LazyColumn(Modifier.fillMaxSize(),contentPadding=PaddingValues(vertical=12.dp),verticalArrangement=Arrangement.spacedBy(10.dp)) {
        item {
            Text("${screen?.appName ?: "No external screen captured"} · ${screen?.elements?.count { it.actionable } ?: 0} controls")
            Text("Last external screen. Switch to your target app and use the floating Explore button, accessibility shortcut, or say ‘what can I click?’ to inspect it live.",style=MaterialTheme.typography.bodySmall)
            Text(if(controls.currentPackage()==app.packageName) "Open the target app to refresh its available controls." else status,style=MaterialTheme.typography.labelMedium)
            Row { Text("Floating Explorer",Modifier.weight(1f)); Switch(floating,{ floating=it; app.preferences.floatingExplorer=it; explorer.overlay.entry(it) }) }
            Row {
                TextButton(onClick={ runCatching { explorer.understanding.capture(true); notice="Screen refreshed." }.onFailure { notice="Switch to the target app and use Explore → Refresh." } }) { Text("Refresh") }
                TextButton(onClick={ screen?.let { app.speak("Last captured screen, ${it.appName}. "+it.elements.filter { e->e.actionable }.take(6).joinToString(". ") { e->e.name }) } }) { Text("Read actions") }
                TextButton(onClick={ runCatching { explorer.show() }.onFailure { notice="Switch to the target app and say ‘show buttons’." } }) { Text("Numbers") }
            }
            if(notice.isNotBlank()) Text(notice)
            screen?.let { captured -> Text("Try: "+explorer.understanding.suggestions(captured).joinToString(" · "),style=MaterialTheme.typography.bodySmall) }
        }
        itemsIndexed(screen?.elements?.filter { it.actionable }.orEmpty(),key={ _,e -> e.id }) { index,element ->
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(14.dp),verticalArrangement=Arrangement.spacedBy(4.dp)) {
                    Text("${index+1}. ${element.name}",style=MaterialTheme.typography.titleMedium)
                    Text("${element.role} · "+(if(element.checked) "checked" else if(element.selected) "selected" else "available"))
                    Text(if(element.displayName==null) "Say ‘show buttons’, then select its current number." else "Say ‘select ${element.name}’.")
                    if(element.aliases.isNotEmpty()) Text("Accepted labels: "+element.aliases.joinToString(" / "),style=MaterialTheme.typography.bodySmall)
                    Text("Position: ${element.bounds.left}, ${element.bounds.top} · Actions: "+element.actions.map { action -> when(action) { 16->"activate"; 1->"focus"; 4096->"scroll forward"; 8192->"scroll backward"; 262144->"expand"; 524288->"collapse"; else->null } }.filterNotNull().distinct().joinToString(),style=MaterialTheme.typography.labelSmall)
                }
            }
        }
        item {
            feedback?.let { Text("Heard: ${it.heard}\nMatched: ${it.matched} · ${(it.confidence*100).toInt()}%\n${it.status}") }
            if(recent.isNotEmpty()) Text("Recent screen actions\n"+recent.joinToString("\n"))
            TextButton(onClick=onSettings) { Text("Matching and voice settings") }
            TextButton(onClick={ explorer.hide(); notice="Numbers hidden." }) { Text("Hide numbers") }
            TextButton(onClick=onClose) { Text("Close") }
        }
    }
}
