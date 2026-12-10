package dev.mate.assistant

import android.app.AlarmManager
import android.app.KeyguardManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.UserManager
import androidx.room.withTransaction
import dev.mate.commands.ExecutionOutcome
import dev.mate.commands.Reply
import dev.mate.tools.ScheduledExecutionMode
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.time.Instant
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter

internal object ReminderScheduler {
    const val ACTION_REMINDER_DUE = "dev.mate.assistant.REMINDER_DUE"
    const val ACTION_CHAIN_DUE = "dev.mate.assistant.CHAIN_DUE"
    private val timerScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val chainExecution = Mutex()

    internal suspend fun <T> changeSchedule(block: suspend () -> T): T? {
        if (!chainExecution.tryLock()) return null
        return try { block() } finally { chainExecution.unlock() }
    }
    @Volatile internal var hasWaitingChains: Boolean = false
    private val inProcessChains = java.util.concurrent.ConcurrentHashMap<Long, kotlinx.coroutines.Job>()
    private val inProcessReminders = java.util.concurrent.ConcurrentHashMap<Long, kotlinx.coroutines.Job>()

    enum class AlarmTiming(val description: String) {
        EXACT("Requested an exact Android alarm. System restrictions can still delay execution."),
        INEXACT("Android registered an inexact alarm and may deliver it later."),
        UNAVAILABLE("Android could not register an alarm. Mate will check for it when it next runs.")
    }

    fun parseTimeSpec(spec: String?, nowMs: Long = System.currentTimeMillis(), zone: ZoneId = ZoneId.systemDefault()): Long =
        dev.mate.commands.TimeScheduleParser.parseTimeSpec(spec, nowMs, zone)

    fun formatTrigger(triggerAtMs: Long, zone: ZoneId = ZoneId.systemDefault()): String {
        if (triggerAtMs <= 0L) return "unscheduled"
        val zdt = ZonedDateTime.ofInstant(Instant.ofEpochMilli(triggerAtMs), zone)
        return zdt.format(DateTimeFormatter.ofPattern("MMM d, h:mm:ss a"))
    }

    fun schedule(context: Context, reminder: ReminderEntity) {
        if (reminder.completed || reminder.triggerAtMs <= System.currentTimeMillis()) return
        val am = context.getSystemService(AlarmManager::class.java)
        if (am != null) {
            val pi = reminderPendingIntent(context, reminder.id, reminder.title)
            scheduleSafeExactOrIdle(am, reminder.triggerAtMs, pi)
        }
        val remaining = reminder.triggerAtMs - System.currentTimeMillis()
        if (remaining in 1L..1_800_000L) {
            inProcessReminders.remove(reminder.id)?.cancel()
            inProcessReminders[reminder.id] = timerScope.launch {
                kotlinx.coroutines.delay(remaining)
                inProcessReminders.remove(reminder.id)
                val app = context.applicationContext as? MateApp ?: return@launch
                val live = app.tasksStore.tasks().activeReminders().firstOrNull { it.id == reminder.id }
                if (live != null && !live.completed) {
                    notifyUser(context, (10000 + reminder.id).toInt(), "Mate reminder", reminder.title)
                }
            }
        }
    }

    fun cancel(context: Context, id: Long) {
        inProcessReminders.remove(id)?.cancel()
        val am = context.getSystemService(AlarmManager::class.java) ?: return
        am.cancel(reminderPendingIntent(context, id, ""))
    }

    fun scheduleChain(context: Context, chain: ScheduledChainEntity): AlarmTiming {
        if (chain.status != "Scheduled" || chain.triggerAtMs <= System.currentTimeMillis()) return AlarmTiming.UNAVAILABLE
        val am = context.getSystemService(AlarmManager::class.java)
        val timing = if (am != null) {
            val pi = chainPendingIntent(context, chain.id)
            scheduleSafeExactOrIdle(am, chain.triggerAtMs, pi)
        } else AlarmTiming.UNAVAILABLE
        // Keep an exact lightweight coroutine timer for short-horizon schedules (<30m) so 1-min commands fire accurately
        val remaining = chain.triggerAtMs - System.currentTimeMillis()
        if (remaining in 1L..1_800_000L) {
            inProcessChains.remove(chain.id)?.cancel()
            inProcessChains[chain.id] = timerScope.launch {
                kotlinx.coroutines.delay(remaining)
                inProcessChains.remove(chain.id)
                val app = context.applicationContext as? MateApp ?: return@launch
                dispatchDueChain(app, context.applicationContext, chain.id)
            }
        }
        return timing
    }

