package dev.mate.proactive

import dev.mate.tools.RiskTier
import java.util.Locale

enum class TriggerType {
    TIME_PERIODIC,
    NOTIFICATION_POSTED,
    BATTERY_THRESHOLD,
    CONNECTIVITY_CHANGED,
    SCREEN_UNLOCK,
    COMMITMENT_DUE,
    QUIET_HOURS_END
}

enum class QuietHoursPolicy {
    SUPPRESS_NON_URGENT,
    BATCH_FOR_BRIEFING,
    ALLOW_URGENT_ONLY,
    IGNORE_QUIET_HOURS
}

enum class MissionStatus { ACTIVE, PAUSED, COMPLETED }

data class ContextTriggerEvent(
    val type: TriggerType,
    val payload: Map<String, String> = emptyMap(),
    val timestampMs: Long = System.currentTimeMillis(),
    val urgent: Boolean = false
)

data class MissionSpec(
    val id: Long = 0L,
    val uuid: String = "",
    val title: String,
    val goalPrompt: String,
    val triggerType: TriggerType,
    val conditionRule: String = "",
    val actionGraphTemplate: String = "",
    val autonomyTierCap: RiskTier = RiskTier.T1,
    val cooldownMinutes: Int = 60,
    val quietHoursPolicy: QuietHoursPolicy = QuietHoursPolicy.BATCH_FOR_BRIEFING,
    val status: MissionStatus = MissionStatus.ACTIVE,
    val lastTriggeredAtMs: Long = 0L
)

object MissionConditionEvaluator {
    fun matches(mission: MissionSpec, event: ContextTriggerEvent): Boolean {
        if (mission.status != MissionStatus.ACTIVE) return false
        if (mission.triggerType != event.type) return false
        val rule = mission.conditionRule.trim()
        if (rule.isEmpty() || rule == "*") return true

        val clauses = rule.split(Regex("\\s+and\\s+", RegexOption.IGNORE_CASE))
        return clauses.all { evaluateClause(it.trim(), event.payload) }
    }

    private fun evaluateClause(clause: String, payload: Map<String, String>): Boolean {
        Regex("^([a-zA-Z0-9_]+)\\s+contains\\s+(.+)$", RegexOption.IGNORE_CASE).matchEntire(clause)?.let { m ->
            val key = m.groupValues[1]
            val needle = m.groupValues[2].trim().trim('"', '\'')
            val actual = payload[key].orEmpty()
            return actual.contains(needle, ignoreCase = true)
        }
        Regex("^([a-zA-Z0-9_]+)\\s*(==|!=|<=|>=|<|>)\\s*(.+)$").matchEntire(clause)?.let { m ->
            val key = m.groupValues[1]
            val op = m.groupValues[2]
            val expected = m.groupValues[3].trim().trim('"', '\'')
            val actual = payload[key].orEmpty()
            val an = actual.toDoubleOrNull()
            val en = expected.toDoubleOrNull()
            return when (op) {
                "==" -> actual.equals(expected, ignoreCase = true)
                "!=" -> !actual.equals(expected, ignoreCase = true)
                "<=" -> an != null && en != null && an <= en
                ">=" -> an != null && en != null && an >= en
                "<" -> an != null && en != null && an < en
                ">" -> an != null && en != null && an > en
                else -> false
            }
        }
        val key = clause.lowercase(Locale.ROOT)
        return payload.values.any { it.lowercase(Locale.ROOT).contains(key) }
    }
}
