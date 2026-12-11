package dev.mate.assistant

import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import dev.mate.commands.CommunicationPolicy
import dev.mate.memory.*
import dev.mate.tools.JsonCodec
import java.io.File
import java.util.Locale
import java.util.UUID
import java.util.concurrent.TimeUnit

/**
 * Unified 3-Layer Memory & Commitment Engine:
 * - Layer 1: WorkingContextStore (active thread, last 5 observations, screen context, coreference)
 * - Layer 2: Vectorized Episodic & Semantic Memory (MemoryChunkEntity + LocalVectorIndex)
 * - Layer 3: Structured Entity & Commitment Graph (EntityNodeEntity + CommitmentEntity)
 */
internal class MemoryEngine(private val app: MateApp) {
    private val dao get() = app.tasksStore.tasks()
    val workingContext = WorkingContextStore()

    @Volatile
    private var cachedEntityBindings: List<EntityAliasBinding> = emptyList()

    private val hybridFallback = EntityExpandedHybridEmbeddingProvider(
        delegate = HybridTfIdfEmbeddingProvider(),
        bindingsProvider = { cachedEntityBindings }
    )

    val neuralEmbedder = OnDeviceNeuralEmbeddingProvider(
        modelDirsProvider = {
            listOfNotNull(
                app.getExternalFilesDir("models/embedder"),
                File(app.filesDir, "models/embedder")
            )
        },
        ramHeadroomChecker = { app.resources.hasMemoryHeadroom(380L) },
        fallback = hybridFallback
    )

    val embedder: LocalEmbeddingProvider get() = neuralEmbedder
    val vectorIndex = LocalVectorIndex(neuralEmbedder)
    val consolidator = MemoryConsolidator(app, dao, vectorIndex)

    fun onTrimMemory(level: Int) {
        if (level >= android.content.ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW) {
            neuralEmbedder.evict()
        } else {
            neuralEmbedder.unloadIfIdle()
        }
    }

    fun embedderStatusSummary(): String = neuralEmbedder.statusSummary()

    private suspend fun loadEntityAliasBindings(): List<EntityAliasBinding> {
        val entities = dao.allEntities()
        val entityBindings = entities.map { node ->
            val meta = JsonCodec.parseObject(node.metadataJson).getOrNull().orEmpty()
            @Suppress("UNCHECKED_CAST")
            val aliasList = (meta["aliases"] as? List<*>)?.mapNotNull { it?.toString() }.orEmpty()
            val roleAlias = meta["relation"]?.toString()?.takeIf { it.isNotBlank() }
            EntityAliasBinding(
                primaryName = node.name,
                aliases = buildSet {
                    add(node.canonicalKey)
                    addAll(aliasList)
                    roleAlias?.let(::add)
                },
                kind = node.kind
            )
        }
        val appBindings = AppNicknameStore(app).exportAll().map { (pkg, aliases) ->
            EntityAliasBinding(primaryName = pkg.substringAfterLast('.'), aliases = aliases.toSet(), kind = "APP")
        }
        val merged = entityBindings + appBindings
        cachedEntityBindings = merged
        return merged
    }

    private fun deviceId(): String = DeviceIdentity.id(app)

    fun scheduleBackgroundConsolidation() {
        runCatching {
            val request = PeriodicWorkRequestBuilder<MemoryConsolidationWorker>(12, TimeUnit.HOURS)
                .setConstraints(
                    Constraints.Builder()
                        .setRequiresBatteryNotLow(true)
                        .setRequiresStorageNotLow(true)
                        .build()
                )
                .build()
            WorkManager.getInstance(app).enqueueUniquePeriodicWork(
                "mate_memory_consolidator",
                ExistingPeriodicWorkPolicy.UPDATE,
                request
            )
        }
    }