    private fun scheduleSafeExactOrIdle(am: AlarmManager, triggerAtMs: Long, operation: PendingIntent): AlarmTiming {
        val canExact = android.os.Build.VERSION.SDK_INT < 31 || am.canScheduleExactAlarms()
        if (canExact) {
            val ok = runCatching {
                am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAtMs, operation)
            }.isSuccess
            if (ok) return AlarmTiming.EXACT
        }
        return if (runCatching {
            am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAtMs, operation)
        }.isSuccess) AlarmTiming.INEXACT else AlarmTiming.UNAVAILABLE
    }

    fun cancelChain(context: Context, id: Long) {
        inProcessChains.remove(id)?.cancel()
        val am = context.getSystemService(AlarmManager::class.java) ?: return
        am.cancel(chainPendingIntent(context, id))
    }

    private fun reminderPendingIntent(context: Context, id: Long, title: String): PendingIntent {
        val intent = Intent(context, ReminderReceiver::class.java)
            .setAction(ACTION_REMINDER_DUE)
            .putExtra("reminder_id", id)
            .putExtra("reminder_title", title)
        return PendingIntent.getBroadcast(
            context,
            id.toInt(),
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    private fun chainPendingIntent(context: Context, id: Long): PendingIntent {
        val intent = Intent(context, ReminderReceiver::class.java)
            .setAction(ACTION_CHAIN_DUE)
            .putExtra("chain_id", id)
        return PendingIntent.getBroadcast(
            context,
            (50000 + id).toInt(),
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    internal fun notifyUser(
        context: Context, notifyId: Int, title: String, body: String, chainId: Long = -1L, quiet: Boolean = false
    ) {
        val nm = context.getSystemService(NotificationManager::class.java) ?: return
        val channel = if (quiet) NotificationChannel(
            "mate_quiet_schedules", "Quiet schedules", NotificationManager.IMPORTANCE_LOW
        ) else NotificationChannel("mate_reminders", "Mate reminders & schedules", NotificationManager.IMPORTANCE_HIGH)
        nm.createNotificationChannel(channel)
        val launch = Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK).apply {
            if (chainId > 0L) putExtra("run_chain_id", chainId)
        }
        val open = PendingIntent.getActivity(
            context,
            notifyId,
            launch,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val privacy = (context.applicationContext as? MateApp)?.preferences?.privacyMode == true
        // The lock screen only ever shows the generic version; Privacy Mode also hides the text in the shade.
        val lockScreenVersion = Notification.Builder(context, channel.id)
            .setSmallIcon(android.R.drawable.ic_lock_idle_alarm)
            .setContentTitle(title)
            .setContentText("Details hidden on the lock screen")
            .build()
        val notification = Notification.Builder(context, channel.id)
            .setSmallIcon(android.R.drawable.ic_lock_idle_alarm)
            .setContentTitle(title)
            .setContentText(if (privacy) "Open Mate to view details." else body)
            .setContentIntent(open)
            .setOnlyAlertOnce(true)
            .setAutoCancel(true)
            .setVisibility(Notification.VISIBILITY_PRIVATE)
            .setPublicVersion(lockScreenVersion)
            .build()
        nm.notify(notifyId, notification)
    }

    fun exactAlarmsAllowed(context: Context): Boolean =
        android.os.Build.VERSION.SDK_INT < 31 ||
            context.getSystemService(AlarmManager::class.java)?.canScheduleExactAlarms() == true

    internal suspend fun resumeDueChains(app: MateApp) {
        if (app.getSystemService(UserManager::class.java)?.isUserUnlocked == false) return
        app.schedulerRecovery.await()
        val due = app.tasksStore.tasks().dueChains(System.currentTimeMillis())
        hasWaitingChains = due.isNotEmpty()
        for (chain in due) dispatchDueChain(app, app, chain.id)
        hasWaitingChains = app.tasksStore.tasks().dueChains(System.currentTimeMillis()).isNotEmpty()
    }

    internal suspend fun rearmWaitingDeadlines(app: MateApp) {
        app.tasksStore.tasks().waitingChainsWithDeadlines().forEach { rearmDeadline(app, it) }
    }

    private fun rearmDeadline(context: Context, chain: ScheduledChainEntity) {
        val deadline = ScheduledPayload.deadline(chain)
        if (deadline <= System.currentTimeMillis()) return
        val manager = context.getSystemService(AlarmManager::class.java) ?: return
        scheduleSafeExactOrIdle(manager, deadline, chainPendingIntent(context, chain.id))
    }

    internal suspend fun dispatchDueChain(app: MateApp, context: Context, chainId: Long) {
        val controls = MateControls.active
        if (controls != null) controls.runScheduledChainInBackground(chainId)
        else runChain(app, context, chainId)
    }

    internal suspend fun runChain(app: MateApp, context: Context, chainId: Long, early: Boolean = false,
        execute: suspend (ScheduledChainEntity) -> Reply = { app.orchestrator.executeScheduledChain(context, it, early) }): Reply? = chainExecution.withLock {
        if (context.getSystemService(UserManager::class.java)?.isUserUnlocked == false) return null
        app.schedulerRecovery.await()
        val dao = app.tasksStore.tasks()
        val chain = dao.findChain(chainId) ?: return null
        val now = System.currentTimeMillis()
        if (!early && chain.triggerAtMs > now) return null
        val deadline = ScheduledPayload.deadline(chain)
        val quiet = chain.executionMode != ScheduledExecutionMode.ALLOW_FOREGROUND.name
        if (deadline > 0 && now >= deadline) {
            val expired = app.tasksStore.withTransaction {
                val changed = dao.expireChain(chainId) == 1
                if (changed) {
                    dao.expireChainGraph(chainId, now)
                    dao.expireChainApprovals(chainId, now)
                }
                changed
            }
            if (!expired) return null
            cancelChain(context, chainId)
            val reply = Reply("The execution deadline passed.", ExecutionOutcome.EXPIRED)
            notifyUser(context, (60000 + chainId).toInt(), "Scheduled command · Expired", reply.body, chainId, quiet)
            return reply
        }
        if (dao.claimChain(chainId, now, early) != 1) return null
        cancelChain(context, chainId)
        val reply = try {
            execute(chain)
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) {
                dao.finishChain(chainId, "Outcome unknown", "Execution stopped. Check the target app before trying again.")
            }
            throw cancelled
        } catch (_: Exception) {
            Reply("Execution was interrupted. Check the target app before trying again.", ExecutionOutcome.OUTCOME_UNKNOWN)
        }
        val status = reply.outcome.label
        val graph = dao.findGraphByChain(chainId)
        val shouldNotify = if (graph != null && (graph.status == reply.outcome.name ||
                graph.status == "RUNNING" && reply.outcome == ExecutionOutcome.OUTCOME_UNKNOWN)) {
            dao.finishChainFromGraph(chainId, graph.graphId, graph.status, status, reply.body) > 0
        } else if (graph == null || graph.status == "PENDING") {
            dao.finishChain(chainId, status, reply.body)
            true
        } else false
        if (reply.outcome.waiting) {
            rearmDeadline(context, chain)
            hasWaitingChains = true
        } else if (chain.recurrenceRule.isNotBlank() && !chain.paused) {
            val zone = runCatching { ZoneId.of(chain.timeZone) }.getOrDefault(ZoneId.systemDefault())
            val nextAt = ProductivityWellbeingExecutor(app).computeNextFromRule(chain.recurrenceRule, System.currentTimeMillis(), zone)
            if (nextAt != null && nextAt > System.currentTimeMillis()) {
                val updated = chain.copy(triggerAtMs = nextAt, status = "Scheduled", expiresAtMs = 0L, lastOutput = reply.body)
                dao.updateChain(updated)
                scheduleChain(app, updated)
            }
        }
        if (shouldNotify && status != chain.status) {
            val details = if (app.preferences.privacyMode) status else reply.body
            notifyUser(context, (60000 + chainId).toInt(), "Scheduled command · $status", details, chainId, quiet)
        }
        return reply
    }
}

class ReminderReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val app = context.applicationContext as? MateApp ?: return
        when (intent.action) {
            Intent.ACTION_TIME_CHANGED, Intent.ACTION_TIMEZONE_CHANGED,
            AlarmManager.ACTION_SCHEDULE_EXACT_ALARM_PERMISSION_STATE_CHANGED -> {
                val pending = goAsync()
                CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
                    try {
                        BootRecoveryCoordinator.recover(app)
                    } finally {
                        pending.finish()
                    }
                }
            }
            Intent.ACTION_USER_PRESENT -> {
                app.triggerBus.onUnlockOrScreenOn()
            }
            DndRestorer.ACTION_DND_RESTORE -> DndRestorer.restoreIfExpired(app)
            ReminderScheduler.ACTION_REMINDER_DUE -> {
                val id = intent.getLongExtra("reminder_id", 0L)
                val title = intent.getStringExtra("reminder_title").orEmpty().ifBlank { "Reminder" }
                ReminderScheduler.notifyUser(context, (10000 + id).toInt(), "Mate reminder", title)
            }
            ReminderScheduler.ACTION_CHAIN_DUE -> {
                val id = intent.getLongExtra("chain_id", -1L)
                if (id <= 0L) return
                val pending = goAsync()
                CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate).launch {
                    try {
                        ReminderScheduler.dispatchDueChain(app, context, id)
                    } finally {
                        pending.finish()
                    }
                }
            }
        }
    }
}

