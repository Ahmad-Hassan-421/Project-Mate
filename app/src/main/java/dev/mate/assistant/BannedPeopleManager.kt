package dev.mate.assistant

import android.Manifest
import android.app.Notification
import android.app.NotificationManager
import android.app.RemoteInput
import android.app.role.RoleManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioManager
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.service.notification.NotificationListenerService
import android.telephony.SmsManager
import android.telephony.PhoneNumberUtils
import android.telephony.TelephonyManager
import dev.mate.commands.AgentCommand
import dev.mate.commands.CommunicationPolicy
import dev.mate.commands.QuietGuardIdentity
import dev.mate.commands.Reply
import dev.mate.tools.JsonCodec
import kotlinx.coroutines.*
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

internal object CallPermissionHelper {
    val requiredPhonePermissions: Array<String>
        get() = buildList {
            add(Manifest.permission.READ_PHONE_STATE)
            add(Manifest.permission.READ_CALL_LOG)
        }.toTypedArray()

    fun hasPhonePermissions(context: Context): Boolean = requiredPhonePermissions.all { perm ->
        context.checkSelfPermission(perm) == PackageManager.PERMISSION_GRANTED
    }

    fun hasSmsPermission(context: Context): Boolean =
        context.checkSelfPermission(Manifest.permission.SEND_SMS) == PackageManager.PERMISSION_GRANTED

    fun hasCallScreeningRole(context: Context): Boolean {
        if (Build.VERSION.SDK_INT < 29) return false
        val rm = context.getSystemService(RoleManager::class.java) ?: return false
        return rm.isRoleHeld(RoleManager.ROLE_CALL_SCREENING)
    }

    fun hasNotificationAccess(context: Context): Boolean {
        if (MateNotificationListener.active != null) return true
        val enabled = android.provider.Settings.Secure.getString(context.contentResolver, "enabled_notification_listeners").orEmpty()
        return enabled.split(':').any { it.startsWith("${context.packageName}/") }
    }

    fun hasNotificationPolicyAccess(context: Context): Boolean =
        context.getSystemService(NotificationManager::class.java)?.isNotificationPolicyAccessGranted == true
}

internal class BannedPeopleManager(private val app: MateApp) {
    private val dao get() = app.tasksStore.tasks()

    companion object {
        const val BAN_PHRASE = "You were banned, try again later"
        const val WHATSAPP_NOTICE = "I’m unavailable right now. Please try again later."

    }

    internal fun exactPhoneKey(raw: String?): String? {
        val dialable = QuietGuardIdentity.dialable(raw.orEmpty()) ?: return null
        val telecom = app.getSystemService(TelephonyManager::class.java)
        val country = runCatching { telecom?.simCountryIso.orEmpty() }.getOrDefault("").uppercase(Locale.ROOT)
        val normalized = if (country.length == 2) PhoneNumberUtils.formatNumberToE164(dialable, country) else null
        return normalized ?: dialable
    }

    suspend fun findBannedPhone(incomingNumber: String?): BannedPersonEntity? = QuietGuardIdentity.byNumber(
        exactPhoneKey(incomingNumber), dao.allBannedPeople().filter { it.enabled && it.kind == "PHONE" }
    ) { exactPhoneKey(it.identifier) }

    suspend fun findBannedWhatsApp(senderOrNumber: String?, observedNumber: String? = null): BannedPersonEntity? {
        if (senderOrNumber.isNullOrBlank() && observedNumber.isNullOrBlank()) return null
        val entries = dao.allBannedPeople().filter { it.enabled && it.kind == "WHATSAPP" }
        val exactNumber = exactPhoneKey(observedNumber ?: senderOrNumber)
        if (!observedNumber.isNullOrBlank() || exactNumber != null) {
            return QuietGuardIdentity.byNumber(exactNumber, entries) { exactPhoneKey(it.identifier) }
        }
        val label = senderOrNumber.orEmpty()
        val normalizedLabel = CommunicationPolicy.recipientKey(label)
        if (entries.none { CommunicationPolicy.recipientKey(it.displayName) == normalizedLabel }) return null
        val contacts = ContactPickerRepository.loadWhatsAppContacts(app)
        if (contacts.size >= 400) return null
        val matches = contacts.filter { CommunicationPolicy.recipientKey(it.displayName) == normalizedLabel }
        val contactNumbers = matches.mapNotNull { exactPhoneKey(it.phoneNumber) }.toSet()
        if (matches.size != 1) return null
        return QuietGuardIdentity.byVerifiedLabel(label, entries, contactNumbers, BannedPersonEntity::displayName) {
            exactPhoneKey(it.identifier)
        }
    }

