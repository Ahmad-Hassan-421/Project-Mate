package dev.mate.assistant

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.room.withTransaction
import dev.mate.commands.ExecutionOutcome
import dev.mate.commands.Reply
import dev.mate.tools.JsonCodec
import dev.mate.tools.RiskTier
import dev.mate.trust.AutonomyPolicyEngine
import dev.mate.trust.PolicyEvaluation
import dev.mate.trust.TrustRule
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import java.util.UUID

/**
 * Coordinates 4-tier autonomy policy evaluation, scoped TrustRule management,
 * non-blocking ApprovalQueue notifications, and immutable AuditEvent ledger + Undo.
 */
internal class AutonomyManager(private val app: MateApp) {
    private val dao get() = app.tasksStore.tasks()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    companion object {
        const val CHANNEL_APPROVALS = "mate_approvals"
        const val DEFAULT_TIMEOUT_MS = 15L * 60_000L
    }

    suspend fun migrateLegacyFastCommunication() {
        if (!app.preferences.consumeLegacyFastCommunicationFlag()) return
        val now = System.currentTimeMillis()
        val devId = DeviceIdentity.id(app)
        listOf("comms.whatsapp", "comms.notification_reply").forEach { toolId ->
            if (dao.findTrustRule(toolId, "*") == null) {
                dao.insertTrustRule(
                    TrustRuleEntity(
                        uuid = UUID.randomUUID().toString(),
                        toolId = toolId,
                        scopePattern = "*",
                        maxRiskTier = RiskTier.T2.name,
                        enabled = true,
                        createdAt = now,
                        updatedAt = now,
                        originDeviceId = devId
                    )
                )
            }
        }
    }

    suspend fun evaluateTool(
        toolId: String,
        riskTier: RiskTier,
        targetScope: String = "*",
        nowMs: Long = System.currentTimeMillis()
    ): PolicyEvaluation {
        migrateLegacyFastCommunication()
        val rules = dao.activeTrustRules().map { it.toTrustRule() }
        return AutonomyPolicyEngine.evaluate(toolId, riskTier, targetScope, rules, nowMs)
    }

    suspend fun grantTrustRule(toolId: String, scopePattern: String, maxRiskTier: RiskTier = RiskTier.T2): TrustRuleEntity {
        val cleanScope = scopePattern.ifBlank { "*" }
        val existing = dao.findTrustRule(toolId, cleanScope)
        val now = System.currentTimeMillis()
        if (existing != null) {
            dao.setTrustRuleEnabled(existing.id, true, now)
            return existing.copy(enabled = true, updatedAt = now)
        }
        val entity = TrustRuleEntity(
            uuid = UUID.randomUUID().toString(),
            toolId = toolId,
            scopePattern = cleanScope,
            maxRiskTier = if (maxRiskTier == RiskTier.T3) RiskTier.T2.name else maxRiskTier.name,
            enabled = true,
            createdAt = now,
            updatedAt = now,
            originDeviceId = DeviceIdentity.id(app)
        )
        val id = dao.insertTrustRule(entity)
        return entity.copy(id = id)
    }

    suspend fun enqueueApproval(
        graphId: String,
        nodeId: String,
        toolId: String,
        riskTier: RiskTier,
        title: String,
        summary: String,
        paramsJson: String = "{}",
        scopeSuggestion: String = "*",
        timeoutMs: Long = app.preferences.approvalTimeoutMinutes * 60_000L
    ): ApprovalRequestEntity {
        val now = System.currentTimeMillis()
        val req = ApprovalRequestEntity(
            uuid = UUID.randomUUID().toString(),
            graphId = graphId,
            nodeId = nodeId,
            toolId = toolId,
            riskTier = riskTier.name,
            title = title.take(100),
            summary = summary.take(260),
            paramsJson = paramsJson,
            scopeSuggestion = scopeSuggestion.ifBlank { "*" },
            status = "PENDING",
            createdAt = now,
            expiresAtMs = now + timeoutMs.coerceAtLeast(60_000L),
            originDeviceId = DeviceIdentity.id(app)
        )
        val saved = app.tasksStore.withTransaction {
            val existing = if (graphId.isNotBlank() && nodeId.isNotBlank()) {
                dao.findPendingNodeApproval(graphId, nodeId)
            } else null
            existing ?: req.copy(id = dao.insertApproval(req))
        }
        postApprovalNotification(saved)
        return saved
    }

    suspend fun resolveApproval(approvalId: Long, action: String): Reply {
        val (reply, _) = resolveApprovalAndAwaitDag(approvalId, action, awaitDag = false)
        return reply
    }

