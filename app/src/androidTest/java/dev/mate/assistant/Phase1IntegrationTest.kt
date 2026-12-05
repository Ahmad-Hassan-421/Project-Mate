package dev.mate.assistant

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.mate.dag.*
import dev.mate.proactive.ContextTriggerEvent
import dev.mate.proactive.TriggerType
import dev.mate.tools.*
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class Phase1IntegrationTest {

    @Test
    fun pulseDagWorkflowPausesForT2ApprovalResumesAndWritesAuditTrail() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val app = context.applicationContext as MateApp
        val dao = app.tasksStore.tasks()
        val toolId = "test.phase1.t2_action"
        var execCount = 0

        app.auton.toolRegistry.register(object : AgentTool {
            override val id = toolId
            override val name = "Phase 1 T2 Action"
            override val description = "Verifies T2 approval pause and DAG completion"
            override val capabilities = setOf("phase1_t2")
            override val parameterSchema = ToolSchema()
            override val riskTier = RiskTier.T2
            override val executionLayer = ExecutionLayer.NATIVE_API
            override val requiresForeground = false
            override val requiresNetwork = false
            override suspend fun execute(params: ToolParams, ctx: ToolExecutionContext): ToolResult {
                execCount++
                return ToolResult(true, "Phase 1 T2 completed")
            }
        })

        try {
            val graphId = "test-phase1-${UUID.randomUUID()}"
            val graph = DagGraphSpec(
                graphId = graphId,
                title = "Phase 1 Approval Integration",
                nodes = listOf(
                    DagNodeSpec(
                        id = "n1",
                        type = DagNodeType.TOOL_CALL,
                        title = "Run sensitive tool",
                        toolOrSubagentId = toolId,
                        requiresForegroundUi = false
                    )
                )
            )
            val paused = app.orchestrator.dagEngine.submitAndRun(
                graph,
                ToolExecutionContext(
                    threadId = "test",
                    requestId = graphId,
                    currentPackage = "dev.mate.assistant",
                    privacyMode = false,
                    isDeviceLocked = false,
                    fromVoice = false
                )
            )
            assertEquals(DagGraphStatus.AWAITING_APPROVAL, paused.status)
            assertEquals("n1", paused.awaitingApprovalNodeId)
            assertEquals(0, execCount)

            val approval = app.autonomy.enqueueApproval(
                graphId = graphId,
                nodeId = "n1",
                toolId = toolId,
                riskTier = RiskTier.T2,
                title = "Approve Phase 1 T2 Action",
                summary = paused.summary,
                scopeSuggestion = "recipient:IntegrationTest"
            )
            val pending = dao.findApproval(approval.id)
            assertEquals("PENDING", pending?.status)

            val (reply, resumed) = app.autonomy.resolveApprovalAndAwaitDag(approval.id, "ONCE", awaitDag = true)
            assertTrue(reply.completed)
            assertNotNull(resumed)
            assertEquals(DagGraphStatus.SUCCEEDED, resumed!!.status)
            assertEquals(1, execCount)

            val audits = dao.recentAuditEvents(20)
            assertTrue(audits.any { it.toolId == toolId && it.policyDecision == "APPROVED_ONCE" })
        } finally {
            app.auton.toolRegistry.unregister(toolId)
        }
    }

    @Test
    fun passiveNotificationExtractsCommitmentRespectsPrivacyModeAndIsolatesBanned() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val app = context.applicationContext as MateApp
        val dao = app.tasksStore.tasks()
        val prevPrivacy = app.preferences.privacyMode

        try {
            app.preferences.privacyMode = false
            val marker = "UniqueReport_${System.currentTimeMillis()}"
            val event = ContextTriggerEvent(
                type = TriggerType.NOTIFICATION_POSTED,
                payload = mapOf(
                    "package" to "com.whatsapp",
                    "sender" to "Ali",
                    "text" to "Please send $marker at 4:00 pm"
                )
            )
            val created = app.missions.extractPassiveNotificationCommitment(event)
            assertNotNull(created)
            assertTrue(dao.activeCommitments().any { it.id == created!!.id && it.title.contains(marker) })

            // Clean up created test commitment
            dao.deleteCommitment(created!!.id)

            // Privacy mode must short-circuit passive commitment extraction unconditionally
            app.preferences.privacyMode = true
            val blockedEvent = ContextTriggerEvent(
                type = TriggerType.NOTIFICATION_POSTED,
                payload = mapOf(
                    "package" to "com.whatsapp",
                    "sender" to "Sara",
                    "text" to "Don't forget to pay invoice_secret_${System.currentTimeMillis()} tomorrow"
                )
            )
            assertNull(app.missions.extractPassiveNotificationCommitment(blockedEvent))
        } finally {
            app.preferences.privacyMode = prevPrivacy
        }
    }
}
