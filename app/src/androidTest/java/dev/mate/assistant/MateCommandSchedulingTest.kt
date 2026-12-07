package dev.mate.assistant

import android.test.InstrumentationTestCase
import androidx.room.Room
import dev.mate.commands.AgentCommand
import dev.mate.commands.AgentParser
import dev.mate.commands.CommunicationKind
import dev.mate.commands.CommunicationPolicy
import dev.mate.commands.ExecutionOutcome
import dev.mate.commands.Reply
import dev.mate.tools.ScheduledExecutionMode
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import java.time.ZoneId
import java.util.UUID

@Suppress("DEPRECATION")
class MateCommandSchedulingTest : InstrumentationTestCase() {
    private val app get() = instrumentation.targetContext.applicationContext as MateApp

    fun testSendSchedulesCaptureFixedAppAndPayload() = runBlocking {
        val dao = app.tasksStore.tasks()
        val ids = mutableListOf<Long>()
        val prefs = app.preferences
        val previous = prefs.defaultMessagingApp
        val now = System.currentTimeMillis()
        try {
            prefs.defaultMessagingApp = CommunicationPolicy.whatsappPackage
            val requests = listOf(
                "Open WhatsApp and send MateFixture helo in 1 minute" to "helo",
                "Send MateFixture helo after one minute" to "helo",
                "Send MateFixture \"line one\nsee you in 1 minute!\" with 1 min time" to "line one\nsee you in 1 minute!"
            )
            for ((index, sample) in requests.withIndex()) {
                val requestedAt = now + index
                val command = AgentParser.parse(sample.first) as AgentCommand.ScheduledChain
                val reply = TasksExecutor(app).handleScheduledChain(command, requestedAt = requestedAt)
                assertEquals(reply.body, ExecutionOutcome.SCHEDULED, reply.outcome)
                val chain = dao.observeScheduledChains().first().single { it.createdAt == requestedAt }
                ids.add(chain.id)
                ReminderScheduler.cancelChain(app, chain.id)
                assertEquals(requestedAt + 60_000, chain.triggerAtMs)
                assertTrue(reply.body.contains(ReminderScheduler.formatTrigger(chain.triggerAtMs, ZoneId.of(chain.timeZone))))
                assertEquals("Scheduled", chain.status)
                val message = ScheduledPayload.decode(chain.stepsRaw).filterIsInstance<AgentCommand.Communicate>().single()
                assertEquals(AgentCommand.Communicate(CommunicationKind.Message, "MateFixture", sample.second,
                    CommunicationPolicy.whatsappPackage), message)
                assertNull(ReminderScheduler.runChain(app, app, chain.id))
            }
            prefs.defaultMessagingApp = ""
            val noApp = AgentParser.parse("Send MateFixture helo a minute from now") as AgentCommand.ScheduledChain
            assertTrue(TasksExecutor(app).handleScheduledChain(noApp).body.startsWith("Which app"))
            assertEquals(ExecutionOutcome.SCHEDULED,
                TasksExecutor(app).handleScheduledChain(noApp, conversationApp = "WhatsApp", requestedAt = now + 20).outcome)
            val contextual = dao.observeScheduledChains().first().single { it.createdAt == now + 20 }
            ids.add(contextual.id)
            ReminderScheduler.cancelChain(app, contextual.id)
            assertEquals(CommunicationPolicy.whatsappPackage,
                (ScheduledPayload.decode(contextual.stepsRaw).single() as AgentCommand.Communicate).app)
        } finally {
            for (id in ids) {
                if (dao.deleteChain(id) == 1) ReminderScheduler.cancelChain(app, id)
            }
            prefs.defaultMessagingApp = previous
        }
    }

