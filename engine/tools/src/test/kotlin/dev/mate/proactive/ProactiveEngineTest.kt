package dev.mate.proactive

import org.junit.Assert.*
import org.junit.Test
import java.time.ZoneId
import java.time.ZonedDateTime

class ProactiveEngineTest {

    @Test
    fun evaluatesNotificationBatteryAndCommitmentConditions() {
        val batteryMission = MissionSpec(
            id = 1L,
            title = "Low battery alert",
            goalPrompt = "Warn when battery <= 15%",
            triggerType = TriggerType.BATTERY_THRESHOLD,
            conditionRule = "battery <= 15"
        )
        assertTrue(
            MissionConditionEvaluator.matches(
                batteryMission,
                ContextTriggerEvent(TriggerType.BATTERY_THRESHOLD, mapOf("battery" to "12"))
            )
        )
        assertFalse(
            MissionConditionEvaluator.matches(
                batteryMission,
                ContextTriggerEvent(TriggerType.BATTERY_THRESHOLD, mapOf("battery" to "45"))
            )
        )

        val notifMission = MissionSpec(
            id = 2L,
            title = "VIP WhatsApp",
            goalPrompt = "Notify when Mama messages",
            triggerType = TriggerType.NOTIFICATION_POSTED,
            conditionRule = "sender contains Mama and package == com.whatsapp"
        )
        assertTrue(
            MissionConditionEvaluator.matches(
                notifMission,
                ContextTriggerEvent(TriggerType.NOTIFICATION_POSTED, mapOf("sender" to "Mama G", "package" to "com.whatsapp"))
            )
        )
        assertFalse(
            MissionConditionEvaluator.matches(
                notifMission,
                ContextTriggerEvent(TriggerType.NOTIFICATION_POSTED, mapOf("sender" to "Spam", "package" to "com.whatsapp"))
            )
        )

        val commitmentMission = MissionSpec(
            id = 3L,
            title = "Deadline nudge",
            goalPrompt = "Nudge 1h before commitment due",
            triggerType = TriggerType.COMMITMENT_DUE,
            conditionRule = "minutes_left <= 60"
        )
        assertTrue(
            MissionConditionEvaluator.matches(
                commitmentMission,
                ContextTriggerEvent(TriggerType.COMMITMENT_DUE, mapOf("minutes_left" to "30"))
            )
        )
    }

    @Test
    fun enforcesQuietHoursUrgentOverrideCooldownAndBriefingBatching() {
        val zone = ZoneId.of("UTC")
        val nightMs = ZonedDateTime.of(2026, 12, 4, 23, 30, 0, 0, zone).toInstant().toEpochMilli()
        val dayMs = ZonedDateTime.of(2026, 12, 5, 10, 0, 0, 0, zone).toInstant().toEpochMilli()

        val budget = AttentionBudgetManager(maxNudgesPerHour = 2, quietStartHour = 22, quietEndHour = 7)
        val batchMission = MissionSpec(
            id = 1L,
            title = "Digest item",
            goalPrompt = "Check news",
            triggerType = TriggerType.TIME_PERIODIC,
            cooldownMinutes = 30,
            quietHoursPolicy = QuietHoursPolicy.BATCH_FOR_BRIEFING
        )

        // Non-urgent during quiet hours gets batched
        val nightRes = budget.evaluateAndConsume(
            batchMission,
            ContextTriggerEvent(TriggerType.TIME_PERIODIC, timestampMs = nightMs, urgent = false),
            nightMs,
            zone
        )
        assertEquals(BudgetDecision.BATCH_QUIET_HOURS, nightRes)

        // Urgent event overrides quiet hours
        val urgentRes = budget.evaluateAndConsume(
            batchMission,
            ContextTriggerEvent(TriggerType.TIME_PERIODIC, timestampMs = nightMs, urgent = true),
            nightMs,
            zone
        )
        assertEquals(BudgetDecision.ALLOW, urgentRes)

        // Cooldown throttling blocks immediate repeat
        val cooldownMission = batchMission.copy(lastTriggeredAtMs = dayMs - 5 * 60_000L)
        assertEquals(
            BudgetDecision.SUPPRESS_COOLDOWN,
            budget.evaluateAndConsume(cooldownMission, ContextTriggerEvent(TriggerType.TIME_PERIODIC, timestampMs = dayMs), dayMs, zone)
        )

        // Draining quiet digest produces Pulse briefing summary
        val queued = budget.drainQueuedDigest()
        assertEquals(1, queued.size)
        val briefing = budget.buildBriefing(
            kind = "QUIET_DIGEST",
            interceptedCount = 2,
            interceptedPreview = listOf("Spammer (Phone)", "Bot (WhatsApp)"),
            openCommitments = listOf("Send slides by 5 PM"),
            queuedItems = queued
        )
        assertEquals(4, briefing.itemCount)
        assertTrue(briefing.body.contains("Quiet Guard intercepted 2"))
        assertTrue(briefing.body.contains("Digest item"))
    }

    @Test
    fun detectsRecurringManualPatternsAsMissionSuggestions() {
        val zone = ZoneId.of("UTC")
        val day1 = ZonedDateTime.of(2026, 12, 1, 8, 5, 0, 0, zone).toInstant().toEpochMilli()
        val day2 = ZonedDateTime.of(2026, 12, 2, 8, 10, 0, 0, zone).toInstant().toEpochMilli()
        val day3 = ZonedDateTime.of(2026, 12, 3, 8, 15, 0, 0, zone).toInstant().toEpochMilli()
        val now = ZonedDateTime.of(2026, 12, 4, 12, 0, 0, 0, zone).toInstant().toEpochMilli()

        val samples = listOf(
            AuditSample("facts.device_info", "Check battery", day1),
            AuditSample("facts.device_info", "Check battery", day2),
            AuditSample("facts.device_info", "Check battery", day3),
            AuditSample("tasks.note", "One-off note", day3)
        )

        val suggestions = ProactiveSuggestionEngine.detectSuggestions(samples, nowMs = now, zone = zone)
        assertEquals(1, suggestions.size)
        assertEquals(3, suggestions.first().occurrences)
        assertEquals("hour == 8", suggestions.first().conditionRule)
    }
}
