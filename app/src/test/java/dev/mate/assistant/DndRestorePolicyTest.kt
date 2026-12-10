package dev.mate.assistant

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DndRestorePolicyTest {
    @Test
    fun windowIsDueOnlyOnceTheEndTimeHasPassed() {
        assertFalse(DndRestorePolicy.isDue(0L, 1_000L))
        assertFalse(DndRestorePolicy.isDue(2_000L, 1_000L))
        assertTrue(DndRestorePolicy.isDue(1_000L, 1_000L))
        assertTrue(DndRestorePolicy.isDue(500L, 1_000L))
    }

    @Test
    fun priorFilterIsKeptWhileEarlierWindowIsPending() {
        // First enable: nothing pending, remember what the user had (ALL = 1).
        assertEquals(1, DndRestorePolicy.priorToStore(0L, -1, currentFilter = 1, nowMs = 100L))
        // Second enable while the first is pending: current is now PRIORITY (2) but the real prior is 1.
        assertEquals(1, DndRestorePolicy.priorToStore(5_000L, 1, currentFilter = 2, nowMs = 100L))
        // Expired or invalid stored values fall back to the live filter.
        assertEquals(2, DndRestorePolicy.priorToStore(50L, 1, currentFilter = 2, nowMs = 100L))
        assertEquals(2, DndRestorePolicy.priorToStore(5_000L, -1, currentFilter = 2, nowMs = 100L))
    }

    @Test
    fun restoreTargetFallsBackToAllForInvalidValues() {
        assertEquals(1, DndRestorePolicy.restoreTarget(-1))
        assertEquals(1, DndRestorePolicy.restoreTarget(0))
        assertEquals(4, DndRestorePolicy.restoreTarget(4))
        assertEquals(1, DndRestorePolicy.restoreTarget(9))
    }

    @Test
    fun userChangedFilterIsNeverOverridden() {
        assertTrue(DndRestorePolicy.mayChangeFilter(DndRestorePolicy.FILTER_PRIORITY))
        assertFalse(DndRestorePolicy.mayChangeFilter(DndRestorePolicy.FILTER_ALL))
        assertFalse(DndRestorePolicy.mayChangeFilter(3))
    }
}
