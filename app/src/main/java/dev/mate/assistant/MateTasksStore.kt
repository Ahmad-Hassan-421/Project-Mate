package dev.mate.assistant

import androidx.room.*
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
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

@Entity(
    tableName = "memory_chunks",
    indices = [Index(value = ["uuid"], unique = true), Index(value = ["type"]), Index(value = ["updatedAt"])]
)
data class MemoryChunkEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val uuid: String,
    val type: String, // FACT | PREFERENCE | EPISODE | NOTE | LESSON
    val content: String,
    val embedding: ByteArray,
    val importanceScore: Float = 0.5f,
    val createdAt: Long = System.currentTimeMillis(),
    val updatedAt: Long = System.currentTimeMillis(),
    val lastAccessedAt: Long = System.currentTimeMillis(),
    val accessCount: Int = 0,
    val originDeviceId: String = "",
    val privacyRedacted: Boolean = false
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is MemoryChunkEntity) return false
        return id == other.id && uuid == other.uuid && type == other.type && content == other.content &&
            embedding.contentEquals(other.embedding) && importanceScore == other.importanceScore &&
            createdAt == other.createdAt && updatedAt == other.updatedAt &&
            lastAccessedAt == other.lastAccessedAt && accessCount == other.accessCount &&
            originDeviceId == other.originDeviceId && privacyRedacted == other.privacyRedacted
    }

    override fun hashCode(): Int {
        var result = id.hashCode()
        result = 31 * result + uuid.hashCode()
        result = 31 * result + type.hashCode()
        result = 31 * result + content.hashCode()
        result = 31 * result + embedding.contentHashCode()
        return result
    }
}

@Entity(
    tableName = "entity_nodes",
    indices = [Index(value = ["uuid"], unique = true), Index(value = ["canonicalKey"])]
)
data class EntityNodeEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val uuid: String,
    val kind: String, // CONTACT | APP | ROUTINE | PREFERENCE | TOPIC
    val name: String,
    val canonicalKey: String,
    val metadataJson: String = "{}",
    val updatedAt: Long = System.currentTimeMillis(),
    val originDeviceId: String = ""
)

@Entity(
    tableName = "commitments",
    indices = [Index(value = ["uuid"], unique = true), Index(value = ["status", "dueAt"]), Index(value = ["counterpartyEntityId"])]
)
data class CommitmentEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val uuid: String,
    val title: String,
    val counterpartyEntityId: Long? = null,
    val dueAt: Long = 0L,
    val status: String = "OPEN", // OPEN | DONE | SNOOZED | EXPIRED
    val sourceRef: String = "",
    val confidence: Float = 0.8f,
    val createdAt: Long = System.currentTimeMillis(),
    val updatedAt: Long = System.currentTimeMillis(),
    val originDeviceId: String = ""
)

@Entity(
    tableName = "task_graphs",
    indices = [Index(value = ["status", "updatedAt"]), Index(value = ["scheduledChainId"])]
)
data class TaskGraphEntity(
    @PrimaryKey val graphId: String,
    val title: String,
    val status: String = "PENDING",
    val summary: String = "",
    val scheduledChainId: Long? = null,
    val createdAt: Long = System.currentTimeMillis(),
    val updatedAt: Long = System.currentTimeMillis(),
    val originDeviceId: String = ""
)

@Entity(
    tableName = "task_nodes",
    foreignKeys = [
        ForeignKey(
            entity = TaskGraphEntity::class,
            parentColumns = ["graphId"],
            childColumns = ["graphId"],
            onDelete = ForeignKey.CASCADE
        )
    ],
    indices = [Index(value = ["graphId", "nodeId"], unique = true), Index(value = ["status"])]
)
data class TaskNodeEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val graphId: String,
    val nodeId: String,
    val nodeType: String,
    val title: String,
    val dependsOnJson: String = "[]",
    val toolOrSubagentId: String = "",
    val inputTemplateJson: String = "{}",
    val conditionExpr: String = "",
    val trueBranchJson: String = "[]",
    val falseBranchJson: String = "[]",
    val status: String = "PENDING",
    val retryCount: Int = 0,
    val maxRetries: Int = 0,
    val retryDelayMs: Long = 250L,
    val requiresForegroundUi: Boolean = false,
    val outputPayloadJson: String = "",
    val errorDetail: String = "",
    val updatedAt: Long = System.currentTimeMillis()
)