    fun testPersistedClaimAndCancellation() = runBlocking {
        val context = instrumentation.targetContext
        val name = "mate-fixture-${UUID.randomUUID()}.db"
        suspend fun <T> usingDatabase(block: suspend (TasksDao) -> T): T {
            val db = Room.databaseBuilder(context, MateTasksStore::class.java, name).build()
            return try { block(db.tasks()) } finally { db.close() }
        }
        val due = System.currentTimeMillis() + 60_000
        val chain = ScheduledChainEntity(title = "isolated fixture", stepsRaw = "Check battery", triggerAtMs = due, timeZone = "UTC")
        try {
            val id = usingDatabase { it.insertChain(chain) }
            usingDatabase { dao ->
                assertEquals(due, dao.findChain(id)?.triggerAtMs)
                assertEquals(0, dao.claimChain(id, due - 1))
                val claims = List(8) { async { dao.claimChain(id, due) } }.awaitAll()
                assertEquals(1, claims.sum())
                assertEquals(0, dao.deleteChain(id))
            }
            usingDatabase { dao ->
                assertEquals(1, dao.recoverInterruptedChains())
                assertEquals("Outcome unknown", dao.findChain(id)?.status)
                assertEquals(0, dao.claimChain(id, due + 1))
                val cancel = dao.insertChain(chain)
                assertEquals(1, dao.deleteChain(cancel))
                assertEquals(0, dao.claimChain(cancel, due + 1))
            }
        } finally { context.deleteDatabase(name) }
        Unit
    }

    fun testRealSchedulerRunsLocalFactAndRejectsDoubleExecution() = runBlocking {
        val now = System.currentTimeMillis()
        val dao = app.tasksStore.tasks()
        val name = "Mate scheduler fixture ${UUID.randomUUID()}"
        val chain = ScheduledChainEntity(title = name, stepsRaw = "Check battery", triggerAtMs = now + 60_000, timeZone = "UTC")
        val id = dao.insertChain(chain)
        try {
            assertNull(ReminderScheduler.runChain(app, app, id))
            ReminderScheduler.scheduleChain(app, chain.copy(id = id))
            withTimeout(75_000) {
                while (dao.findChain(id)?.status in listOf("Scheduled", "Running")) delay(100)
            }
            val completed = dao.findChain(id)
            assertEquals(ExecutionOutcome.SUCCEEDED.label, completed?.status)
            assertTrue(System.currentTimeMillis() >= chain.triggerAtMs)
            assertTrue(completed?.lastOutput.orEmpty().contains("battery", true))
            assertNull(ReminderScheduler.runChain(app, app, id, early = true) { error("Task was dispatched twice") })
        } finally {
            ReminderScheduler.cancelChain(app, id)
            dao.deleteChain(id)
        }
        Unit
    }

    fun testMissingScreenControlsKeepsDueAppTaskPending() = runBlocking {
        assertNull("Use an isolated Mate installation with screen controls off", MateControls.active)
        val dao = app.tasksStore.tasks()
        val chain = ScheduledChainEntity(title = "Isolated permission fixture", stepsRaw = "Open Calculator",
            triggerAtMs = System.currentTimeMillis() - 1, timeZone = "UTC",
            executionMode = ScheduledExecutionMode.ALLOW_FOREGROUND.name)
        val id = dao.insertChain(chain)
        try {
            val result = ReminderScheduler.runChain(app, app, id)
            assertTrue(result?.outcome in setOf(ExecutionOutcome.WAITING_PERMISSIONS, ExecutionOutcome.PAUSED_UNLOCK))
            assertTrue(dao.findChain(id)?.status in setOf("Pending unlock", "Pending controls"))
        } finally {
            dao.deleteChain(id)
        }
        Unit
    }

    fun testExpiredMissionDoesNotCallExecutorEvenWhenRunNowIsRequested() = runBlocking {
        val dao = app.tasksStore.tasks()
        val now = System.currentTimeMillis()
        val id = dao.insertChain(ScheduledChainEntity(
            title = "Expired fixture", stepsRaw = "Check battery", triggerAtMs = now - 60_000,
            timeZone = "UTC", expiresAtMs = now - 1
        ))
        try {
            val result = ReminderScheduler.runChain(app, app, id, early = true) { error("An expired mission executed") }
            assertEquals(ExecutionOutcome.EXPIRED, result?.outcome)
            assertEquals("Expired", dao.findChain(id)?.status)
        } finally {
            dao.deleteChain(id)
        }
        Unit
    }
}
