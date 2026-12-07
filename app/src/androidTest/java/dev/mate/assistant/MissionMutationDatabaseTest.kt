package dev.mate.assistant

import android.content.Context
import androidx.room.Room
import androidx.room.withTransaction
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class MissionMutationDatabaseTest {
    @Test fun detachedVersionCannotClaimAnEditedMission() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val store = Room.inMemoryDatabaseBuilder(context, MateTasksStore::class.java).build()
        try {
            val dao = store.tasks()
            val now = 10_000L
            val id = dao.insertChain(ScheduledChainEntity(title = "Fixture", stepsRaw = "check battery", triggerAtMs = now,
                timeZone = "UTC", status = "Awaiting approval"))
            dao.insertGraph(TaskGraphEntity("old", "Fixture", "AWAITING_APPROVAL", scheduledChainId = id))
            store.withTransaction {
                dao.updateGraphStatus("old", "CANCELLED", "Superseded", now)
                dao.detachScheduledGraph("old")
                dao.insertGraph(TaskGraphEntity("new", "Replacement", "AWAITING_APPROVAL", scheduledChainId = id))
            }
            assertEquals(0, dao.claimChainForApproval(id, "old", now))
            assertEquals("new", dao.findGraphByChain(id)?.graphId)
            assertEquals(1, dao.claimChainForApproval(id, "new", now))
            assertEquals(0, dao.deleteChain(id))
            assertEquals("Running", dao.findChain(id)?.status)
        } finally { store.close() }
    }

    @Test fun historyDeletionPreservesActiveAndUnrelatedRequests() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val store = Room.inMemoryDatabaseBuilder(context, MateStore::class.java).build()
        try {
            val dao = store.exchanges()
            dao.record(Exchange("running", "fixture", 10L, "Battery", "…", "Battery", false, "Running"))
            dao.record(Exchange("finished", "fixture", 20L, "Battery", "Verified", "Battery", true, "Verified complete"))
            dao.record(Exchange("other", "another", 50L, "Date", "Verified", "Date", true, "Verified complete"))
            dao.step(ExecutionStep(requestId = "finished", action = INTERPRETATION_STEP, status = "RULES", targetPackage = "", createdAt = 20L))
            assertEquals(0, dao.deleteThread("fixture"))
            assertEquals(1, dao.deleteRange(0L, 30L))
            assertNotNull(dao.find("other"))
            assertNotNull(dao.find("running"))
            assertNull(dao.find("finished"))
        } finally { store.close() }
    }
}
