package dev.mate.memory

import dev.mate.tools.JsonCodec
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.util.Base64

enum class BrainBackupGroup(val label: String, val sections: List<String>, val sensitive: Boolean = false) {
    CONTEXT("Memory, entities and commitments", listOf("memories", "entities", "commitments")),
    NOTES("Notes", listOf("notes")),
    LESSONS("Auton lessons", listOf("lessons"), true),
    ROUTINES("Routines", listOf("routines"), true),
    MISSIONS("Standing missions", listOf("missions"), true),
    TRUST("Trust rules", listOf("trustRules"), true),
    GUARD("Quiet Guard entries", listOf("bannedPeople"), true),
    GUARD_ACTIVITY("Quiet Guard activity", listOf("bannedCallRecords")),
    ALIASES("App nicknames", listOf("appNicknames"), true)
}

class BrainBackupSnapshot internal constructor(
    val version: Int,
    val exportedAtMs: Long,
    private val records: Map<String, List<Map<String, Any?>>>,
    val appNicknames: Map<String, List<String>>
) {
    fun rows(section: String): List<Map<String, Any?>> = records.getValue(section)
    fun count(section: String): Int = if (section == "appNicknames") appNicknames.values.sumOf { it.size } else rows(section).size
}

/** Versions 1 and 2 have the same domain sections. Version 2 records the actual source Room schema. */
object BrainBackupFormat {
    const val CURRENT_VERSION = 2
    private const val MAX_SECTION_ROWS = 2_500
    private const val MAX_TOTAL_RECORDS = 5_000
    private const val MAX_VALUES = 90_000
    private const val MAX_STRING = 16_384
    private val rootFields = setOf("backupVersion", "dbSchemaVersion", "exportedAtMs", "includePrivacyRedacted", "appNicknames")
    private val sections = linkedMapOf(
        "memories" to "uuid type content embeddingB64 importanceScore createdAt updatedAt lastAccessedAt accessCount originDeviceId privacyRedacted",
        "entities" to "id uuid kind name canonicalKey metadataJson updatedAt originDeviceId",
        "commitments" to "uuid title counterpartyEntityId dueAt status sourceRef confidence createdAt updatedAt originDeviceId",
        "missions" to "uuid title goalPrompt triggerSpecJson conditionRule actionGraphTemplate autonomyTierCap cooldownMinutes quietHoursPolicy status lastTriggeredAtMs createdAt updatedAt originDeviceId",
        "trustRules" to "uuid toolId scopePattern maxRiskTier enabled expiresAtMs createdAt updatedAt originDeviceId",
        "lessons" to "kind patternKey contextPkg resolution failureReason failCount successCount updatedAt",
        "notes" to "content createdAt",
        "routines" to "name stepsRaw createdAt",
        "bannedPeople" to "kind displayName identifier normalizedKey muteMessages autoAnswer createdAt",
        "bannedCallRecords" to "source personLabel identifier actionTaken durationSec createdAt"
    ).mapValues { (_, fields) -> fields.split(' ').toSet() }
    private val requiredText = setOf("uuid", "type", "kind", "name", "title", "content", "canonicalKey", "toolId", "patternKey", "identifier", "displayName")
    private val longFields = setOf("id", "createdAt", "updatedAt", "lastAccessedAt", "dueAt", "lastTriggeredAtMs", "expiresAtMs")
    private val intFields = setOf("accessCount", "cooldownMinutes", "failCount", "successCount", "durationSec")
    private val boolFields = setOf("privacyRedacted", "enabled", "muteMessages", "autoAnswer")
    private val numberFields = setOf("importanceScore", "confidence")

