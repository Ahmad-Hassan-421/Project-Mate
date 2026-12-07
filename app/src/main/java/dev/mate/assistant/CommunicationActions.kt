package dev.mate.assistant

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.accessibility.AccessibilityNodeInfo as Node
import dev.mate.commands.*
import dev.mate.tools.RiskTier
import dev.mate.tools.ToolExecutionContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull

/** Only explicit communication commands enter this adapter. Generic clicks still use their normal review. */
internal class CommunicationActions(private val app: MateApp) {
    private val whatsapp = CommunicationPolicy.whatsappPackage
    private val allowedPackages get() = setOf(whatsapp)

    suspend fun perform(context: Context, request: AgentCommand.Communicate, execution: ToolExecutionContext): Reply {
        val scheduled = execution.scheduledChainId != null || execution.scheduledRunId != null
        val scheduledApproved = scheduled || execution.extras["dagApproved"] == true
        if (!CommunicationPolicy.validRequest(request)) return Reply("Specify one exact recipient and a supported action.", ExecutionOutcome.NEEDS_CLARIFICATION)
        if (app.getSystemService(android.app.KeyguardManager::class.java).isDeviceLocked)
            return Reply("Unlock your phone before using communication actions.", ExecutionOutcome.PAUSED_UNLOCK)
        val service = MateControls.active ?: return Reply("Enable Mate screen controls to verify the recipient.", ExecutionOutcome.WAITING_PERMISSIONS)
        if (request.kind == CommunicationKind.Dial) return dial(service, request.recipient)
        if (request.kind == CommunicationKind.Message || request.kind == CommunicationKind.VoiceCall) {
            app.dispatches.priorResult(execution)?.let { return it }
        }
        val conversationApp = execution.recentApp.takeUnless { scheduled }
        val appName = request.app ?: CommunicationPolicy.appPackage(conversationApp)
            ?: app.preferences.defaultMessagingApp.ifBlank { return Reply("Which app should I use? Say ‘On WhatsApp, message…’.", ExecutionOutcome.NEEDS_CLARIFICATION) }
        if (CommunicationPolicy.appPackage(appName) != whatsapp)
            return Reply("Mate supports this action in WhatsApp. Specify WhatsApp to continue.", ExecutionOutcome.UNSUPPORTED)
        val opened = InstalledApps(context).open(whatsapp)
        if (!opened.completed) return opened
        val choices = ContactPickerRepository.suggestedNames(app, request.recipient)
        val exact = choices.size == 1 && CommunicationPolicy.exactRecipients(request.recipient, choices).size == 1
        val resolvedName = when {
            choices.isEmpty() -> request.recipient
            exact -> choices.single()
            scheduledApproved -> return Reply("The scheduled recipient needs review. Choose the exact WhatsApp contact before retrying.", ExecutionOutcome.NEEDS_CLARIFICATION)
            else -> {
                if (choices.distinctBy(CommunicationPolicy::recipientKey).size != choices.size)
                    return Reply("Several contacts share that name. Use a distinct contact name in WhatsApp and retry.", ExecutionOutcome.NEEDS_CLARIFICATION)
                service.chooseWhatsAppRecipient(request.recipient, choices.take(6))
                    ?: return Reply("Choose the exact recipient before sending.", ExecutionOutcome.NEEDS_CLARIFICATION)
            }
        }
        val reviewedMatch = !resolvedName.equals(request.recipient, true) || (choices.isNotEmpty() && !exact)
        val resolvedRequest = if (resolvedName == request.recipient) request else request.copy(recipient = resolvedName)
        val engine = AccessibilityEngine(service)
        val selected = openRecipient(engine, resolvedName, verifiedName = exact || reviewedMatch)
        if (!selected.completed || request.kind == CommunicationKind.OpenContact) return selected

        val root = engine.root(allowedPackages)
        val window = root.windowId
        if (!matchesConversation(engine.nodes(root), resolvedName))
            return Reply("The WhatsApp conversation identity could not be verified.", false)
        val policyEval = app.autonomy.evaluateTool(
            toolId = "comms.whatsapp",
            riskTier = RiskTier.T2,
            targetScope = "recipient:$resolvedName"
        )
        val trustAllowed = policyEval.canAutoExecute || scheduledApproved
        val confirmed = reviewedMatch || !trustAllowed
        if (confirmed) {
            val summary = when {
                app.preferences.privacyMode -> "Run the requested WhatsApp action for the verified recipient?"
                request.kind == CommunicationKind.VoiceCall -> "Start a WhatsApp voice call to $resolvedName?"
                else -> "Send to $resolvedName?\n\n${request.message}"
            }
            if (!service.confirm(summary, whatsapp)) {
                app.autonomy.recordAudit("comms.whatsapp", "Cancelled ${request.kind} to $resolvedName", "T2", "REJECTED", "Cancelled")
                return Reply("Cancelled.", ExecutionOutcome.CANCELLED)
            }
        }
        if (execution.fromVoice && BroVoiceService.active == null) return Reply("The voice session ended before dispatch.", false)
        val fresh = engine.root(allowedPackages)
        if (fresh.windowId != window || !matchesConversation(engine.nodes(fresh), resolvedName))
            return Reply("The recipient changed. Communication stopped.", false)
        val reply = if (request.kind == CommunicationKind.Message) send(engine, window, resolvedRequest, execution)
            else call(engine, window, resolvedRequest, execution)
        app.autonomy.recordAudit(
            toolId = "comms.whatsapp",
            actionSummary = "${request.kind} -> $resolvedName",
            riskTier = "T2",
            policyDecision = policyEval.decision.name,
            outcomeStatus = reply.outcome.label
        )
        return reply
    }

