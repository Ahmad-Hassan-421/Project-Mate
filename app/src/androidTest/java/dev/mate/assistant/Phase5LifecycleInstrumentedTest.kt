package dev.mate.assistant

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.mate.dag.*
import dev.mate.tools.*
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class Phase5LifecycleInstrumentedTest {

    @Test
    fun approvalRejectAndAlwaysAllowRuleAndBootRecoveryWorkEndToEnd() = runBlocking {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val app = ctx.applicationContext as MateApp
        val dao = app.tasksStore.tasks()
        val toolId = "test.phase5.guard_tool"

        app.auton.toolRegistry.register(object : AgentTool {
            override val id = toolId
            override val name = "Phase 5 Tool"
            override val description = "Verifies reject & rule approval lifecycle"
            override val capabilities = setOf("phase5_cap")
            override val parameterSchema = ToolSchema()
            override val riskTier = RiskTier.T2
            override val executionLayer = ExecutionLayer.NATIVE_API
            override val requiresForeground = false
            override val requiresNetwork = false
            override suspend fun execute(params: ToolParams, ctx: ToolExecutionContext) =
                ToolResult(true, "Phase 5 ok")
        })

        try {
            // Rejecting the pending approval cancels the graph.
            val rejectGraphId = "p5-rej-${UUID.randomUUID()}"
            val rejectGraph = DagGraphSpec(
                graphId = rejectGraphId,
                title = "Phase 5 Reject Test",
                nodes = listOf(DagNodeSpec("n1", DagNodeType.TOOL_CALL, "Step 1", toolOrSubagentId = toolId))
            )
            app.orchestrator.dagEngine.submitAndRun(
                rejectGraph,
                ToolExecutionContext("t", rejectGraphId, "dev.mate.assistant", false, false, false)
            )
            val rejApproval = app.autonomy.enqueueApproval(
                graphId = rejectGraphId,
                nodeId = "n1",
                toolId = toolId,
                riskTier = RiskTier.T2,
                title = "Reject test",
                summary = "Verify reject",
                scopeSuggestion = "recipient:TestOnly"
            )
            val (rejReply, rejDag) = app.autonomy.resolveApprovalAndAwaitDag(rejApproval.id, "REJECT", awaitDag = true)
            assertFalse(rejReply.completed)
            assertEquals(DagGraphStatus.CANCELLED, rejDag?.status)

            // 2. RULE ("Always Allow") creates scoped trust rule & completes DAG
            val ruleGraphId = "p5-rule-${UUID.randomUUID()}"
            val ruleGraph = DagGraphSpec(
                graphId = ruleGraphId,
                title = "Phase 5 Rule Test",
                nodes = listOf(DagNodeSpec("n1", DagNodeType.TOOL_CALL, "Step 1", toolOrSubagentId = toolId))
            )
            app.orchestrator.dagEngine.submitAndRun(
                ruleGraph,
                ToolExecutionContext("t", ruleGraphId, "dev.mate.assistant", false, false, false)
            )
            val ruleApproval = app.autonomy.enqueueApproval(
                graphId = ruleGraphId,
                nodeId = "n1",
                toolId = toolId,
                riskTier = RiskTier.T2,
                title = "Always allow test",
                summary = "Verify rule grant",
                scopeSuggestion = "recipient:Phase5Target"
            )
            val (ruleReply, ruleDag) = app.autonomy.resolveApprovalAndAwaitDag(ruleApproval.id, "RULE", awaitDag = true)
            assertTrue(ruleReply.completed)
            assertEquals(DagGraphStatus.SUCCEEDED, ruleDag?.status)

            val savedRule = dao.findTrustRule(toolId, "recipient:Phase5Target")
            assertNotNull(savedRule)
            savedRule?.let { dao.deleteTrustRule(it.id) }

            // Rearming alarms in a live process must never recover active executions.
            app.schedulerRecovery.await()
            val interruptedId = "p5-boot-${UUID.randomUUID()}"
            dao.insertGraph(
                TaskGraphEntity(
                    graphId = interruptedId,
                    title = "Interrupted on reboot",
                    status = DagGraphStatus.RUNNING.name,
                    summary = "Running",
                    scheduledChainId = null,
                    createdAt = System.currentTimeMillis(),
                    updatedAt = System.currentTimeMillis(),
                    originDeviceId = "test"
                )
            )
            val summary = BootRecoveryCoordinator.recover(app)
            assertTrue(summary.userUnlocked)
            val recoveredGraph = dao.findGraph(interruptedId)
            assertEquals(DagGraphStatus.RUNNING.name, recoveredGraph?.status)

            // 4. SystemGuardHealth evaluates without throwing & builds fix intents
            val health = SystemGuardHealth.evaluate(ctx)
            assertEquals(5, health.items.size)
            HealthFixAction.values().forEach { act ->
                assertNotNull(SystemGuardHealth.fixIntent(ctx, act).action)
            }
        } finally {
            app.auton.toolRegistry.unregister(toolId)
        }
    }
}