    /** Layer 2 write: persists and indexes memory only when Privacy Mode is OFF. */
    suspend fun remember(
        type: String,
        content: String,
        importanceScore: Float = 0.6f,
        privacySensitive: Boolean = false
    ): MemoryChunkEntity? {
        if (app.preferences.privacyMode) return null
        val clean = content.trim().take(600)
        if (clean.isBlank()) return null

        val now = System.currentTimeMillis()
        val vecBytes = vectorIndex.embedToBytes(clean)
        val existingOfType = dao.memoryChunksByType(type)
        val candidateRec = MemoryRecord(
            id = 0L,
            uuid = "",
            type = type,
            content = clean,
            embedding = vecBytes,
            importanceScore = importanceScore,
            createdAt = now,
            updatedAt = now,
            lastAccessedAt = now,
            accessCount = 0,
            originDeviceId = deviceId(),
            privacyRedacted = privacySensitive
        )
        val dup = existingOfType.firstOrNull { row ->
            vectorIndex.isNearDuplicate(candidateRec, row.toMemoryRecord())
        }
        if (dup != null) {
            val merged = dup.copy(
                content = if (clean.length > dup.content.length) clean else dup.content,
                importanceScore = maxOf(dup.importanceScore, importanceScore).coerceIn(0.05f, 1.0f),
                updatedAt = now,
                lastAccessedAt = now,
                accessCount = dup.accessCount + 1
            )
            dao.updateMemoryChunk(merged)
            return merged
        }

        val entity = MemoryChunkEntity(
            uuid = UUID.randomUUID().toString(),
            type = type,
            content = clean,
            embedding = vecBytes,
            importanceScore = importanceScore.coerceIn(0.05f, 1.0f),
            createdAt = now,
            updatedAt = now,
            lastAccessedAt = now,
            accessCount = 0,
            originDeviceId = deviceId(),
            privacyRedacted = false
        )
        val id = dao.insertMemoryChunk(entity)
        return entity.copy(id = id)
    }

    /** Layer 2 hybrid semantic retrieval across facts, preferences, notes, episodes, and lessons. */
    suspend fun recallSemantic(query: String, topK: Int = 5, types: Set<String>? = null): List<ScoredMemory> {
        if (app.preferences.privacyMode || query.isBlank()) return emptyList()
        val rows = dao.recentMemoryChunks(300)
            .let { list -> if (types == null) list else list.filter { it.type in types } }
        if (rows.isEmpty()) return emptyList()
        val bindings = loadEntityAliasBindings()
        val now = System.currentTimeMillis()
        val ranked = vectorIndex.rank(
            query = query,
            candidates = rows.map { it.toMemoryRecord() },
            topK = topK,
            nowMs = now,
            entityBindings = bindings
        )
        if (ranked.isNotEmpty()) {
            dao.touchMemoryChunks(ranked.map { it.record.id }, now)
        }
        return ranked
    }

    /** Unified semantic + keyword note search replacing legacy flat substring filtering. */
    suspend fun searchNotesSemantic(query: String, limit: Int = 5): List<NoteEntity> {
        val clean = query.trim()
        if (clean.isBlank()) return dao.allNotes().take(limit)
        val allNotes = dao.allNotes()
        if (allNotes.isEmpty()) return emptyList()

        // Ensure every NoteEntity is indexed into memory_chunks when Privacy Mode is off
        if (!app.preferences.privacyMode) {
            val indexedContents = dao.memoryChunksByType("NOTE").map { it.content }.toHashSet()
            for (note in allNotes) {
                if (note.content !in indexedContents) {
                    remember(type = "NOTE", content = note.content, importanceScore = 0.8f)
                }
            }
        }

        val bindings = loadEntityAliasBindings()
        val now = System.currentTimeMillis()
        val noteRecords = allNotes.map { note ->
            MemoryRecord(
                id = note.id,
                uuid = "note-${note.id}",
                type = "NOTE",
                content = note.content,
                embedding = vectorIndex.embedToBytes(note.content),
                importanceScore = 0.8f,
                createdAt = note.createdAt,
                updatedAt = note.createdAt,
                lastAccessedAt = note.createdAt,
                accessCount = 0,
                originDeviceId = deviceId(),
                privacyRedacted = false
            )
        }
        val ranked = vectorIndex.rank(clean, noteRecords, topK = limit, nowMs = now, minScore = 0.14, entityBindings = bindings)
        val noteById = allNotes.associateBy { it.id }
        return ranked.mapNotNull { noteById[it.record.id] }
    }

