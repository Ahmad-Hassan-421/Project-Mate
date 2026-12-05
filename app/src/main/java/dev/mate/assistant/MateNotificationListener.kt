package dev.mate.assistant

import android.app.ActivityOptions
import android.app.Notification
import android.app.RemoteInput
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import dev.mate.commands.AgentCommand
import dev.mate.commands.CommunicationPolicy
import dev.mate.commands.Reply
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch

internal data class NotificationSummary(
    val key: String,
    val pkg: String,
    val sender: String,
    val text: String,
    val postedAt: Long,
    val replyAction: Notification.Action? = null
)

/** Opt-in NotificationListenerService: reads notifications, mutes banned callers/senders, and handles banned WhatsApp calls. */
class MateNotificationListener : NotificationListenerService() {
    companion object {
        @Volatile var active: MateNotificationListener? = null
            private set
        internal val recent = MutableStateFlow<List<NotificationSummary>>(emptyList())

        fun clear() { recent.value = emptyList() }

        fun hasReplyableNotificationFor(recipient: String): Boolean {
            if (active == null) return false
            val key = CommunicationPolicy.recipientKey(recipient)
            if (key.isBlank()) return false
            return recent.value.count {
                CommunicationPolicy.recipientKey(it.sender) == key && it.replyAction != null
            } == 1
        }
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    @Volatile private var lastMutedLogAt = 0L
    @Volatile private var lastMutedKey = ""
    @Volatile private var lastNotifTriggerAt = 0L
    @Volatile private var lastNotifTriggerKey = ""

    override fun onListenerConnected() {
        active = this
        refreshSnapshot()
    }

    override fun onListenerDisconnected() {
        if (active === this) active = null
        clear()
    }

    override fun onDestroy() {
        super.onDestroy()
        scope.cancel()
    }

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        if (sbn != null) {
            scope.launch { inspectForBanned(sbn) }
        }
        refreshSnapshot()
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification?) {
        refreshSnapshot()
    }

    internal fun applyTemporarySilence(enable: Boolean, restoreFilter: Int?) {
        if (enable) {
            runCatching { requestInterruptionFilter(INTERRUPTION_FILTER_NONE) }
            runCatching { requestListenerHints(HINT_HOST_DISABLE_CALL_EFFECTS or HINT_HOST_DISABLE_NOTIFICATION_EFFECTS) }
        } else {
            runCatching { requestListenerHints(0) }
            restoreFilter?.let { prev -> runCatching { requestInterruptionFilter(prev) } }
        }
    }

