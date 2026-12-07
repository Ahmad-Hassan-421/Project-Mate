package dev.mate.assistant

import org.junit.Assert.*
import org.junit.Test

class ScheduledMissionEditPolicyTest {
    @Test fun editsAcceptOnlyUnstartedWorkflowVersions() {
        assertTrue(ScheduledMissionEditor.canReplaceWorkflow(null, emptyList(), false, false))
        assertTrue(ScheduledMissionEditor.canReplaceWorkflow("AWAITING_APPROVAL", listOf("PENDING", "AWAITING_APPROVAL"), false, false))
        assertFalse(ScheduledMissionEditor.canReplaceWorkflow("RUNNING", listOf("PENDING"), false, false))
        assertFalse(ScheduledMissionEditor.canReplaceWorkflow("WAITING_FOREGROUND", listOf("SUCCEEDED", "WAITING_FOREGROUND"), false, false))
        assertFalse(ScheduledMissionEditor.canReplaceWorkflow("PENDING", listOf("DISPATCH_UNVERIFIED"), false, false))
    }

    @Test fun savedApprovalAndAnyDispatchEvidencePreventEditing() {
        assertFalse(ScheduledMissionEditor.canReplaceWorkflow("AWAITING_APPROVAL", listOf("AWAITING_APPROVAL"), false, true))
        assertFalse(ScheduledMissionEditor.canReplaceWorkflow("PENDING", listOf("PENDING"), true, false))
        assertFalse(ScheduledMissionEditor.canReplaceWorkflow(null, emptyList(), true, false))
    }
}
