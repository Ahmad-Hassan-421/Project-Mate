package dev.mate.memory

import dev.mate.commands.TimeScheduleParser
import java.time.ZoneId
import java.util.Locale

data class CommitmentDraft(
    val title: String,
    val counterpartyName: String? = null,
    val dueAtMs: Long = 0L,
    val confidence: Float = 0.8f
)

/**
 * Layer 3 — Extracts structured commitments, promises, and deadlines from user utterances
 * and tool actions offline.
 */
object CommitmentExtractor {
    private val promisePattern = Regex(
        "^(?:i\\s+(?:promised|committed|agreed|need|have|must)\\s+(?:to\\s+)?)([^.!?]+)$",
        RegexOption.IGNORE_CASE
    )
    private val remindCommitmentPattern = Regex(
        "^(?:remind\\s+me\\s+(?:in\\s+\\d+\\s+\\w+\\s+|at\\s+[\\d:]+\\s*(?:am|pm)?\\s+)?to\\s+)(.+)$",
        RegexOption.IGNORE_CASE
    )
    private val counterpartyPattern = Regex(
        "^(?:([A-Z][a-zA-Z0-9_.-]{1,28})\\s+to\\s+|(?:call|message|text|email|reply\\s+to|send\\s+to|meet|pay)\\s+([A-Z][a-zA-Z0-9_.-]{1,28}))"
    )
    private val trailingByClock = Regex(
        "\\s+(?:by|at)\\s+((?:tomorrow\\s+)?\\d{1,2}(?::\\d{2})?\\s*(?:am|pm)?)$",
        RegexOption.IGNORE_CASE
    )
    private val trailingRelative = Regex(
        "\\s+((?:in|after)\\s+\\d+\\s+(?:seconds?|secs?|minutes?|mins?|hours?|hrs?|days?))$",
        RegexOption.IGNORE_CASE
    )

    fun extract(raw: String, nowMs: Long = System.currentTimeMillis(), zone: ZoneId = ZoneId.systemDefault()): CommitmentDraft? {
        val trimmed = raw.trim()
        if (trimmed.length < 8) return null

        val match = promisePattern.matchEntire(trimmed) ?: remindCommitmentPattern.matchEntire(trimmed) ?: return null
        var body = match.groupValues[1].trim()
        var dueAt = 0L

        trailingByClock.find(body)?.let { m ->
            val clockPart = m.groupValues[1].trim()
            val spec = if (clockPart.startsWith("tomorrow", true)) {
                "tomorrow at " + clockPart.removePrefix("tomorrow").removePrefix("Tomorrow").trim()
            } else {
                "at $clockPart"
            }
            val parsed = TimeScheduleParser.parseTimeSpec(spec, nowMs, zone)
            if (parsed > 0L) {
                dueAt = parsed
                body = body.substring(0, m.range.first).trim()
            }
        }
        if (dueAt == 0L) {
            trailingRelative.find(body)?.let { m ->
                val parsed = TimeScheduleParser.parseTimeSpec(m.groupValues[1].trim(), nowMs, zone)
                if (parsed > 0L) {
                    dueAt = parsed
                    body = body.substring(0, m.range.first).trim()
                }
            }
        }

        if (body.length < 3) return null
        val cpMatch = counterpartyPattern.find(body)
        val counterparty = cpMatch?.let { m ->
            m.groupValues[1].ifBlank { m.groupValues[2] }.takeIf { it.isNotBlank() }
        }
        val cleanTitle = body.replaceFirstChar { it.titlecase(Locale.ROOT) }.take(160)
        return CommitmentDraft(
            title = cleanTitle,
            counterpartyName = counterparty,
            dueAtMs = dueAt,
            confidence = if (dueAt > 0L || counterparty != null) 0.9f else 0.75f
        )
    }
}
