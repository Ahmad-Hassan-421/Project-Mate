package dev.mate.assistant

import android.Manifest
import android.app.role.RoleManager
import android.content.Intent
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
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

    var tab by remember { mutableStateOf(0) } // 0 = Phone, 1 = WhatsApp, 2 = Records
    var manualInput by remember { mutableStateOf("") }
    var notice by remember { mutableStateOf("") }
    var pickingContacts by remember { mutableStateOf(false) }
    var contactsLoading by remember { mutableStateOf(false) }
    var contactQuery by remember { mutableStateOf("") }
    var loadedContacts by remember { mutableStateOf<List<PickableContact>>(emptyList()) }
    var permTick by remember { mutableStateOf(0) }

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
    val allReady = phoneGranted && contactsGranted && screeningGranted && notifGranted && dndPolicyGranted

    val phonePermLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        permTick++
        notice = if (CallPermissionHelper.hasPhonePermissions(context)) "Call permissions granted."
        else "Call permissions are required to detect and block banned calls."
    }
    val smsPermLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        permTick++
        notice = if (granted) "Auto-SMS notice enabled for blocked Phone calls."
        else "Banned calls will still be blocked silently without sending SMS."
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
        // Permissions Card (compact when all granted)
        Surface(
            color = if (allReady) MaterialTheme.colorScheme.primary.copy(alpha = 0.12f) else MaterialTheme.colorScheme.surfaceVariant,
            shape = RoundedCornerShape(14.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            if (allReady) {
                Row(Modifier.padding(horizontal = 14.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        if (smsGranted) "All Phone & WhatsApp protections active" else "Silent blocking active · Allow SMS to auto-text",
                        Modifier.weight(1f),
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.primary
                    )
                    if (!smsGranted) {
                        TextButton(onClick = { smsPermLauncher.launch(Manifest.permission.SEND_SMS) }) {
                            Text("Allow SMS")
                        }
                    }
                }
            } else {
                Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("Permissions needed for automatic blocking", style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        if (!phoneGranted) {
                            FilledTonalButton(onClick = { phonePermLauncher.launch(CallPermissionHelper.requiredPhonePermissions) }) {
                                Text("Call access")
                            }
                        }
                        if (!contactsGranted) {
                            FilledTonalButton(onClick = { contactsPermLauncher.launch(Manifest.permission.READ_CONTACTS) }) {
                                Text("Contacts")
                            }
                        }
                    }
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        if (!screeningGranted && Build.VERSION.SDK_INT >= 29) {
                            OutlinedButton(onClick = {
                                val rm = context.getSystemService(RoleManager::class.java)
                                if (rm != null && rm.isRoleAvailable(RoleManager.ROLE_CALL_SCREENING)) {
                                    roleLauncher.launch(rm.createRequestRoleIntent(RoleManager.ROLE_CALL_SCREENING))
                                }
                            }) { Text("Call screening") }
                        }
                        if (!notifGranted) {
                            OutlinedButton(onClick = {
                                runCatching { context.startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)) }
                            }) { Text("Notification mute") }
                        }
                    }
                    if (!dndPolicyGranted) {
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            OutlinedButton(onClick = {
                                runCatching { context.startActivity(Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS)) }
                            }) { Text("Mute call vibration") }
                        }
                    }
                }
            }
        }

        // Clean 3-pill selector
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf("Phone", "WhatsApp", "Records (${records.size})").forEachIndexed { idx, label ->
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

        if (pickingContacts && tab in 0..1) {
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
                    label = { Text(if (isWa) "Or type WhatsApp name / number" else "Or type phone number") },
                    singleLine = true,
                    modifier = Modifier.weight(1f)
                )
                FilledTonalButton(enabled = manualInput.isNotBlank(), onClick = {
                    if (!isWa && !phoneGranted) {
                        phonePermLauncher.launch(CallPermissionHelper.requiredPhonePermissions)
                        return@FilledTonalButton
                    }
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
                                    "Pick a contact above. When they call, Mate silently blocks it in the background with no pop-up, mutes their messages, and logs it in Records.",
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
                                Text(person.displayName, style = MaterialTheme.typography.titleMedium)
                                if (person.identifier != person.displayName) {
                                    Text(person.identifier, style = MaterialTheme.typography.bodySmall)
                                }
                                Text("Silent background block + message mute", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
                            }
                            TextButton(onClick = { scope.launch { dao.deleteBannedPerson(person.id) } }) {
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
                    TextButton(onClick = { scope.launch { dao.clearBannedCallRecords() } }) { Text("Clear") }
                }
            }
            LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (records.isEmpty()) {
                    item { Text("No banned call or message activity recorded yet.") }
                }
                items(records, key = { it.id }) { rec ->
                    Card(Modifier.fillMaxWidth(), shape = RoundedCornerShape(14.dp)) {
                        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text("${rec.source} · ${rec.personLabel}", style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
                            Text(rec.actionTaken, style = MaterialTheme.typography.bodyMedium)
                            val dur = if (rec.durationSec > 0) " · ${rec.durationSec}s" else ""
                            val whenText = DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date(rec.createdAt))
                            Text("${rec.identifier}$dur · $whenText", style = MaterialTheme.typography.labelSmall)
                        }
                    }
                }
            }
        }
    }
}
