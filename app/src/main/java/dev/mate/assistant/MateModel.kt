package dev.mate.assistant

import android.app.Application
import android.app.Activity
import android.app.KeyguardManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.provider.Settings
import android.content.IntentFilter
import android.os.BatteryManager
import androidx.core.content.ContextCompat
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import androidx.room.Room
import dev.mate.commands.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch
import java.time.Clock
import java.util.Locale
import java.util.UUID

const val WAITING = "Open the target app and tap the Mate accessibility shortcut within 90 seconds."

class MateApp : Application() {
    private val writes = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.IO)
    internal val schedulerRecovery by lazy {
        writes.async {
            tasksStore.tasks().recoverInterruptedChains()
            tasksStore.tasks().recoverInterruptedGraphs()
        }
    }
    override fun onCreate() {
        super.onCreate()
        preferences.recordVoiceActivation(false)
        val started = System.currentTimeMillis()
        val unlockFilter = IntentFilter().apply {
            addAction(Intent.ACTION_USER_PRESENT)
            addAction(Intent.ACTION_SCREEN_ON)
        }
        ContextCompat.registerReceiver(
            this,
            object : BroadcastReceiver() {
                override fun onReceive(ctx: Context?, intent: Intent?) {
                    writes.launch {
                        kotlinx.coroutines.delay(400)
                        val locked = getSystemService(KeyguardManager::class.java)?.isDeviceLocked == true
                        if (!locked) {
                            ReminderScheduler.resumeDueChains(this@MateApp)
                            orchestrator.resumePendingDagGraphs(this@MateApp)
                        }
                    }
                }
            },
            unlockFilter,
            ContextCompat.RECEIVER_EXPORTED
        )
        writes.launch {
            store.exchanges().interruptOldRequests(WAITING, started)
            store.exchanges().recover()
            tasksStore.tasks().upcomingReminders(started).forEach { ReminderScheduler.schedule(this@MateApp, it) }
            tasksStore.tasks().upcomingChains(started).forEach { ReminderScheduler.scheduleChain(this@MateApp, it) }
            autonomy.migrateLegacyFastCommunication()
            autonomy.expireTimedOutApprovals(started)
            ReminderScheduler.resumeDueChains(this@MateApp)
            orchestrator.resumePendingDagGraphs(this@MateApp)
            memoryEngine.scheduleBackgroundConsolidation()
        }
    }
    fun saveFinalResult(id: String, message: String, success: Boolean) {
        writes.launch { store.exchanges().result(id, message, success) }
        android.os.Handler(mainLooper).post { speak(message) }
    }
    internal val diagnostics by lazy { VoiceDiagnostics(this) }
    val preferences by lazy { AgentPreferences(this) }
    internal val auton by lazy { AutonMemoryManager(this) }
    internal val memoryEngine by lazy { MemoryEngine(this) }
    internal val autonomy by lazy { AutonomyManager(this) }
    val orchestrator by lazy { ActionOrchestrator(this) }
    internal val reader by lazy { ContinuousScreenReader(this) }
    val speaker by lazy { MateSpeaker(this) }
    fun speak(text: String) {
        if (reader.play(text)) return
        val service = BroVoiceService.active
        if (service != null && !service.isPaused) service.respond(text) else {
            MateControls.active?.showExecution("Speaking…")
            speaker.say(text) { MateControls.active?.showExecution(null) }
        }
    }
    val store by lazy { Room.databaseBuilder(this, MateStore::class.java, "mate.db").addMigrations(MateStore.MIGRATION_1_2).build() }
    val tasksStore by lazy {
        Room.databaseBuilder(this, MateTasksStore::class.java, "mate_tasks.db")
            .addMigrations(MateTasksStore.MIGRATION_1_2, MateTasksStore.MIGRATION_2_3, MateTasksStore.MIGRATION_3_4)
            .build()
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        auton.onTrimMemory(level)
    }
}

class MateModel(app: Application) : AndroidViewModel(app) {
    private val dao = (app as MateApp).store.exchanges()
    val exchanges = dao.observe().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    val busy = MutableStateFlow(false)
    val error = MutableStateFlow<String?>(null)

    fun steps(id: String) = dao.steps(id)
    fun delete(start: Long, end: Long) {
        getApplication<MateApp>().orchestrator.cancel()
        viewModelScope.launch {
            try { dao.deleteRange(start, end) }
            catch (e: android.database.sqlite.SQLiteException) { error.value = "Mate couldn’t delete those exchanges." }
        }
    }

    fun submit(activity: Activity, thread: String, input: String, saved: () -> Unit) {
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
                val reply = CommandRunner(app).run(activity, thread, input)
                if (parse(input) == Command.SLEEP) {
                    val service = BroVoiceService.active
                    if (service != null) service.sleepAfterReply() else app.speaker.say(reply)
                } else app.speak(reply)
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
