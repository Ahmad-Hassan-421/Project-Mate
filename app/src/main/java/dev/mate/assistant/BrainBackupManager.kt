package dev.mate.assistant

import android.net.Uri
import androidx.room.withTransaction
import dev.mate.memory.BrainCrypto
import dev.mate.tools.JsonCodec
import kotlinx.coroutines.Dispatchers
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

/**
 * Single-file encrypted export & transactional restore of Mate's learned brain
 * (`PBKDF2WithHmacSHA256` + `AES-256-GCM`) via `.matebackup` snapshots.
 */
internal class BrainBackupManager(private val app: MateApp) {
    companion object {
        private const val BACKUP_VERSION = 1
        private const val DB_SCHEMA_VERSION = 5
    }

    suspend fun exportEncrypted(passphrase: String, includePrivacyRedacted: Boolean = false): Pair<ByteArray, BrainBackupStats> =
        withContext(Dispatchers.IO) {
            val dao = app.tasksStore.tasks()
            val nicknameStore = AppNicknameStore(app)
            val memories = dao.allMemoryChunks()
                .filter { includePrivacyRedacted || !it.privacyRedacted }
            val entities = dao.allEntities()
            val commitments = dao.allCommitments()
            val missions = dao.allMissions()
            val trustRules = dao.allTrustRules()
            val lessons = dao.recentLessons()
            val notes = dao.allNotes()
            val routines = dao.allRoutines()
            val bannedPeople = dao.allBannedPeople()
            val bannedRecords = dao.allBannedCallRecords()
            val nicknames = nicknameStore.exportAll()

            val encoder = Base64.getEncoder()
            val payload = mapOf(
                "backupVersion" to BACKUP_VERSION,
                "dbSchemaVersion" to DB_SCHEMA_VERSION,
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
                        "createdAt" to it.createdAt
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

            val jsonBytes = JsonCodec.encode(payload).toByteArray(Charsets.UTF_8)
            val encrypted = BrainCrypto.encrypt(jsonBytes, passphrase)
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
            encrypted to stats
        }

    suspend fun restoreEncrypted(bytes: ByteArray, passphrase: String): BrainBackupStats =
        withContext(Dispatchers.IO) {
            val plaintext = BrainCrypto.decrypt(bytes, passphrase).toString(Charsets.UTF_8)
            val root = JsonCodec.parseObject(plaintext).getOrElse {
                throw IllegalArgumentException("Decrypted backup JSON was invalid.")
            }
            val version = (root["backupVersion"] as? Number)?.toInt()
                ?: throw IllegalArgumentException("Missing backupVersion in snapshot.")
            if (version != BACKUP_VERSION) {
                throw IllegalArgumentException("Unsupported backup version: $version.")
            }

            val decoder = Base64.getDecoder()
            val memoriesList = asObjectList(root["memories"])
            val entitiesList = asObjectList(root["entities"])
            val commitmentsList = asObjectList(root["commitments"])
            val missionsList = asObjectList(root["missions"])
            val trustRulesList = asObjectList(root["trustRules"])
            val lessonsList = asObjectList(root["lessons"])
            val notesList = asObjectList(root["notes"])
            val routinesList = asObjectList(root["routines"])
            val bannedPeopleList = asObjectList(root["bannedPeople"])
            val bannedRecordsList = asObjectList(root["bannedCallRecords"])
            @Suppress("UNCHECKED_CAST")
            val nicknamesMap = (root["appNicknames"] as? Map<String, Any?>).orEmpty().mapValues { (_, v) ->
                (v as? List<*>)?.mapNotNull { it?.toString() }.orEmpty()
            }

            val dao = app.tasksStore.tasks()
            app.tasksStore.withTransaction {
                dao.clearMemoryChunks()
                dao.clearCommitments()
                dao.clearEntities()
                dao.clearMissions()
                dao.clearTrustRules()
                dao.clearLessons()
                dao.clearNotes()
                dao.clearRoutines()
                dao.clearBannedPeople()
                dao.clearBannedCallRecords()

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
                    val emb = if (b64.isNotBlank()) runCatching { decoder.decode(b64) }.getOrDefault(ByteArray(0)) else ByteArray(0)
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
                            status = str(row, "status").ifBlank { "ACTIVE" },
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
                            enabled = (row["enabled"] as? Boolean) ?: true,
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
                            createdAt = numLong(row, "createdAt", System.currentTimeMillis())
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

            AppNicknameStore(app).replaceAll(nicknamesMap)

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
            app.autonomy.recordAudit(
                toolId = "memory.backup",
                actionSummary = "Restored ${stats.total} items from encrypted .matebackup",
                riskTier = "T1",
                policyDecision = "AUTO_ALLOW",
                outcomeStatus = "Completed"
            )
            stats
        }

    suspend fun exportToUri(uri: Uri, passphrase: String, includePrivacyRedacted: Boolean = false): BrainBackupStats =
        withContext(Dispatchers.IO) {
            val (bytes, stats) = exportEncrypted(passphrase, includePrivacyRedacted)
            app.contentResolver.openOutputStream(uri)?.use { out ->
                out.write(bytes)
                out.flush()
            } ?: throw IllegalStateException("Could not open backup destination for writing.")
            stats
        }

    suspend fun importFromUri(uri: Uri, passphrase: String): BrainBackupStats =
        withContext(Dispatchers.IO) {
            val bytes = app.contentResolver.openInputStream(uri)?.use { it.readBytes() }
                ?: throw IllegalStateException("Could not read selected backup file.")
            restoreEncrypted(bytes, passphrase)
        }

    @Suppress("UNCHECKED_CAST")
    private fun asObjectList(raw: Any?): List<Map<String, Any?>> =
        (raw as? List<*>)?.mapNotNull { it as? Map<String, Any?> }.orEmpty()

    private fun str(map: Map<String, Any?>, key: String): String = map[key]?.toString().orEmpty()

    private fun numLong(map: Map<String, Any?>, key: String, fallback: Long): Long =
        (map[key] as? Number)?.toLong() ?: fallback
}
