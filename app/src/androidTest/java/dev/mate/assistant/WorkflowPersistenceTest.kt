package dev.mate.assistant

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.mate.commands.ExecutionOutcome
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test
import org.junit.runner.RunWith
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class WorkflowPersistenceTest {
    @Test
    fun reopenedDatabasePreservesDispatchClaimAndApprovalHasOneWinner() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val name = "workflow-recovery-${UUID.randomUUID()}.db"
        suspend fun withDatabase(test: suspend (TasksDao) -> Unit) {
            val database = Room.databaseBuilder(context, MateTasksStore::class.java, name).build()
            try {
                test(database.tasks())
            } finally {
                database.close()
            }
        }
        val attempt = ExternalDispatchEntity(
            attemptId = "attempt-1",
            executionId = "chain-1",
            nodeId = "n1",
            requestId = "r1",
            scheduledChainId = 1,
            approvalId = 8,
            channel = "whatsapp_message",
            outcome = ExecutionOutcome.RUNNING.name,
            updatedAt = 100
        )
        try {
            withDatabase { dao ->
                assertNotEquals(-1L, dao.insertDispatch(attempt))
            }
            withDatabase { dao ->
                assertEquals(1, dao.recoverInterruptedDispatches(150))
                assertEquals(-1L, dao.insertDispatch(attempt.copy(attemptId = "duplicate")))
                val saved = dao.findDispatch(attempt.executionId, attempt.nodeId)
                assertEquals(ExecutionOutcome.OUTCOME_UNKNOWN.name, saved?.outcome)
                assertEquals(attempt.approvalId, saved?.approvalId)
                assertEquals(attempt.scheduledChainId, saved?.scheduledChainId)

                val approvalId = dao.insertApproval(ApprovalRequestEntity(
                    uuid = "approval-fixture", toolId = "fixture", riskTier = "T2",
                    title = "Fixture", summary = "Fixture", expiresAtMs = 200
                ))
                val claims = List(8) { async { dao.resolveApprovalStatus(approvalId, "APPROVED_ONCE", 150) } }.awaitAll()
                assertEquals(1, claims.sum())
                assertEquals("APPROVED_ONCE", dao.findApproval(approvalId)?.status)
                assertEquals(0, dao.resolveApprovalStatus(approvalId, "REJECTED", 151))
            }
        } finally {
            context.deleteDatabase(name)
        }
        Unit
    }
}