    suspend fun resolveApprovalAndAwaitDag(
        approvalId: Long,
        action: String,
        awaitDag: Boolean = true
    ): Pair<Reply, dev.mate.dag.DagExecutionResult?> {
        val req = dao.findApproval(approvalId) ?: return Reply("Approval request not found.", false) to null
        if (req.status != "PENDING") return Reply("Approval already resolved (${req.status}).") to null
        val now = System.currentTimeMillis()
        if (req.expiresAtMs <= now) {
            if (dao.resolveApprovalStatus(approvalId, "EXPIRED", now) != 1) {
                return Reply("Approval was already resolved.", ExecutionOutcome.CANCELLED) to null
            }
            cancelApprovalNotification(approvalId)
            recordAudit(req.toolId, "Expired approval: ${req.title}", req.riskTier, "EXPIRED", "Expired")
            if (req.graphId.isNotBlank() && req.nodeId.isNotBlank()) {
                app.orchestrator.resolveDagApproval(req.graphId, req.nodeId, approved = false, expired = true)
            }
            return Reply("Approval request expired.", ExecutionOutcome.EXPIRED) to null
        }

        val normalizedAction = action.uppercase()
        val newStatus = when (normalizedAction) {
            "RULE" -> if (req.riskTier == RiskTier.T3.name) "APPROVED_ONCE" else "APPROVED_RULE"
            "ONCE" -> "APPROVED_ONCE"
            else -> "REJECTED"
        }
        val claimed = app.tasksStore.withTransaction {
            val chainId = dao.findGraph(req.graphId)?.scheduledChainId
            if (chainId != null) {
                val chain = dao.findChain(chainId)
                val deadline = chain?.let(ScheduledPayload::deadline) ?: 0L
                if (chain == null || chain.status == ExecutionOutcome.EXPIRED.label || deadline in 1L..now) {
                    dao.expireChainApprovals(chainId, now)
                    return@withTransaction false
                }
            }
            val won = dao.resolveApprovalStatus(approvalId, newStatus, now) == 1
            if (won && newStatus == "APPROVED_RULE") {
                grantTrustRule(req.toolId, req.scopeSuggestion, RiskTier.T2)
            }
            won
        }
        if (!claimed) {
            if (dao.findApproval(approvalId)?.status == "EXPIRED") {
                cancelApprovalNotification(approvalId)
                return Reply("The scheduled mission expired or was removed.", ExecutionOutcome.EXPIRED) to null
            }
            return Reply("Approval was already resolved.", ExecutionOutcome.CANCELLED) to null
        }
        cancelApprovalNotification(approvalId)

        val approved = newStatus != "REJECTED"
        recordAudit(
            toolId = req.toolId,
            actionSummary = "${if (approved) "Approved" else "Rejected"}: ${req.title}",
            riskTier = req.riskTier,
            policyDecision = newStatus,
            outcomeStatus = if (approved) "Approved" else "Rejected"
        )

        var dagResult: dev.mate.dag.DagExecutionResult? = null
        if (req.graphId.isNotBlank() && req.nodeId.isNotBlank()) {
            if (awaitDag) {
                dagResult = resumeGraphAndNotify(req, approvalId, approved)
            } else {
                scope.launch(Dispatchers.Main.immediate) {
                    resumeGraphAndNotify(req, approvalId, approved)
                }
            }
        }
        val reply = when {
            !approved -> Reply("Rejected: ${req.title}.", ExecutionOutcome.CANCELLED)
            dagResult != null -> Reply(dagResult.summary, dagResult.status, dagResult.messageEvidence)
            else -> Reply("Approved: ${req.title}.", ExecutionOutcome.DISPATCH_REQUESTED)
        }
        return reply to dagResult
    }

    private suspend fun resumeGraphAndNotify(
        req: ApprovalRequestEntity,
        approvalId: Long,
        approved: Boolean
    ): dev.mate.dag.DagExecutionResult? {
        val res = app.orchestrator.resolveDagApproval(req.graphId, req.nodeId, approved, approvalId = approvalId)
        val label = res.status.label
        ReminderScheduler.notifyUser(app, (80000 + approvalId).toInt(), "Mate · $label",
            if (app.preferences.privacyMode) label else res.summary)
        return res
    }

