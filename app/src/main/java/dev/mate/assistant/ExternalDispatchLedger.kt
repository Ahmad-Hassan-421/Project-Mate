package dev.mate.assistant

import dev.mate.commands.ExecutionOutcome
import dev.mate.commands.MessageEvidence
import dev.mate.commands.Reply
import dev.mate.tools.ToolExecutionContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.util.UUID

/** Claims an external action before invoking its adapter. A claim is never replayed automatically. */
internal class ExternalDispatchLedger(private val app: MateApp) {
    private val dao get() = app.tasksStore.tasks()

    suspend fun priorResult(ctx: ToolExecutionContext): Reply? {
        app.schedulerRecovery.await()
        return priorResult(ctx.executionId(), ctx.executionNodeId())
    }

    suspend fun priorResult(executionId: String, nodeId: String): Reply? =
        dao.findDispatch(executionId, nodeId)?.toReply()

    suspend fun dispatch(
        ctx: ToolExecutionContext,
        channel: String,
        perform: suspend () -> Reply
    ): Reply {
        app.schedulerRecovery.await()
        if (ctx.scheduledDeadlineMs in 1L..System.currentTimeMillis()) {
            return Reply("The execution deadline passed before dispatch.", ExecutionOutcome.EXPIRED)
        }
        val attempt = ExternalDispatchEntity(
            attemptId = UUID.randomUUID().toString(),
            executionId = ctx.executionId(),
            nodeId = ctx.executionNodeId(),
            requestId = ctx.requestId,
            scheduledChainId = ctx.scheduledChainId,
            approvalId = ctx.approvalId,
            channel = channel,
            outcome = ExecutionOutcome.RUNNING.name,
            updatedAt = System.currentTimeMillis()
        )
        if (dao.insertDispatch(attempt) == -1L) {
            return dao.findDispatch(attempt.executionId, attempt.nodeId)?.toReply() ?: unknown()
        }
        val reply = try {
            currentCoroutineContext().ensureActive()
            if (ctx.scheduledDeadlineMs in 1L..System.currentTimeMillis()) {
                Reply("The execution deadline passed before dispatch.", ExecutionOutcome.EXPIRED)
            } else perform()
        } catch (cancelled: CancellationException) {
            finish(attempt.attemptId, unknown())
            throw cancelled
        } catch (_: Exception) {
            unknown()
        }
        return if (finish(attempt.attemptId, reply)) reply else unknown()
    }

    private suspend fun finish(attemptId: String, reply: Reply): Boolean = withContext(NonCancellable) {
        try {
            dao.finishDispatch(attemptId, reply.outcome.name, reply.messageEvidence?.name, System.currentTimeMillis()) == 1
        } catch (_: android.database.sqlite.SQLiteException) {
            false
        }
    }

    private fun ToolExecutionContext.executionId() = workflowId ?: "request:$requestId"
    private fun ToolExecutionContext.executionNodeId() =
        workflowNodeId ?: (extras["reactStep"] as? Int)?.let { "step-$it" } ?: "command"

    private fun unknown() = Reply(
        "A prior dispatch may have reached the target app. Check there before authorizing a new attempt.",
        ExecutionOutcome.OUTCOME_UNKNOWN
    )

    private fun ExternalDispatchEntity.toReply(): Reply {
        val state = ExecutionOutcome.entries.firstOrNull { it.name == outcome }
        val observed = MessageEvidence.entries.firstOrNull { it.name == evidence }
        return when (state) {
            ExecutionOutcome.DISPATCH_REQUESTED, ExecutionOutcome.DISPATCH_UNVERIFIED ->
                Reply("Mate already requested this action. Check the target app for the result.", state, observed)
            ExecutionOutcome.SUCCEEDED ->
                Reply("Mate already verified this action.", state, observed)
            ExecutionOutcome.FAILED ->
                Reply("The prior dispatch was declined. Authorize a new attempt to retry.", ExecutionOutcome.CANCELLED, observed)
            ExecutionOutcome.EXPIRED -> Reply("The execution deadline passed before dispatch.", state, observed)
            else -> unknown()
        }
    }
}
