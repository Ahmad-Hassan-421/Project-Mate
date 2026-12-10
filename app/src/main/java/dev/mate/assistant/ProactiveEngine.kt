package dev.mate.assistant

import android.app.KeyguardManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import androidx.core.content.ContextCompat
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import dev.mate.dag.*
import dev.mate.memory.CommitmentExtractor
import dev.mate.proactive.*
import dev.mate.tools.JsonCodec
import dev.mate.tools.RiskTier
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.time.LocalDate
import java.time.LocalTime
import java.util.UUID
import java.util.concurrent.TimeUnit

/**
 * Unified local Event Trigger Bus consolidating system broadcasts (unlock, boot, battery),
 * notification events, periodic sweeps, and commitment deadline checks.
 */
internal class ContextTriggerBus(private val app: MateApp) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val _events = MutableSharedFlow<ContextTriggerEvent>(extraBufferCapacity = 32)
    val events = _events.asSharedFlow()

    @Volatile private var started = false
    @Volatile private var lastBatteryBucket = -1
    @Volatile private var wasQuiet = false

    fun start() {
        if (started) return
        started = true
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_USER_PRESENT)
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(Intent.ACTION_BATTERY_CHANGED)
        }
        ContextCompat.registerReceiver(
            app,
            object : BroadcastReceiver() {
                override fun onReceive(context: Context?, intent: Intent?) {
                    when (intent?.action) {
                        Intent.ACTION_USER_PRESENT, Intent.ACTION_SCREEN_ON -> onUnlockOrScreenOn()
                        Intent.ACTION_BATTERY_CHANGED -> onBatteryIntent(intent)
                    }
                }
            },
            filter,
            ContextCompat.RECEIVER_NOT_EXPORTED
        )
        ensurePeriodicSweepScheduled()
    }

    fun ensurePeriodicSweepScheduled() {
        runCatching {
            val req = PeriodicWorkRequestBuilder<ProactiveSweepWorker>(15, TimeUnit.MINUTES).build()
            WorkManager.getInstance(app).enqueueUniquePeriodicWork(
                "mate_proactive_sweep",
                ExistingPeriodicWorkPolicy.KEEP,
                req
            )
        }
    }

    fun onUnlockOrScreenOn() {
        scope.launch {
            delay(400)
            val locked = app.getSystemService(KeyguardManager::class.java)?.isDeviceLocked == true
            if (!locked) {
                DndRestorer.restoreIfExpired(app)
                ReminderScheduler.resumeDueChains(app)
                app.orchestrator.resumePendingDagGraphs(app)
                emit(ContextTriggerEvent(TriggerType.SCREEN_UNLOCK))
            }
        }
    }

    fun onNotificationPosted(pkg: String, sender: String, text: String) {
        if (app.preferences.privacyMode) return
        emit(
            ContextTriggerEvent(
                type = TriggerType.NOTIFICATION_POSTED,
                payload = mapOf("package" to pkg, "sender" to sender, "text" to text.take(120))
            )
        )
    }

    private fun onBatteryIntent(intent: Intent) {
        val level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
        val scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, -1)
        if (level < 0 || scale <= 0) return
        val pct = level * 100 / scale
        val bucket = pct / 5
        if (bucket != lastBatteryBucket) {
            lastBatteryBucket = bucket
            val status = intent.getIntExtra(BatteryManager.EXTRA_STATUS, -1)
            val charging = status == BatteryManager.BATTERY_STATUS_CHARGING || status == BatteryManager.BATTERY_STATUS_FULL
            emit(
                ContextTriggerEvent(
                    type = TriggerType.BATTERY_THRESHOLD,
                    payload = mapOf("battery" to pct.toString(), "charging" to charging.toString()),
                    urgent = pct <= 15 && !charging
                )
            )
        }
    }

    suspend fun runPeriodicSweep(nowMs: Long = System.currentTimeMillis()) {
        DndRestorer.restoreIfExpired(app, nowMs)
        ReminderScheduler.resumeDueChains(app)
        val dao = app.tasksStore.tasks()
        // 1. Check commitments due within 60 minutes
        val openCommitments = dao.activeCommitments().filter { it.status == "OPEN" && it.dueAt > nowMs }
        for (c in openCommitments) {
            val minsLeft = (c.dueAt - nowMs) / 60_000L
            if (minsLeft in 0L..60L) {
                emit(
                    ContextTriggerEvent(
                        type = TriggerType.COMMITMENT_DUE,
                        payload = mapOf("title" to c.title, "minutes_left" to minsLeft.toString()),
                        timestampMs = nowMs,
                        urgent = minsLeft <= 15L
                    )
                )
            }
        }

        // 2. Check Quiet Hours exit & Morning/Evening briefing windows
        val quietNow = app.missions.isQuietHoursNow(nowMs)
        if (wasQuiet && !quietNow) {
            emit(ContextTriggerEvent(TriggerType.QUIET_HOURS_END, timestampMs = nowMs))
            app.missions.generateBriefingIfDue("QUIET_DIGEST", nowMs)
        }
        wasQuiet = quietNow

        val hour = LocalTime.now().hour
        if (hour in 7..9) app.missions.generateBriefingIfDue("MORNING_BRIEF", nowMs)
        else if (hour in 20..21) app.missions.generateBriefingIfDue("EVENING_WRAP", nowMs)

        // 3. Emit periodic time event + refresh proactive pattern suggestions
        emit(
            ContextTriggerEvent(
                type = TriggerType.TIME_PERIODIC,
                payload = mapOf("hour" to hour.toString()),
                timestampMs = nowMs
            )
        )
        app.missions.refreshSuggestions(nowMs)
        app.autonomy.expireTimedOutApprovals(nowMs)
        app.resources.enforceDiscipline()
    }

    fun emit(event: ContextTriggerEvent) {
        _events.tryEmit(event)
        scope.launch { app.missions.onTriggerEvent(event) }
    }
}

