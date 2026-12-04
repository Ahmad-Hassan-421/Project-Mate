package dev.mate.commands

import org.junit.Assert.*
import org.junit.Test
import java.time.*

class PhoneActionsTest {
    @Test fun closeCommands() {
        assertEquals(PhoneAction("close", "app"), phoneAction("Close app."))
        assertEquals(PhoneAction("close", "Calculator"), phoneAction("Bro close Calculator"))
        assertNull(phoneAction("close"))
    }
    @Test fun actionAliasesAndLabels() {
        assertEquals(PhoneAction("open", "WhatsApp"), phoneAction("Hey Mate, launch WhatsApp!"))
        assertEquals(PhoneAction("click", "My Account"), phoneAction("Tap My Account"))
        assertEquals(PhoneAction("swipe", "left"), phoneAction("Swipe LEFT"))
        assertNull(phoneAction("scroll somewhere"))
        assertNull(phoneAction("click"))
    }
    @Test fun calendarRangesAcrossYearBoundary() {
        val zone = ZoneId.of("Asia/Karachi")
        val today = LocalDate.parse("2027-01-01")
        fun dates(p: HistoryPeriod): List<String> {
            val r = p.bounds(today, zone)
            return listOf(r.first, r.second).map { Instant.ofEpochMilli(it).atZone(zone).toLocalDate().toString() }
        }
        assertEquals(listOf("2027-01-01", "2027-01-02"), dates(HistoryPeriod.TODAY))
        assertEquals(listOf("2026-12-21", "2026-12-28"), dates(HistoryPeriod.WEEK))
        assertEquals(listOf("2026-12-01", "2027-01-01"), dates(HistoryPeriod.MONTH))
    }
    @Test fun daylightSavingDayUsesLocalMidnights() {
        val r = HistoryPeriod.TODAY.bounds(LocalDate.parse("2026-03-08"), ZoneId.of("America/New_York"))
        assertEquals(23L, Duration.ofMillis(r.second - r.first).toHours())
    }
}
