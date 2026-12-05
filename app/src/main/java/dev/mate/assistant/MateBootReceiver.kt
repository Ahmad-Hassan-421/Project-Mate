package dev.mate.assistant

import android.app.KeyguardManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.UserManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * Shared recovery coordinator invoked after device boot, user unlock after direct-boot,
 * or app package replacement.
 */
internal object BootRecoveryCoordinator {
    suspend fun recover(app: MateApp, nowMs: Long = System.currentTimeMillis()): RecoverySummary {
        val unlocked = app.getSystemService(UserManager::class.java)?.isUserUnlocked != false
        if (!unlocked) {
            return RecoverySummary(userUnlocked = false)
        }
        val dao = app.tasksStore.tasks()
        val recoveredGraphs = dao.recoverInterruptedGraphs(nowMs)
        val recoveredChains = dao.recoverInterruptedChains()

        val upcomingReminders = dao.upcomingReminders(nowMs)
        upcomingReminders.forEach { ReminderScheduler.schedule(app, it) }

        val upcomingChains = dao.upcomingChains(nowMs)
        upcomingChains.forEach { ReminderScheduler.scheduleChain(app, it) }

        app.triggerBus.ensurePeriodicSweepScheduled()

        val keyLocked = app.getSystemService(KeyguardManager::class.java)?.isDeviceLocked == true
        if (!keyLocked) {
            ReminderScheduler.resumeDueChains(app)
            app.orchestrator.resumePendingDagGraphs(app)
        }
        return RecoverySummary(
            userUnlocked = true,
            rearmedReminders = upcomingReminders.size,
            rearmedChains = upcomingChains.size,
            recoveredGraphs = recoveredGraphs,
            recoveredChains = recoveredChains
        )
    }

    data class RecoverySummary(
        val userUnlocked: Boolean,
        val rearmedReminders: Int = 0,
        val rearmedChains: Int = 0,
        val recoveredGraphs: Int = 0,
        val recoveredChains: Int = 0
    )
}

/**
 * Re-arms scheduled alarms, active standing missions, and interrupted DAG nodes across
 * device reboots, locked-boot unlock transitions, and package updates.
 */
class MateBootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action ?: return
        if (action !in setOf(
                Intent.ACTION_BOOT_COMPLETED,
                Intent.ACTION_LOCKED_BOOT_COMPLETED,
                Intent.ACTION_USER_UNLOCKED,
                Intent.ACTION_MY_PACKAGE_REPLACED
            )
        ) return

        val app = context.applicationContext as? MateApp ?: return
        val pending = goAsync()
        CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
            try {
                BootRecoveryCoordinator.recover(app)
            } finally {
                pending.finish()
            }
        }
    }
}