@Entity(
    tableName = "trust_rules",
    indices = [Index(value = ["uuid"], unique = true), Index(value = ["toolId", "enabled"])]
)
data class TrustRuleEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val uuid: String,
    val toolId: String,
    val scopePattern: String = "*",
    val maxRiskTier: String = "T2",
    val enabled: Boolean = true,
    val expiresAtMs: Long = 0L,
    val createdAt: Long = System.currentTimeMillis(),
    val updatedAt: Long = System.currentTimeMillis(),
    val originDeviceId: String = ""
)

@Entity(
    tableName = "approval_requests",
    indices = [Index(value = ["uuid"], unique = true), Index(value = ["status", "expiresAtMs"]), Index(value = ["graphId"])]
)
data class ApprovalRequestEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val uuid: String,
    val graphId: String = "",
    val nodeId: String = "",
    val toolId: String,
    val riskTier: String,
    val title: String,
    val summary: String,
    val paramsJson: String = "{}",
    val scopeSuggestion: String = "*",
    val status: String = "PENDING", // PENDING | APPROVED_ONCE | APPROVED_RULE | REJECTED | EXPIRED
    val createdAt: Long = System.currentTimeMillis(),
    val expiresAtMs: Long = System.currentTimeMillis() + 15L * 60_000L,
    val resolvedAt: Long = 0L,
    val originDeviceId: String = ""
)

@Entity(
    tableName = "audit_events",
    indices = [Index(value = ["uuid"], unique = true), Index(value = ["createdAt"]), Index(value = ["toolId"])]
)
data class AuditEventEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val uuid: String,
    val toolId: String,
    val actionSummary: String,
    val riskTier: String,
    val policyDecision: String,
    val outcomeStatus: String,
    val undoPayloadJson: String = "",
    val undone: Boolean = false,
    val createdAt: Long = System.currentTimeMillis(),
    val updatedAt: Long = System.currentTimeMillis(),
    val originDeviceId: String = ""
)

@Entity(
    tableName = "missions",
    indices = [Index(value = ["uuid"], unique = true), Index(value = ["status", "updatedAt"])]
)
data class MissionEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val uuid: String,
    val title: String,
    val goalPrompt: String,
    val triggerSpecJson: String,
    val conditionRule: String = "",
    val actionGraphTemplate: String = "{}",
    val autonomyTierCap: String = "T1",
    val cooldownMinutes: Int = 60,
    val quietHoursPolicy: String = "BATCH_FOR_BRIEFING",
    val status: String = "ACTIVE", // ACTIVE | PAUSED | COMPLETED
    val lastTriggeredAtMs: Long = 0L,
    val createdAt: Long = System.currentTimeMillis(),
    val updatedAt: Long = System.currentTimeMillis(),
    val originDeviceId: String = ""
)