    suspend fun removeNoteMemory(content: String) {
        dao.deleteMemoryChunksByContent("NOTE", content)
    }

    /** Layer 3 entity upsert. */
    suspend fun upsertEntity(kind: String, name: String, metadata: Map<String, String> = emptyMap()): EntityNodeEntity? {
        if (app.preferences.privacyMode || name.isBlank()) return null
        val cleanName = name.trim().take(120)
        val key = CommunicationPolicy.recipientKey(cleanName)
        val now = System.currentTimeMillis()
        val existing = dao.findEntity(kind, key)
        if (existing != null) {
            val updated = existing.copy(
                name = cleanName,
                metadataJson = if (metadata.isEmpty()) existing.metadataJson else JsonCodec.encode(metadata),
                updatedAt = now
            )
            dao.updateEntity(updated)
            return updated
        }
        val inserted = EntityNodeEntity(
            uuid = UUID.randomUUID().toString(),
            kind = kind,
            name = cleanName,
            canonicalKey = key,
            metadataJson = JsonCodec.encode(metadata),
            updatedAt = now,
            originDeviceId = deviceId()
        )
        val id = dao.insertEntity(inserted)
        return inserted.copy(id = id)
    }

    /** Layer 3 commitment tracking. */
    suspend fun trackCommitment(
        title: String,
        counterpartyName: String? = null,
        dueAtMs: Long = 0L,
        sourceRef: String = "",
        confidence: Float = 0.85f
    ): CommitmentEntity? {
        if (app.preferences.privacyMode || title.isBlank()) return null
        val counterpartyId = if (!counterpartyName.isNullOrBlank()) {
            upsertEntity("CONTACT", counterpartyName)?.id
        } else null
        val now = System.currentTimeMillis()
        val entity = CommitmentEntity(
            uuid = UUID.randomUUID().toString(),
            title = title.trim().take(160),
            counterpartyEntityId = counterpartyId,
            dueAt = dueAtMs,
            status = "OPEN",
            sourceRef = sourceRef,
            confidence = confidence.coerceIn(0.1f, 1.0f),
            createdAt = now,
            updatedAt = now,
            originDeviceId = deviceId()
        )
        val id = dao.insertCommitment(entity)
        return entity.copy(id = id)
    }

    suspend fun captureFromUtterance(rawInput: String, replyText: String, requestId: String, success: Boolean) {
        if (app.preferences.privacyMode || !success) return
        val draft = CommitmentExtractor.extract(rawInput)
        if (draft != null) {
            trackCommitment(
                title = draft.title,
                counterpartyName = draft.counterpartyName,
                dueAtMs = draft.dueAtMs,
                sourceRef = "chat:$requestId",
                confidence = draft.confidence
            )
        }
        val lower = rawInput.lowercase(Locale.ROOT)
        if (lower.startsWith("remember ") || lower.startsWith("my ") || lower.contains("prefer ")) {
            val type = if (lower.contains("prefer")) "PREFERENCE" else "FACT"
            remember(type = type, content = rawInput, importanceScore = 0.85f)
        } else if (rawInput.length >= 12 && !lower.startsWith("what time") && !lower.startsWith("check battery") &&
            !isMemoryManagement(lower, replyText)) {
            remember(type = "EPISODE", content = "${rawInput.take(120)} -> ${replyText.take(160)}", importanceScore = 0.45f)
        }
    }

    /** Recall/forget exchanges must not be stored as episodes, or later recalls echo (and nest) their own output. */
    private fun isMemoryManagement(lowerInput: String, reply: String): Boolean =
        lowerInput.startsWith("recall ") || lowerInput.startsWith("forget ") ||
            lowerInput.startsWith("what do you remember") ||
            reply.startsWith("Recalled for") || reply.startsWith("Removed ")

