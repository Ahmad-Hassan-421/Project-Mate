package dev.mate.assistant

import org.junit.Assert.*
import org.junit.Test

class Phase5LifecycleTest {

    @Test
    fun guardHealthSnapshotTracksIssuesAndClearStateAccurately() {
        val allGood = GuardHealthSnapshot(
            batteryUnrestricted = true,
            accessibilityConnected = true,
            notificationListenerConnected = true,
            callScreeningRoleHeld = true,
            exactAlarmsAllowed = true
        )
        assertFalse(allGood.needsAttention)
        assertEquals(0, allGood.issueCount)
        assertEquals(5, allGood.items.size)
        assertTrue(allGood.items.all { it.healthy })

        val partial = GuardHealthSnapshot(
            batteryUnrestricted = false,
            accessibilityConnected = true,
            notificationListenerConnected = false,
            callScreeningRoleHeld = true,
            exactAlarmsAllowed = false
        )
        assertTrue(partial.needsAttention)
        assertEquals(3, partial.issueCount)
        assertEquals(
            setOf(
                HealthFixAction.BATTERY_OPTIMIZATION,
                HealthFixAction.NOTIFICATION_LISTENER,
                HealthFixAction.EXACT_ALARMS
            ),
            partial.items.filterNot { it.healthy }.map { it.id }.toSet()
        )
    }

    @Test
    fun approvalReceiverConstantsAndBootReceiverExistCleanly() {
        assertEquals("dev.mate.assistant.APPROVAL_RESOLVE", ApprovalActionReceiver.ACTION_RESOLVE)
        assertEquals("approval_id", ApprovalActionReceiver.EXTRA_APPROVAL_ID)
        assertEquals("decision", ApprovalActionReceiver.EXTRA_DECISION)
        assertNotNull(MateBootReceiver())
    }
}
