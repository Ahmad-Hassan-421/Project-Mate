package dev.mate.assistant

import androidx.room.withTransaction
import dev.mate.commands.AgentCommand
import dev.mate.commands.ExecutionOutcome
import dev.mate.commands.Reply
import dev.mate.dag.DagBuilder
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import java.util.UUID

/** Coordinates saved mission changes with the scheduler and keeps old dispatch evidence intact. */
internal class ScheduledMissionEditor(private val app: MateApp) {
    private val dao get() = app.tasksStore.tasks()

    suspend fun replace(expected: ScheduledChainEntity, next: ScheduledChainEntity, commands: List<AgentCommand>): Reply =
        ReminderScheduler.changeSchedule {
            val replacement = next.copy(id = expected.id, createdAt = expected.createdAt)
            val oldApprovalIds = app.tasksStore.withTransaction {
                val current = dao.findChain(expected.id) ?: return@withTransaction null
                if (current != expected || current.status !in editable || replacement.triggerAtMs <= System.currentTimeMillis()) {
                    return@withTransaction null
                }
                val previous = dao.findGraphByChain(current.id)
                val previousId = previous?.graphId ?: "chain-${current.id}"
                if (!canReplaceWorkflow(previous?.status, dao.findNodesForGraph(previousId).map { it.status },
                        dao.graphHasDispatchAttempt(previousId), dao.graphHasApprovedRequest(previousId))) {
                    return@withTransaction null
                }
                val approvals = retireGraph(current.id, previous, "Superseded by a mission edit.", detach = true)
                check(dao.updateChain(replacement) == 1)
                val graph = DagBuilder.fromCommands("chain-${current.id}-${UUID.randomUUID()}", replacement.title, commands,
                    app.auton.reasonerV2, app.auton.toolRegistry)
                RoomDagStoreAdapter(app).saveGraphWithChain(graph, scheduledChainId = current.id)
                approvals
            } ?: return@changeSchedule Reply("That mission has changed or started. Edit an unstarted mission with a future time.", ExecutionOutcome.NEEDS_CLARIFICATION)
            withContext(NonCancellable) {
                closeOldSchedule(expected.id, oldApprovalIds)
                val alarm = ReminderScheduler.scheduleChain(app, replacement)
                Reply("Mission updated for ${ReminderScheduler.formatTrigger(replacement.triggerAtMs)}. ${alarm.description}", ExecutionOutcome.SCHEDULED)
            }
        } ?: busyReply()

    suspend fun remove(expected: ScheduledChainEntity, delete: Boolean): Reply = ReminderScheduler.changeSchedule {
        val approvals = app.tasksStore.withTransaction {
            val current = dao.findChain(expected.id) ?: return@withTransaction null
            if (current != expected || current.status == ExecutionOutcome.RUNNING.label) return@withTransaction null
            if (delete && current.status in cancellable || !delete && current.status !in cancellable) return@withTransaction null
            val graph = dao.findGraphByChain(current.id)
            if (dao.graphHasRunningDispatch(graph?.graphId ?: "chain-${current.id}") || graph?.status == ExecutionOutcome.RUNNING.name) {
                return@withTransaction null
            }
            val cancelled = retireGraph(current.id, graph, "Mission cancelled by the user.", detach = delete, cancelGraph = !delete)
            if (delete) check(dao.deleteChain(current.id) == 1)
            else check(dao.updateChain(current.copy(status = ExecutionOutcome.CANCELLED.label, lastOutput = "Future execution cancelled.")) == 1)
            cancelled
        } ?: return@changeSchedule Reply("The mission changed or an action is running. Wait for its result before trying again.", ExecutionOutcome.NEEDS_CLARIFICATION)
        withContext(NonCancellable) { closeOldSchedule(expected.id, approvals) }
        if (delete) Reply("Saved mission removed.") else Reply("Future mission execution cancelled.", ExecutionOutcome.CANCELLED)
    } ?: busyReply()

    private suspend fun retireGraph(chainId: Long, graph: TaskGraphEntity?, reason: String, detach: Boolean, cancelGraph: Boolean = true): List<Long> {
        val graphId = graph?.graphId ?: return emptyList()
        val approvals = dao.pendingGraphApprovalIds(graphId)
        val now = System.currentTimeMillis()
        dao.expireChainApprovals(chainId, now)
        if (cancelGraph) dao.updateGraphStatus(graphId, ExecutionOutcome.CANCELLED.name, reason, now)
        if (detach) dao.detachScheduledGraph(graphId)
        return approvals
    }

    private fun closeOldSchedule(id: Long, approvals: List<Long>) {
        ReminderScheduler.cancelChain(app, id)
        approvals.forEach(app.autonomy::cancelApprovalNotification)
    }

    private fun busyReply() = Reply("A scheduled action is running. Wait for its result before changing missions.", ExecutionOutcome.WAITING_FOREGROUND)

    companion object {
        val editable = setOf(ExecutionOutcome.SCHEDULED, ExecutionOutcome.PAUSED_UNLOCK, ExecutionOutcome.WAITING_PERMISSIONS,
            ExecutionOutcome.WAITING_FOREGROUND, ExecutionOutcome.WAITING_NETWORK, ExecutionOutcome.AWAITING_APPROVAL).mapTo(hashSetOf()) { it.label }
        val cancellable = editable + setOf(ExecutionOutcome.NEEDS_INPUT.label, ExecutionOutcome.NEEDS_CLARIFICATION.label)
        private val editableGraph = setOf("PENDING", "PAUSED_UNLOCK", "WAITING_PERMISSIONS", "WAITING_FOREGROUND", "WAITING_NETWORK", "AWAITING_APPROVAL")

        internal fun canReplaceWorkflow(graph: String?, nodes: List<String>, hasDispatch: Boolean, alreadyApproved: Boolean): Boolean =
            !hasDispatch && !alreadyApproved && (graph == null || graph in editableGraph) && nodes.all { it in editableGraph }
    }
}