/**
 * Manages Standing Missions, AttentionBudget pacing, Pulse Briefings, and Pattern Suggestions.
 */
internal class MissionManager(private val app: MateApp) {
    private val dao get() = app.tasksStore.tasks()
    private val _suggestions = MutableStateFlow<List<MissionSuggestion>>(emptyList())
    val suggestions: StateFlow<List<MissionSuggestion>> = _suggestions.asStateFlow()

    private val attentionBudget = AttentionBudgetManager()

    /** Re-reads user settings on every access so Quiet Hours and nudge caps apply without a restart. */
    private val budget: AttentionBudgetManager
        get() = attentionBudget.also {
            it.configure(
                maxNudgesPerHour = app.preferences.maxProactiveNudgesPerHour,
                quietStartHour = app.preferences.quietStartHour,
                quietEndHour = app.preferences.quietEndHour
            )
        }

    @Volatile private var lastMorningBriefDay: LocalDate? = null
    @Volatile private var lastEveningBriefDay: LocalDate? = null

    fun isQuietHoursNow(nowMs: Long = System.currentTimeMillis()): Boolean = budget.isQuietHours(nowMs)

    suspend fun createMission(
        title: String,
        goalPrompt: String,
        triggerType: TriggerType,
        conditionRule: String = "",
        autonomyTierCap: RiskTier = RiskTier.T1,
        cooldownMinutes: Int = 60,
        quietHoursPolicy: QuietHoursPolicy = QuietHoursPolicy.BATCH_FOR_BRIEFING
    ): MissionEntity {
        val now = System.currentTimeMillis()
        val entity = MissionEntity(
            uuid = UUID.randomUUID().toString(),
            title = title.trim().take(100),
            goalPrompt = goalPrompt.trim().take(240),
            triggerSpecJson = JsonCodec.encode(mapOf("triggerType" to triggerType.name)),
            conditionRule = conditionRule.trim(),
            actionGraphTemplate = "{}",
            autonomyTierCap = autonomyTierCap.name,
            cooldownMinutes = cooldownMinutes.coerceIn(1, 1440),
            quietHoursPolicy = quietHoursPolicy.name,
            status = MissionStatus.ACTIVE.name,
            lastTriggeredAtMs = 0L,
            createdAt = now,
            updatedAt = now,
            originDeviceId = DeviceIdentity.id(app)
        )
        val id = dao.insertMission(entity)
        return entity.copy(id = id)
    }