    suspend fun addPerson(kind: String, displayName: String, identifier: String): Result<BannedPersonEntity> {
        val upperKind = kind.uppercase(Locale.ROOT)
        if (upperKind !in setOf("PHONE", "WHATSAPP")) return Result.failure(IllegalArgumentException("Choose Phone or WhatsApp."))
        var cleanId = identifier.trim()
        if (cleanId.isBlank()) return Result.failure(IllegalArgumentException("Enter a name or phone number."))
        var resolvedName = displayName.trim().ifBlank { cleanId }

        if (ContactPickerRepository.hasContactsPermission(app)) {
            if (upperKind == "PHONE" && exactPhoneKey(cleanId) == null) {
                val contacts = ContactPickerRepository.loadPhoneContacts(app)
                val match = CommunicationPolicy.exactRecipients(cleanId, contacts.map { it.displayName })
                    .singleOrNull()?.let(contacts::get)
                if (match != null) {
                    resolvedName = match.displayName
                    cleanId = match.phoneNumber
                }
            } else if (upperKind == "WHATSAPP" && exactPhoneKey(cleanId) == null) {
                val contacts = ContactPickerRepository.loadWhatsAppContacts(app)
                val matches = CommunicationPolicy.exactRecipients(cleanId, contacts.map { it.displayName })
                if (matches.size > 1) return Result.failure(IllegalArgumentException("Choose the exact WhatsApp contact from the list."))
                val match = matches
                    .singleOrNull()?.let(contacts::get)
                if (match != null) {
                    resolvedName = match.displayName
                    if (match.phoneNumber.isNotBlank()) cleanId = match.phoneNumber
                }
            } else if (resolvedName == cleanId && cleanId.any(Char::isDigit)) {
                val digits = exactPhoneKey(cleanId)
                val contact = ContactPickerRepository.loadPhoneContacts(app)
                    .singleOrNull { digits != null && exactPhoneKey(it.phoneNumber) == digits }
                if (contact != null) resolvedName = contact.displayName
            }
        }

        val norm = if (upperKind == "PHONE") {
            exactPhoneKey(cleanId) ?: return Result.failure(IllegalArgumentException("Enter a full phone number or select the exact contact."))
        } else {
            exactPhoneKey(cleanId) ?: return Result.failure(IllegalArgumentException("Choose a WhatsApp contact or enter their full number."))
        }
        val existing = dao.allBannedPeople().firstOrNull {
            it.kind == upperKind && exactPhoneKey(it.identifier) == norm
        }
        if (existing != null) return Result.success(existing)
        val entity = BannedPersonEntity(
            kind = upperKind,
            displayName = resolvedName,
            identifier = cleanId,
            normalizedKey = norm
        )
        val id = dao.insertBannedPerson(entity)
        app.autonomy.recordAudit(
            toolId = "guard.ban",
            actionSummary = "Banned $resolvedName ($upperKind)",
            riskTier = "T2",
            policyDecision = "AUTO_ALLOW",
            outcomeStatus = "Completed",
            undoPayloadJson = JsonCodec.encode(
                mapOf("undoKind" to "ban_add", "banId" to id, "displayName" to resolvedName)
            )
        )
        return Result.success(entity.copy(id = id))
    }

