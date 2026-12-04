package dev.mate.proactive

import dev.mate.tools.RiskTier
import java.time.Instant
import java.time.ZoneId
import java.time.ZonedDateTime

data class AuditSample(
    val toolId: String,
    val actionSummary: String,
    val createdAtMs: Long
)

data class MissionSuggestion(
    val id: String,
    val title: String,
    val goalPrompt: String,
    val triggerType: TriggerType,
    val conditionRule: String,
    val occurrences: Int,
    val autonomyTierCap: RiskTier = RiskTier.T1
)

/**
 * Detects recurring manual patterns in AuditEvent history and suggests one-tap standing missions.
 */
object ProactiveSuggestionEngine {
    fun detectSuggestions(
        samples: List<AuditSample>,
        existingMissionTitles: Set<String> = emptySet(),
        nowMs: Long = System.currentTimeMillis(),
        zone: ZoneId = ZoneId.systemDefault(),
        minOccurrences: Int = 3
    ): List<MissionSuggestion> {
        val windowStart = nowMs - 14L * 86_400_000L
        val recent = samples.filter { it.createdAtMs >= windowStart && it.toolId.isNotBlank() }
        if (recent.isEmpty()) return emptyList()

        // Group by (toolId + normalized action summary)
        val grouped = recent.groupBy { s ->
            val normSummary = s.actionSummary.lowercase().replace(Regex("\\s+"), " ").trim().take(60)
            "${s.toolId}::$normSummary"
        }

        val suggestions = mutableListOf<MissionSuggestion>()
        for ((key, items) in grouped) {
            if (items.size < minOccurrences) continue
            val sample = items.first()
            val title = "Auto: ${sample.actionSummary.take(48)}"
            if (existingMissionTitles.any { it.equals(title, ignoreCase = true) }) continue

            val avgHour = items.map {
                ZonedDateTime.ofInstant(Instant.ofEpochMilli(it.createdAtMs), zone).hour
            }.groupingBy { it }.eachCount().maxByOrNull { it.value }?.key ?: 9

            suggestions += MissionSuggestion(
                id = "sug-${key.hashCode()}",
                title = title,
                goalPrompt = sample.actionSummary,
                triggerType = TriggerType.TIME_PERIODIC,
                conditionRule = "hour == $avgHour",
                occurrences = items.size,
                autonomyTierCap = if (sample.toolId.startsWith("comms.") || sample.toolId.startsWith("guard.")) RiskTier.T2 else RiskTier.T1
            )
        }
        return suggestions.sortedByDescending { it.occurrences }.take(3)
    }
}