@Entity(
    tableName = "pulse_briefings",
    indices = [Index(value = ["createdAt"])]
)
data class PulseBriefingEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val uuid: String,
    val kind: String, // MORNING_BRIEF | EVENING_WRAP | QUIET_DIGEST
    val title: String,
    val body: String,
    val itemCount: Int = 0,
    val dismissed: Boolean = false,
    val createdAt: Long = System.currentTimeMillis()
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

    @Query("DELETE FROM notes")
    suspend fun clearNotes()

    @Insert
    suspend fun insertNote(note: NoteEntity): Long

    @Query("DELETE FROM notes WHERE id = :id")
    suspend fun deleteNote(id: Long)

    // Routines
    @Query("SELECT * FROM routines ORDER BY name ASC")
    fun observeRoutines(): Flow<List<RoutineEntity>>

    @Query("SELECT * FROM routines ORDER BY name ASC")
    suspend fun allRoutines(): List<RoutineEntity>

    @Query("DELETE FROM routines")
    suspend fun clearRoutines()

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

    @Query("DELETE FROM banned_people")
    suspend fun clearBannedPeople()

    @Insert
    suspend fun insertBannedPerson(person: BannedPersonEntity): Long

    @Query("DELETE FROM banned_people WHERE id = :id")
    suspend fun deleteBannedPerson(id: Long)

    @Query("SELECT * FROM banned_call_records ORDER BY createdAt DESC")
    fun observeBannedCallRecords(): Flow<List<BannedCallRecordEntity>>

    @Query("SELECT * FROM banned_call_records ORDER BY createdAt DESC")
    suspend fun allBannedCallRecords(): List<BannedCallRecordEntity>

    @Insert
    suspend fun insertBannedCallRecord(record: BannedCallRecordEntity): Long

    @Query("DELETE FROM banned_call_records")
    suspend fun clearBannedCallRecords()

    // Auton Self-Learning Lessons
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

    // Layer 2: Vectorized Semantic & Episodic Memory
    @Query("SELECT * FROM memory_chunks WHERE privacyRedacted = 0 ORDER BY lastAccessedAt DESC LIMIT :limit")
    suspend fun recentMemoryChunks(limit: Int = 250): List<MemoryChunkEntity>

    @Query("SELECT * FROM memory_chunks ORDER BY updatedAt ASC")
    suspend fun allMemoryChunks(): List<MemoryChunkEntity>

    @Query("SELECT * FROM memory_chunks WHERE type = :type AND privacyRedacted = 0 ORDER BY updatedAt DESC")
    suspend fun memoryChunksByType(type: String): List<MemoryChunkEntity>

    @Query("SELECT * FROM memory_chunks ORDER BY updatedAt DESC")
    fun observeMemoryChunks(): Flow<List<MemoryChunkEntity>>

    @Insert
    suspend fun insertMemoryChunk(chunk: MemoryChunkEntity): Long

    @Update
    suspend fun updateMemoryChunk(chunk: MemoryChunkEntity)

    @Query("UPDATE memory_chunks SET lastAccessedAt = :accessedAt, accessCount = accessCount + 1 WHERE id IN (:ids)")
    suspend fun touchMemoryChunks(ids: List<Long>, accessedAt: Long)

    @Query("DELETE FROM memory_chunks WHERE id = :id")
    suspend fun deleteMemoryChunk(id: Long)

    @Query("DELETE FROM memory_chunks WHERE type = :type AND content = :content")
    suspend fun deleteMemoryChunksByContent(type: String, content: String)

    @Query("DELETE FROM memory_chunks")
    suspend fun clearMemoryChunks()

    // Layer 3: Structured Entities & Commitments
    @Query("SELECT * FROM entity_nodes WHERE kind = :kind AND canonicalKey = :canonicalKey LIMIT 1")
    suspend fun findEntity(kind: String, canonicalKey: String): EntityNodeEntity?

    @Query("SELECT * FROM entity_nodes ORDER BY updatedAt DESC LIMIT 200")
    fun observeEntities(): Flow<List<EntityNodeEntity>>

    @Query("SELECT * FROM entity_nodes ORDER BY updatedAt ASC")
    suspend fun allEntities(): List<EntityNodeEntity>

    @Query("DELETE FROM entity_nodes")
    suspend fun clearEntities()

    @Insert
    suspend fun insertEntity(entity: EntityNodeEntity): Long

    @Update
    suspend fun updateEntity(entity: EntityNodeEntity)

    @Query("SELECT * FROM commitments ORDER BY CASE WHEN status = 'OPEN' THEN 0 WHEN status = 'SNOOZED' THEN 1 ELSE 2 END ASC, CASE WHEN dueAt > 0 THEN dueAt ELSE 9223372036854775807 END ASC, updatedAt DESC")
    fun observeCommitments(): Flow<List<CommitmentEntity>>

    @Query("SELECT * FROM commitments WHERE status IN ('OPEN', 'SNOOZED') ORDER BY CASE WHEN dueAt > 0 THEN dueAt ELSE 9223372036854775807 END ASC")
    suspend fun activeCommitments(): List<CommitmentEntity>

    @Query("SELECT * FROM commitments ORDER BY createdAt ASC")
    suspend fun allCommitments(): List<CommitmentEntity>

    @Query("DELETE FROM commitments")
    suspend fun clearCommitments()

    @Query("SELECT * FROM commitments WHERE status = 'OPEN' AND dueAt > 0 AND dueAt <= :beforeMs")
    suspend fun overdueCommitments(beforeMs: Long): List<CommitmentEntity>

    @Insert
    suspend fun insertCommitment(commitment: CommitmentEntity): Long

    @Query("UPDATE commitments SET status = :status, updatedAt = :updatedAt WHERE id = :id")
    suspend fun updateCommitmentStatus(id: Long, status: String, updatedAt: Long)

    @Query("UPDATE commitments SET status = 'DONE', updatedAt = :updatedAt WHERE sourceRef = :sourceRef AND status = 'OPEN'")
    suspend fun completeCommitmentsBySource(sourceRef: String, updatedAt: Long)

    @Query("DELETE FROM commitments WHERE id = :id")
    suspend fun deleteCommitment(id: Long)

    // Phase 3: Persistent DAG Task Graphs & Nodes
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertGraph(graph: TaskGraphEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertNodes(nodes: List<TaskNodeEntity>)

    @Query("SELECT * FROM task_graphs WHERE graphId = :graphId LIMIT 1")
    suspend fun findGraph(graphId: String): TaskGraphEntity?

    @Query("SELECT * FROM task_graphs WHERE scheduledChainId = :chainId LIMIT 1")
    suspend fun findGraphByChain(chainId: Long): TaskGraphEntity?

    @Query("SELECT * FROM task_graphs ORDER BY updatedAt DESC LIMIT 50")
    fun observeGraphs(): Flow<List<TaskGraphEntity>>

    @Query("SELECT * FROM task_graphs WHERE status IN ('PAUSED_UNLOCK', 'AWAITING_APPROVAL', 'PENDING') ORDER BY updatedAt ASC")
    suspend fun incompleteGraphs(): List<TaskGraphEntity>

    @Query("SELECT * FROM task_nodes WHERE graphId = :graphId ORDER BY id ASC")
    suspend fun findNodesForGraph(graphId: String): List<TaskNodeEntity>

    @Query("UPDATE task_graphs SET status = :status, summary = :summary, updatedAt = :updatedAt WHERE graphId = :graphId")
    suspend fun updateGraphStatus(graphId: String, status: String, summary: String, updatedAt: Long)

    @Query(
        "UPDATE task_nodes SET status = :status, retryCount = :retryCount, outputPayloadJson = :outputPayloadJson, " +
            "errorDetail = :errorDetail, updatedAt = :updatedAt WHERE graphId = :graphId AND nodeId = :nodeId"
    )
    suspend fun updateTaskNodeState(
        graphId: String,
        nodeId: String,
        status: String,
        retryCount: Int,
        outputPayloadJson: String,
        errorDetail: String,
        updatedAt: Long
    )

    @Query("UPDATE task_graphs SET status = 'PAUSED_UNLOCK', summary = 'Interrupted by restart; ready to resume.', updatedAt = :updatedAt WHERE status = 'RUNNING'")
    suspend fun recoverInterruptedGraphs(updatedAt: Long = System.currentTimeMillis()): Int

    // Phase 4: Trust Rules, Approval Queue, and Immutable Audit Ledger
    @Query("SELECT * FROM trust_rules ORDER BY updatedAt DESC")
    fun observeTrustRules(): Flow<List<TrustRuleEntity>>

    @Query("SELECT * FROM trust_rules WHERE enabled = 1")
    suspend fun activeTrustRules(): List<TrustRuleEntity>

    @Query("SELECT * FROM trust_rules ORDER BY createdAt ASC")
    suspend fun allTrustRules(): List<TrustRuleEntity>

    @Query("DELETE FROM trust_rules")
    suspend fun clearTrustRules()

    @Query("SELECT * FROM trust_rules WHERE toolId = :toolId AND scopePattern = :scopePattern LIMIT 1")
    suspend fun findTrustRule(toolId: String, scopePattern: String): TrustRuleEntity?

    @Insert
    suspend fun insertTrustRule(rule: TrustRuleEntity): Long

    @Query("UPDATE trust_rules SET enabled = :enabled, updatedAt = :updatedAt WHERE id = :id")
    suspend fun setTrustRuleEnabled(id: Long, enabled: Boolean, updatedAt: Long)

    @Query("DELETE FROM trust_rules WHERE id = :id")
    suspend fun deleteTrustRule(id: Long)

    @Query("SELECT * FROM approval_requests ORDER BY CASE WHEN status = 'PENDING' THEN 0 ELSE 1 END ASC, createdAt DESC LIMIT 50")
    fun observeApprovals(): Flow<List<ApprovalRequestEntity>>

    @Query("SELECT * FROM approval_requests WHERE status = 'PENDING' ORDER BY createdAt ASC")
    suspend fun pendingApprovals(): List<ApprovalRequestEntity>

    @Query("SELECT * FROM approval_requests WHERE id = :id LIMIT 1")
    suspend fun findApproval(id: Long): ApprovalRequestEntity?

    @Query("SELECT * FROM approval_requests WHERE status = 'PENDING' AND expiresAtMs <= :nowMs")
    suspend fun expiredApprovals(nowMs: Long): List<ApprovalRequestEntity>

    @Insert
    suspend fun insertApproval(req: ApprovalRequestEntity): Long

    @Query("UPDATE approval_requests SET status = :status, resolvedAt = :resolvedAt WHERE id = :id")
    suspend fun resolveApprovalStatus(id: Long, status: String, resolvedAt: Long)

    @Query("SELECT * FROM audit_events ORDER BY createdAt DESC LIMIT 150")
    fun observeAuditEvents(): Flow<List<AuditEventEntity>>

    @Query("SELECT * FROM audit_events WHERE id = :id LIMIT 1")
    suspend fun findAuditEvent(id: Long): AuditEventEntity?

    @Query("SELECT * FROM audit_events WHERE undone = 0 AND undoPayloadJson != '' ORDER BY createdAt DESC LIMIT 1")
    suspend fun latestReversibleAudit(): AuditEventEntity?

    @Insert
    suspend fun insertAuditEvent(event: AuditEventEntity): Long

    @Query("UPDATE audit_events SET undone = 1, updatedAt = :updatedAt WHERE id = :id")
    suspend fun markAuditUndone(id: Long, updatedAt: Long)

    @Query("SELECT * FROM audit_events ORDER BY createdAt DESC LIMIT :limit")
    suspend fun recentAuditEvents(limit: Int = 100): List<AuditEventEntity>

    @Query("SELECT * FROM banned_call_records WHERE createdAt >= :sinceMs ORDER BY createdAt DESC")
    suspend fun bannedCallRecordsSince(sinceMs: Long): List<BannedCallRecordEntity>

    // Phase 5: Proactive Missions & Pulse Briefings
    @Query("SELECT * FROM missions ORDER BY CASE WHEN status = 'ACTIVE' THEN 0 WHEN status = 'PAUSED' THEN 1 ELSE 2 END ASC, updatedAt DESC")
    fun observeMissions(): Flow<List<MissionEntity>>

    @Query("SELECT * FROM missions WHERE status = 'ACTIVE'")
    suspend fun activeMissions(): List<MissionEntity>

    @Query("SELECT * FROM missions ORDER BY createdAt ASC")
    suspend fun allMissions(): List<MissionEntity>

    @Query("DELETE FROM missions")
    suspend fun clearMissions()

    @Insert
    suspend fun insertMission(mission: MissionEntity): Long

    @Query("UPDATE missions SET status = :status, updatedAt = :updatedAt WHERE id = :id")
    suspend fun updateMissionStatus(id: Long, status: String, updatedAt: Long)

    @Query("UPDATE missions SET lastTriggeredAtMs = :triggeredAt, updatedAt = :triggeredAt WHERE id = :id")
    suspend fun markMissionTriggered(id: Long, triggeredAt: Long)

    @Query("DELETE FROM missions WHERE id = :id")
    suspend fun deleteMission(id: Long)

    @Query("SELECT * FROM pulse_briefings WHERE dismissed = 0 ORDER BY createdAt DESC LIMIT 10")
    fun observeBriefings(): Flow<List<PulseBriefingEntity>>

    @Insert
    suspend fun insertBriefing(briefing: PulseBriefingEntity): Long

    @Query("UPDATE pulse_briefings SET dismissed = 1 WHERE id = :id")
    suspend fun dismissBriefing(id: Long)
}

