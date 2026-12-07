package dev.mate.assistant

import androidx.room.*
import kotlinx.coroutines.flow.Flow

internal const val INTERPRETATION_STEP = "Interpretation provider"
data class HistoryAttribution(val requestId: String, val status: String)
// Each row is one atomic, read-only command attempt with its user and assistant messages.
@Entity(tableName = "exchanges", indices = [Index("threadId")])
data class Exchange(
    @PrimaryKey val requestId: String,
    val threadId: String,
    val createdAt: Long,
    val question: String,
    val answer: String,
    val task: String,
    val completed: Boolean,
    val status: String = if (completed) "Completed" else "Failed",
    val targetPackage: String = ""
)

@Entity(tableName = "execution_steps", foreignKeys = [ForeignKey(entity = Exchange::class,
    parentColumns = ["requestId"], childColumns = ["requestId"], onDelete = ForeignKey.CASCADE)],
    indices = [Index("requestId")])
data class ExecutionStep(@PrimaryKey(autoGenerate = true) val id: Long = 0, val requestId: String,
    val action: String, val targetPackage: String, val status: String, val createdAt: Long)

@Dao
interface ExchangeDao {
    @Query("SELECT * FROM exchanges ORDER BY createdAt ASC, rowid ASC")
    fun observe(): Flow<List<Exchange>>

    @Query("DELETE FROM exchanges WHERE createdAt >= :start AND createdAt < :end AND status NOT IN ('Running','Awaiting input','Awaiting approval')")
    suspend fun deleteRange(start: Long, end: Long): Int

    @Query("DELETE FROM exchanges WHERE threadId = :thread AND NOT EXISTS (SELECT 1 FROM exchanges e WHERE e.threadId = :thread AND e.status IN ('Running','Awaiting input','Awaiting approval'))")
    suspend fun deleteThread(thread: String): Int

    @Query("DELETE FROM exchanges WHERE requestId = :id AND status NOT IN ('Running','Awaiting input','Awaiting approval')")
    suspend fun deleteExchange(id: String): Int

    @Query("UPDATE exchanges SET answer = :message, completed = :completed, status = :status WHERE requestId = :id")
    suspend fun result(id: String, message: String, completed: Boolean, status: String)

    @Query("UPDATE exchanges SET answer = 'Screen command interrupted.', status = 'Interrupted' WHERE completed = 0 AND answer = :waiting AND createdAt <= :before")
    suspend fun interruptOldRequests(waiting: String, before: Long)

    @Query("SELECT * FROM exchanges WHERE requestId = :id LIMIT 1")
    suspend fun find(id: String): Exchange?

    @Query("UPDATE exchanges SET answer = :message, completed = :ok, status = :status, targetPackage = :target WHERE requestId = :id")
    suspend fun finish(id: String, message: String, ok: Boolean, status: String, target: String)

    @Insert
    suspend fun step(step: ExecutionStep)

    @Query("SELECT * FROM execution_steps WHERE requestId = :id ORDER BY id")
    fun steps(id: String): Flow<List<ExecutionStep>>

    @Query("SELECT requestId, status FROM execution_steps WHERE action = 'Interpretation provider' ORDER BY id")
    fun observeAttribution(): Flow<List<HistoryAttribution>>

    @Query("UPDATE exchanges SET answer = 'Execution interrupted by process restart.', status = 'Interrupted' WHERE status = 'Running'")
    suspend fun recover()

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun record(exchange: Exchange)
}

@Database(entities = [Exchange::class, ExecutionStep::class], version = 2)
abstract class MateStore : RoomDatabase() {
    abstract fun exchanges(): ExchangeDao
    companion object {
        val MIGRATION_1_2 = object : androidx.room.migration.Migration(1, 2) {
            override fun migrate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE exchanges ADD COLUMN status TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE exchanges ADD COLUMN targetPackage TEXT NOT NULL DEFAULT ''")
                db.execSQL("UPDATE exchanges SET status = CASE WHEN completed = 1 THEN 'Completed' ELSE 'Failed' END")
                db.execSQL("CREATE TABLE IF NOT EXISTS execution_steps (id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, requestId TEXT NOT NULL, action TEXT NOT NULL, targetPackage TEXT NOT NULL, status TEXT NOT NULL, createdAt INTEGER NOT NULL, FOREIGN KEY(requestId) REFERENCES exchanges(requestId) ON UPDATE NO ACTION ON DELETE CASCADE)")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_execution_steps_requestId ON execution_steps(requestId)")
            }
        }
    }
}
