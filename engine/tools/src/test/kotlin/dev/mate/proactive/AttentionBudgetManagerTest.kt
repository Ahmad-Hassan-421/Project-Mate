package dev.mate.proactive

import java.time.ZoneId
import java.time.ZonedDateTime
import org.junit.Assert.assertEquals
import org.junit.Test

class AttentionBudgetManagerTest {
    private val zone = ZoneId.of("UTC")
    private fun at(hour: Int) = ZonedDateTime.of(2026, 12, 5, hour, 0, 0, 0, zone).toInstant().toEpochMilli()

    @Test
    fun configureMovesQuietHoursWithoutDroppingQueuedItems() {
        val manager = AttentionBudgetManager(maxNudgesPerHour = 3, quietStartHour = 22, quietEndHour = 7)
        assertEquals(BudgetDecision.BATCH_QUIET_HOURS, manager.evaluatePassiveNudge("n", "t", "d", at(23), false, zone))
        // 15:00 is outside the default window, so a nudge is allowed before reconfiguring.
        assertEquals(BudgetDecision.ALLOW, manager.evaluatePassiveNudge("n", "t", "d", at(15), false, zone))
        // Now 14:00-16:00 is quiet; the earlier queued item must survive the reconfiguration.
        manager.configure(maxNudgesPerHour = 3, quietStartHour = 14, quietEndHour = 16)
        assertEquals(true, manager.isQuietHours(at(15), zone))
        assertEquals(false, manager.isQuietHours(at(23), zone))
        assertEquals(1, manager.drainQueuedDigest().size)
    }

    @Test
    fun configureLowersHourlyCapImmediately() {
        val manager = AttentionBudgetManager(maxNudgesPerHour = 5, quietStartHour = 22, quietEndHour = 7)
        val noon = at(12)
        assertEquals(BudgetDecision.ALLOW, manager.evaluatePassiveNudge("a", "t", "d", noon, false, zone))
        manager.configure(maxNudgesPerHour = 1, quietStartHour = 22, quietEndHour = 7)
        assertEquals(BudgetDecision.SUPPRESS_HOURLY_CAP, manager.evaluatePassiveNudge("b", "t", "d", noon + 1_000L, false, zone))
    }

    @Test
    fun configureClampsInvalidValues() {
        val manager = AttentionBudgetManager()
        manager.configure(maxNudgesPerHour = 0, quietStartHour = 99, quietEndHour = -4)
        // cap is raised to 1, hours are clamped into 0..23 (start 23, end 0: only 23:00-23:59 is quiet)
        assertEquals(true, manager.isQuietHours(at(23), zone))
        assertEquals(false, manager.isQuietHours(at(12), zone))
        assertEquals(BudgetDecision.ALLOW, manager.evaluatePassiveNudge("a", "t", "d", at(12), false, zone))
        assertEquals(BudgetDecision.SUPPRESS_HOURLY_CAP, manager.evaluatePassiveNudge("a", "t", "d", at(12) + 1L, false, zone))
    }
}