@Database(
    entities = [
        ReminderEntity::class,
        NoteEntity::class,
        RoutineEntity::class,
        ScheduledChainEntity::class,
        BannedPersonEntity::class,
        BannedCallRecordEntity::class,
        AutonLessonEntity::class,
        MemoryChunkEntity::class,
        EntityNodeEntity::class,
        CommitmentEntity::class,
        TaskGraphEntity::class,
        TaskNodeEntity::class,
        TrustRuleEntity::class,
        ApprovalRequestEntity::class,
        AuditEventEntity::class,
        MissionEntity::class,
        PulseBriefingEntity::class
    ],
    version = 5
)
abstract class MateTasksStore : RoomDatabase() {
    abstract fun tasks(): TasksDao

    companion object {
        val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `memory_chunks` (
                        `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        `uuid` TEXT NOT NULL,
                        `type` TEXT NOT NULL,
                        `content` TEXT NOT NULL,
                        `embedding` BLOB NOT NULL,
                        `importanceScore` REAL NOT NULL,
                        `createdAt` INTEGER NOT NULL,
                        `updatedAt` INTEGER NOT NULL,
                        `lastAccessedAt` INTEGER NOT NULL,
                        `accessCount` INTEGER NOT NULL,
                        `originDeviceId` TEXT NOT NULL,
                        `privacyRedacted` INTEGER NOT NULL
                    )
                    """.trimIndent()
                )
                db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS `index_memory_chunks_uuid` ON `memory_chunks` (`uuid`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_memory_chunks_type` ON `memory_chunks` (`type`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_memory_chunks_updatedAt` ON `memory_chunks` (`updatedAt`)")

                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `entity_nodes` (
                        `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        `uuid` TEXT NOT NULL,
                        `kind` TEXT NOT NULL,
                        `name` TEXT NOT NULL,
                        `canonicalKey` TEXT NOT NULL,
                        `metadataJson` TEXT NOT NULL,
                        `updatedAt` INTEGER NOT NULL,
                        `originDeviceId` TEXT NOT NULL
                    )
                    """.trimIndent()
                )
                db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS `index_entity_nodes_uuid` ON `entity_nodes` (`uuid`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_entity_nodes_canonicalKey` ON `entity_nodes` (`canonicalKey`)")

                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `commitments` (
                        `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        `uuid` TEXT NOT NULL,
                        `title` TEXT NOT NULL,
                        `counterpartyEntityId` INTEGER,
                        `dueAt` INTEGER NOT NULL,
                        `status` TEXT NOT NULL,
                        `sourceRef` TEXT NOT NULL,
                        `confidence` REAL NOT NULL,
                        `createdAt` INTEGER NOT NULL,
                        `updatedAt` INTEGER NOT NULL,
                        `originDeviceId` TEXT NOT NULL
                    )
                    """.trimIndent()
                )
                db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS `index_commitments_uuid` ON `commitments` (`uuid`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_commitments_status_dueAt` ON `commitments` (`status`, `dueAt`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_commitments_counterpartyEntityId` ON `commitments` (`counterpartyEntityId`)")
            }
        }