    private suspend fun inspectForBanned(sbn: StatusBarNotification) {
        val app = applicationContext as? MateApp ?: return
        if (sbn.packageName == packageName) return
        val extras = sbn.notification.extras ?: return
        val title = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString()?.trim().orEmpty()
        val text = extras.getCharSequence(Notification.EXTRA_TEXT)?.toString()?.trim().orEmpty()
        val manager = BannedPeopleManager(app)

        if (sbn.packageName == "com.whatsapp" || sbn.packageName == "com.whatsapp.w4b") {
            val banned = manager.findBannedWhatsApp(title)
                ?: manager.findBannedWhatsApp(text.substringBefore(":"))
                ?: return
            val isMissedCall = text.contains("missed", true) &&
                (text.contains("voice call", true) || text.contains("video call", true) || text.contains("call", true))
            if (isMissedCall) {
                BannedCallResponder.suppressVibrationTemporarily(app)
                runCatching { cancelNotification(sbn.key) }
                BannedCallResponder.tryReplyViaWhatsAppNotification(this, banned, BannedPeopleManager.WHATSAPP_MUTED_PHRASE)
                return
            }
            val isCall = sbn.notification.category == Notification.CATEGORY_CALL ||
                text.contains("incoming", true) ||
                text.contains("voice call", true) ||
                text.contains("video call", true) ||
                sbn.notification.actions.orEmpty().any {
                    val label = it.title?.toString().orEmpty()
                    label.contains("Answer", true) || label.contains("Accept", true)
                }
            if (isCall) {
                BannedCallResponder.suppressVibrationTemporarily(app)
                val declineAction = sbn.notification.actions.orEmpty().firstOrNull {
                    val label = it.title?.toString().orEmpty()
                    label.contains("Decline", true) ||
                        label.contains("Reject", true) ||
                        label.contains("Dismiss", true) ||
                        label.contains("Ignore", true)
                }
                val declined = if (banned.autoAnswer && declineAction != null) {
                    runCatching {
                        if (Build.VERSION.SDK_INT >= 34) {
                            val opts = ActivityOptions.makeBasic()
                                .setPendingIntentBackgroundActivityStartMode(ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOWED)
                                .toBundle()
                            declineAction.actionIntent.send(this, 0, null, null, null, null, opts)
                        } else {
                            declineAction.actionIntent.send()
                        }
                        true
                    }.getOrDefault(false)
                } else {
                    false
                }
                runCatching { cancelNotification(sbn.key) }
                if (!BannedCallResponder.shouldHandleCallEvent("wa:${banned.id}")) return
                var replied = BannedCallResponder.tryReplyViaWhatsAppNotification(this, banned, BannedPeopleManager.WHATSAPP_MUTED_PHRASE)
                if (!replied && declined) {
                    kotlinx.coroutines.delay(900)
                    replied = BannedCallResponder.tryReplyViaWhatsAppNotification(this, banned, BannedPeopleManager.WHATSAPP_MUTED_PHRASE)
                }
                val summary = when {
                    declined && replied -> "Declined WhatsApp call silently · Replied “Your call was muted, try again later”"
                    declined -> "Declined WhatsApp call silently in background (WhatsApp exposed no background reply box)"
                    else -> "Muted incoming WhatsApp call"
                }
                logRecordOnce(app, "WhatsApp", banned, summary)
            } else if (banned.muteMessages) {
                BannedCallResponder.suppressVibrationTemporarily(app, 1800L)
                runCatching { cancelNotification(sbn.key) }
                logRecordOnce(app, "WhatsApp", banned, "Muted WhatsApp message notification")
            }
            return
        }

        // Mute SMS/message notifications from banned Phone numbers
        val bannedPhone = manager.findBannedPhone(title)
            ?: app.tasksStore.tasks().allBannedPeople().firstOrNull {
                it.kind == "PHONE" && it.muteMessages &&
                    CommunicationPolicy.recipientKey(it.displayName) == CommunicationPolicy.recipientKey(title)
            }
        if (bannedPhone != null && bannedPhone.muteMessages) {
            runCatching { cancelNotification(sbn.key) }
            logRecordOnce(app, "Phone", bannedPhone, "Muted message notification")
            return
        }
        if (!sbn.isOngoing && !AppAccessPolicy.blocksPackage(sbn.packageName) &&
            !app.preferences.privacyMode && (title.isNotBlank() || text.isNotBlank())
        ) {
            val now = SystemClock.elapsedRealtime()
            val sig = "${sbn.packageName}|$title|${text.take(80)}"
            if (sig != lastNotifTriggerKey || now - lastNotifTriggerAt >= 15_000L) {
                lastNotifTriggerKey = sig
                lastNotifTriggerAt = now
                app.triggerBus.onNotificationPosted(sbn.packageName, title, text)
            }
        }
    }

    private suspend fun logRecordOnce(app: MateApp, source: String, person: BannedPersonEntity, action: String) {
        val now = SystemClock.elapsedRealtime()
        val dedupe = "$source:${person.id}:$action"
        if (dedupe == lastMutedKey && now - lastMutedLogAt < 4000L) return
        lastMutedKey = dedupe
        lastMutedLogAt = now
        app.tasksStore.tasks().insertBannedCallRecord(
            BannedCallRecordEntity(
                source = source,
                personLabel = person.displayName,
                identifier = person.identifier,
                actionTaken = action
            )
        )
    }

