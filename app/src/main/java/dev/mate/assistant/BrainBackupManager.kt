package dev.mate.assistant

import android.net.Uri
import androidx.room.withTransaction
import dev.mate.memory.BrainCrypto
import dev.mate.memory.BrainBackupFormat
import dev.mate.memory.BrainBackupGroup
import dev.mate.memory.BrainBackupSnapshot
import dev.mate.tools.JsonCodec
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.Base64
import java.util.UUID

internal data class BrainBackupStats(
    val memories: Int,
    val entities: Int,
    val commitments: Int,
    val missions: Int,
    val trustRules: Int,
    val lessons: Int,
    val notes: Int,
    val routines: Int,
    val bannedPeople: Int,
    val bannedRecords: Int,
    val appNicknames: Int
) {
    val total: Int
        get() = memories + entities + commitments + missions + trustRules + lessons + notes + routines + bannedPeople + bannedRecords + appNicknames
}

internal data class BrainBackupPreview internal constructor(
    val snapshot: BrainBackupSnapshot,
    private val currentCounts: Map<String, Int>,
    internal val currentAliases: Map<String, List<String>>
) {
    fun existing(section: String): Int = currentCounts.getValue(section)
    fun incoming(section: String): Int = snapshot.count(section)
}

internal data class BrainRestoreResult(val stats: BrainBackupStats, val pendingAliases: Boolean)

/**
 * Single-file encrypted export & transactional restore of Mate's learned brain
 * (`PBKDF2WithHmacSHA256` + `AES-256-GCM`) via `.matebackup` snapshots.
 */
