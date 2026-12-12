package dev.mate.assistant

import android.app.Application
import android.app.Activity
import android.content.Intent
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import androidx.room.Room
import androidx.room.withTransaction
import dev.mate.commands.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch
import java.util.UUID

const val WAITING = "Open the target app and tap the Mate accessibility shortcut within 90 seconds."

class MateApp : Application() {
    private val writes = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.IO)
    internal val schedulerRecovery by lazy {
        writes.async {
            tasksStore.withTransaction {
                val dao = tasksStore.tasks()
                val now = System.currentTimeMillis()
                dao.recoverInterruptedDispatches(now)
                val chains = dao.requeueChainsWithSavedGraphs() + dao.recoverInterruptedChains()
                val graphs = dao.recoverInterruptedGraphs(now)
                chains to graphs
            }
        }
    }
    override fun onCreate() {
        super.onCreate()
        preferences.recordVoiceActivation(false)
        BannedCallResponder.restoreAudio(this)
        val started = System.currentTimeMillis()
        triggerBus.start()
        writes.launch {
            // Each recovery step is isolated: one failing step must neither crash the app on launch
            // nor stop the remaining steps (reminders, chains, approvals) from being restored.
            suspend fun step(name: String, block: suspend () -> Unit) {
                try {
                    block()
                } catch (cancel: CancellationException) {
                    throw cancel
                } catch (failure: Exception) {
                    android.util.Log.w("MateStartup", "Recovery step '$name' failed: ${failure.javaClass.simpleName}")
                }
            }
            step("alias restore") { BrainBackupManager(this@MateApp).recoverAliasRestore() }
            step("exchanges") {
                store.exchanges().interruptOldRequests(WAITING, started)
                store.exchanges().recover()
            }
            step("reminders") {
                tasksStore.tasks().upcomingReminders(started).forEach { ReminderScheduler.schedule(this@MateApp, it) }
            }
            step("chains") {
                tasksStore.tasks().upcomingChains(started).forEach { ReminderScheduler.scheduleChain(this@MateApp, it) }
                ReminderScheduler.rearmWaitingDeadlines(this@MateApp)
            }
            step("do not disturb") { DndRestorer.rearm(this@MateApp) }
            step("legacy trust migration") { autonomy.migrateLegacyFastCommunication() }
            step("scheduler recovery") { schedulerRecovery.await() }
            step("approval expiry") { autonomy.expireTimedOutApprovals(started) }
            step("due chains") { ReminderScheduler.resumeDueChains(this@MateApp) }
            step("dag resume") { orchestrator.resumePendingDagGraphs(this@MateApp) }
            step("memory consolidation") { memoryEngine.scheduleBackgroundConsolidation() }
            step("suggestions") { missions.refreshSuggestions(started) }
        }
    }
    fun saveFinalResult(
        id: String, message: String, outcome: ExecutionOutcome,
        workflowId: String? = null, workflowNodeId: String? = null
    ) {
        writes.launch(kotlinx.coroutines.Dispatchers.Main.immediate) {
            val reply = if (workflowId != null && workflowNodeId != null) {
                orchestrator.resolveDagScreenReview(workflowId, workflowNodeId, Reply(message, outcome))
            } else Reply(message, outcome)
            store.exchanges().result(id, reply.body, reply.completed, reply.outcome.label)
            speak(reply.body)
        }
    }
    internal val diagnostics by lazy { VoiceDiagnostics(this) }
    val preferences by lazy { AgentPreferences(this) }
    internal val auton by lazy { AutonMemoryManager(this) }
    internal val memoryEngine by lazy { MemoryEngine(this) }
    internal val autonomy by lazy { AutonomyManager(this) }
    internal val dispatches by lazy { ExternalDispatchLedger(this) }
    internal val triggerBus by lazy { ContextTriggerBus(this) }
    internal val missions by lazy { MissionManager(this) }
    internal val network by lazy { NetworkManager(this) }
    internal val cloudSync by lazy { CloudSyncClient(this, network.httpClient) }
    internal val updater by lazy { AppUpdater(this) }
    internal val geminiBrain by lazy { GeminiBrainManager(this) }
    internal val resources by lazy { ResourceGovernor(this) }
    internal val v3Seams by lazy { dev.mate.sync.V3ExpansionBindings() }
    val orchestrator by lazy { ActionOrchestrator(this) }
    internal val reader by lazy { ContinuousScreenReader(this) }
    val speaker by lazy { MateSpeaker(this) }
    fun speak(text: String, conversationThread: String? = null) {
        if (reader.play(text)) return
        val service = BroVoiceService.active
        if (service != null && !service.isPaused) service.respond(text, followUp = conversationThread != null,
            conversationThread = conversationThread) else {
            MateControls.active?.showExecution("Speaking…")
            speaker.say(text) { MateControls.active?.showExecution(null) }
        }
    }
    val store by lazy { Room.databaseBuilder(this, MateStore::class.java, "mate.db").addMigrations(MateStore.MIGRATION_1_2).build() }
    val tasksStore by lazy {
        Room.databaseBuilder(this, MateTasksStore::class.java, "mate_tasks.db")
            .addMigrations(
                MateTasksStore.MIGRATION_1_2,
                MateTasksStore.MIGRATION_2_3,
                MateTasksStore.MIGRATION_3_4,
                MateTasksStore.MIGRATION_4_5,
                MateTasksStore.MIGRATION_5_6,
                MateTasksStore.MIGRATION_6_7,
                MateTasksStore.MIGRATION_7_8,
                MateTasksStore.MIGRATION_8_9
            )
            .build()
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        auton.onTrimMemory(level)
        memoryEngine.onTrimMemory(level)
        resources.enforceDiscipline(level)
    }
}

class MateModel(app: Application) : AndroidViewModel(app) {
    private val dao = (app as MateApp).store.exchanges()
    val exchanges = dao.observe().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    val busy = MutableStateFlow(false)
    val error = MutableStateFlow<String?>(null)

    fun steps(id: String) = dao.steps(id)
    fun submit(activity: Activity, thread: String, input: String, fromVoice: Boolean = false, saved: () -> Unit) {
        if (AgentParser.parse(input) in listOf(AgentCommand.Stop, AgentCommand.StopReading)) {
            getApplication<MateApp>().orchestrator.cancel()
            getApplication<MateApp>().speaker.stop()
            saved()
            return
        }
        if (busy.value || input.isBlank()) return
        busy.value = true
        error.value = null
        viewModelScope.launch {
            try {
                val app = getApplication<MateApp>()
                val reply = CommandRunner(app).run(activity, thread, input, fromVoice = fromVoice)
                if (parse(input) == Command.SLEEP) {
                    val service = BroVoiceService.active
                    if (service != null) service.sleepAfterReply() else app.speaker.say(reply)
                } else app.speak(reply, conversationThread = thread)
                saved()
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (failure: Exception) {
                error.value = "Mate couldn’t save this exchange. Please try again."
            } finally {
                busy.value = false
            }
        }
    }

}