    suspend fun removePerson(id: Long) {
        val existing = dao.allBannedPeople().firstOrNull { it.id == id }
        dao.deleteBannedPerson(id)
        if (existing != null) {
            app.autonomy.recordAudit(
                toolId = "guard.ban",
                actionSummary = "Unbanned ${existing.displayName} (${existing.kind})",
                riskTier = "T2",
                policyDecision = "AUTO_ALLOW",
                outcomeStatus = "Completed",
                undoPayloadJson = JsonCodec.encode(
                    mapOf(
                        "undoKind" to "ban_remove",
                        "kind" to existing.kind,
                        "displayName" to existing.displayName,
                        "identifier" to existing.identifier,
                        "normalizedKey" to existing.normalizedKey,
                        "muteMessages" to existing.muteMessages,
                        "autoAnswer" to existing.autoAnswer,
                        "enabled" to existing.enabled
                    )
                )
            )
        }
    }

    suspend fun handleCommand(command: AgentCommand.Ban): Reply {
        return when (command.action) {
            "list" -> {
                val all = dao.allBannedPeople()
                if (all.isEmpty()) Reply("No one is in Banned People.")
                else Reply("Banned People: " + all.joinToString(", ") { "${it.displayName} (${it.kind})" } + ".")
            }
            "records" -> {
                val records = mutableListOf<String>()
                // Query latest via helper DAO method
                val db = app.tasksStore.openHelper.readableDatabase
                db.query("SELECT source, personLabel, actionTaken FROM banned_call_records ORDER BY createdAt DESC LIMIT 5").use { c ->
                    while (c.moveToNext()) {
                        records += "${c.getString(0)} · ${c.getString(1)}: ${c.getString(2)}"
                    }
                }
                if (records.isEmpty()) Reply("No banned call or message records yet.")
                else Reply(records.joinToString(". ") + ".")
            }
            "add" -> {
                val target = command.target.trim()
                if (command.kind.equals("all", true)) {
                    val waRes = addPerson("WHATSAPP", target, target)
                    val phoneRes = addPerson("PHONE", target, target)
                    val addedKinds = buildList {
                        if (phoneRes.isSuccess) add("Phone")
                        if (waRes.isSuccess) add("WhatsApp")
                    }
                    return if (addedKinds.isNotEmpty()) {
                        val name = phoneRes.getOrNull()?.displayName ?: waRes.getOrNull()?.displayName ?: target
                        Reply("Added $name to Banned (${addedKinds.joinToString(" & ")}).")
                    } else {
                        Reply(waRes.exceptionOrNull()?.message ?: phoneRes.exceptionOrNull()?.message ?: "Could not ban target.", false)
                    }
                }
                val needsPerms = !CallPermissionHelper.hasPhonePermissions(app) ||
                    (command.kind.equals("whatsapp", true) && !CallPermissionHelper.hasNotificationAccess(app))
                val res = addPerson(command.kind, target, target)
                res.fold(
                    onSuccess = { person ->
                        val suffix = if (needsPerms) " Open Banned People in Mate to grant call/notification access." else ""
                        Reply("Added ${person.displayName} to Banned ${person.kind.lowercase().replaceFirstChar { it.uppercase() }}.$suffix")
                    },
                    onFailure = { Reply(it.message ?: "Could not ban target.", false) }
                )
            }
            "remove" -> {
                val rawTarget = command.target.trim()
                val key = CommunicationPolicy.recipientKey(rawTarget)
                val phoneKey = exactPhoneKey(rawTarget)
                val scoped = dao.allBannedPeople().filter { command.kind == "all" || it.kind.equals(command.kind, true) }
                val matches = scoped.filter {
                    if (phoneKey != null) exactPhoneKey(it.identifier) == phoneKey
                    else CommunicationPolicy.recipientKey(it.displayName) == key
                }
                if (matches.size > 1 && (command.kind != "all" || matches.map { exactPhoneKey(it.identifier) }.distinct().size != 1)) {
                    return Reply("More than one entry matches. Choose the exact number.", false)
                }
                if (matches.isEmpty()) return Reply("No matching banned entry found for “$rawTarget”.", false)
                matches.forEach { removePerson(it.id) }
                val label = matches.first().displayName
                Reply("Removed $label from Banned (${matches.joinToString(" & ") { it.kind.lowercase().replaceFirstChar { c -> c.uppercase() } }}).")
            }
            else -> Reply("Unsupported ban command.", false)
        }
    }
}

