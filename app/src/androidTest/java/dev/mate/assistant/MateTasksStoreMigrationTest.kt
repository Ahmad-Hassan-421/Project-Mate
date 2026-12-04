package dev.mate.assistant

import androidx.room.testing.MigrationTestHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class MateTasksStoreMigrationTest {
    private val testDb = "mate_tasks_migration_test.db"

    @get:Rule
    val helper = MigrationTestHelper(
        InstrumentationRegistry.getInstrumentation(),
        MateTasksStore::class.java,
        emptyList(),
        FrameworkSQLiteOpenHelperFactory()
    )

    @Test
    fun migrate1To2PreservesExistingRowsAndCreatesVectorMemoryTables() {
        helper.createDatabase(testDb, 1).apply {
            execSQL("INSERT INTO notes (content, createdAt) VALUES ('Gate code is 4412', 1000)")
            execSQL("INSERT INTO reminders (title, triggerAtMs, timeZone, completed, createdAt) VALUES ('Check oven', 5000, 'UTC', 0, 1000)")
            execSQL("INSERT INTO banned_people (kind, displayName, identifier, normalizedKey, muteMessages, autoAnswer, createdAt) VALUES ('PHONE', 'Spammer', '03001234567', '3001234567', 1, 1, 1000)")
            execSQL("INSERT INTO auton_lessons (kind, patternKey, contextPkg, resolution, failureReason, failCount, successCount, updatedAt) VALUES ('PHRASE_FIX', 'check juice', '', 'check battery', '', 0, 2, 1000)")
            close()
        }

        val db = helper.runMigrationsAndValidate(
            testDb,
            5,
            true,
            MateTasksStore.MIGRATION_1_2,
            MateTasksStore.MIGRATION_2_3,
            MateTasksStore.MIGRATION_3_4,
            MateTasksStore.MIGRATION_4_5
        )
        db.query("SELECT content FROM notes").use { c ->
            assertEquals(1, c.count)
            c.moveToFirst()
            assertEquals("Gate code is 4412", c.getString(0))
        }
        db.query("SELECT title FROM reminders").use { c ->
            assertEquals(1, c.count)
            c.moveToFirst()
            assertEquals("Check oven", c.getString(0))
        }
        db.query("SELECT normalizedKey FROM banned_people").use { c ->
            assertEquals(1, c.count)
            c.moveToFirst()
            assertEquals("3001234567", c.getString(0))
        }
        db.query("SELECT patternKey FROM auton_lessons").use { c ->
            assertEquals(1, c.count)
            c.moveToFirst()
            assertEquals("check juice", c.getString(0))
        }
        db.close()
    }
}
