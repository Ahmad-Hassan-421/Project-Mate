package dev.mate.assistant

import android.Manifest
import android.app.ActivityOptions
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
import dev.mate.commands.AgentCommand
import dev.mate.commands.CommunicationPolicy
import dev.mate.commands.Reply
import dev.mate.tools.JsonCodec
import kotlinx.coroutines.*
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

internal object CallPermissionHelper {
    val requiredPhonePermissions: Array<String>
        get() = buildList {
            add(Manifest.permission.READ_PHONE_STATE)
            add(Manifest.permission.ANSWER_PHONE_CALLS)
            add(Manifest.permission.READ_CALL_LOG)
            if (Build.VERSION.SDK_INT >= 33) add(Manifest.permission.POST_NOTIFICATIONS)
        }.toTypedArray()

    fun hasPhonePermissions(context: Context): Boolean = requiredPhonePermissions.all { perm ->
        context.checkSelfPermission(perm) == PackageManager.PERMISSION_GRANTED
    }

    fun hasSmsPermission(context: Context): Boolean =
        context.checkSelfPermission(Manifest.permission.SEND_SMS) == PackageManager.PERMISSION_GRANTED

    fun hasCallScreeningRole(context: Context): Boolean {
        if (Build.VERSION.SDK_INT < 29) return true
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
        const val WHATSAPP_MUTED_PHRASE = "Your call was muted, try again later"

        fun normalizePhoneKey(raw: String): String = CommunicationPolicy.normalizePhoneKey(raw)

        fun normalizeWhatsAppKey(raw: String): String = CommunicationPolicy.normalizeWhatsAppKey(raw)
    }

    suspend fun findBannedPhone(incomingNumber: String?): BannedPersonEntity? {
        if (incomingNumber.isNullOrBlank()) return null
        val key = normalizePhoneKey(incomingNumber)
        val nameKey = CommunicationPolicy.recipientKey(incomingNumber)
        if (key.length < 4 && nameKey.isBlank()) return null
        return dao.allBannedPeople().firstOrNull {
            it.kind == "PHONE" && (
                (key.length >= 4 && (it.normalizedKey == key ||
                    (it.normalizedKey.length >= 7 && key.endsWith(it.normalizedKey)) ||
                    (key.length >= 7 && it.normalizedKey.endsWith(key)))) ||
                    (nameKey.isNotBlank() && CommunicationPolicy.recipientKey(it.displayName) == nameKey)
                )
        }
    }

    suspend fun findBannedWhatsApp(senderOrNumber: String?): BannedPersonEntity? {
        if (senderOrNumber.isNullOrBlank()) return null
        val nameKey = CommunicationPolicy.recipientKey(senderOrNumber)
        val phoneKey = normalizePhoneKey(senderOrNumber)
        return dao.allBannedPeople().firstOrNull { person ->
            if (person.kind != "WHATSAPP") return@firstOrNull false
            val savedNameKey = CommunicationPolicy.recipientKey(person.displayName)
            val savedIdDigits = normalizePhoneKey(person.identifier)
            (nameKey.isNotBlank() && (person.normalizedKey == nameKey || savedNameKey == nameKey ||
                (savedNameKey.length >= 3 && nameKey.contains(savedNameKey)))) ||
                (phoneKey.length >= 7 && (person.normalizedKey == phoneKey || savedIdDigits == phoneKey))
        }
    }

