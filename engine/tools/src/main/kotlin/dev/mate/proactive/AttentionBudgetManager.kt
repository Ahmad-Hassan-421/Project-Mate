package dev.mate.proactive

import java.time.Instant
import java.time.ZoneId
import java.time.ZonedDateTime

enum class BudgetDecision {
    ALLOW,
    SUPPRESS_COOLDOWN,
    SUPPRESS_QUIET_HOURS,
    BATCH_QUIET_HOURS,
    SUPPRESS_HOURLY_CAP
}

data class BatchedBriefingItem(
    val source: String,
    val title: String,
    val detail: String,
    val createdAtMs: Long
)

data class PulseBriefingSummary(
    val kind: String, // MORNING_BRIEF | EVENING_WRAP | QUIET_DIGEST
    val title: String,
    val body: String,
    val itemCount: Int
)

/**
 * Enforces anti-spam pacing: Quiet Hours (with URGENT override), per-mission cooldowns,
 * global hourly proactive nudge caps, and batched Pulse Briefings.
 */
class AttentionBudgetManager(
    maxNudgesPerHour: Int = 3,
    quietStartHour: Int = 22,
    quietEndHour: Int = 7
) {
    @Volatile private var maxNudgesPerHour = maxNudgesPerHour
    @Volatile private var quietStartHour = quietStartHour
    @Volatile private var quietEndHour = quietEndHour

    /**
     * Applies changed user settings without discarding the nudge history or queued digest items.
     * Callers invoke this before each evaluation so Settings changes take effect immediately.
     */
    @Synchronized
    fun configure(maxNudgesPerHour: Int, quietStartHour: Int, quietEndHour: Int) {
        this.maxNudgesPerHour = maxNudgesPerHour.coerceAtLeast(1)
        this.quietStartHour = quietStartHour.coerceIn(0, 23)
        this.quietEndHour = quietEndHour.coerceIn(0, 23)
    }

    private val nudgeTimestamps = ArrayDeque<Long>()
    private val queuedDigestItems = mutableListOf<BatchedBriefingItem>()

    @Synchronized
    fun isQuietHours(nowMs: Long, zone: ZoneId = ZoneId.systemDefault()): Boolean {
        val hour = ZonedDateTime.ofInstant(Instant.ofEpochMilli(nowMs), zone).hour
        return if (quietStartHour > quietEndHour) {
            hour >= quietStartHour || hour < quietEndHour
        } else {
            hour in quietStartHour until quietEndHour
        }
    }

    @Synchronized
    fun evaluateAndConsume(
        mission: MissionSpec,
        event: ContextTriggerEvent,
        nowMs: Long = event.timestampMs,
        zone: ZoneId = ZoneId.systemDefault()
    ): BudgetDecision {
        // 1. Per-mission cooldown
        val cooldownMs = mission.cooldownMinutes.coerceAtLeast(1) * 60_000L
        if (mission.lastTriggeredAtMs > 0L && nowMs - mission.lastTriggeredAtMs < cooldownMs) {
            return BudgetDecision.SUPPRESS_COOLDOWN
        }

        // 2. Quiet hours with URGENT override
        if (isQuietHours(nowMs, zone)) {
            val allowUrgent = event.urgent && mission.quietHoursPolicy != QuietHoursPolicy.SUPPRESS_NON_URGENT
            if (!allowUrgent && mission.quietHoursPolicy != QuietHoursPolicy.IGNORE_QUIET_HOURS) {
                return if (mission.quietHoursPolicy == QuietHoursPolicy.BATCH_FOR_BRIEFING) {
                    queuedDigestItems += BatchedBriefingItem(
                        source = "mission:${mission.title}",
                        title = mission.title,
                        detail = mission.goalPrompt,
                        createdAtMs = nowMs
                    )
                    BudgetDecision.BATCH_QUIET_HOURS
                } else {
                    BudgetDecision.SUPPRESS_QUIET_HOURS
                }
            }
        }

        // 3. Global hourly cap (urgent notifications can still bypass if explicitly urgent)
        val oneHourAgo = nowMs - 3_600_000L
        while (nudgeTimestamps.isNotEmpty() && nudgeTimestamps.first() < oneHourAgo) {
            nudgeTimestamps.removeFirst()
        }
        if (!event.urgent && nudgeTimestamps.size >= maxNudgesPerHour) {
            return BudgetDecision.SUPPRESS_HOURLY_CAP
        }

        nudgeTimestamps.addLast(nowMs)
        return BudgetDecision.ALLOW
    }

    /**
     * Evaluates passive notification-derived nudges (e.g., extracted commitments) against
     * Quiet Hours and the hourly nudge cap so background traffic never spams the user.
     */
    @Synchronized
    fun evaluatePassiveNudge(
        source: String,
        title: String,
        detail: String,
        nowMs: Long = System.currentTimeMillis(),
        urgent: Boolean = false,
        zone: ZoneId = ZoneId.systemDefault()
    ): BudgetDecision {
        if (isQuietHours(nowMs, zone)) {
            queuedDigestItems += BatchedBriefingItem(
                source = source,
                title = title,
                detail = detail,
                createdAtMs = nowMs
            )
            return BudgetDecision.BATCH_QUIET_HOURS
        }
        val oneHourAgo = nowMs - 3_600_000L
        while (nudgeTimestamps.isNotEmpty() && nudgeTimestamps.first() < oneHourAgo) {
            nudgeTimestamps.removeFirst()
        }
        if (!urgent && nudgeTimestamps.size >= maxNudgesPerHour) {
            return BudgetDecision.SUPPRESS_HOURLY_CAP
        }
        nudgeTimestamps.addLast(nowMs)
        return BudgetDecision.ALLOW
    }

    @Synchronized
    fun drainQueuedDigest(): List<BatchedBriefingItem> {
        val copy = queuedDigestItems.toList()
        queuedDigestItems.clear()
        return copy
    }

    fun buildBriefing(
        kind: String,
        interceptedCount: Int,
        interceptedPreview: List<String>,
        openCommitments: List<String>,
        queuedItems: List<BatchedBriefingItem>
    ): PulseBriefingSummary {
        val sections = mutableListOf<String>()
        if (interceptedCount > 0) {
            val preview = interceptedPreview.take(3).joinToString("; ")
            sections += "Quiet Guard intercepted $interceptedCount call/message(s)${if (preview.isNotBlank()) ": $preview" else "."}"
        }
        if (openCommitments.isNotEmpty()) {
            sections += "Open commitments (${openCommitments.size}): ${openCommitments.take(3).joinToString("; ")}"
        }
        if (queuedItems.isNotEmpty()) {
            sections += "Queued updates (${queuedItems.size}): ${queuedItems.take(4).joinToString("; ") { it.title }}"
        }
        val title = when (kind) {
            "MORNING_BRIEF" -> "Morning Brief"
            "EVENING_WRAP" -> "Evening Wrap-Up"
            else -> "Quiet-Hours Digest"
        }
        val body = if (sections.isEmpty()) "All clear — no pending nudges or intercepted calls." else sections.joinToString("\n")
        return PulseBriefingSummary(kind, title, body, interceptedCount + openCommitments.size + queuedItems.size)
    }
}