        val MIGRATION_2_3 = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `task_graphs` (
                        `graphId` TEXT NOT NULL,
                        `title` TEXT NOT NULL,
                        `status` TEXT NOT NULL,
                        `summary` TEXT NOT NULL,
                        `scheduledChainId` INTEGER,
                        `createdAt` INTEGER NOT NULL,
                        `updatedAt` INTEGER NOT NULL,
                        `originDeviceId` TEXT NOT NULL,
                        PRIMARY KEY(`graphId`)
                    )
                    """.trimIndent()
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_task_graphs_status_updatedAt` ON `task_graphs` (`status`, `updatedAt`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_task_graphs_scheduledChainId` ON `task_graphs` (`scheduledChainId`)")

                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `task_nodes` (
                        `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        `graphId` TEXT NOT NULL,
                        `nodeId` TEXT NOT NULL,
                        `nodeType` TEXT NOT NULL,
                        `title` TEXT NOT NULL,
                        `dependsOnJson` TEXT NOT NULL,
                        `toolOrSubagentId` TEXT NOT NULL,
                        `inputTemplateJson` TEXT NOT NULL,
                        `conditionExpr` TEXT NOT NULL,
                        `trueBranchJson` TEXT NOT NULL,
                        `falseBranchJson` TEXT NOT NULL,
                        `status` TEXT NOT NULL,
                        `retryCount` INTEGER NOT NULL,
                        `maxRetries` INTEGER NOT NULL,
                        `retryDelayMs` INTEGER NOT NULL,
                        `requiresForegroundUi` INTEGER NOT NULL,
                        `outputPayloadJson` TEXT NOT NULL,
                        `errorDetail` TEXT NOT NULL,
                        `updatedAt` INTEGER NOT NULL,
                        FOREIGN KEY(`graphId`) REFERENCES `task_graphs`(`graphId`) ON UPDATE NO ACTION ON DELETE CASCADE
                    )
                    """.trimIndent()
                )
                db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS `index_task_nodes_graphId_nodeId` ON `task_nodes` (`graphId`, `nodeId`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_task_nodes_status` ON `task_nodes` (`status`)")
            }
        }

        val MIGRATION_3_4 = object : Migration(3, 4) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `trust_rules` (
                        `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        `uuid` TEXT NOT NULL,
                        `toolId` TEXT NOT NULL,
                        `scopePattern` TEXT NOT NULL,
                        `maxRiskTier` TEXT NOT NULL,
                        `enabled` INTEGER NOT NULL,
                        `expiresAtMs` INTEGER NOT NULL,
                        `createdAt` INTEGER NOT NULL,
                        `updatedAt` INTEGER NOT NULL,
                        `originDeviceId` TEXT NOT NULL
                    )
                    """.trimIndent()
                )
                db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS `index_trust_rules_uuid` ON `trust_rules` (`uuid`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_trust_rules_toolId_enabled` ON `trust_rules` (`toolId`, `enabled`)")

                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `approval_requests` (
                        `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        `uuid` TEXT NOT NULL,
                        `graphId` TEXT NOT NULL,
                        `nodeId` TEXT NOT NULL,
                        `toolId` TEXT NOT NULL,
                        `riskTier` TEXT NOT NULL,
                        `title` TEXT NOT NULL,
                        `summary` TEXT NOT NULL,
                        `paramsJson` TEXT NOT NULL,
                        `scopeSuggestion` TEXT NOT NULL,
                        `status` TEXT NOT NULL,
                        `createdAt` INTEGER NOT NULL,
                        `expiresAtMs` INTEGER NOT NULL,
                        `resolvedAt` INTEGER NOT NULL,
                        `originDeviceId` TEXT NOT NULL
                    )
                    """.trimIndent()
                )
                db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS `index_approval_requests_uuid` ON `approval_requests` (`uuid`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_approval_requests_status_expiresAtMs` ON `approval_requests` (`status`, `expiresAtMs`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_approval_requests_graphId` ON `approval_requests` (`graphId`)")

                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `audit_events` (
                        `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        `uuid` TEXT NOT NULL,
                        `toolId` TEXT NOT NULL,
                        `actionSummary` TEXT NOT NULL,
                        `riskTier` TEXT NOT NULL,
                        `policyDecision` TEXT NOT NULL,
                        `outcomeStatus` TEXT NOT NULL,
                        `undoPayloadJson` TEXT NOT NULL,
                        `undone` INTEGER NOT NULL,
                        `createdAt` INTEGER NOT NULL,
                        `updatedAt` INTEGER NOT NULL,
                        `originDeviceId` TEXT NOT NULL
                    )
                    """.trimIndent()
                )
                db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS `index_audit_events_uuid` ON `audit_events` (`uuid`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_audit_events_createdAt` ON `audit_events` (`createdAt`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_audit_events_toolId` ON `audit_events` (`toolId`)")
            }
        }

        val MIGRATION_4_5 = object : Migration(4, 5) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `missions` (
                        `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        `uuid` TEXT NOT NULL,
                        `title` TEXT NOT NULL,
                        `goalPrompt` TEXT NOT NULL,
                        `triggerSpecJson` TEXT NOT NULL,
                        `conditionRule` TEXT NOT NULL,
                        `actionGraphTemplate` TEXT NOT NULL,
                        `autonomyTierCap` TEXT NOT NULL,
                        `cooldownMinutes` INTEGER NOT NULL,
                        `quietHoursPolicy` TEXT NOT NULL,
                        `status` TEXT NOT NULL,
                        `lastTriggeredAtMs` INTEGER NOT NULL,
                        `createdAt` INTEGER NOT NULL,
                        `updatedAt` INTEGER NOT NULL,
                        `originDeviceId` TEXT NOT NULL
                    )
                    """.trimIndent()
                )
                db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS `index_missions_uuid` ON `missions` (`uuid`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_missions_status_updatedAt` ON `missions` (`status`, `updatedAt`)")

                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `pulse_briefings` (
                        `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        `uuid` TEXT NOT NULL,
                        `kind` TEXT NOT NULL,
                        `title` TEXT NOT NULL,
                        `body` TEXT NOT NULL,
                        `itemCount` INTEGER NOT NULL,
                        `dismissed` INTEGER NOT NULL,
                        `createdAt` INTEGER NOT NULL
                    )
                    """.trimIndent()
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_pulse_briefings_createdAt` ON `pulse_briefings` (`createdAt`)")
            }
        }
    }
}