    suspend fun addPerson(kind: String, displayName: String, identifier: String): Result<BannedPersonEntity> {
        val upperKind = kind.uppercase(Locale.ROOT)
        var cleanId = identifier.trim()
        if (cleanId.isBlank()) return Result.failure(IllegalArgumentException("Enter a name or phone number."))
        var resolvedName = displayName.trim().ifBlank { cleanId }

        if (ContactPickerRepository.hasContactsPermission(app)) {
            if (upperKind == "PHONE" && normalizePhoneKey(cleanId).length < 4) {
                val contacts = ContactPickerRepository.loadPhoneContacts(app)
                val match = CommunicationPolicy.matchingRecipients(cleanId, contacts.map { it.displayName })
                    .singleOrNull()?.let(contacts::get)
                if (match != null) {
                    resolvedName = match.displayName
                    cleanId = match.phoneNumber
                }
            } else if (upperKind == "WHATSAPP" && normalizePhoneKey(cleanId).length < 4) {
                val contacts = ContactPickerRepository.loadWhatsAppContacts(app)
                val match = CommunicationPolicy.matchingRecipients(cleanId, contacts.map { it.displayName })
                    .singleOrNull()?.let(contacts::get)
                if (match != null) {
                    resolvedName = match.displayName
                    if (match.phoneNumber.isNotBlank()) cleanId = match.phoneNumber
                }
            } else if (resolvedName == cleanId && cleanId.any(Char::isDigit)) {
                val digits = normalizePhoneKey(cleanId)
                val contact = ContactPickerRepository.loadPhoneContacts(app)
                    .firstOrNull { normalizePhoneKey(it.phoneNumber) == digits }
                if (contact != null) resolvedName = contact.displayName
            }
        }

        val norm = if (upperKind == "PHONE") {
            val k = normalizePhoneKey(cleanId)
            if (k.length < 4) return Result.failure(IllegalArgumentException("Enter a valid phone number or select a contact."))
            k
        } else {
            val k = normalizeWhatsAppKey(cleanId)
            if (k.isBlank()) return Result.failure(IllegalArgumentException("Enter a WhatsApp name or number."))
            k
        }
        val existing = dao.allBannedPeople().firstOrNull {
            it.kind == upperKind && (it.normalizedKey == norm ||
                CommunicationPolicy.recipientKey(it.displayName) == CommunicationPolicy.recipientKey(resolvedName))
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
                        "normalizedKey" to existing.normalizedKey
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
                val key = rawTarget.lowercase(Locale.ROOT)
                val phoneDigits = normalizePhoneKey(rawTarget)
                val scoped = dao.allBannedPeople().filter { command.kind == "all" || it.kind.equals(command.kind, true) }
                val exactOrContains = scoped.filter {
                    it.displayName.equals(key, true) ||
                        it.identifier.equals(rawTarget, true) ||
                        (phoneDigits.length >= 7 && (it.normalizedKey == phoneDigits || normalizePhoneKey(it.identifier) == phoneDigits))
                }
                val matches = exactOrContains.ifEmpty {
                    val idx = CommunicationPolicy.matchingRecipients(rawTarget, scoped.map { it.displayName })
                    idx.map(scoped::get)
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

/**
 * Handles silent background call rejection follow-ups (SMS or active-notification RemoteInput)
 * with zero local TTS audio playback and zero foreground UI pop-ups.
 */
internal object BannedCallResponder {
    private const val REPLY_COOLDOWN_MS = 60_000L
    private const val CALL_EVENT_COOLDOWN_MS = 4_000L
    private val lastReplyAt = ConcurrentHashMap<String, Long>()
    private val lastEventAt = ConcurrentHashMap<String, Long>()
    private val silenceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var silenceRestoreJob: Job? = null
    @Volatile private var suppressUntilMs = 0L
    private var savedRingerMode: Int? = null
    private var savedListenerFilter: Int? = null
    private var savedPolicyFilter: Int? = null

    /**
     * Temporarily suppresses ringer, notification, and call vibration while rejecting a banned call
     * (including trailing missed-call alerts), then restores the exact prior device mode.
     */
    fun suppressVibrationTemporarily(app: MateApp, durationMs: Long = 3200L) {
        val now = SystemClock.elapsedRealtime()
        suppressUntilMs = maxOf(suppressUntilMs, now + durationMs)
        val audio = app.getSystemService(AudioManager::class.java)
        val nm = app.getSystemService(NotificationManager::class.java)
        val listener = MateNotificationListener.active

        if (silenceRestoreJob?.isActive != true) {
            if (nm?.isNotificationPolicyAccessGranted == true) {
                savedRingerMode = runCatching { audio?.ringerMode }.getOrNull()
                savedPolicyFilter = runCatching { nm.currentInterruptionFilter }.getOrNull()
            } else {
                savedRingerMode = null
                savedPolicyFilter = null
            }
            savedListenerFilter = listener?.let { runCatching { it.currentInterruptionFilter }.getOrNull() }
        }

        if (nm?.isNotificationPolicyAccessGranted == true) {
            runCatching { audio?.ringerMode = AudioManager.RINGER_MODE_SILENT }
            runCatching { nm.setInterruptionFilter(NotificationManager.INTERRUPTION_FILTER_NONE) }
        }
        listener?.applyTemporarySilence(enable = true, restoreFilter = savedListenerFilter)

        if (silenceRestoreJob?.isActive == true) return
        silenceRestoreJob = silenceScope.launch {
            try {
                while (SystemClock.elapsedRealtime() < suppressUntilMs) {
                    val wait = (suppressUntilMs - SystemClock.elapsedRealtime()).coerceAtLeast(100L)
                    delay(wait)
                }
            } finally {
                val activeListener = MateNotificationListener.active
                activeListener?.applyTemporarySilence(enable = false, restoreFilter = savedListenerFilter)
                if (nm?.isNotificationPolicyAccessGranted == true) {
                    savedPolicyFilter?.let { prev -> runCatching { nm.setInterruptionFilter(prev) } }
                    savedRingerMode?.let { mode -> runCatching { audio?.ringerMode = mode } }
                }
                savedRingerMode = null
                savedPolicyFilter = null
                savedListenerFilter = null
            }
        }
    }

    fun shouldHandleCallEvent(dedupeKey: String): Boolean {
        val now = SystemClock.elapsedRealtime()
        val prev = lastEventAt[dedupeKey] ?: 0L
        if (now - prev < CALL_EVENT_COOLDOWN_MS) return false
        lastEventAt[dedupeKey] = now
        return true
    }

    suspend fun sendSmsNotice(app: MateApp, rawNumber: String): Boolean {
        if (!CallPermissionHelper.hasSmsPermission(app)) return false
        val dialable = rawNumber.filter { it == '+' || it.isDigit() }
        if (dialable.count(Char::isDigit) < 7) return false
        val cooldownKey = "sms:${BannedPeopleManager.normalizePhoneKey(dialable)}"
        val now = SystemClock.elapsedRealtime()
        val prev = lastReplyAt[cooldownKey] ?: 0L
        if (now - prev < REPLY_COOLDOWN_MS) return false
        lastReplyAt[cooldownKey] = now

        return withContext(Dispatchers.IO) {
            runCatching {
                val manager = if (Build.VERSION.SDK_INT >= 31) {
                    app.getSystemService(SmsManager::class.java)
                } else {
                    @Suppress("DEPRECATION")
                    SmsManager.getDefault()
                }
                manager?.sendTextMessage(dialable, null, BannedPeopleManager.BAN_PHRASE, null, null)
                manager != null
            }.getOrDefault(false)
        }
    }

    fun tryReplyViaWhatsAppNotification(
        listener: MateNotificationListener,
        person: BannedPersonEntity,
        message: String = BannedPeopleManager.WHATSAPP_MUTED_PHRASE
    ): Boolean {
        val cooldownKey = "wa:${person.id}"
        val now = SystemClock.elapsedRealtime()
        val prev = lastReplyAt[cooldownKey] ?: 0L
        if (now - prev < REPLY_COOLDOWN_MS) return false

        val targetKey = CommunicationPolicy.recipientKey(person.displayName)
        val notifications = runCatching { listener.activeNotifications.orEmpty().toList() }.getOrDefault(emptyList())
        for (sbn in notifications) {
            if (sbn.packageName != "com.whatsapp" && sbn.packageName != "com.whatsapp.w4b") continue
            val title = sbn.notification.extras?.getCharSequence(Notification.EXTRA_TITLE)?.toString()?.trim().orEmpty()
            if (title.isBlank()) continue
            val matches = CommunicationPolicy.matchingRecipients(person.displayName, listOf(title)).isNotEmpty() ||
                (targetKey.isNotBlank() && CommunicationPolicy.recipientKey(title) == targetKey)
            if (!matches) continue
            val replyAction = sbn.notification.actions.orEmpty().firstOrNull { action ->
                action.remoteInputs?.any { it.allowFreeFormInput } == true
            } ?: continue
            val remoteInputs = replyAction.remoteInputs ?: continue
            val fillIn = Intent()
            val results = Bundle()
            remoteInputs.forEach { results.putCharSequence(it.resultKey, message) }
            RemoteInput.addResultsToIntent(remoteInputs, fillIn, results)
            val sent = runCatching {
                if (Build.VERSION.SDK_INT >= 34) {
                    val opts = ActivityOptions.makeBasic()
                        .setPendingIntentBackgroundActivityStartMode(ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOWED)
                        .toBundle()
                    replyAction.actionIntent.send(listener, 0, fillIn, null, null, null, opts)
                } else {
                    replyAction.actionIntent.send(listener, 0, fillIn)
                }
                true
            }.getOrDefault(false)
            if (sent) {
                lastReplyAt[cooldownKey] = now
                return true
            }
        }
        return false
    }
}
