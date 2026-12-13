package dev.mate.assistant

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch

/**
 * Tab #3 — Make (Web UI Parity: Versioned Cloud Artifacts + Local Workspace Notes).
 */
@Composable
internal fun MakeHubScreen() {
    val context = LocalContext.current
    val app = context.applicationContext as MateApp
    val dao = app.tasksStore.tasks()
    val scope = rememberCoroutineScope()

    val cloudState by app.cloudSync.state.collectAsState()
    val artifacts by app.cloudSync.artifacts.collectAsState()
    val localNotes by dao.observeNotes().collectAsState(emptyList())
    val privacy = remember(app.preferences.revision.collectAsState().value) { app.preferences.privacyMode }

    var showCreate by remember { mutableStateOf(false) }
    var draftTitle by remember { mutableStateOf("") }
    var draftBody by remember { mutableStateOf("") }

    var editingCloud by remember { mutableStateOf<CloudArtifactItem?>(null) }
    var editTitle by remember { mutableStateOf("") }
    var editBody by remember { mutableStateOf("") }
    var feedback by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(Unit) {
        if (app.cloudSync.isConfiguredAndPermitted()) app.cloudSync.refresh()
    }

    editingCloud?.let { art ->
        AlertDialog(
            onDismissRequest = { editingCloud = null },
            containerColor = MateObsidian,
            title = { Text("${art.title} (v${art.version})", color = MateCyan) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = editTitle,
                        onValueChange = { editTitle = it.take(120) },
                        label = { Text("Title") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        value = editBody,
                        onValueChange = { editBody = it },
                        label = { Text("Document content") },
                        modifier = Modifier.fillMaxWidth().heightIn(min = 160.dp, max = 280.dp)
                    )
                }
            },
            confirmButton = {
                Button(onClick = {
                    val id = art.id; val t = editTitle.trim(); val c = editBody
                    editingCloud = null
                    scope.launch {
                        val ok = app.cloudSync.editArtifact(id, c, t.ifBlank { null })
                        feedback = if (ok) "Saved new document version." else "Unable to save changes."
                    }
                }) { Text("Save Version") }
            },
            dismissButton = {
                TextButton(onClick = { editingCloud = null }) { Text("Cancel") }
            }
        )
    }

    Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
            Text(
                "Deliverables & Notes",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.weight(1f)
            )
            FilledTonalButton(
                onClick = { showCreate = !showCreate },
                shape = RoundedCornerShape(10.dp),
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)
            ) {
                Text(if (showCreate) "Close" else "+ New")
            }
        }

        if (showCreate) {
            DotSurfaceCard {
                OutlinedTextField(
                    value = draftTitle,
                    onValueChange = { draftTitle = it.take(120) },
                    label = { Text("Title") },
                    placeholder = { Text("Enter deliverable or note title") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = draftBody,
                    onValueChange = { draftBody = it.take(4000) },
                    label = { Text("Content") },
                    placeholder = { Text("Write brief, summary, or note content") },
                    modifier = Modifier.fillMaxWidth().heightIn(min = 100.dp)
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                    if (cloudState.connected) {
                        Button(
                            enabled = draftTitle.isNotBlank() && draftBody.isNotBlank(),
                            modifier = Modifier.weight(1f),
                            shape = RoundedCornerShape(10.dp),
                            onClick = {
                                val t = draftTitle.trim(); val b = draftBody.trim()
                                draftTitle = ""; draftBody = ""; showCreate = false
                                scope.launch {
                                    val ok = app.cloudSync.createArtifact(t, b)
                                    feedback = if (ok) "Created cloud deliverable." else "Cloud creation failed."
                                }
                            }
                        ) { Text("Save to Cloud") }
                    }
                    FilledTonalButton(
                        enabled = draftBody.isNotBlank(),
                        modifier = Modifier.weight(1f),
                        shape = RoundedCornerShape(10.dp),
                        onClick = {
                            val title = draftTitle.trim().ifBlank { "Note" }
                            val body = draftBody.trim()
                            draftTitle = ""; draftBody = ""; showCreate = false
                            scope.launch {
                                dao.insertNote(NoteEntity(content = "$title\n$body"))
                                feedback = "Saved local note."
                            }
                        }
                    ) { Text("Save Locally") }
                }
            }
        }

        feedback?.let {
            Text(it, style = MaterialTheme.typography.bodySmall, color = MateMint)
        }

        LazyColumn(
            modifier = Modifier.weight(1f).fillMaxWidth().testTag("make_list"),
            verticalArrangement = Arrangement.spacedBy(10.dp),
            contentPadding = PaddingValues(bottom = 12.dp)
        ) {
            items(artifacts, key = { "art_${it.id}" }) { art ->
                DotSurfaceCard {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(art.title, style = MaterialTheme.typography.titleSmall, color = MateCyan, fontWeight = FontWeight.SemiBold)
                            Text("Cloud · ${art.type} · v${art.version}", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        TextButton(onClick = {
                            editingCloud = art
                            editTitle = art.title
                            editBody = art.content
                        }) { Text("Edit") }
                    }
                    Text(art.content.take(320), style = MaterialTheme.typography.bodySmall)
                }
            }

            items(localNotes, key = { "note_${it.id}" }) { note ->
                DotSurfaceCard {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(if (privacy) "Private note" else note.content, style = MaterialTheme.typography.bodyMedium)
                            Text("Local note", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        TextButton(onClick = { scope.launch { dao.deleteNote(note.id) } }) {
                            Text("Delete", color = MateCoral)
                        }
                    }
                }
            }

            if (artifacts.isEmpty() && localNotes.isEmpty()) {
                item {
                    Surface(
                        color = MateSlate,
                        shape = RoundedCornerShape(16.dp),
                        border = BorderStroke(1.dp, MateSurfaceHigh),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            "No deliverables or notes yet. Tap + New to draft a document or connect Cloud Sync.",
                            modifier = Modifier.padding(20.dp),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
        }
    }
}