/** Records the actions Android accepted and manages optional follow-up notices. */
internal object BannedCallResponder {
    private const val REPLY_COOLDOWN_MS = 60_000L
    private const val CALL_EVENT_COOLDOWN_MS = 4_000L
    private val lastReplyAt = ConcurrentHashMap<String, Long>()
    private val lastEventAt = ConcurrentHashMap<String, Long>()
    private val silenceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var restoreJob: Job? = null

    private fun reserve(history: ConcurrentHashMap<String, Long>, key: String, interval: Long): Boolean {
        val now = SystemClock.elapsedRealtime()
        if (history.size >= 256) history.entries.removeIf { now - it.value >= interval }
        var claimed = false
        history.compute(key) { _, prior ->
            if (prior == null || now - prior >= interval) {
                claimed = true
                now
            } else prior
        }
        return claimed
    }

    fun shouldHandleCallEvent(key: String): Boolean = reserve(lastEventAt, key, CALL_EVENT_COOLDOWN_MS)
    fun releaseCallEvent(key: String) { lastEventAt.remove(key) }

    suspend fun record(app: MateApp, source: String, person: BannedPersonEntity, outcome: String) {
        if (!app.preferences.quietGuardEnabled(QuietGuardControl.RECORDS) || app.preferences.privacyMode) return
        app.tasksStore.tasks().insertBannedCallRecord(BannedCallRecordEntity(
            source = source, personLabel = person.displayName, identifier = person.identifier, actionTaken = outcome
        ))
    }

    fun suppressVibrationTemporarily(app: MateApp, durationMs: Long = 3200L): String? {
        if (!CallPermissionHelper.hasNotificationPolicyAccess(app)) return null
        val ringer = app.preferences.quietGuardEnabled(QuietGuardControl.RINGER)
        val dnd = app.preferences.quietGuardEnabled(QuietGuardControl.DND)
        if (!ringer && !dnd) return null
        val lease = app.getSharedPreferences("quiet_guard_audio", Context.MODE_PRIVATE)
        val audio = app.getSystemService(AudioManager::class.java)
        val policy = app.getSystemService(NotificationManager::class.java)
        val priorRinger = audio?.ringerMode
        val priorFilter = policy?.currentInterruptionFilter
        val changeRinger = !lease.contains("ringer") && ringer && priorRinger != null && priorRinger != AudioManager.RINGER_MODE_SILENT
        val changeDnd = !lease.contains("dnd") && dnd && priorFilter != null &&
            priorFilter != NotificationManager.INTERRUPTION_FILTER_NONE
        if (changeRinger || changeDnd) {
            val edit = lease.edit()
            if (changeRinger && priorRinger != null) edit.putInt("ringer", priorRinger)
            if (changeDnd && priorFilter != null) edit.putInt("dnd", priorFilter)
            if (!edit.commit()) return null
            if (changeRinger) {
                runCatching { audio?.ringerMode = AudioManager.RINGER_MODE_SILENT }
                if (!dnd && priorFilter != null && policy.currentInterruptionFilter != priorFilter) {
                    runCatching { policy.setInterruptionFilter(priorFilter) }
                }
            }
            if (changeDnd) {
                runCatching { policy?.setInterruptionFilter(NotificationManager.INTERRUPTION_FILTER_NONE) }
            }
        }
        restoreJob?.cancel()
        restoreJob = silenceScope.launch {
            delay(durationMs.coerceAtMost(5000))
            restoreAudio(app)
        }
        return when {
            changeRinger && audio?.ringerMode == AudioManager.RINGER_MODE_SILENT -> "Device ringer observed silent."
            changeDnd && policy?.currentInterruptionFilter == NotificationManager.INTERRUPTION_FILTER_NONE -> "Do Not Disturb active."
            changeRinger || changeDnd -> "Audio change requested. Outcome unverified."
            else -> null
        }
    }