    suspend fun acceptSuggestion(suggestion: MissionSuggestion): MissionEntity {
        val created = createMission(
            title = suggestion.title,
            goalPrompt = suggestion.goalPrompt,
            triggerType = suggestion.triggerType,
            conditionRule = suggestion.conditionRule,
            autonomyTierCap = suggestion.autonomyTierCap
        )
        _suggestions.value = _suggestions.value.filterNot { it.id == suggestion.id }
        return created
    }

    suspend fun onTriggerEvent(event: ContextTriggerEvent) {
        if (app.preferences.privacyMode) return

        if (event.type == TriggerType.NOTIFICATION_POSTED) {
            extractPassiveNotificationCommitment(event)
        }

        val active = dao.activeMissions()
        for (entity in active) {
            val spec = entity.toSpec()
            if (!MissionConditionEvaluator.matches(spec, event)) continue

            val decision = budget.evaluateAndConsume(spec, event, event.timestampMs)
            if (decision != BudgetDecision.ALLOW) continue

            dao.markMissionTriggered(entity.id, event.timestampMs)
            executeMission(entity, event)
        }
    }

    private val passiveMessagingPackages = setOf(
        "com.whatsapp",
        "com.whatsapp.w4b",
        "com.google.android.apps.messaging",
        "com.android.mms",
        "com.samsung.android.messaging",
        "org.telegram.messenger",
        "com.facebook.orca"
    )

    internal suspend fun extractPassiveNotificationCommitment(event: ContextTriggerEvent): CommitmentEntity? {
        if (app.preferences.privacyMode) return null
        val pkg = event.payload["package"].orEmpty()
        if (pkg !in passiveMessagingPackages) return null
        val sender = event.payload["sender"].orEmpty()
        val text = event.payload["text"].orEmpty()
        val draft = CommitmentExtractor.extractFromNotification(sender, text, event.timestampMs) ?: return null

        val dup = dao.activeCommitments().any { existing ->
            existing.title.equals(draft.title, ignoreCase = true)
        }
        if (dup) return null

        val saved = app.memoryEngine.trackCommitment(
            title = draft.title,
            counterpartyName = draft.counterpartyName,
            dueAtMs = draft.dueAtMs,
            sourceRef = "notif:$pkg:${sender.take(40)}",
            confidence = draft.confidence
        ) ?: return null

        app.memoryEngine.remember(
            type = "COMMITMENT",
            content = "Notification commitment: ${saved.title}",
            importanceScore = 0.85f
        )

        val decision = budget.evaluatePassiveNudge(
            source = "notif:$pkg",
            title = "Tracked commitment: ${saved.title}",
            detail = text.take(120),
            nowMs = event.timestampMs,
            urgent = false
        )
        if (decision == BudgetDecision.ALLOW) {
            ReminderScheduler.notifyUser(
                app,
                (95000 + (saved.id % 1000)).toInt(),
                "Commitment tracked",
                saved.title
            )
        }
        return saved
    }

    private suspend fun executeMission(entity: MissionEntity, event: ContextTriggerEvent) {
        val tierCap = runCatching { RiskTier.valueOf(entity.autonomyTierCap) }.getOrDefault(RiskTier.T1)
        if (tierCap == RiskTier.T2 || tierCap == RiskTier.T3) {
            val eval = app.autonomy.evaluateTool("mission.${entity.id}", tierCap, entity.title)
            if (!eval.canAutoExecute) {
                app.autonomy.enqueueApproval(
                    graphId = "",
                    nodeId = "",
                    toolId = "mission.${entity.id}",
                    riskTier = tierCap,
                    title = "Run mission: ${entity.title}",
                    summary = entity.goalPrompt,
                    scopeSuggestion = entity.title
                )
                return
            }
        }
        val detail = if (event.payload.isEmpty()) entity.goalPrompt else "${entity.goalPrompt} (${event.payload.entries.joinToString { "${it.key}=${it.value}" }})"
        ReminderScheduler.notifyUser(
            app,
            (90000 + entity.id).toInt(),
            "Mission · ${entity.title}",
            detail
        )
        app.autonomy.recordAudit(
            toolId = "mission.${entity.id}",
            actionSummary = "Proactive mission fired: ${entity.title}",
            riskTier = tierCap.name,
            policyDecision = "AUTO_ALLOW",
            outcomeStatus = "Triggered"
        )
    }