    private suspend fun dial(service: MateControls, value: String): Reply {
        val number = CommunicationPolicy.dialNumber(value) ?: return Reply("Use a full phone number with at least seven digits.", false)
        val intent = Intent(Intent.ACTION_DIAL, Uri.fromParts("tel", number, null)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (intent.resolveActivity(app.packageManager) == null) return Reply("No phone dialer is available.", false)
        return try {
            service.startActivity(intent)
            Reply("Phone number opened in the dialer. Tap its call button when ready.")
        } catch (_: RuntimeException) { Reply("Android could not open the phone dialer.", false) }
    }

    private suspend fun openRecipient(engine: AccessibilityEngine, name: String, verifiedName: Boolean): Reply {
        val service = engine.service
        val first = engine.root(allowedPackages)
        val firstNodes = engine.nodes(first)
        if (verifiedName && matchesConversation(firstNodes, name)) return Reply("Verified WhatsApp conversation.")
        if (editor(firstNodes) != null) {
            engine.navigate(false)
            if (editor(engine.nodes(engine.root(allowedPackages))) != null) engine.navigate(false)
        }
        if (verifiedName) {
            val rows = engine.nodes(engine.root(allowedPackages)).filter {
                it.isVisibleToUser && it.viewIdResourceName == "$whatsapp:id/conversations_row_contact_name"
            }
            val indices = CommunicationPolicy.exactRecipients(name, rows.map { it.text?.toString().orEmpty() })
            if (indices.size > 1) return Reply("Several WhatsApp chats share that name. Use a distinct contact name.", false)
            val target = indices.singleOrNull()?.let(rows::get)?.let(ScreenElementResolver::actionable)
            if (target != null && target.refresh() && target.performAction(Node.ACTION_CLICK)) {
                if (awaitConversation(engine, name)) return Reply("Verified WhatsApp conversation.")
                return Reply("The chat opened without a verifiable recipient. No message was sent.", false)
            }
        }
        val pickerOpen = isContactPickerOpen(engine.nodes(engine.root(allowedPackages)))
        if (!pickerOpen) {
            var launch = service.explorer.select("new chat", allowSelfLookup = false, exactOnly = true, expectedPackage = whatsapp)
            if (!launch.completed && !launch.dispatched) {
                engine.navigate(false)
                delay(250)
                service.explorer.select("Chats", allowSelfLookup = false, exactOnly = true, expectedPackage = whatsapp)
                delay(200)
                launch = service.explorer.select("new chat", allowSelfLookup = false, exactOnly = true, expectedPackage = whatsapp)
            }
            if (!launch.completed && !launch.dispatched) return Reply("Open WhatsApp’s Chats tab and try again.", false)
            delay(250)
        }
        if (!isContactPickerOpen(engine.nodes(engine.root(allowedPackages))))
            return Reply("WhatsApp’s contact picker could not be verified.", false)
        val searched = service.contextualTasks.search(name)
        if (!searched.completed) return Reply("WhatsApp’s contact search could not be verified.", false)
        val matched = withTimeoutOrNull(3500) {
            var lastSnapshot = emptyList<String>()
            var stableCount = 0
            while (true) {
                delay(180)
                val root = engine.root(allowedPackages)
                val nodes = engine.nodes(root).filter { it.isVisibleToUser }
                val names = nodes.filter { it.viewIdResourceName == "$whatsapp:id/contactpicker_row_name" }
                val labels = names.map { it.text?.toString().orEmpty() }
                if (labels.isEmpty()) {
                    stableCount = 0
                    lastSnapshot = emptyList()
                    continue
                }
                if (labels == lastSnapshot) stableCount++ else { lastSnapshot = labels; stableCount = 1 }
                if (stableCount < 2) continue
                val matches = CommunicationPolicy.exactRecipients(name, labels)
                if (matches.size > 1) return@withTimeoutOrNull Reply("Several WhatsApp contacts share that name. Choose the intended person in WhatsApp and use a distinct contact name.", false)
                val target = matches.singleOrNull()?.let(names::get)?.let(ScreenElementResolver::actionable) ?: continue
                if (!target.refresh() || !target.isVisibleToUser || !target.isEnabled) continue
                if (!target.performAction(Node.ACTION_CLICK)) return@withTimeoutOrNull Reply("WhatsApp declined contact selection.", false)
                if (awaitConversation(engine, name)) return@withTimeoutOrNull Reply("Verified WhatsApp conversation.")
                return@withTimeoutOrNull Reply("The chat opened without a verifiable recipient.", false, true)
            }
            @Suppress("UNREACHABLE_CODE") null
        }
        return matched ?: Reply("No unique, exact WhatsApp contact was verified. Open the intended chat and try again.", false)
    }

    private suspend fun awaitConversation(engine: AccessibilityEngine, name: String): Boolean {
        repeat(14) {
            delay(160)
            if (matchesConversation(engine.nodes(engine.root(allowedPackages)), name)) return true
        }
        return false
    }

    private fun isContactPickerOpen(nodes: List<Node>): Boolean = nodes.any {
        it.viewIdResourceName == "$whatsapp:id/contact_picker_layout" ||
            (it.isVisibleToUser && it.text?.toString()?.equals("Select contact", true) == true)
    }

    private fun editor(nodes: List<Node>) = nodes.singleOrNull {
        it.isVisibleToUser && it.isEditable && it.isEnabled && !it.isPassword && it.viewIdResourceName == "$whatsapp:id/entry"
    } ?: nodes.filter {
        it.isVisibleToUser && it.isEditable && it.isEnabled && !it.isPassword &&
            (it.hintText?.toString()?.equals("Message", true) == true || it.contentDescription?.toString()?.equals("Message", true) == true)
    }.maxByOrNull { android.graphics.Rect().also(it::getBoundsInScreen).bottom }

    private fun matchesConversation(nodes: List<Node>, name: String): Boolean {
        if (editor(nodes) == null) return false
        val labels = nodes.filter { it.isVisibleToUser && it.viewIdResourceName == "$whatsapp:id/conversation_contact_name" }
            .mapNotNull { it.text?.toString() ?: it.contentDescription?.toString() }
        return CommunicationPolicy.exactRecipients(name, labels).size == 1
    }

    private fun conversation(engine: AccessibilityEngine, window: Int, request: AgentCommand.Communicate): List<Node>? {
        val root = engine.root(allowedPackages)
        if (root.windowId != window) return null
        return engine.nodes(root).takeIf { matchesConversation(it, request.recipient) }
    }

    private fun sendControl(node: Node): Boolean = node.isVisibleToUser && node.isEnabled && node.isClickable &&
        !node.isEditable && (node.viewIdResourceName == "$whatsapp:id/send" ||
            node.contentDescription?.toString().equals("Send", true))

    private fun composerValue(engine: AccessibilityEngine, nodes: List<Node>, composer: Node): String {
        val value = engine.value(composer)
        if (value == "Message" && composer.viewIdResourceName == "$whatsapp:id/entry" &&
            nodes.none(::sendControl) && nodes.any {
                it.isVisibleToUser && it.isEnabled && it.viewIdResourceName == "$whatsapp:id/voice_note_btn"
            }) return ""
        return value
    }

    private suspend fun send(engine: AccessibilityEngine, window: Int, request: AgentCommand.Communicate, execution: ToolExecutionContext): Reply {
        val body = checkNotNull(request.message)
        val initial = conversation(engine, window, request)
        val composer = initial?.let(::editor)
            ?: return Reply("The verified WhatsApp composer is unavailable.", false)
        val initialNodes = checkNotNull(initial)
        if (composerValue(engine, initialNodes, composer).isNotBlank())
            return Reply("The chat already has a draft. Clear it before requesting a message.", false)
        val text = Bundle().apply { putCharSequence(Node.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, body) }
        if (!composer.performAction(Node.ACTION_SET_TEXT, text)) return Reply("WhatsApp declined the message draft.", false)
        val ready = withTimeoutOrNull(2200) {
            while (true) {
                delay(100)
                val fresh = conversation(engine, window, request) ?: break
                if (editor(fresh)?.let { composerValue(engine, fresh, it) } != body) continue
                val send = fresh.singleOrNull(::sendControl)
                if (send != null) return@withTimeoutOrNull true
            }
            false
        } == true
        if (!ready) return Reply("A draft was entered. A verified Send button was unavailable.",
            MessageEvidence.PREPARED.outcome, MessageEvidence.PREPARED)

        return app.dispatches.dispatch(execution, "whatsapp_message") {
            sendPreparedMessage(engine, window, request, body)
        }
    }

    private suspend fun sendPreparedMessage(engine: AccessibilityEngine, window: Int, request: AgentCommand.Communicate, body: String): Reply {
        val verified = conversation(engine, window, request)
        if (verified == null || editor(verified)?.let { composerValue(engine, verified, it) } != body)
            return Reply("The chat or draft changed. No Send was requested.", false)
        val target = verified.singleOrNull(::sendControl)
        val before = outgoingMatches(verified, body)
        if (target == null || !target.performAction(Node.ACTION_CLICK)) return Reply(
            "WhatsApp did not accept Send. Check the draft.", ExecutionOutcome.FAILED, MessageEvidence.PREPARED
        )
        repeat(15) {
            delay(130)
            val fresh = conversation(engine, window, request) ?: return@repeat
            val entry = editor(fresh) ?: return@repeat
            if (composerValue(engine, fresh, entry).isBlank() && outgoingMatches(fresh, body) > before)
                return Reply("A new outgoing message appeared in WhatsApp. Delivery and read status are unavailable.",
                    MessageEvidence.OUTGOING_BUBBLE_OBSERVED.outcome, MessageEvidence.OUTGOING_BUBBLE_OBSERVED)
        }
        return Reply("Send was requested once. WhatsApp did not expose a verifiable result.",
            MessageEvidence.SEND_REQUESTED.outcome, MessageEvidence.SEND_REQUESTED)
    }

    private fun outgoingMatches(nodes: List<Node>, body: String): Int = nodes.count { node ->
        node.isVisibleToUser && node.viewIdResourceName == "$whatsapp:id/message_text" && node.text?.toString() == body &&
            generateSequence(node.parent) { it.parent }.takeWhile { parent ->
                parent.viewIdResourceName != "$whatsapp:id/conversation_layout" &&
                    parent.className?.toString()?.let { !it.endsWith("ListView") && !it.endsWith("RecyclerView") } == true
            }.take(5).any { parent ->
                (0 until parent.childCount).any { index -> parent.getChild(index)?.viewIdResourceName == "$whatsapp:id/status" }
            }
    }

    private suspend fun call(engine: AccessibilityEngine, window: Int, request: AgentCommand.Communicate, execution: ToolExecutionContext): Reply {
        if (!app.packageManager.checkPermission(android.Manifest.permission.RECORD_AUDIO, whatsapp)
                .let { it == android.content.pm.PackageManager.PERMISSION_GRANTED })
            return Reply("WhatsApp needs microphone access before it can place a voice call.", false)
        return app.dispatches.dispatch(execution, "whatsapp_call") {
            val target = conversation(engine, window, request)?.singleOrNull {
                it.isVisibleToUser && it.isEnabled && it.isClickable && it.contentDescription?.toString().equals("Voice call", true)
            } ?: return@dispatch Reply("No unique WhatsApp voice call control was verified.", false)
            if (!target.performAction(Node.ACTION_CLICK)) return@dispatch Reply("WhatsApp declined the call request.", false)
            Reply("WhatsApp received the call request. Check its screen for call status or any app confirmation.", ExecutionOutcome.DISPATCH_REQUESTED)
        }
    }
}
