package dev.mate.assistant

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/** Handles actionable Approval Queue notification buttons (Approve Once, Always Allow, Reject). */
class ApprovalActionReceiver : BroadcastReceiver() {
    companion object {
        const val ACTION_RESOLVE = "dev.mate.assistant.APPROVAL_RESOLVE"
        const val EXTRA_APPROVAL_ID = "approval_id"
        const val EXTRA_DECISION = "decision"
    }

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != ACTION_RESOLVE) return
        val approvalId = intent.getLongExtra(EXTRA_APPROVAL_ID, -1L)
        val decision = intent.getStringExtra(EXTRA_DECISION) ?: return
        if (approvalId <= 0L) return

        val app = context.applicationContext as? MateApp ?: return
        val pendingResult = goAsync()
        CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
            try {
                app.autonomy.resolveApprovalAndAwaitDag(approvalId, decision, awaitDag = true)
            } finally {
                pendingResult.finish()
            }
        }
    }
}
