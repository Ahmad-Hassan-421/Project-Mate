package dev.mate.assistant

import android.app.Notification
import android.app.Person
import android.app.RemoteInput
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import dev.mate.commands.AgentCommand
import dev.mate.commands.CommunicationPolicy
import dev.mate.commands.ExecutionOutcome
import dev.mate.commands.Reply
import dev.mate.tools.ToolExecutionContext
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
        internal val incomingCallLabels = setOf("incoming call", "incoming voice call", "incoming video call")

        internal fun isGroupNotification(notification: Notification): Boolean {
            if (notification.flags and Notification.FLAG_GROUP_SUMMARY != 0) return true
            val extras = notification.extras ?: return false
            return if (Build.VERSION.SDK_INT >= 28) extras.getBoolean(Notification.EXTRA_IS_GROUP_CONVERSATION)
            else !extras.getCharSequence(Notification.EXTRA_CONVERSATION_TITLE).isNullOrBlank()
        }

        @Suppress("DEPRECATION")
        internal fun exactNotificationNumber(notification: Notification): String? {
            val extras = notification.extras ?: return null
            val uris = if (Build.VERSION.SDK_INT >= 28) {
                extras.getParcelableArrayList<Person>(Notification.EXTRA_PEOPLE_LIST).orEmpty().mapNotNull { it.uri }
            } else extras.getStringArray(Notification.EXTRA_PEOPLE).orEmpty().toList()
            return uris.mapNotNull { android.net.Uri.parse(it).takeIf { uri -> uri.scheme == "tel" }?.schemeSpecificPart }
                .distinct().singleOrNull()
        }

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
    private val autoReplySentAt = mutableMapOf<String, Long>()

    internal fun dismissForApp(context: Context, query: String): Int {
        val targetPkg = InstalledApps(context).resolve(query).firstOrNull()?.packageName
        var dismissed = 0
        for (sbn in activeNotifications.orEmpty()) {
            if (sbn.isOngoing) continue
            val pkg = sbn.packageName
            val label = runCatching {
                context.packageManager.getApplicationLabel(context.packageManager.getApplicationInfo(pkg, 0)).toString()
            }.getOrDefault("")
            if (pkg == targetPkg || pkg.contains(query, true) || label.contains(query, true)) {
                if (runCatching { cancelNotification(sbn.key) }.isSuccess) dismissed++
            }
        }
        refreshSnapshot()
        return dismissed
    }

    override fun onListenerConnected() {
        active = this
        refreshSnapshot()
    }

    override fun onListenerDisconnected() {
        pendingWhatsAppCall = null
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
        if (sbn?.key == pendingWhatsAppCall?.notificationKey) pendingWhatsAppCall = null
        refreshSnapshot()
    }

    internal data class WhatsAppCallReview(
        val packageName: String,
        val notificationKey: String,
        val label: String,
        val person: BannedPersonEntity,
        val expiresAt: Long
    )

    private var pendingWhatsAppCall: WhatsAppCallReview? = null

    internal fun whatsappCallForScreen(pkg: String, visibleLabels: List<String>): WhatsAppCallReview? {
        val request = pendingWhatsAppCall ?: return null
        if (SystemClock.elapsedRealtime() >= request.expiresAt) {
            pendingWhatsAppCall = null
            return null
        }
        val labelKey = CommunicationPolicy.recipientKey(request.label)
        return request.takeIf {
            it.packageName == pkg && labelKey.isNotBlank() &&
                visibleLabels.count { label -> CommunicationPolicy.recipientKey(label) == labelKey } == 1
        }
    }

    internal fun claimWhatsAppScreenCall(review: WhatsAppCallReview): Boolean {
        if (pendingWhatsAppCall != review) return false
        pendingWhatsAppCall = null
        return BannedCallResponder.shouldHandleCallEvent("wa:${review.person.id}")
    }

    private suspend fun inspectForBanned(sbn: StatusBarNotification) {
        val app = applicationContext as? MateApp ?: return
        if (sbn.packageName == packageName || AppAccessPolicy.blocksPackage(sbn.packageName)) return
        val notification = sbn.notification
        val extras = notification.extras ?: return
        val title = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString()?.trim().orEmpty()
        val text = extras.getCharSequence(Notification.EXTRA_TEXT)?.toString()?.trim().orEmpty()
        val manager = BannedPeopleManager(app)
        val isGroup = isGroupNotification(notification)

        if (sbn.packageName in setOf("com.whatsapp", "com.whatsapp.w4b") && !isGroup) {
            val banned = manager.findBannedWhatsApp(title, exactNotificationNumber(notification))
            if (banned != null) {
                val actions = notification.actions.orEmpty()
                val incoming = notification.category == Notification.CATEGORY_CALL &&
                    (actions.any { it.title?.toString()?.trim()?.equals("Answer", true) == true ||
                        it.title?.toString()?.trim()?.equals("Accept", true) == true } ||
                        text.lowercase(java.util.Locale.ROOT) in incomingCallLabels)
                if (incoming) {
                    if (app.preferences.quietGuardEnabled(QuietGuardControl.WHATSAPP) && banned.autoAnswer) {
                        handleWhatsAppCall(app, sbn, banned, title)
                    }
                    return
                }
                if (banned.muteMessages && app.preferences.quietGuardEnabled(QuietGuardControl.NOTIFICATIONS) &&
                    notification.category in setOf(Notification.CATEGORY_MESSAGE, Notification.CATEGORY_MISSED_CALL)) {
                    val requested = runCatching { cancelNotification(sbn.key) }.isSuccess
                    logRecordOnce(app, "WhatsApp", banned,
                        if (requested) "Matched notification. Dismissal requested." else "Matched notification. Dismissal unavailable.")
                    return
                }
            }
        }

        val smsPackage = android.provider.Telephony.Sms.getDefaultSmsPackage(app)
        if (sbn.packageName == smsPackage && notification.category == Notification.CATEGORY_MESSAGE && !isGroup &&
            app.preferences.quietGuardEnabled(QuietGuardControl.NOTIFICATIONS)) {
            val banned = manager.findBannedPhone(exactNotificationNumber(notification) ?: title)
            if (banned?.muteMessages == true) {
                val requested = runCatching { cancelNotification(sbn.key) }.isSuccess
                logRecordOnce(app, "Phone", banned,
                    if (requested) "Matched SMS notification. Dismissal requested." else "Matched SMS notification. Dismissal unavailable.")
                return
            }
        }

        if (!sbn.isOngoing && !app.preferences.privacyMode && (title.isNotBlank() || text.isNotBlank())) {
            val nowEpoch = System.currentTimeMillis()
            val activeRules = app.tasksStore.tasks().activeAutomationRules()
            for (rule in activeRules) {
                if (rule.untilMs in 1L..nowEpoch) {
                    app.tasksStore.tasks().deleteAutomationRule(rule.id)
                    continue
                }
                when (rule.ruleKind) {
                    "MUTE" -> {
                        val pkgMatch = rule.appPackage.isBlank() || sbn.packageName == rule.appPackage
                        if (pkgMatch && (rule.target.equals("all", true) || title.contains(rule.target, true))) {
                            runCatching { cancelNotification(sbn.key) }
                            return
                        }
                    }
                    "WATCH_APP" -> {
                        val pkgMatch = rule.appPackage.isBlank() || sbn.packageName == rule.appPackage
                        if (pkgMatch && (title.contains(rule.target, true) || text.contains(rule.target, true))) {
                            ReminderScheduler.notifyUser(app, (91000 + rule.id.toInt()), "Watch Alert · ${rule.payload.ifBlank { sbn.packageName }}", "$title: $text")
                        }
                    }
                    "AUTO_REPLY" -> {
                        val pkgMatch = rule.appPackage.isBlank() || sbn.packageName == rule.appPackage
                        val senderMatch = rule.target.equals("all", true) || title.contains(rule.target, true)
                        val replyAct = notification.actions.orEmpty().firstOrNull { a -> a.remoteInputs?.any { it.allowFreeFormInput } == true }
                        val remote = replyAct?.remoteInputs?.firstOrNull { it.allowFreeFormInput }
                        val rateKey = "${sbn.packageName}:${title.lowercase(java.util.Locale.ROOT)}"
                        val lastAt = autoReplySentAt[rateKey] ?: 0L
                        if (!isGroup && pkgMatch && senderMatch && replyAct != null && remote != null && nowEpoch - lastAt >= 60_000L) {
                            autoReplySentAt[rateKey] = nowEpoch
                            val fillIn = Intent()
                            val bundle = Bundle().apply { putCharSequence(remote.resultKey, rule.payload) }
                            RemoteInput.addResultsToIntent(replyAct.remoteInputs, fillIn, bundle)
                            runCatching { replyAct.actionIntent.send(this, 0, fillIn) }
                        }
                    }
                }
            }
            val now = SystemClock.elapsedRealtime()
            val sig = "${sbn.packageName}|$title|${text.take(80)}"
            if (sig != lastNotifTriggerKey || now - lastNotifTriggerAt >= 15_000L) {
                lastNotifTriggerKey = sig
                lastNotifTriggerAt = now
                app.triggerBus.onNotificationPosted(sbn.packageName, title, text)
            }
        }
    }

    private suspend fun handleWhatsAppCall(app: MateApp, sbn: StatusBarNotification, person: BannedPersonEntity, label: String) {
        if (!app.preferences.quietGuardEnabled(QuietGuardControl.WHATSAPP)) return
        val live = activeNotifications.orEmpty().singleOrNull { it.key == sbn.key && it.postTime == sbn.postTime } ?: return
        val decline = live.notification.actions.orEmpty().singleOrNull {
            it.title?.toString()?.trim()?.lowercase(java.util.Locale.ROOT) in setOf("decline", "reject")
        }
        val eventKey = "wa:${person.id}"
        if (decline != null && !BannedCallResponder.shouldHandleCallEvent(eventKey)) return
        val requested = decline != null && runCatching { decline.actionIntent.send() }.isSuccess
        if (!requested) {
            if (decline != null) BannedCallResponder.releaseCallEvent(eventKey)
            pendingWhatsAppCall = WhatsAppCallReview(sbn.packageName, sbn.key, label, person, SystemClock.elapsedRealtime() + 8000)
            logRecordOnce(app, "WhatsApp", person, "Incoming caller matched. Notification decline unavailable.")
            MateControls.active?.checkBannedWhatsAppCallOverlay(sbn.packageName)
            return
        }
        pendingWhatsAppCall = null
        val audio = BannedCallResponder.suppressVibrationTemporarily(app)
        val notice = BannedCallResponder.tryReplyViaWhatsAppNotification(this, person)
        val status = "Incoming caller matched. Decline requested. Outcome unverified."
        logRecordOnce(app, "WhatsApp", person, listOfNotNull(status, audio,
            "WhatsApp notice requested.".takeIf { notice }).joinToString(" "))
    }

    private suspend fun logRecordOnce(app: MateApp, source: String, person: BannedPersonEntity, action: String) {
        val now = SystemClock.elapsedRealtime()
        val dedupe = "$source:${person.id}:$action"
        if (dedupe == lastMutedKey && now - lastMutedLogAt < 4000L) return
        lastMutedKey = dedupe
        lastMutedLogAt = now
        BannedCallResponder.record(app, source, person, action)
    }

    internal fun refreshSnapshot() {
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

    internal suspend fun handle(command: AgentCommand.Notifications, execution: ToolExecutionContext): Reply {
        val app = applicationContext as MateApp
        if (app.preferences.privacyMode) return Reply("Notification reading is disabled in Privacy Mode.", false)
        refreshSnapshot()
        val items = recent.value
        if (command.action == "read") {
            if (items.isEmpty()) return Reply("You have no recent notifications.")
            return Reply(items.take(5).joinToString(". ") { "${it.sender}: ${it.text}" } + ".")
        }
        app.dispatches.priorResult(execution)?.let { return it }
        val target = command.target?.trim().orEmpty()
        val replyText = command.replyText.orEmpty()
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
                return Reply("Cancelled.", ExecutionOutcome.CANCELLED)
            }
        }
        val fillIn = Intent()
        val results = Bundle().apply { putCharSequence(remoteInput.resultKey, replyText) }
        RemoteInput.addResultsToIntent(action.remoteInputs, fillIn, results)
        val reply = app.dispatches.dispatch(execution, "notification_reply") {
            if (activeNotifications.orEmpty().none { it.key == chosen.key }) {
                return@dispatch Reply("The notification was removed before reply.", false)
            }
            try {
                action.actionIntent.send(this, 0, fillIn)
                Reply("Reply requested for ${chosen.sender}. The app did not expose delivery status.", ExecutionOutcome.DISPATCH_REQUESTED)
            } catch (_: android.app.PendingIntent.CanceledException) {
                Reply("The app withdrew its notification reply action.", false)
            }
        }
        app.autonomy.recordAudit("comms.notification_reply", "Notification reply to ${chosen.sender}", "T2", eval.decision.name, reply.outcome.label)
        return reply
    }
}