    fun restoreAudio(app: MateApp) {
        if (!CallPermissionHelper.hasNotificationPolicyAccess(app)) return
        val lease = app.getSharedPreferences("quiet_guard_audio", Context.MODE_PRIVATE)
        val audio = app.getSystemService(AudioManager::class.java)
        val policy = app.getSystemService(NotificationManager::class.java)
        val priorRinger = lease.getInt("ringer", -1)
        val priorFilter = lease.getInt("dnd", -1)
        // A different current value is a user or system change, so leave it in place.
        if (policy != null && QuietGuardIdentity.canRestoreAudio(priorFilter, policy.currentInterruptionFilter, NotificationManager.INTERRUPTION_FILTER_NONE)) {
            runCatching { policy.setInterruptionFilter(priorFilter) }
        }
        if (audio != null && QuietGuardIdentity.canRestoreAudio(priorRinger, audio.ringerMode, AudioManager.RINGER_MODE_SILENT)) {
            runCatching { audio.ringerMode = priorRinger }
        }
        lease.edit().remove("ringer").remove("dnd").apply()
    }

    suspend fun sendSmsNotice(app: MateApp, number: String): Boolean {
        if (!app.preferences.quietGuardEnabled(QuietGuardControl.SMS_NOTICE) || app.preferences.privacyMode ||
            !CallPermissionHelper.hasSmsPermission(app)) return false
        val dialable = QuietGuardIdentity.dialable(number) ?: return false
        val key = BannedPeopleManager(app).exactPhoneKey(dialable) ?: return false
        if (!reserve(lastReplyAt, "sms:$key", REPLY_COOLDOWN_MS)) return false
        return withContext(Dispatchers.IO) {
            if (!app.preferences.quietGuardEnabled(QuietGuardControl.SMS_NOTICE) || app.preferences.privacyMode) {
                return@withContext false
            }
            runCatching {
                val manager = if (Build.VERSION.SDK_INT >= 31) app.getSystemService(SmsManager::class.java)
                else @Suppress("DEPRECATION") SmsManager.getDefault()
                manager?.sendTextMessage(dialable, null, BannedPeopleManager.BAN_PHRASE, null, null)
                manager != null
            }.getOrDefault(false)
        }
    }

    suspend fun tryReplyViaWhatsAppNotification(listener: MateNotificationListener, person: BannedPersonEntity): Boolean {
        val app = listener.applicationContext as MateApp
        if (!app.preferences.quietGuardEnabled(QuietGuardControl.WHATSAPP_NOTICE) || app.preferences.privacyMode) return false
        val manager = BannedPeopleManager(app)
        val notifications = runCatching { listener.activeNotifications.orEmpty().toList() }.getOrDefault(emptyList())
        val matches = mutableListOf<android.service.notification.StatusBarNotification>()
        for (sbn in notifications) {
            val notification = sbn.notification
            if (sbn.packageName !in setOf("com.whatsapp", "com.whatsapp.w4b") ||
                notification.category != Notification.CATEGORY_MESSAGE || MateNotificationListener.isGroupNotification(notification)) continue
            val title = notification.extras?.getCharSequence(Notification.EXTRA_TITLE)?.toString().orEmpty()
            if (manager.findBannedWhatsApp(title, MateNotificationListener.exactNotificationNumber(notification))?.id == person.id) {
                matches += sbn
            }
        }
        val chosen = matches.singleOrNull() ?: return false
        val action = chosen.notification.actions.orEmpty().singleOrNull {
            it.remoteInputs?.count { input -> input.allowFreeFormInput } == 1
        } ?: return false
        val input = action.remoteInputs?.singleOrNull { it.allowFreeFormInput } ?: return false
        if (!reserve(lastReplyAt, "wa:${person.id}", REPLY_COOLDOWN_MS)) return false
        val fillIn = Intent()
        val results = Bundle().apply { putCharSequence(input.resultKey, BannedPeopleManager.WHATSAPP_NOTICE) }
        RemoteInput.addResultsToIntent(arrayOf(input), fillIn, results)
        if (!app.preferences.quietGuardEnabled(QuietGuardControl.WHATSAPP_NOTICE) ||
            app.preferences.privacyMode || listener.activeNotifications.orEmpty().none {
                it.key == chosen.key && it.postTime == chosen.postTime
            }) return false
        return runCatching {
            action.actionIntent.send(listener, 0, fillIn)
        }.isSuccess
    }
}
