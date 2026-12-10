package dev.mate.assistant

import android.app.AlarmManager
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent

/**
 * Pure decisions for timed Do Not Disturb. Kept free of Android calls so they are unit tested on the JVM.
 * Filter values match [NotificationManager] (`ALL` = 1, `PRIORITY` = 2, `NONE` = 3, `ALARMS` = 4).
 */
internal object DndRestorePolicy {
    const val FILTER_ALL = 1
    const val FILTER_PRIORITY = 2

    /** The saved prior filter survives while an earlier Mate-initiated DND window is still pending. */
    fun priorToStore(pendingUntilMs: Long, storedPrior: Int, currentFilter: Int, nowMs: Long): Int =
        if (pendingUntilMs > nowMs && storedPrior in 1..4) storedPrior else currentFilter

    fun isDue(untilMs: Long, nowMs: Long): Boolean = untilMs in 1L..nowMs

    fun restoreTarget(prior: Int): Int = if (prior in 1..4) prior else FILTER_ALL

    /** If the user changed the filter themselves during the window, Mate must not override it. */
    fun mayChangeFilter(currentFilter: Int): Boolean = currentFilter == FILTER_PRIORITY
}

/** Turns Do Not Disturb back to the saved filter once a timed Mate DND or Focus window ends. */
internal object DndRestorer {
    const val ACTION_DND_RESTORE = "dev.mate.assistant.DND_RESTORE"
    private const val REQUEST_CODE = 49_999

    /** Enables priority-only DND, remembers what to restore, and arms the restore alarm. */
    fun begin(context: Context, app: MateApp, untilMs: Long): Boolean {
        val nm = context.getSystemService(NotificationManager::class.java) ?: return false
        if (!nm.isNotificationPolicyAccessGranted) return false
        val now = System.currentTimeMillis()
        restoreIfExpired(app, now)
        val prefs = app.preferences
        prefs.dndPriorFilter = DndRestorePolicy.priorToStore(
            prefs.dndRestoreUntilMs, prefs.dndPriorFilter, nm.currentInterruptionFilter, now
        )
        nm.setInterruptionFilter(NotificationManager.INTERRUPTION_FILTER_PRIORITY)
        prefs.dndRestoreUntilMs = untilMs.takeIf { it > now } ?: 0L
        arm(context, app)
        return true
    }

    /** Called when DND is switched on without an end time or switched off explicitly. */
    fun clear(context: Context, app: MateApp) {
        app.preferences.dndRestoreUntilMs = 0L
        app.preferences.dndPriorFilter = -1
        cancel(context)
    }

    fun restoreIfExpired(app: MateApp, nowMs: Long = System.currentTimeMillis()) {
        val prefs = app.preferences
        if (!DndRestorePolicy.isDue(prefs.dndRestoreUntilMs, nowMs)) return
        val nm = app.getSystemService(NotificationManager::class.java)
        if (nm != null && nm.isNotificationPolicyAccessGranted &&
            DndRestorePolicy.mayChangeFilter(nm.currentInterruptionFilter)) {
            runCatching { nm.setInterruptionFilter(DndRestorePolicy.restoreTarget(prefs.dndPriorFilter)) }
        }
        prefs.dndRestoreUntilMs = 0L
        prefs.dndPriorFilter = -1
    }

    /** Re-arms the alarm after boot, app update or time changes; restores immediately if already due. */
    fun rearm(app: MateApp) {
        val now = System.currentTimeMillis()
        restoreIfExpired(app, now)
        if (app.preferences.dndRestoreUntilMs > now) arm(app, app)
    }

    private fun arm(context: Context, app: MateApp) {
        val untilMs = app.preferences.dndRestoreUntilMs
        if (untilMs <= System.currentTimeMillis()) return
        val am = context.getSystemService(AlarmManager::class.java) ?: return
        val operation = pendingIntent(context)
        val exact = android.os.Build.VERSION.SDK_INT < 31 || am.canScheduleExactAlarms()
        val scheduled = exact && runCatching {
            am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, untilMs, operation)
        }.isSuccess
        if (!scheduled) runCatching { am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, untilMs, operation) }
    }

    private fun cancel(context: Context) {
        context.getSystemService(AlarmManager::class.java)?.cancel(pendingIntent(context))
    }

    private fun pendingIntent(context: Context): PendingIntent = PendingIntent.getBroadcast(
        context, REQUEST_CODE,
        Intent(context, ReminderReceiver::class.java).setAction(ACTION_DND_RESTORE),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
    )
}
