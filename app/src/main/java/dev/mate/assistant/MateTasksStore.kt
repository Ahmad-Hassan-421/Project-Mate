package dev.mate.assistant

import androidx.room.*
import kotlinx.coroutines.flow.Flow

@Entity(tableName = "reminders")
data class ReminderEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val title: String,
    val triggerAtMs: Long,
    val timeZone: String,
    val completed: Boolean = false,
    val createdAt: Long = System.currentTimeMillis()
)

@Entity(tableName = "notes")
data class NoteEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val content: String,
    val createdAt: Long = System.currentTimeMillis()
)

@Entity(tableName = "routines")
data class RoutineEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val name: String,
    val stepsRaw: String,
    val createdAt: Long = System.currentTimeMillis()
)

@Entity(tableName = "scheduled_chains")
data class ScheduledChainEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val title: String,
    val stepsRaw: String,
    val triggerAtMs: Long,
    val timeZone: String,
    val status: String = "Scheduled",
    val lastOutput: String = "",
    val createdAt: Long = System.currentTimeMillis()
)

@Entity(tableName = "banned_people")
data class BannedPersonEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val kind: String, // "PHONE" | "WHATSAPP"
    val displayName: String,
    val identifier: String,
    val normalizedKey: String,
    val muteMessages: Boolean = true,
    val autoAnswer: Boolean = true,
    val createdAt: Long = System.currentTimeMillis()
)

@Entity(tableName = "banned_call_records")
data class BannedCallRecordEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val source: String, // "Phone" | "WhatsApp"
    val personLabel: String,
    val identifier: String,
    val actionTaken: String,
    val durationSec: Int = 0,
    val createdAt: Long = System.currentTimeMillis()
)

@Entity(tableName = "auton_lessons", indices = [Index("patternKey")])
data class AutonLessonEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val kind: String,
    val patternKey: String,
    val contextPkg: String,
    val resolution: String,
    val failureReason: String,
    val failCount: Int = 0,
    val successCount: Int = 0,
    val updatedAt: Long = System.currentTimeMillis()
)

@Dao
interface TasksDao {
    // Reminders
    @Query("SELECT * FROM reminders ORDER BY completed ASC, CASE WHEN triggerAtMs > 0 THEN triggerAtMs ELSE 9223372036854775807 END ASC, createdAt DESC")
    fun observeReminders(): Flow<List<ReminderEntity>>

    @Query("SELECT * FROM reminders WHERE completed = 0 AND triggerAtMs > :after")
    suspend fun upcomingReminders(after: Long): List<ReminderEntity>

    @Query("SELECT * FROM reminders WHERE completed = 0")
    suspend fun activeReminders(): List<ReminderEntity>

    @Insert
    suspend fun insertReminder(reminder: ReminderEntity): Long

    @Query("UPDATE reminders SET completed = :done WHERE id = :id")
    suspend fun setReminderCompleted(id: Long, done: Boolean)

    @Query("DELETE FROM reminders WHERE id = :id")
    suspend fun deleteReminder(id: Long)

    // Notes
    @Query("SELECT * FROM notes ORDER BY createdAt DESC")
    fun observeNotes(): Flow<List<NoteEntity>>

    @Query("SELECT * FROM notes ORDER BY createdAt DESC")
    suspend fun allNotes(): List<NoteEntity>

    @Insert
    suspend fun insertNote(note: NoteEntity): Long

    @Query("DELETE FROM notes WHERE id = :id")
    suspend fun deleteNote(id: Long)

    // Routines
    @Query("SELECT * FROM routines ORDER BY name ASC")
    fun observeRoutines(): Flow<List<RoutineEntity>>

    @Query("SELECT * FROM routines ORDER BY name ASC")
    suspend fun allRoutines(): List<RoutineEntity>

    @Insert
    suspend fun insertRoutine(routine: RoutineEntity): Long

    @Query("DELETE FROM routines WHERE id = :id")
    suspend fun deleteRoutine(id: Long)

    // Scheduled Command Chains
    @Query("SELECT * FROM scheduled_chains ORDER BY CASE WHEN status = 'Scheduled' OR status = 'Pending unlock' THEN 0 ELSE 1 END ASC, triggerAtMs ASC, createdAt DESC")
    fun observeScheduledChains(): Flow<List<ScheduledChainEntity>>