    suspend fun buildPromptContext(query: String): Pair<List<String>, List<String>> {
        if (app.preferences.privacyMode) return emptyList<String>() to emptyList()
        val semantic = recallSemantic(query, topK = 4)
            .map { "[${it.record.type}] ${it.record.content}" }
        val working = workingContext.recentObservations().takeLast(3)
            .map { "[RECENT:${it.toolId}] ${it.summary}" }
        val openCommitments = dao.activeCommitments().take(4).map { c ->
            val due = if (c.dueAt > 0L) " (due ${ReminderScheduler.formatTrigger(c.dueAt)})" else ""
            "${c.title}$due [${c.status}]"
        }
        return (semantic + working).distinct().take(5) to openCommitments
    }
}

private fun MemoryChunkEntity.toMemoryRecord() = MemoryRecord(
    id = id,
    uuid = uuid,
    type = type,
    content = content,
    embedding = embedding,
    importanceScore = importanceScore,
    createdAt = createdAt,
    updatedAt = updatedAt,
    lastAccessedAt = lastAccessedAt,
    accessCount = accessCount,
    originDeviceId = originDeviceId,
    privacyRedacted = privacyRedacted
)

/**
 * Deduplicates near-identical memories, decays stale low-importance episodic rows,
 * expires old overdue commitments, and strictly respects Privacy Mode.
 */
internal class MemoryConsolidator(
    private val app: MateApp,
    private val dao: TasksDao,
    private val vectorIndex: LocalVectorIndex
) {
    data class ConsolidationReport(val deduplicated: Int, val decayed: Int, val expiredCommitments: Int)

    suspend fun consolidateNow(nowMs: Long = System.currentTimeMillis()): ConsolidationReport {
        if (app.preferences.privacyMode) return ConsolidationReport(0, 0, 0)
        val chunks = dao.recentMemoryChunks(300)
        val kept = mutableListOf<MemoryChunkEntity>()
        var deduplicated = 0
        var decayed = 0

        for (chunk in chunks) {
            val ageDays = ((nowMs - chunk.lastAccessedAt.coerceAtLeast(chunk.createdAt)).coerceAtLeast(0L)) / 86_400_000.0
            // Decay stale low-importance episodic rows older than 30 days with 0 accesses
            if (chunk.type == "EPISODE" && ageDays > 30.0 && chunk.accessCount == 0 && chunk.importanceScore < 0.35f) {
                dao.deleteMemoryChunk(chunk.id)
                decayed++
                continue
            }
            val dup = kept.firstOrNull { existing ->
                existing.type == chunk.type && vectorIndex.isNearDuplicate(existing.toMemoryRecord(), chunk.toMemoryRecord())
            }
            if (dup != null) {
                val merged = dup.copy(
                    importanceScore = maxOf(dup.importanceScore, chunk.importanceScore),
                    accessCount = dup.accessCount + chunk.accessCount,
                    updatedAt = maxOf(dup.updatedAt, chunk.updatedAt),
                    lastAccessedAt = maxOf(dup.lastAccessedAt, chunk.lastAccessedAt)
                )
                dao.updateMemoryChunk(merged)
                dao.deleteMemoryChunk(chunk.id)
                kept[kept.indexOf(dup)] = merged
                deduplicated++
            } else {
                kept += chunk
            }
        }

        // Expire commitments that are > 7 days overdue
        val staleCutoff = nowMs - 7L * 86_400_000L
        val overdue = dao.overdueCommitments(staleCutoff)
        for (c in overdue) {
            dao.updateCommitmentStatus(c.id, "EXPIRED", nowMs)
        }
        return ConsolidationReport(deduplicated, decayed, overdue.size)
    }
}

class MemoryConsolidationWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {
    override suspend fun doWork(): Result {
        val app = applicationContext as? MateApp ?: return Result.success()
        app.memoryEngine.consolidator.consolidateNow()
        return Result.success()
    }
}
