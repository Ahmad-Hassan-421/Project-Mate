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

    private val incomingAskPattern = Regex(
        "(?:can\\s+you|could\\s+you|please|pls|don'?t\\s+forget\\s+to|remember\\s+to|remind\\s+me\\s+to|let'?s|we\\s+should|need\\s+to|have\\s+to)\\s+([^.!?\\n]{6,140})",
        RegexOption.IGNORE_CASE
    )
    private val inlineClockWithMeridiem = Regex(
        "\\s+(?:by|at)\\s+((?:tomorrow\\s+)?\\d{1,2}(?::\\d{2})?\\s*(?:am|pm))\\b",
        RegexOption.IGNORE_CASE
    )
    private val otpOrSpamNoise = Regex(
        "\\b(?:otp|verification\\s+code|one-?time\\s+password|security\\s+code|do\\s+not\\s+share)\\b",
        RegexOption.IGNORE_CASE
    )

    /**
     * Passively extracts follow-up commitments or scheduled asks from incoming non-banned
     * messaging notifications (WhatsApp, SMS, Telegram) while ignoring OTP/noise traffic.
     */
    fun extractFromNotification(
        sender: String,
        text: String,
        nowMs: Long = System.currentTimeMillis(),
        zone: ZoneId = ZoneId.systemDefault()
    ): CommitmentDraft? {
        val cleanSender = sender.trim()
        val cleanText = text.trim()
        if (cleanText.length < 10 || otpOrSpamNoise.containsMatchIn(cleanText)) return null
        if (cleanText.matches(Regex("^\\d{4,8}$"))) return null

        val direct = extract(cleanText, nowMs, zone)
        if (direct != null) {
            return direct.copy(
                counterpartyName = direct.counterpartyName ?: cleanSender.takeIf { it.isNotBlank() }
            )
        }

        val match = incomingAskPattern.find(cleanText) ?: return null
        var body = match.groupValues[1].trim()
        var dueAt = 0L

        (trailingByClock.find(body) ?: inlineClockWithMeridiem.find(body))?.let { m ->
            val clockPart = m.groupValues[1].trim()
            val spec = if (clockPart.startsWith("tomorrow", true)) {
                "tomorrow at " + clockPart.removePrefix("tomorrow").removePrefix("Tomorrow").trim()
            } else {
                "at $clockPart"
            }
            val parsed = TimeScheduleParser.parseTimeSpec(spec, nowMs, zone)
            if (parsed > 0L) {
                dueAt = parsed
                body = body.removeRange(m.range).replace(Regex("\\s{2,}"), " ").trim()
            }
        }
        if (dueAt == 0L) {
            trailingRelative.find(body)?.let { m ->
                val parsed = TimeScheduleParser.parseTimeSpec(m.groupValues[1].trim(), nowMs, zone)
                if (parsed > 0L) {
                    dueAt = parsed
                    body = body.removeRange(m.range).replace(Regex("\\s{2,}"), " ").trim()
                }
            }
        }
        if (dueAt == 0L && body.contains("tomorrow", ignoreCase = true)) {
            val tomorrowParsed = TimeScheduleParser.parseTimeSpec("tomorrow at 9:00 am", nowMs, zone)
            if (tomorrowParsed > 0L) dueAt = tomorrowParsed
        }

        if (body.length < 4) return null
        val prefix = if (cleanSender.isNotBlank()) "$cleanSender: " else ""
        val cleanTitle = (prefix + body.replaceFirstChar { it.titlecase(Locale.ROOT) }).take(160)
        return CommitmentDraft(
            title = cleanTitle,
            counterpartyName = cleanSender.takeIf { it.isNotBlank() },
            dueAtMs = dueAt,
            confidence = if (dueAt > 0L) 0.85f else 0.72f
        )
    }
}