internal class BrainBackupManager(
    private val app: MateApp,
    private val store: MateTasksStore = app.tasksStore,
    private val recordRestore: suspend (Boolean) -> Unit = { pendingAliases ->
        app.autonomy.recordAudit(
            toolId = "memory.backup", actionSummary = "Restored selected encrypted backup sections", riskTier = "T1",
            policyDecision = "USER_CONFIRMED", outcomeStatus = if (pendingAliases) "Nickname restore pending" else "Completed"
        )
    }
) {
    companion object {
        private val restoreLock = Mutex()
    }

    suspend fun exportEncrypted(passphrase: String, includePrivacyRedacted: Boolean = false): Pair<ByteArray, BrainBackupStats> =
        withContext(Dispatchers.IO) {
            val (payload, stats) = store.withTransaction { exportSnapshot(includePrivacyRedacted) }
            val jsonBytes = JsonCodec.encode(payload).toByteArray(Charsets.UTF_8)
            val encrypted = try {
                BrainBackupFormat.decode(jsonBytes, MateTasksStore.SCHEMA_VERSION)
                BrainCrypto.encrypt(jsonBytes, passphrase)
            } finally { jsonBytes.fill(0) }
            encrypted to stats
        }

    private suspend fun exportSnapshot(includePrivacyRedacted: Boolean): Pair<Map<String, Any?>, BrainBackupStats> {
        val dao = store.tasks()
        val nicknameStore = AppNicknameStore(app)
        val nicknames = nicknameStore.exportAll()
        val counts = currentCounts(nicknames)
        require(counts.values.all { it <= 2_500 } && counts.values.sum() <= 5_000) { "Stored data exceeds the supported backup record limit." }
        val memories = dao.allMemoryChunks()
            .filter { includePrivacyRedacted || !it.privacyRedacted }
        val entities = dao.allEntities()
        val commitments = dao.allCommitments()
        val missions = dao.allMissions()
        val trustRules = dao.allTrustRules()
        val lessons = dao.allBackupLessons()
        val notes = dao.allNotes()
        val routines = dao.allRoutines()
        val bannedPeople = dao.allBannedPeople()
        val bannedRecords = dao.allBannedCallRecords()

        val encoder = Base64.getEncoder()
        val payload = mapOf(
            "backupVersion" to BrainBackupFormat.CURRENT_VERSION,
            "dbSchemaVersion" to MateTasksStore.SCHEMA_VERSION,
            "exportedAtMs" to System.currentTimeMillis(),
            "includePrivacyRedacted" to includePrivacyRedacted,
            "memories" to memories.map {
                mapOf(
                    "uuid" to it.uuid,
                    "type" to it.type,
                    "content" to it.content,
                    "embeddingB64" to encoder.encodeToString(it.embedding),
                    "importanceScore" to it.importanceScore.toDouble(),
                    "createdAt" to it.createdAt,
                    "updatedAt" to it.updatedAt,
                    "lastAccessedAt" to it.lastAccessedAt,
                    "accessCount" to it.accessCount,
                    "originDeviceId" to it.originDeviceId,
                    "privacyRedacted" to it.privacyRedacted
                )
            },
            "entities" to entities.map {
                mapOf(
                    "id" to it.id,
                    "uuid" to it.uuid,
                    "kind" to it.kind,
                    "name" to it.name,
                    "canonicalKey" to it.canonicalKey,
                    "metadataJson" to it.metadataJson,
                    "updatedAt" to it.updatedAt,
                    "originDeviceId" to it.originDeviceId
                )
            },
            "commitments" to commitments.map {
                mapOf(
                    "uuid" to it.uuid,
                    "title" to it.title,
                    "counterpartyEntityId" to it.counterpartyEntityId,
                    "dueAt" to it.dueAt,
                    "status" to it.status,
                    "sourceRef" to it.sourceRef,
                    "confidence" to it.confidence.toDouble(),
                    "createdAt" to it.createdAt,
                    "updatedAt" to it.updatedAt,
                    "originDeviceId" to it.originDeviceId
                )
            },
            "missions" to missions.map {
                mapOf(
                    "uuid" to it.uuid,
                    "title" to it.title,
                    "goalPrompt" to it.goalPrompt,
                    "triggerSpecJson" to it.triggerSpecJson,
                    "conditionRule" to it.conditionRule,
                    "actionGraphTemplate" to it.actionGraphTemplate,
                    "autonomyTierCap" to it.autonomyTierCap,
                    "cooldownMinutes" to it.cooldownMinutes,
                    "quietHoursPolicy" to it.quietHoursPolicy,
                    "status" to it.status,
                    "lastTriggeredAtMs" to it.lastTriggeredAtMs,
                    "createdAt" to it.createdAt,
                    "updatedAt" to it.updatedAt,
                    "originDeviceId" to it.originDeviceId
                )
            },
            "trustRules" to trustRules.map {
                mapOf(
                    "uuid" to it.uuid,
                    "toolId" to it.toolId,
                    "scopePattern" to it.scopePattern,
                    "maxRiskTier" to it.maxRiskTier,
                    "enabled" to it.enabled,
                    "expiresAtMs" to it.expiresAtMs,
                    "createdAt" to it.createdAt,
                    "updatedAt" to it.updatedAt,
                    "originDeviceId" to it.originDeviceId
                )
            },
            "lessons" to lessons.map {
                mapOf(
                    "kind" to it.kind,
                    "patternKey" to it.patternKey,
                    "contextPkg" to it.contextPkg,
                    "resolution" to it.resolution,
                    "failureReason" to it.failureReason,
                    "failCount" to it.failCount,
                    "successCount" to it.successCount,
                    "updatedAt" to it.updatedAt
                )
            },
            "notes" to notes.map {
                mapOf("content" to it.content, "createdAt" to it.createdAt)
            },
            "routines" to routines.map {
                mapOf("name" to it.name, "stepsRaw" to it.stepsRaw, "createdAt" to it.createdAt)
            },
            "bannedPeople" to bannedPeople.map {
                mapOf(
                    "kind" to it.kind,
                    "displayName" to it.displayName,
                    "identifier" to it.identifier,
                    "normalizedKey" to it.normalizedKey,
                    "muteMessages" to it.muteMessages,
                    "autoAnswer" to it.autoAnswer,
                    "createdAt" to it.createdAt,
                    "enabled" to it.enabled
                )
            },
            "bannedCallRecords" to bannedRecords.map {
                mapOf(
                    "source" to it.source,
                    "personLabel" to it.personLabel,
                    "identifier" to it.identifier,
                    "actionTaken" to it.actionTaken,
                    "durationSec" to it.durationSec,
                    "createdAt" to it.createdAt
                )
            },
            "appNicknames" to nicknames
        )

        val stats = BrainBackupStats(
            memories = memories.size,
            entities = entities.size,
            commitments = commitments.size,
            missions = missions.size,
            trustRules = trustRules.size,
            lessons = lessons.size,
            notes = notes.size,
            routines = routines.size,
            bannedPeople = bannedPeople.size,
            bannedRecords = bannedRecords.size,
            appNicknames = nicknames.values.sumOf { it.size }
        )
        return payload to stats
    }

    suspend fun previewEncrypted(bytes: ByteArray, passphrase: String): BrainBackupPreview =
        withContext(Dispatchers.IO) {
            val plaintext = BrainCrypto.decrypt(bytes, passphrase)
            val snapshot = try { BrainBackupFormat.decode(plaintext, MateTasksStore.SCHEMA_VERSION) } finally { plaintext.fill(0) }
            val aliases = AppNicknameStore(app).exportAll()
            BrainBackupPreview(snapshot, currentCounts(aliases), aliases)
        }

    suspend fun restore(preview: BrainBackupPreview, selected: Set<BrainBackupGroup>, confirmedSensitive: Set<BrainBackupGroup>): BrainRestoreResult =
        withContext(Dispatchers.IO) { restoreLock.withLock {
            require(selected.isNotEmpty()) { "Choose at least one data group to restore." }
            require(selected.filter { it.sensitive }.all { it in confirmedSensitive }) { "Confirm each selected restricted data group." }
            val fields = selected.flatMap { it.sections }.toSet()
            fun rows(section: String) = if (section in fields) preview.snapshot.rows(section) else emptyList()

            val decoder = Base64.getDecoder()
            val memoriesList = rows("memories")
            val entitiesList = rows("entities")
            val commitmentsList = rows("commitments")
            val missionsList = rows("missions")
            val trustRulesList = rows("trustRules")
            val lessonsList = rows("lessons")
            val notesList = rows("notes")
            val routinesList = rows("routines")
            val bannedPeopleList = rows("bannedPeople")
            val bannedRecordsList = rows("bannedCallRecords")
            val restoreAliases = BrainBackupGroup.ALIASES in selected
            val nicknamesMap = if (restoreAliases) preview.snapshot.appNicknames else emptyMap()

            val dao = store.tasks()
            store.withTransaction {
                val aliases = AppNicknameStore(app).exportAll()
                val current = currentCounts(aliases)
                require(fields.all { current[it] == preview.existing(it) } && (!restoreAliases || aliases == preview.currentAliases)) {
                    "Stored data changed since the preview. Open the backup again to review current counts."
                }
                if (restoreAliases) {
                    check(dao.pendingBackupAliasRestore() == null) { "Finish or discard the pending nickname restore first." }
                    dao.stageBackupAliasRestore(BackupAliasRestoreEntity(aliasesJson = JsonCodec.encode(nicknamesMap), previousJson = JsonCodec.encode(aliases)))
                }
                if (BrainBackupGroup.CONTEXT in selected) {
                    dao.clearMemoryChunks()
                    dao.clearCommitments()
                    dao.clearEntities()
                }
                if (BrainBackupGroup.MISSIONS in selected) dao.clearMissions()
                if (BrainBackupGroup.TRUST in selected) dao.clearTrustRules()
                if (BrainBackupGroup.LESSONS in selected) dao.clearLessons()
                if (BrainBackupGroup.NOTES in selected) dao.clearNotes()
                if (BrainBackupGroup.ROUTINES in selected) dao.clearRoutines()
                if (BrainBackupGroup.GUARD in selected) dao.clearBannedPeople()
                if (BrainBackupGroup.GUARD_ACTIVITY in selected) dao.clearBannedCallRecords()

                val entityIdMap = HashMap<Long, Long>()
                for (row in entitiesList) {
                    val oldId = (row["id"] as? Number)?.toLong() ?: 0L
                    val newId = dao.insertEntity(
                        EntityNodeEntity(
                            uuid = str(row, "uuid").ifBlank { UUID.randomUUID().toString() },
                            kind = str(row, "kind").ifBlank { "CONTACT" },
                            name = str(row, "name"),
                            canonicalKey = str(row, "canonicalKey"),
                            metadataJson = str(row, "metadataJson").ifBlank { "{}" },
                            updatedAt = numLong(row, "updatedAt", System.currentTimeMillis()),
                            originDeviceId = str(row, "originDeviceId")
                        )
                    )
                    if (oldId > 0L) entityIdMap[oldId] = newId
                }

                for (row in memoriesList) {
                    val b64 = str(row, "embeddingB64")
                    val emb = decoder.decode(b64)
                    dao.insertMemoryChunk(
                        MemoryChunkEntity(
                            uuid = str(row, "uuid").ifBlank { UUID.randomUUID().toString() },
                            type = str(row, "type").ifBlank { "FACT" },
                            content = str(row, "content"),
                            embedding = emb,
                            importanceScore = (row["importanceScore"] as? Number)?.toFloat() ?: 0.6f,
                            createdAt = numLong(row, "createdAt", System.currentTimeMillis()),
                            updatedAt = numLong(row, "updatedAt", System.currentTimeMillis()),
                            lastAccessedAt = numLong(row, "lastAccessedAt", System.currentTimeMillis()),
                            accessCount = (row["accessCount"] as? Number)?.toInt() ?: 0,
                            originDeviceId = str(row, "originDeviceId"),
                            privacyRedacted = (row["privacyRedacted"] as? Boolean) ?: false
                        )
                    )
                }

                for (row in commitmentsList) {
                    val oldCp = (row["counterpartyEntityId"] as? Number)?.toLong()
                    val mappedCp = oldCp?.let { entityIdMap[it] }
                    dao.insertCommitment(
                        CommitmentEntity(
                            uuid = str(row, "uuid").ifBlank { UUID.randomUUID().toString() },
                            title = str(row, "title"),
                            counterpartyEntityId = mappedCp,
                            dueAt = numLong(row, "dueAt", 0L),
                            status = str(row, "status").ifBlank { "OPEN" },
                            sourceRef = str(row, "sourceRef"),
                            confidence = (row["confidence"] as? Number)?.toFloat() ?: 0.8f,
                            createdAt = numLong(row, "createdAt", System.currentTimeMillis()),
                            updatedAt = numLong(row, "updatedAt", System.currentTimeMillis()),
                            originDeviceId = str(row, "originDeviceId")
                        )
                    )
                }

                for (row in missionsList) {
                    dao.insertMission(
                        MissionEntity(
                            uuid = str(row, "uuid").ifBlank { UUID.randomUUID().toString() },
                            title = str(row, "title"),
                            goalPrompt = str(row, "goalPrompt"),
                            triggerSpecJson = str(row, "triggerSpecJson").ifBlank { "{}" },
                            conditionRule = str(row, "conditionRule"),
                            actionGraphTemplate = str(row, "actionGraphTemplate").ifBlank { "{}" },
                            autonomyTierCap = str(row, "autonomyTierCap").ifBlank { "T1" },
                            cooldownMinutes = (row["cooldownMinutes"] as? Number)?.toInt() ?: 60,
                            quietHoursPolicy = str(row, "quietHoursPolicy").ifBlank { "BATCH_FOR_BRIEFING" },
                            status = "PAUSED",
                            lastTriggeredAtMs = numLong(row, "lastTriggeredAtMs", 0L),
                            createdAt = numLong(row, "createdAt", System.currentTimeMillis()),
                            updatedAt = numLong(row, "updatedAt", System.currentTimeMillis()),
                            originDeviceId = str(row, "originDeviceId")
                        )
                    )
                }

                for (row in trustRulesList) {
                    dao.insertTrustRule(
                        TrustRuleEntity(
                            uuid = str(row, "uuid").ifBlank { UUID.randomUUID().toString() },
                            toolId = str(row, "toolId"),
                            scopePattern = str(row, "scopePattern").ifBlank { "*" },
                            maxRiskTier = str(row, "maxRiskTier").ifBlank { "T2" },
                            enabled = false,
                            expiresAtMs = numLong(row, "expiresAtMs", 0L),
                            createdAt = numLong(row, "createdAt", System.currentTimeMillis()),
                            updatedAt = numLong(row, "updatedAt", System.currentTimeMillis()),
                            originDeviceId = str(row, "originDeviceId")
                        )
                    )
                }

                for (row in lessonsList) {
                    dao.insertLesson(
                        AutonLessonEntity(
                            kind = str(row, "kind"),
                            patternKey = str(row, "patternKey"),
                            contextPkg = str(row, "contextPkg"),
                            resolution = str(row, "resolution"),
                            failureReason = str(row, "failureReason"),
                            failCount = (row["failCount"] as? Number)?.toInt() ?: 0,
                            successCount = (row["successCount"] as? Number)?.toInt() ?: 0,
                            updatedAt = numLong(row, "updatedAt", System.currentTimeMillis())
                        )
                    )
                }

                for (row in notesList) {
                    dao.insertNote(NoteEntity(content = str(row, "content"), createdAt = numLong(row, "createdAt", System.currentTimeMillis())))
                }

                for (row in routinesList) {
                    dao.insertRoutine(RoutineEntity(name = str(row, "name"), stepsRaw = str(row, "stepsRaw"), createdAt = numLong(row, "createdAt", System.currentTimeMillis())))
                }

                for (row in bannedPeopleList) {
                    dao.insertBannedPerson(
                        BannedPersonEntity(
                            kind = str(row, "kind").ifBlank { "PHONE" },
                            displayName = str(row, "displayName"),
                            identifier = str(row, "identifier"),
                            normalizedKey = str(row, "normalizedKey"),
                            muteMessages = (row["muteMessages"] as? Boolean) ?: true,
                            autoAnswer = (row["autoAnswer"] as? Boolean) ?: true,
                            createdAt = numLong(row, "createdAt", System.currentTimeMillis()),
                            enabled = false
                        )
                    )
                }

                for (row in bannedRecordsList) {
                    dao.insertBannedCallRecord(
                        BannedCallRecordEntity(
                            source = str(row, "source").ifBlank { "Phone" },
                            personLabel = str(row, "personLabel"),
                            identifier = str(row, "identifier"),
                            actionTaken = str(row, "actionTaken"),
                            durationSec = (row["durationSec"] as? Number)?.toInt() ?: 0,
                            createdAt = numLong(row, "createdAt", System.currentTimeMillis())
                        )
                    )
                }
            }

            val pendingAliases = restoreAliases && !withContext(NonCancellable) { recoverAliasRestoreLocked() }

            val stats = BrainBackupStats(
                memories = memoriesList.size,
                entities = entitiesList.size,
                commitments = commitmentsList.size,
                missions = missionsList.size,
                trustRules = trustRulesList.size,
                lessons = lessonsList.size,
                notes = notesList.size,
                routines = routinesList.size,
                bannedPeople = bannedPeopleList.size,
                bannedRecords = bannedRecordsList.size,
                appNicknames = nicknamesMap.values.sumOf { it.size }
            )
            withContext(NonCancellable) {
                runCatching { recordRestore(pendingAliases) }
            }
            BrainRestoreResult(stats, pendingAliases)
        } }

    suspend fun exportToUri(uri: Uri, passphrase: String, includePrivacyRedacted: Boolean = false): BrainBackupStats =
        withContext(Dispatchers.IO) {
            val (bytes, stats) = exportEncrypted(passphrase, includePrivacyRedacted)
            app.contentResolver.openOutputStream(uri, "wt")?.use { out ->
                out.write(bytes)
                out.flush()
            } ?: throw IllegalStateException("Could not open backup destination for writing.")
            stats
        }

    suspend fun previewFromUri(uri: Uri, passphrase: String): BrainBackupPreview =
        withContext(Dispatchers.IO) {
            val input = app.contentResolver.openInputStream(uri)
                ?: throw IllegalStateException("Could not read selected backup file.")
            val bytes = try { BrainCrypto.readEnvelope(input) } finally { input.close() }
            previewEncrypted(bytes, passphrase)
        }

    suspend fun recoverAliasRestore(): Boolean = withContext(Dispatchers.IO) { restoreLock.withLock { recoverAliasRestoreLocked() } }

    suspend fun discardPendingAliases() = withContext(Dispatchers.IO) { restoreLock.withLock { store.tasks().clearBackupAliasRestore() } }

    private suspend fun recoverAliasRestoreLocked(): Boolean {
        val dao = store.tasks()
        val entry = dao.pendingBackupAliasRestore() ?: return true
        val aliases = runCatching { BrainBackupFormat.validateAliases(JsonCodec.parseStrictObject(entry.aliasesJson).getOrThrow()) }.getOrNull() ?: return false
        val previous = runCatching { BrainBackupFormat.validateAliases(JsonCodec.parseStrictObject(entry.previousJson).getOrThrow()) }.getOrNull() ?: return false
        val nicknames = AppNicknameStore(app)
        val actual = nicknames.exportAll()
        if (actual != previous && actual != aliases) return false
        if (!nicknames.replaceAll(aliases, durable = true)) return false
        dao.clearBackupAliasRestore()
        return true
    }

    private suspend fun currentCounts(nicknames: Map<String, List<String>>): Map<String, Int> =
        store.tasks().backupSectionCounts().associate { it.section to it.count } + ("appNicknames" to nicknames.values.sumOf { it.size })

    private fun str(map: Map<String, Any?>, key: String): String = map[key]?.toString().orEmpty()

    private fun numLong(map: Map<String, Any?>, key: String, fallback: Long): Long =
        (map[key] as? Number)?.toLong() ?: fallback
}