    suspend fun expireTimedOutApprovals(nowMs: Long = System.currentTimeMillis()): Int {
        val expired = dao.expiredApprovals(nowMs)
        var resolved = 0
        for (req in expired) {
            if (dao.resolveApprovalStatus(req.id, "EXPIRED", nowMs) != 1) continue
            resolved++
            cancelApprovalNotification(req.id)
            recordAudit(req.toolId, "Expired approval: ${req.title}", req.riskTier, "EXPIRED", "Expired")
            if (req.graphId.isNotBlank() && req.nodeId.isNotBlank()) {
                app.orchestrator.resolveDagApproval(req.graphId, req.nodeId, approved = false, expired = true)
            }
        }
        return resolved
    }

    suspend fun recoverResolvedGraphApprovals() {
        for (request in dao.resolvedApprovalsToRecover()) {
            app.orchestrator.resolveDagApproval(
                graphId = request.graphId,
                nodeId = request.nodeId,
                approved = request.status in setOf("APPROVED_ONCE", "APPROVED_RULE"),
                expired = request.status == "EXPIRED",
                approvalId = request.id
            )
        }
    }

    suspend fun recordAudit(
        toolId: String,
        actionSummary: String,
        riskTier: String,
        policyDecision: String,
        outcomeStatus: String,
        undoPayloadJson: String = ""
    ): Long {
        val now = System.currentTimeMillis()
        val cleanSummary = if (app.preferences.privacyMode) "Redacted action ($toolId)" else actionSummary.take(240)
        val cleanUndo = if (app.preferences.privacyMode) "" else undoPayloadJson
        return dao.insertAuditEvent(
            AuditEventEntity(
                uuid = UUID.randomUUID().toString(),
                toolId = toolId,
                actionSummary = cleanSummary,
                riskTier = riskTier,
                policyDecision = policyDecision,
                outcomeStatus = outcomeStatus,
                undoPayloadJson = cleanUndo,
                undone = false,
                createdAt = now,
                updatedAt = now,
                originDeviceId = DeviceIdentity.id(app)
            )
        )
    }

    suspend fun undoLastReversible(): Reply {
        val latest = dao.latestReversibleAudit() ?: return Reply("There is no recent reversible action to undo.", false)
        return undoAuditEvent(latest.id)
    }

    suspend fun undoAuditEvent(auditId: Long): Reply {
        val event = dao.findAuditEvent(auditId) ?: return Reply("Audit entry not found.", false)
        if (event.undone || event.undoPayloadJson.isBlank()) {
            return Reply("That action cannot be undone.", false)
        }
        val payload = JsonCodec.parseObject(event.undoPayloadJson).getOrNull()
            ?: return Reply("Undo payload was unreadable.", false)
        val kind = payload["undoKind"]?.toString().orEmpty()
        val now = System.currentTimeMillis()
        val reply = when (kind) {
            "ban_add" -> {
                val banId = (payload["banId"] as? Number)?.toLong() ?: -1L
                val label = payload["displayName"]?.toString().orEmpty()
                if (banId > 0L) {
                    dao.deleteBannedPerson(banId)
                    Reply("Undid ban for $label.")
                } else Reply("Banned record no longer exists.", false)
            }
            "ban_remove" -> {
                val bKind = payload["kind"]?.toString() ?: "PHONE"
                val name = payload["displayName"]?.toString().orEmpty()
                val identifier = payload["identifier"]?.toString().orEmpty()
                val key = payload["normalizedKey"]?.toString().orEmpty()
                dao.insertBannedPerson(
                    BannedPersonEntity(
                        kind = bKind,
                        displayName = name,
                        identifier = identifier,
                        normalizedKey = key,
                        muteMessages = payload["muteMessages"] as? Boolean ?: true,
                        autoAnswer = payload["autoAnswer"] as? Boolean ?: true,
                        createdAt = now,
                        enabled = payload["enabled"] as? Boolean ?: true
                    )
                )
                Reply("Restored $name to Quiet Guard.")
            }
            "note_create" -> {
                val noteId = (payload["noteId"] as? Number)?.toLong() ?: -1L
                val content = payload["content"]?.toString().orEmpty()
                if (noteId > 0L) {
                    dao.deleteNote(noteId)
                    if (content.isNotBlank()) app.memoryEngine.removeNoteMemory(content)
                    Reply("Undid saved note.")
                } else Reply("Note no longer exists.", false)
            }
            "note_delete" -> {
                val content = payload["content"]?.toString().orEmpty()
                if (content.isNotBlank()) {
                    dao.insertNote(NoteEntity(content = content, createdAt = now))
                    app.memoryEngine.remember("NOTE", content, importanceScore = 0.8f)
                    Reply("Restored deleted note.")
                } else Reply("Note content missing.", false)
            }
            "reminder_create" -> {
                val remId = (payload["reminderId"] as? Number)?.toLong() ?: -1L
                if (remId > 0L) {
                    ReminderScheduler.cancel(app, remId)
                    dao.deleteReminder(remId)
                    Reply("Undid saved reminder.")
                } else Reply("Reminder no longer exists.", false)
            }
            "reminder_delete" -> {
                val title = payload["title"]?.toString().orEmpty()
                val triggerAtMs = (payload["triggerAtMs"] as? Number)?.toLong() ?: 0L
                val tz = payload["timeZone"]?.toString() ?: java.time.ZoneId.systemDefault().id
                if (title.isNotBlank()) {
                    val entity = ReminderEntity(title = title, triggerAtMs = triggerAtMs, timeZone = tz)
                    val id = dao.insertReminder(entity)
                    if (triggerAtMs > now) ReminderScheduler.schedule(app, entity.copy(id = id))
                    Reply("Restored reminder “$title”.")
                } else Reply("Reminder title missing.", false)
            }
            else -> Reply("Unsupported undo type '$kind'.", false)
        }
        if (reply.completed) {
            dao.markAuditUndone(auditId, now)
            recordAudit(event.toolId, "Undid: ${event.actionSummary}", RiskTier.T1.name, "UNDO", "Completed")
        }
        return reply
    }

