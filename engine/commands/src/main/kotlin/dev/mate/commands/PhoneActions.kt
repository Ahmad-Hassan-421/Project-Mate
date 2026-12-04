package dev.mate.commands

import java.time.*
import java.time.temporal.TemporalAdjusters

object TimeScheduleParser {
    private val numbers = listOf("zero", "one", "two", "three", "four", "five", "six", "seven", "eight", "nine", "ten",
        "eleven", "twelve", "thirteen", "fourteen", "fifteen", "sixteen", "seventeen", "eighteen", "nineteen", "twenty")
    private val quantity = "(?:[0-9]+|a|an|${numbers.joinToString("|")})"
    private val unit = "(?:sec(?:ond)?s?|min(?:ute)?s?|h(?:ou)?rs?)"
    private val duration = "$quantity\\s*$unit"
    internal val timeExpression =
        "(?:(?:tomorrow\\s+)?at\\s+\\d{1,2}(?::\\d{2})?\\s*(?:am|pm)?|(?:in|after)\\s+$duration|with\\s+$duration\\s+time|$duration\\s+from now)"
    private val relative = Regex("^(?:(?:in|after|with)\\s+)?($quantity)\\s*($unit)(?:\\s+(?:from now|time))?$")

    fun parseTimeSpec(spec: String?, nowMs: Long = System.currentTimeMillis(), zone: ZoneId = ZoneId.systemDefault()): Long {
        if (spec.isNullOrBlank()) return 0L
        val s = spec.trim().lowercase(java.util.Locale.ROOT)
        relative.matchEntire(s)?.let { m ->
            val count = m.groupValues[1]
            val n = count.toLongOrNull() ?: if (count == "a" || count == "an") 1L else numbers.indexOf(count).toLong()
            val unitMs = when {
                m.groupValues[2].startsWith("sec") -> 1000L
                m.groupValues[2].startsWith("min") -> 60_000L
                else -> 3_600_000L
            }
            if (n <= 0) return 0L
            return runCatching { Math.addExact(nowMs, Math.multiplyExact(n, unitMs)) }.getOrDefault(0L)
        }
        val tomorrow = s.contains("tomorrow")
        val timeText = s.removePrefix("at ").replace("tomorrow", "").replace("today", "").trim()
        val timeMatch = Regex("^(\\d{1,2})(?::(\\d{2}))?\\s*(am|pm)?$").matchEntire(timeText) ?: return 0L
        var hour = timeMatch.groupValues[1].toIntOrNull() ?: return 0L
        val minute = timeMatch.groupValues[2].toIntOrNull() ?: 0
        val ampm = timeMatch.groupValues[3]
        if (ampm == "pm" && hour in 1..11) hour += 12
        if (ampm == "am" && hour == 12) hour = 0
        if (hour !in 0..23 || minute !in 0..59) return 0L
        val nowZdt = ZonedDateTime.ofInstant(Instant.ofEpochMilli(nowMs), zone)
        val targetDate = nowZdt.toLocalDate().let { if (tomorrow) it.plusDays(1) else it }
        var target = ZonedDateTime.of(targetDate, LocalTime.of(hour, minute), zone)
        if (!tomorrow && target.toInstant().toEpochMilli() <= nowMs) {
            target = target.plusDays(1)
        }
        return target.toInstant().toEpochMilli()
    }
}

enum class HistoryPeriod(val label: String) {
    TODAY("Delete today's"), WEEK("Delete last week's"), MONTH("Delete last month's"), ALL("Delete all chat history");

    fun bounds(today: LocalDate, zone: ZoneId): Pair<Long, Long> {
        val monday = today.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))
        val dates = when (this) {
            TODAY -> today to today.plusDays(1)
            WEEK -> monday.minusWeeks(1) to monday
            MONTH -> today.withDayOfMonth(1).minusMonths(1) to today.withDayOfMonth(1)
            ALL -> return Long.MIN_VALUE to Long.MAX_VALUE
        }
        return dates.first.atStartOfDay(zone).toInstant().toEpochMilli() to dates.second.atStartOfDay(zone).toInstant().toEpochMilli()
    }
}

data class PhoneAction(val verb: String, val target: String) {
    val label get() = "$verb $target"
}
fun phoneAction(raw: String): PhoneAction? {
    val input = (wakeCommand(raw) ?: raw).trim().replace(Regex("^(?:hey[ ,]+)?mate[ ,]+", RegexOption.IGNORE_CASE), "").trimEnd('.', '!', '?')
    val match = Regex("(open|launch|start|close|click|tap|scroll|swipe)\\s+(.{1,100})", RegexOption.IGNORE_CASE).matchEntire(input) ?: return null
    val verb = when (val v = match.groupValues[1].lowercase()) { "launch", "start" -> "open"; "tap" -> "click"; else -> v }
    val target = match.groupValues[2].trim()
    if (target.isBlank()) return null
    if (verb in listOf("scroll","swipe") && target.lowercase() !in listOf("up","down","left","right")) return null
    return PhoneAction(verb, if (verb in listOf("scroll","swipe")) target.lowercase() else target)
}
