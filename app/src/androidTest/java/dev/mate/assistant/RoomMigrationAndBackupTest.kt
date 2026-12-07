package dev.mate.assistant

import android.content.Context
import androidx.room.Room
import androidx.room.testing.MigrationTestHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.mate.memory.BrainBackupGroup
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class RoomMigrationAndBackupTest {

    @get:Rule
    val tasksHelper = MigrationTestHelper(
        InstrumentationRegistry.getInstrumentation(),
        MateTasksStore::class.java,
        emptyList(),
        FrameworkSQLiteOpenHelperFactory()
    )

    @get:Rule
    val storeHelper = MigrationTestHelper(
        InstrumentationRegistry.getInstrumentation(),
        MateStore::class.java,
        emptyList(),
        FrameworkSQLiteOpenHelperFactory()
    )

    @Test
    fun migrateMateTasksStoreV1ToV8PreservesAllV096RowsOnRealAndroidSqlite() {
        val dbName = "migration-tasks-v1-v8-test"
        InstrumentationRegistry.getInstrumentation().targetContext.deleteDatabase(dbName)

        tasksHelper.createDatabase(dbName, 1).apply {
            execSQL("INSERT INTO reminders (title, triggerAtMs, timeZone, completed, createdAt) VALUES ('Pay bill', 9000, 'UTC', 0, 100)")
            execSQL("INSERT INTO notes (content, createdAt) VALUES ('Gate code 4412', 100)")
            execSQL("INSERT INTO routines (name, stepsRaw, createdAt) VALUES ('morning', 'check battery', 100)")
            execSQL("INSERT INTO scheduled_chains (title, stepsRaw, triggerAtMs, timeZone, status, lastOutput, createdAt) VALUES ('Ping', '[]', 9000, 'UTC', 'Scheduled', '', 100)")
            execSQL("INSERT INTO banned_people (kind, displayName, identifier, normalizedKey, muteMessages, autoAnswer, createdAt) VALUES ('PHONE', 'Spam', '03001234567', '3001234567', 1, 1, 100)")
            execSQL("INSERT INTO banned_call_records (source, personLabel, identifier, actionTaken, durationSec, createdAt) VALUES ('Phone', 'Spam', '03001234567', 'Rejected', 0, 100)")
            execSQL("INSERT INTO auton_lessons (kind, patternKey, contextPkg, resolution, failureReason, failCount, successCount, updatedAt) VALUES ('PHRASE_FIX', 'check juice', '', 'check battery', '', 0, 2, 100)")
            close()
        }

        val migrated = tasksHelper.runMigrationsAndValidate(
            dbName,
            9,
            true,
            MateTasksStore.MIGRATION_1_2,
            MateTasksStore.MIGRATION_2_3,
            MateTasksStore.MIGRATION_3_4,
            MateTasksStore.MIGRATION_4_5,
            MateTasksStore.MIGRATION_5_6,
            MateTasksStore.MIGRATION_6_7,
            MateTasksStore.MIGRATION_7_8,
            MateTasksStore.MIGRATION_8_9
        )

        migrated.query("SELECT title FROM reminders").use { c ->
            assertTrue(c.moveToFirst()); assertEquals("Pay bill", c.getString(0))
        }
        migrated.query("SELECT content FROM notes").use { c ->
            assertTrue(c.moveToFirst()); assertEquals("Gate code 4412", c.getString(0))
        }
        migrated.query("SELECT normalizedKey, enabled FROM banned_people").use { c ->
            assertTrue(c.moveToFirst()); assertEquals("3001234567", c.getString(0)); assertEquals(1, c.getInt(1))
        }
        migrated.close()

        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val room = Room.databaseBuilder(ctx, MateTasksStore::class.java, dbName)
            .addMigrations(
                MateTasksStore.MIGRATION_1_2,
                MateTasksStore.MIGRATION_2_3,
                MateTasksStore.MIGRATION_3_4,
                MateTasksStore.MIGRATION_4_5,
                MateTasksStore.MIGRATION_5_6,
                MateTasksStore.MIGRATION_6_7,
                MateTasksStore.MIGRATION_7_8,
                MateTasksStore.MIGRATION_8_9
            )
            .build()
        try {
            runBlocking {
                assertEquals(1, room.tasks().allNotes().size)
                assertEquals(1, room.tasks().allBannedPeople().size)
                assertEquals(1, room.tasks().recentLessons().size)
            }
        } finally {
            room.close()
            ctx.deleteDatabase(dbName)
        }
    }

    @Test
    fun migrateMateStoreV1ToV2PreservesExchangesOnRealAndroidSqlite() {
        val dbName = "migration-store-v1-v2-test"
        InstrumentationRegistry.getInstrumentation().targetContext.deleteDatabase(dbName)

        storeHelper.createDatabase(dbName, 1).apply {
            execSQL(
                "INSERT INTO exchanges (requestId, threadId, createdAt, question, answer, task, completed) " +
                    "VALUES ('req-1', 'thr-1', 1000, 'What time?', '10:00 AM', 'Facts', 1)"
            )
            close()
        }

        val migrated = storeHelper.runMigrationsAndValidate(dbName, 2, true, MateStore.MIGRATION_1_2)
        migrated.query("SELECT question, status FROM exchanges WHERE requestId = 'req-1'").use { c ->
            assertTrue(c.moveToFirst())
            assertEquals("What time?", c.getString(0))
            assertEquals("Completed", c.getString(1))
        }
        migrated.close()
        InstrumentationRegistry.getInstrumentation().targetContext.deleteDatabase(dbName)
    }

    @Test
    fun encryptedBrainBackupExportsRestoresTransactionallyAndSkipsPrivacyRedactedByDefault() = runBlocking {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val app = ctx.applicationContext as MateApp
        val isolated = Room.inMemoryDatabaseBuilder(ctx, MateTasksStore::class.java).build()
        try {
            val dao = isolated.tasks()
            val manager = BrainBackupManager(app, isolated) {}
            val noteId = dao.insertNote(NoteEntity(content = "Backup fixture"))
            dao.insertMemoryChunk(MemoryChunkEntity(uuid = "redacted-fixture", type = "FACT", content = "Redacted fixture",
                embedding = ByteArray(0), privacyRedacted = true))
            dao.insertBannedPerson(BannedPersonEntity(kind = "PHONE", displayName = "Fixture", identifier = "+15550100", normalizedKey = "+15550100"))
            val (encrypted, stats) = manager.exportEncrypted("StrongMatePass!1", includePrivacyRedacted = false)
            assertEquals(1, stats.notes)
            assertEquals(0, stats.memories)
            assertTrue(runCatching { manager.previewEncrypted(encrypted, "BadPassword!") }.exceptionOrNull() is SecurityException)
            assertEquals("Backup fixture", dao.allNotes().single().content)
            dao.deleteNote(noteId)
            val preview = manager.previewEncrypted(encrypted, "StrongMatePass!1")
            assertEquals(0, preview.existing("notes"))
            assertEquals(1, preview.incoming("notes"))
            assertTrue(dao.allNotes().isEmpty())
            assertTrue(runCatching { manager.restore(preview, setOf(BrainBackupGroup.GUARD), emptySet()) }.isFailure)
            assertTrue(dao.allBannedPeople().single().enabled)
            val restored = manager.restore(preview, setOf(BrainBackupGroup.NOTES, BrainBackupGroup.GUARD), setOf(BrainBackupGroup.GUARD))
            assertEquals(1, restored.stats.notes)
            assertEquals("Backup fixture", dao.allNotes().single().content)
            assertFalse(dao.allBannedPeople().single().enabled)
            assertTrue(dao.allMemoryChunks().single().privacyRedacted)
        } finally { isolated.close() }
    }
}