    private fun postApprovalNotification(req: ApprovalRequestEntity) {
        val nm = app.getSystemService(NotificationManager::class.java) ?: return
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL_APPROVALS, "Mate approvals", NotificationManager.IMPORTANCE_HIGH)
        )
        val notifId = approvalNotificationId(req.id)
        val oncePi = actionPendingIntent(req.id, "ONCE", notifId * 10 + 1)
        val rejectPi = actionPendingIntent(req.id, "REJECT", notifId * 10 + 3)

        val privacy = app.preferences.privacyMode
        val lockScreenVersion = Notification.Builder(app, CHANNEL_APPROVALS)
            .setSmallIcon(android.R.drawable.ic_dialog_alert)
            .setContentTitle("Approval needed (${req.riskTier})")
            .setContentText("Unlock to review the request.")
            .build()
        val builder = Notification.Builder(app, CHANNEL_APPROVALS)
            .setSmallIcon(android.R.drawable.ic_dialog_alert)
            .setContentTitle(if (privacy) "Approval needed (${req.riskTier})" else "Approval needed (${req.riskTier}): ${req.title}")
            .setContentText(if (privacy) "Open Mate to review the request." else req.summary)
            .setAutoCancel(true)
            .setVisibility(Notification.VISIBILITY_PRIVATE)
            .setPublicVersion(lockScreenVersion)
            .addAction(Notification.Action.Builder(null, "Approve Once", oncePi).build())

        if (req.riskTier != RiskTier.T3.name) {
            val rulePi = actionPendingIntent(req.id, "RULE", notifId * 10 + 2)
            builder.addAction(Notification.Action.Builder(null, "Always Allow", rulePi).build())
        }
        builder.addAction(Notification.Action.Builder(null, "Reject", rejectPi).build())
        nm.notify(notifId, builder.build())
    }

    internal fun cancelApprovalNotification(approvalId: Long) {
        app.getSystemService(NotificationManager::class.java)?.cancel(approvalNotificationId(approvalId))
    }

    private fun approvalNotificationId(approvalId: Long): Int = (70000 + approvalId).toInt()

    private fun actionPendingIntent(approvalId: Long, action: String, reqCode: Int): PendingIntent {
        val intent = Intent(app, ApprovalActionReceiver::class.java)
            .setPackage(app.packageName)
            .setAction(ApprovalActionReceiver.ACTION_RESOLVE)
            .setData(Uri.parse("mate://approval/$approvalId/$action"))
            .putExtra(ApprovalActionReceiver.EXTRA_APPROVAL_ID, approvalId)
            .putExtra(ApprovalActionReceiver.EXTRA_DECISION, action)
        return PendingIntent.getBroadcast(
            app,
            ((approvalId % 100_000L) * 10L + (reqCode % 10)).toInt(),
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    private fun TrustRuleEntity.toTrustRule() = TrustRule(
        id = id,
        uuid = uuid,
        toolId = toolId,
        scopePattern = scopePattern,
        maxRiskTier = runCatching { RiskTier.valueOf(maxRiskTier) }.getOrDefault(RiskTier.T2),
        enabled = enabled,
        expiresAtMs = expiresAtMs,
        updatedAt = updatedAt,
        originDeviceId = originDeviceId
    )
}