    suspend fun generateBriefingIfDue(kind: String, nowMs: Long = System.currentTimeMillis()): PulseBriefingEntity? {
        val today = LocalDate.now()
        if (kind == "MORNING_BRIEF" && lastMorningBriefDay == today) return null
        if (kind == "EVENING_WRAP" && lastEveningBriefDay == today) return null
        if (kind == "MORNING_BRIEF" || kind == "EVENING_WRAP") {
            // The in-memory day marker is lost on process restart; the database is the source of truth.
            val startOfDay = today.atStartOfDay(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli()
            if (dao.briefingCountSince(kind, startOfDay) > 0) {
                if (kind == "MORNING_BRIEF") lastMorningBriefDay = today else lastEveningBriefDay = today
                return null
            }
        }

        val since = nowMs - 12L * 3_600_000L
        val intercepted = dao.bannedCallRecordsSince(since)
        val openCommitments = dao.activeCommitments().filter { it.status == "OPEN" }.map { it.title }
        val queued = budget.drainQueuedDigest()
        if (intercepted.isEmpty() && openCommitments.isEmpty() && queued.isEmpty() && kind == "QUIET_DIGEST") {
            return null
        }

        val summary = budget.buildBriefing(
            kind = kind,
            interceptedCount = intercepted.size,
            interceptedPreview = intercepted.map { "${it.personLabel} (${it.source})" },
            openCommitments = openCommitments,
            queuedItems = queued
        )
        val entity = PulseBriefingEntity(
            uuid = UUID.randomUUID().toString(),
            kind = summary.kind,
            title = summary.title,
            body = summary.body,
            itemCount = summary.itemCount,
            dismissed = false,
            createdAt = nowMs
        )
        val id = dao.insertBriefing(entity)
        if (kind == "MORNING_BRIEF") lastMorningBriefDay = today
        if (kind == "EVENING_WRAP") lastEveningBriefDay = today
        return entity.copy(id = id)
    }

    suspend fun refreshSuggestions(nowMs: Long = System.currentTimeMillis()) {
        if (app.preferences.privacyMode) {
            _suggestions.value = emptyList()
            return
        }
        val samples = dao.recentAuditEvents(120).map {
            AuditSample(it.toolId, it.actionSummary, it.createdAt)
        }
        val existing = dao.activeMissions().map { it.title }.toSet()
        _suggestions.value = ProactiveSuggestionEngine.detectSuggestions(samples, existing, nowMs)
    }

    private fun MissionEntity.toSpec(): MissionSpec {
        val trigger = JsonCodec.parseObject(triggerSpecJson).getOrNull()?.get("triggerType")?.toString()
            ?.let { runCatching { TriggerType.valueOf(it) }.getOrNull() }
            ?: TriggerType.TIME_PERIODIC
        return MissionSpec(
            id = id,
            uuid = uuid,
            title = title,
            goalPrompt = goalPrompt,
            triggerType = trigger,
            conditionRule = conditionRule,
            actionGraphTemplate = actionGraphTemplate,
            autonomyTierCap = runCatching { RiskTier.valueOf(autonomyTierCap) }.getOrDefault(RiskTier.T1),
            cooldownMinutes = cooldownMinutes,
            quietHoursPolicy = runCatching { QuietHoursPolicy.valueOf(quietHoursPolicy) }.getOrDefault(QuietHoursPolicy.BATCH_FOR_BRIEFING),
            status = runCatching { MissionStatus.valueOf(status) }.getOrDefault(MissionStatus.ACTIVE),
            lastTriggeredAtMs = lastTriggeredAtMs
        )
    }
}

class ProactiveSweepWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {
    override suspend fun doWork(): Result {
        val app = applicationContext as? MateApp ?: return Result.success()
        app.triggerBus.runPeriodicSweep()
        return Result.success()
    }
}