    private fun refreshSnapshot() {
        val app = applicationContext as? MateApp ?: return
        if (app.preferences.privacyMode) {
            clear()
            return
        }
        val list = runCatching { activeNotifications.orEmpty().toList() }.getOrDefault(emptyList())
            .filter { !it.isOngoing && it.packageName != packageName && !AppAccessPolicy.blocksPackage(it.packageName) }
            .mapNotNull { sbn ->
                val extras = sbn.notification.extras ?: return@mapNotNull null
                val title = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString()?.trim().orEmpty()
                val text = extras.getCharSequence(Notification.EXTRA_TEXT)?.toString()?.trim().orEmpty()
                if (title.isBlank() && text.isBlank()) return@mapNotNull null
                val replyAction = sbn.notification.actions.orEmpty().firstOrNull { action ->
                    action.remoteInputs?.any { it.allowFreeFormInput } == true
                }
                NotificationSummary(sbn.key, sbn.packageName, title, text.take(180), sbn.postTime, replyAction)
            }
            .sortedByDescending { it.postedAt }
            .take(12)
        recent.value = list
    }

    internal suspend fun handle(command: AgentCommand.Notifications): Reply {
        val app = applicationContext as MateApp
        if (app.preferences.privacyMode) return Reply("Notification reading is disabled in Privacy Mode.", false)
        refreshSnapshot()
        val items = recent.value
        if (command.action == "read") {
            if (items.isEmpty()) return Reply("You have no recent notifications.")
            return Reply(items.take(5).joinToString(". ") { "${it.sender}: ${it.text}" } + ".")
        }
        val target = command.target?.trim().orEmpty()
        val replyText = command.replyText?.trim().orEmpty()
        if (target.isBlank() || replyText.isBlank()) return Reply("Specify who to reply to and what to say.", false)
        val matching = items.filter {
            CommunicationPolicy.recipientKey(it.sender) == CommunicationPolicy.recipientKey(target) && it.replyAction != null
        }
        val chosen = matching.singleOrNull()
            ?: return Reply("No unique replyable notification from “$target” was found.", false)
        val action = chosen.replyAction!!
        val remoteInput = action.remoteInputs?.firstOrNull { it.allowFreeFormInput }
            ?: return Reply("That notification does not support quick reply.", false)
        val controls = MateControls.active
        val eval = app.autonomy.evaluateTool(
            toolId = "comms.notification_reply",
            riskTier = dev.mate.tools.RiskTier.T2,
            targetScope = "recipient:${chosen.sender}"
        )
        if (!eval.canAutoExecute) {
            if (controls == null) return Reply("Enable Mate screen controls or add a trust rule to confirm replies.", false)
            if (!controls.confirm("Reply to ${chosen.sender}?\n\n$replyText", controls.currentPackage().orEmpty())) {
                app.autonomy.recordAudit("comms.notification_reply", "Cancelled reply to ${chosen.sender}", "T2", "REJECTED", "Cancelled")
                return Reply("Cancelled.", false)
            }
        }
        val fillIn = Intent()
        val results = Bundle().apply { putCharSequence(remoteInput.resultKey, replyText) }
        RemoteInput.addResultsToIntent(action.remoteInputs, fillIn, results)
        return try {
            action.actionIntent.send(this, 0, fillIn)
            app.autonomy.recordAudit("comms.notification_reply", "Replied to ${chosen.sender}", "T2", eval.decision.name, "Completed")
            Reply("Reply sent to ${chosen.sender}.")
        } catch (_: Exception) {
            app.autonomy.recordAudit("comms.notification_reply", "Failed reply to ${chosen.sender}", "T2", eval.decision.name, "Failed")
            Reply("Could not send notification reply.", false)
        }
    }
}