    fun decode(plaintext: ByteArray, currentSchema: Int): BrainBackupSnapshot {
        require(plaintext.size in 1..BrainCrypto.MAX_PLAINTEXT_BYTES) { "Backup data exceeds the supported 6 MiB limit." }
        val json = try {
            Charsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(plaintext)).toString()
        } catch (_: CharacterCodingException) {
            throw IllegalArgumentException("The backup does not contain valid UTF-8 text.")
        }
        val root = JsonCodec.parseStrictObject(json, MAX_VALUES).getOrElse { throw IllegalArgumentException("Invalid backup structure.") }
        val version = root["backupVersion"] as? Long
        require(version in setOf(1L, CURRENT_VERSION.toLong())) { "Unsupported backup version." }
        val schema = root["dbSchemaVersion"] as? Long
        require(schema != null && schema in 1L..currentSchema.toLong()) { "The backup requires a different version of Mate." }
        require(root.keys == rootFields + sections.keys && root["includePrivacyRedacted"] is Boolean) { "Unexpected backup fields." }
        val timestamp = root["exportedAtMs"] as? Long ?: throw IllegalArgumentException("Missing backup timestamp.")
        require(timestamp >= 0L) { "Invalid backup timestamp." }
        val records = sections.mapValues { (section, fields) ->
            val values = root[section] as? List<*> ?: invalid(section)
            if (values.size > MAX_SECTION_ROWS) invalid(section)
            val keys = if (section == "bannedPeople" && version == CURRENT_VERSION.toLong()) fields + "enabled" else fields
            val rows = values.map { element ->
                @Suppress("UNCHECKED_CAST")
                val row = element as? Map<String, Any?> ?: invalid(section)
                if (row.keys != keys) invalid(section)
                for ((key, value) in row) if (!validField(key, value)) invalid(section)
                validateRecord(section, row)
                row
            }
            if ("uuid" in fields && rows.map { it["uuid"] }.toSet().size != rows.size) invalid(section)
            rows
        }
        val nicknames = validateAliases(root["appNicknames"])
        require(records.values.sumOf { it.size } + nicknames.values.sumOf { it.size } <= MAX_TOTAL_RECORDS) {
            "The backup has too many records to restore on this build."
        }
        val ids = records.getValue("entities").map { it["id"] as Long }
        require(ids.toSet().size == ids.size && ids.all { it > 0L }) { "Invalid entity identifiers in backup." }
        return BrainBackupSnapshot(checkNotNull(version).toInt(), timestamp, records, nicknames)
    }

    fun validateAliases(value: Any?): Map<String, List<String>> {
        val entries = value as? Map<*, *> ?: invalid("appNicknames")
        if (entries.size > MAX_SECTION_ROWS) invalid("appNicknames")
        return entries.entries.associate { (key, raw) ->
            val name = key as? String ?: invalid("appNicknames")
            if (name.isBlank() || name.length > 160 || name.any { !it.isLetterOrDigit() && it !in "._" }) invalid("appNicknames")
            val aliases = raw as? List<*> ?: invalid("appNicknames")
            if (aliases.size !in 1..6) invalid("appNicknames")
            name to aliases.map { it as? String ?: invalid("appNicknames") }.also { values ->
                if (values.any { it.isBlank() || it.length > 40 || it.any(Char::isISOControl) }) invalid("appNicknames")
            }
        }
    }

    private fun validField(key: String, value: Any?): Boolean = when (key) {
        in longFields -> value is Long && value >= 0L
        "counterpartyEntityId" -> value == null || value is Long && value > 0L
        in intFields -> value is Long && value in 0L..Int.MAX_VALUE.toLong()
        in boolFields -> value is Boolean
        in numberFields -> value is Number && value.toDouble().isFinite() && value.toDouble() in 0.0..1.0
        else -> value is String && value.length <= MAX_STRING && (key !in requiredText || value.isNotBlank()) && '\u0000' !in value
    }

    private fun validateRecord(section: String, row: Map<String, Any?>) {
        when (section) {
            "memories" -> {
                val decoded = runCatching { Base64.getDecoder().decode(row.getValue("embeddingB64") as String) }.getOrNull() ?: invalid(section)
                if (decoded.size > 8_192 || decoded.size % 4 != 0) invalid(section)
            }
            "entities" -> validateNestedJson(row, "metadataJson", section)
            "missions" -> {
                validateNestedJson(row, "triggerSpecJson", section)
                validateNestedJson(row, "actionGraphTemplate", section)
                if (row["autonomyTierCap"] !in setOf("T0", "T1", "T2", "T3")) invalid(section)
            }
            "trustRules" -> if (row["maxRiskTier"] !in setOf("T0", "T1", "T2")) invalid(section)
            "bannedPeople" -> if (row["kind"] !in setOf("PHONE", "WHATSAPP")) invalid(section)
        }
    }

    private fun validateNestedJson(row: Map<String, Any?>, field: String, section: String) {
        val json = row.getValue(field) as String
        if (json.isNotBlank() && JsonCodec.parseStrictObject(json, 2_000).isFailure) invalid(section)
    }

    private fun invalid(section: String): Nothing = throw IllegalArgumentException("Invalid records in backup section $section.")
}