    @Query("SELECT * FROM scheduled_chains WHERE id = :id LIMIT 1")
    suspend fun findChain(id: Long): ScheduledChainEntity?

    @Query("SELECT * FROM scheduled_chains WHERE status = 'Scheduled' AND triggerAtMs > :after")
    suspend fun upcomingChains(after: Long): List<ScheduledChainEntity>

    @Query("SELECT * FROM scheduled_chains WHERE status = 'Pending unlock' ORDER BY triggerAtMs ASC")
    suspend fun pendingUnlockChains(): List<ScheduledChainEntity>

    @Query("SELECT * FROM scheduled_chains WHERE triggerAtMs <= :now AND status IN ('Scheduled', 'Pending unlock', 'Pending controls') ORDER BY triggerAtMs")
    suspend fun dueChains(now: Long): List<ScheduledChainEntity>

    @Insert
    suspend fun insertChain(chain: ScheduledChainEntity): Long

    @Query("UPDATE scheduled_chains SET status = 'Running', lastOutput = 'Executing…' WHERE id = :id AND status IN ('Scheduled', 'Pending unlock', 'Pending controls') AND (:early OR triggerAtMs <= :now)")
    suspend fun claimChain(id: Long, now: Long, early: Boolean = false): Int

    @Query("UPDATE scheduled_chains SET status = :status, lastOutput = :output WHERE id = :id AND triggerAtMs <= :now AND status IN ('Scheduled', 'Pending unlock', 'Pending controls')")
    suspend fun waitForAccess(id: Long, now: Long, status: String, output: String): Int

    @Query("UPDATE scheduled_chains SET status = :status, lastOutput = :output WHERE id = :id AND status = 'Running'")
    suspend fun finishChain(id: Long, status: String, output: String)

    @Query("UPDATE scheduled_chains SET status = 'Outcome unknown', lastOutput = 'Mate stopped during execution. Check the target app before trying again.' WHERE status = 'Running'")
    suspend fun recoverInterruptedChains(): Int

    @Query("DELETE FROM scheduled_chains WHERE id = :id AND status != 'Running'")
    suspend fun deleteChain(id: Long): Int

    // Banned People & Records
    @Query("SELECT * FROM banned_people ORDER BY createdAt DESC")
    fun observeBannedPeople(): Flow<List<BannedPersonEntity>>

    @Query("SELECT * FROM banned_people")
    suspend fun allBannedPeople(): List<BannedPersonEntity>

    @Insert
    suspend fun insertBannedPerson(person: BannedPersonEntity): Long

    @Query("DELETE FROM banned_people WHERE id = :id")
    suspend fun deleteBannedPerson(id: Long)

    @Query("SELECT * FROM banned_call_records ORDER BY createdAt DESC")
    fun observeBannedCallRecords(): Flow<List<BannedCallRecordEntity>>

    @Insert
    suspend fun insertBannedCallRecord(record: BannedCallRecordEntity): Long

    @Query("DELETE FROM banned_call_records")
    suspend fun clearBannedCallRecords()

    // Auton 1.0 Self-Learning Lessons
    @Query("SELECT * FROM auton_lessons ORDER BY updatedAt DESC LIMIT 200")
    fun observeLessons(): Flow<List<AutonLessonEntity>>

    @Query("SELECT * FROM auton_lessons ORDER BY updatedAt DESC LIMIT 200")
    suspend fun recentLessons(): List<AutonLessonEntity>

    @Query("SELECT * FROM auton_lessons WHERE kind = :kind AND patternKey = :patternKey AND contextPkg = :contextPkg LIMIT 1")
    suspend fun findLesson(kind: String, patternKey: String, contextPkg: String): AutonLessonEntity?

    @Insert
    suspend fun insertLesson(lesson: AutonLessonEntity): Long

    @Update
    suspend fun updateLesson(lesson: AutonLessonEntity)

    @Query("DELETE FROM auton_lessons WHERE id = :id")
    suspend fun deleteLesson(id: Long)

    @Query("DELETE FROM auton_lessons")
    suspend fun clearLessons()
}

@Database(
    entities = [
        ReminderEntity::class,
        NoteEntity::class,
        RoutineEntity::class,
        ScheduledChainEntity::class,
        BannedPersonEntity::class,
        BannedCallRecordEntity::class,
        AutonLessonEntity::class
    ],
    version = 1
)
abstract class MateTasksStore : RoomDatabase() {
    abstract fun tasks(): TasksDao
}
