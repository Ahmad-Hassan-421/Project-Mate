package dev.mate.assistant

import android.Manifest
import android.app.role.RoleManager
import android.content.Intent
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import kotlinx.coroutines.launch
import java.text.DateFormat
import java.util.Date

@Composable
internal fun BannedPeopleScreen() {
    val context = LocalContext.current
    val owner = LocalLifecycleOwner.current
    val app = context.applicationContext as MateApp
    val dao = app.tasksStore.tasks()
    val people by dao.observeBannedPeople().collectAsState(emptyList())
    val records by dao.observeBannedCallRecords().collectAsState(emptyList())
    val scope = rememberCoroutineScope()
    val revision by app.preferences.revision.collectAsState()

    var tab by remember { mutableStateOf(0) } // 0 = Phone, 1 = WhatsApp, 2 = Records
    var manualInput by remember { mutableStateOf("") }
    var notice by remember { mutableStateOf("") }
    var pickingContacts by remember { mutableStateOf(false) }
    var contactsLoading by remember { mutableStateOf(false) }
    var contactQuery by remember { mutableStateOf("") }
    var loadedContacts by remember { mutableStateOf<List<PickableContact>>(emptyList()) }
    var permTick by remember { mutableStateOf(0) }
    val privacyRevision by app.preferences.revision.collectAsState()
    val privacy = remember(privacyRevision) { app.preferences.privacyMode }
    var dataChange by remember { mutableStateOf<DataChange?>(null) }
    dataChange?.let { change ->
        ConfirmDataChange(change.title, change.description, change.actionLabel, onDismiss = { dataChange = null }, onConfirm = {
            dataChange = null
            scope.launch { change.perform() }
        })
    }

    DisposableEffect(owner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) permTick++
        }
        owner.lifecycle.addObserver(observer)
        onDispose { owner.lifecycle.removeObserver(observer) }
    }

    val phoneGranted = remember(permTick) { CallPermissionHelper.hasPhonePermissions(context) }
    val smsGranted = remember(permTick) { CallPermissionHelper.hasSmsPermission(context) }
    val dndPolicyGranted = remember(permTick) { CallPermissionHelper.hasNotificationPolicyAccess(context) }
    val contactsGranted = remember(permTick) { ContactPickerRepository.hasContactsPermission(context) }
    val screeningGranted = remember(permTick) { CallPermissionHelper.hasCallScreeningRole(context) }
    val notifGranted = remember(permTick) { CallPermissionHelper.hasNotificationAccess(context) }

    val phonePermLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        permTick++
        notice = if (CallPermissionHelper.hasPhonePermissions(context)) "Call permissions granted."
        else "Caller detection requires phone and call-log permissions."
    }
    val smsPermLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        permTick++
        if (granted) app.preferences.setQuietGuardEnabled(QuietGuardControl.SMS_NOTICE, true)
        notice = if (granted) "SMS notices enabled." else "SMS notices are off."
    }
    val contactsPermLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        permTick++
        if (granted) {
            pickingContacts = true
            contactsLoading = true
            scope.launch {
                loadedContacts = if (tab == 1) ContactPickerRepository.loadWhatsAppContacts(context)
                else ContactPickerRepository.loadPhoneContacts(context)
                contactsLoading = false
            }
        } else {
            notice = "Contacts permission is needed to choose from your Phone/WhatsApp contacts."
        }
    }
    val roleLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        permTick++
    }

    fun openPicker(isWhatsApp: Boolean) {
        if (!contactsGranted) {
            contactsPermLauncher.launch(Manifest.permission.READ_CONTACTS)
            return
        }
        pickingContacts = true
        contactsLoading = true
        contactQuery = ""
        scope.launch {
            loadedContacts = if (isWhatsApp) ContactPickerRepository.loadWhatsAppContacts(context)
            else ContactPickerRepository.loadPhoneContacts(context)
            contactsLoading = false
        }
    }

    Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf("Phone", "WhatsApp", "Records (${records.size})", "Controls").forEachIndexed { idx, label ->
                FilterChip(
                    selected = tab == idx,
                    onClick = { tab = idx; pickingContacts = false; notice = "" },
                    label = { Text(label) }
                )
            }
        }

        if (notice.isNotBlank()) {
            Text(notice, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
        }

        if (tab == 3) {
            LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                item {
                    Text(
                        if (screeningGranted) "Android call screening role granted."
                        else "Call screening unavailable. With phone permissions, Mate can record an exact caller match.",
                        style = MaterialTheme.typography.bodySmall
                    )
                    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (!screeningGranted && Build.VERSION.SDK_INT >= 29) {
                            TextButton(onClick = {
                                val role = context.getSystemService(RoleManager::class.java)
                                if (role?.isRoleAvailable(RoleManager.ROLE_CALL_SCREENING) == true) {
                                    roleLauncher.launch(role.createRequestRoleIntent(RoleManager.ROLE_CALL_SCREENING))
                                }
                            }) { Text("Call screening access") }
                        }
                        if (!phoneGranted) {
                            TextButton(onClick = { phonePermLauncher.launch(CallPermissionHelper.requiredPhonePermissions) }) { Text("Phone access") }
                        }
                        if (!notifGranted) {
                            TextButton(onClick = { context.startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)) }) {
                                Text("Notification access")
                            }
                        }
                    }
                }
                items(QuietGuardControl.entries, key = { it.name }) { control ->
                    val enabled = remember(revision, control) { app.preferences.quietGuardEnabled(control) }
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Text(control.label, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                        Switch(checked = enabled, onCheckedChange = { checked ->
                            when {
                                checked && control == QuietGuardControl.SMS_NOTICE && !smsGranted ->
                                    smsPermLauncher.launch(Manifest.permission.SEND_SMS)
                                checked && control in setOf(QuietGuardControl.RINGER, QuietGuardControl.DND) && !dndPolicyGranted -> {
                                    notice = "Grant notification policy access, then enable this control."
                                    context.startActivity(Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS))
                                }
                                else -> app.preferences.setQuietGuardEnabled(control, checked)
                            }
                        })
                    }
                }
                item {
                    Text(
                        "WhatsApp handling depends on the caller identity and controls the app exposes. An alert may already have appeared before Mate receives it.",
                        style = MaterialTheme.typography.bodySmall
                    )
                }
            }
        } else if (pickingContacts && tab in 0..1) {
            val isWa = tab == 1
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = contactQuery,
                    onValueChange = { contactQuery = it },
                    label = { Text(if (isWa) "Search WhatsApp contacts" else "Search phone contacts") },
                    singleLine = true,
                    modifier = Modifier.weight(1f)
                )
                TextButton(onClick = { pickingContacts = false }) { Text("Done") }
            }
            if (contactsLoading) {
                Box(Modifier.fillMaxWidth().padding(24.dp), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator()
                }
            } else {
                val filteredContacts = loadedContacts.filter {
                    contactQuery.isBlank() ||
                        it.displayName.contains(contactQuery, true) ||
                        it.phoneNumber.contains(contactQuery, true)
                }
                LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    if (filteredContacts.isEmpty()) {
                        item { Text("No matching contacts found.") }
                    }
                    items(filteredContacts, key = { "${it.displayName}:${it.phoneNumber}" }) { c ->
                        Card(Modifier.fillMaxWidth()) {
                            Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                                Column(Modifier.weight(1f)) {
                                    Text(c.displayName, style = MaterialTheme.typography.titleSmall)
                                    Text(c.phoneNumber, style = MaterialTheme.typography.bodySmall)
                                }
                                Button(onClick = {
                                    val kind = if (isWa) "WHATSAPP" else "PHONE"
                                    scope.launch {
                                        val res = BannedPeopleManager(app).addPerson(kind, c.displayName, c.phoneNumber)
                                        res.fold(
                                            onSuccess = {
                                                pickingContacts = false
                                                notice = "Banned ${it.displayName} (${if (isWa) "WhatsApp" else "Phone"})."
                                            },
                                            onFailure = { notice = it.message ?: "Could not ban contact." }
                                        )
                                    }
                                }) { Text("Ban") }
                            }
                        }
                    }
                }
            }
        } else if (tab in 0..1) {
            val isWa = tab == 1
            val kind = if (isWa) "WHATSAPP" else "PHONE"
            val filtered = people.filter { it.kind == kind }

            Button(
                onClick = { openPicker(isWa) },
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(12.dp)
            ) {
                Text(if (isWa) "+ Choose from WhatsApp Contacts" else "+ Choose from Phone Contacts")
            }

            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = manualInput,
                    onValueChange = { manualInput = it.take(60) },
                    label = { Text(if (isWa) "Exact contact name or full number" else "Full phone number") },
                    singleLine = true,
                    modifier = Modifier.weight(1f)
                )
                FilledTonalButton(enabled = manualInput.isNotBlank(), onClick = {
                    val value = manualInput
                    scope.launch {
                        val res = BannedPeopleManager(app).addPerson(kind, value, value)
                        res.fold(
                            onSuccess = {
                                manualInput = ""
                                notice = "Banned ${it.displayName}."
                            },
                            onFailure = { notice = it.message ?: "Could not add." }
                        )
                    }
                }) { Text("Add") }
            }

            LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (filtered.isEmpty()) {
                    item {
                        Card(Modifier.fillMaxWidth()) {
                            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Text(
                                    if (isWa) "No banned WhatsApp contacts yet" else "No banned Phone numbers yet",
                                    style = MaterialTheme.typography.titleSmall
                                )
                                Text(
                                    "Choose a contact or enter a full number. Quiet Guard acts when it can verify the identity and the required controls are available.",
                                    style = MaterialTheme.typography.bodySmall
                                )
                            }
                        }
                    }
                }
                items(filtered, key = { it.id }) { person ->
                    Card(Modifier.fillMaxWidth(), shape = RoundedCornerShape(14.dp)) {
                        Row(Modifier.padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                Text(if (privacy) "Blocked contact" else person.displayName, style = MaterialTheme.typography.titleMedium)
                                if (!privacy && person.identifier != person.displayName) {
                                    Text(person.identifier, style = MaterialTheme.typography.bodySmall)
                                }
                                if (!person.enabled) Text("Paused · review before enabling", style = MaterialTheme.typography.bodySmall)
                            }
                            if (!person.enabled && !privacy) TextButton(onClick = { dataChange = DataChange("Enable Quiet Guard entry?",
                                "Apply the current Quiet Guard controls to ${person.displayName}.", "Enable entry") {
                                    dao.setBannedPersonEnabled(person.id, true)
                                } }) { Text("Enable") }
                            TextButton(onClick = { dataChange = DataChange("Remove Quiet Guard entry?",
                                "Unban this saved person. Previous Quiet Guard activity is retained.", "Unban") { dao.deleteBannedPerson(person.id) } }) {
                                Text("Unban")
                            }
                        }
                    }
                }
            }
        } else {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Intercepted Calls & Muted Messages", Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
                if (records.isNotEmpty()) {
                    TextButton(onClick = { dataChange = DataChange("Clear Quiet Guard activity?",
                        "Remove recorded Quiet Guard calls and messages. Blocked entries stay active.", "Clear activity") { dao.clearBannedCallRecords() } }) { Text("Clear") }
                }
            }
            LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (records.isEmpty()) {
                    item { Text("No banned call or message activity recorded yet.") }
                }
                items(records, key = { it.id }) { rec ->
                    Card(Modifier.fillMaxWidth(), shape = RoundedCornerShape(14.dp)) {
                        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text(if (privacy) rec.source else "${rec.source} · ${rec.personLabel}", style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
                            Text(if (privacy) "Quiet Guard activity" else rec.actionTaken, style = MaterialTheme.typography.bodyMedium)
                            val dur = if (rec.durationSec > 0) " · ${rec.durationSec}s" else ""
                            val whenText = DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date(rec.createdAt))
                            Text(if (privacy) whenText else "${rec.identifier}$dur · $whenText", style = MaterialTheme.typography.labelSmall)
                            TextButton(onClick = { dataChange = DataChange("Delete Quiet Guard record?",
                                "Remove this activity record. Its configured rule is retained.", "Delete record") { dao.deleteBannedCallRecord(rec.id) } }) { Text("Delete") }
                        }
                    }
                }
            }
        }
    }
}
