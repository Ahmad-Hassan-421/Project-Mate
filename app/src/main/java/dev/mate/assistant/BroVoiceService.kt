package dev.mate.assistant

import android.app.*
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.AudioManager
import android.media.ToneGenerator
import android.os.*
import android.speech.SpeechRecognizer
import android.util.Log
import dev.mate.commands.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import java.util.UUID

class BroVoiceService : Service() {
    companion object {
        val enabled = MutableStateFlow(false)
        val status = MutableStateFlow("Voice activation off")
        var active: BroVoiceService? = null
            private set
    }

    private val serviceJob = SupervisorJob()
    private val scope = CoroutineScope(serviceJob + Dispatchers.Main.immediate)
    private lateinit var androidSession: VoiceSession
    private lateinit var local: QuietWakeListener
    private val app get() = application as MateApp
    private var stopped = false
    private var paused = false
    internal val isPaused get() = paused
    private var readingAloud = false
    private var pendingPlayback = false
    private var commandMode = false
    private var captureJob: Job? = null
    private var runningCommand: Job? = null
    private var tone: ToneGenerator? = null
    private var selectedProvider = ""
    private var androidFailures = 0
    private var androidCooldownUntil = 0L
    private fun androidAvailable() = Build.VERSION.SDK_INT >= 31 && SpeechRecognizer.isOnDeviceRecognitionAvailable(this)
    internal val thread = UUID.randomUUID().toString()

    override fun onBind(intent: Intent?) = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == "OFF") { deactivate(); return START_NOT_STICKY }
        if (intent?.action == "CANCEL") {
            if (active === this && !paused) { cancelTurn(); respond("Stopped.", false) }
            return START_NOT_STICKY
        }
        if (active === this) return START_NOT_STICKY
        try {
            val manager = getSystemService(NotificationManager::class.java)
            manager.createNotificationChannel(NotificationChannel("bro_voice", "Bro voice activation", NotificationManager.IMPORTANCE_LOW).apply {
                setSound(null, null)
                enableVibration(false)
            })
            fun action(name: String, id: Int) = PendingIntent.getService(this, id,
                Intent(this, BroVoiceService::class.java).setAction(name), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
            val open = PendingIntent.getActivity(this, 11, Intent(this, MainActivity::class.java),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
            val notification = Notification.Builder(this, "bro_voice").setSmallIcon(android.R.drawable.ic_btn_speak_now)
                .setContentTitle("Mate voice activation").setContentText("Say Bro or Hey Mate to start")
                .setContentIntent(open).setOngoing(true).setOnlyAlertOnce(true)
                .addAction(Notification.Action.Builder(null, "Stop task", action("CANCEL", 13)).build())
                .addAction(Notification.Action.Builder(null, "Off", action("OFF", 12)).build()).build()
            if (Build.VERSION.SDK_INT >= 29) startForeground(12, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
            else startForeground(12, notification)
            androidSession = VoiceSession(this)
            local = QuietWakeListener(this, scope)
            active = this
            setActivation(true)
            listen(false)
        } catch (_: RuntimeException) {
            status.value = "Voice activation unavailable. Check microphone access."
            deactivate(keepStatus = true)
        }
        return START_NOT_STICKY
    }

    private fun setActivation(value: Boolean) {
        app.preferences.recordVoiceActivation(value)
        enabled.value = value
    }

    private fun stopCapture() {
        captureJob?.cancel()
        captureJob = null
        commandMode = false
        if (::androidSession.isInitialized) androidSession.stop()
        if (::local.isInitialized) local.stop()
    }

    private fun cancelTurn() {
        readingAloud = false
        pendingPlayback = false
        runningCommand?.cancel()
        runningCommand = null
        stopCapture()
        app.orchestrator.cancel()
        app.speaker.stop()
        MateControls.active?.showExecution(null)
    }

    private fun deactivate(keepStatus: Boolean = false) {
        if (stopped) return
        stopped = true
        setActivation(false)
        cancelTurn()
        app.diagnostics.clearTranscript()
        if (!keepStatus) status.value = "Voice activation off"
        stopSelf()
    }

    internal fun listenNow() {
        if (stopped) return
        paused = false
        cancelTurn()
        listen(true)
    }

    internal fun restMicrophone() {
        if (stopped || paused) return
        cancelTurn()
        listen(false)
    }

    internal fun pause() {
        if (stopped) return
        paused = true
        cancelTurn()
        app.diagnostics.clearTranscript()
        status.value = "Paused · Resume from Mate"
    }

    internal fun resume() {
        if (!paused || stopped) return
        paused = false
        listen(false)
    }

    internal fun beginReading() {
        if (stopped || paused) return
        stopCapture()
        readingAloud = true
        status.value = "Reading aloud"
        armInterruption(playback = true)
    }

    internal fun finishReading() {
        if (!readingAloud) return
        readingAloud = false
        listen(true)
    }

    internal fun stopReadingOnly() {
        readingAloud = false
    }

    private fun interrupt(words: String) {
        if (stopped || paused) return
        if (parse(words) == Command.SLEEP) { sleepAfterReply(); return }
        cancelTurn()
        val command = wakeCommand(words)
        if (!command.isNullOrBlank()) {
            execute(command)
            return
        }
        val acknowledgement = if (command != null) "Yes sir." else "Stopped."
        status.value = acknowledgement.trimEnd('.')
        app.speaker.say(acknowledgement) { listen(true) }
    }

    private fun armInterruption(playback: Boolean) {
        val allowed: (String) -> Boolean = { phrase ->
            val prefix = if (phrase.startsWith("hey mate")) "hey mate" else if (wakeCommand(phrase) != null) "bro" else phrase
            !app.speaker.containsSpokenKeyword(prefix)
        }
        local.start(if (playback) CaptureMode.Barge else CaptureMode.Interrupt, {}, { words, _ -> interrupt(words) },
            { _, _ ->
                if (playback && !stopped && !paused && (readingAloud || pendingPlayback || app.speaker.speaking.value))
                    local.start(CaptureMode.Interrupt, {}, { words, _ -> interrupt(words) }, { _, _ -> }, allowed = allowed)
            }, allowed = allowed)
    }

    private fun listen(command: Boolean) {
        if (stopped || paused) return
        stopCapture()
        val requestedAt = SystemClock.elapsedRealtime()
        status.value = if (command) "Opening command microphone…" else "Opening wake microphone…"
        if (!command) {
            app.diagnostics.display("", "", "")
            local.start(CaptureMode.Wake, {
                status.value = "Listening for Bro…"
                Log.i("MateVoice", "Quiet wake microphone ready")
            }, { words, _ ->
                if (!wakeCommand(words).isNullOrBlank() && AgentParser.parse(words) != AgentCommand.Utility("heard"))
                    app.diagnostics.finalTranscript(words)
                acceptTranscript(words)
            }, { message, _ ->
                status.value = message
                deactivate(keepStatus = true)
            })
            return
        }
        val prefs = app.preferences
        val timeout = if (app.orchestrator.awaitingInput) 30_000 else prefs.commandStartMs
        var readyAt: Long? = null
        fun ready() {
            if (stopped || paused) return
            if (selectedProvider == "android") androidFailures = 0
            val first = readyAt == null
            if (first) readyAt = SystemClock.elapsedRealtime()
            commandMode = true
            status.value = "Ready for your next command"
            app.diagnostics.note("Microphone ready · ${SystemClock.elapsedRealtime() - requestedAt} ms")
            app.diagnostics.display("Listening", "", "")
            Log.i("MateVoice", "Command microphone ready ($selectedProvider)")
            if (first) feedback()
        }
        fun failure(message: String, code: Int) {
            if (stopped || paused) return
            Log.i("MateVoice", "Recognition ended with code $code")
            if (code != 6) app.diagnostics.fail(message)
            if (code == 9) {
                status.value = message
                deactivate(keepStatus = true)
                return
            }
            if (selectedProvider == "android") {
                val noSpeech = code in setOf(6, 7)
                if (!noSpeech) {
                    androidFailures++
                    if (androidFailures >= 2) androidCooldownUntil = SystemClock.elapsedRealtime() + 60_000
                } else androidFailures = 0
                val elapsed = readyAt?.let { SystemClock.elapsedRealtime() - it } ?: 0L
                val remaining = timeout - elapsed
                if (remaining > 350) {
                    commandMode = false
                    startLocalCommand(remaining, ::ready, ::failure)
                    return
                }
            }
            listen(false)
        }
        val androidCooledDown = SystemClock.elapsedRealtime() >= androidCooldownUntil
        if (prefs.recognizer != "local" && androidCooledDown && androidAvailable()) {
            selectedProvider = "android"
            captureJob = scope.launch {
                local.awaitStopped()
                var alternatives = emptyList<String>()
                androidSession.start({ recognized(it, alternatives) }, ::failure, ::ready,
                    { status.value = "Processing speech…" },
                    { app.diagnostics.note("Speech detected · ${SystemClock.elapsedRealtime() - requestedAt} ms") },
                    timeoutMs = timeout, partial = { app.diagnostics.display("Listening", it, "") },
                    alternatives = { alternatives = it })
            }
        } else startLocalCommand(timeout, ::ready, ::failure)
    }

    private fun startLocalCommand(timeout: Long, ready: () -> Unit, failure: (String, Int) -> Unit) {
        selectedProvider = "local"
        local.start(CaptureMode.Command, ready, ::recognized, failure, timeout, app.preferences.silenceMs,
            partial = { app.diagnostics.display("Listening", it, "") }, stage = app.diagnostics::note,
            acceptCommand = { raw, alternatives ->
                val prefs = app.preferences
                val command = AgentParser.parseMatched(raw, prefs.fuzzyEnabled, prefs.matchThreshold.toDouble(), prefs.matchMargin.toDouble())
                val isMultiWordNaturalQuery = raw.trim().split(Regex("\\s+")).size >= 2
                val accepted = command !is AgentCommand.Unknown || isMultiWordNaturalQuery ||
                    app.orchestrator.awaitingInput ||
                    MateControls.active?.explorer?.hasContext == true || alternateSpokenControl(alternatives) != null
                if (!accepted) {
                    app.diagnostics.finalTranscript(raw)
                    app.diagnostics.display("Listening", raw, "No matching command")
                    app.diagnostics.fail("Mate’s offline recognizer did not identify a supported command.")
                }
                accepted
            })
    }

    private fun feedback() {
        when (app.preferences.listeningFeedback) {
            "haptic" -> runCatching {
                @Suppress("DEPRECATION")
                getSystemService(Vibrator::class.java)?.takeIf { it.hasVibrator() }
                    ?.vibrate(VibrationEffect.createOneShot(22, VibrationEffect.DEFAULT_AMPLITUDE))
            }
            "sound" -> runCatching {
                val player = tone ?: ToneGenerator(AudioManager.STREAM_MUSIC, 30).also { tone = it }
                player.startTone(ToneGenerator.TONE_PROP_BEEP, 75)
            }
        }
    }

    private fun recognized(words: String, alternatives: List<String>) {
        if (stopped || paused || !commandMode) return
        val resolver = InstalledApps(this)
        val preferences = app.preferences
        val parsed = AgentParser.parseMatched(words, preferences.fuzzyEnabled,
            preferences.matchThreshold.toDouble(), preferences.matchMargin.toDouble())
        val replacement = if (app.orchestrator.awaitingInput) null
            else if (parsed is AgentCommand.Open && !resolver.blocked(parsed.name) && resolver.resolve(parsed.name).isEmpty()) {
                alternatives.mapNotNull { candidate ->
                    val other = AgentParser.parse(candidate) as? AgentCommand.Open ?: return@mapNotNull null
                    if (resolver.blocked(other.name)) return@mapNotNull null
                    resolver.matches(other.name).singleOrNull()?.takeUnless { AppAccessPolicy.blocksPackage(it.packageName) }
                        ?.let { app -> app.packageName to candidate }
                }.distinctBy { it.first }.singleOrNull()?.second
            } else if (parsed is AgentCommand.Unknown) alternateSpokenControl(alternatives) else null
        if (AgentParser.parse(words) != AgentCommand.Utility("heard")) app.diagnostics.finalTranscript(words)
        app.diagnostics.display("Recognized", words, if (replacement == null) "" else "Using alternate recognition")
        acceptTranscript(replacement ?: words)
    }

    // Shared by real recognition results and device regression tests.
    internal fun acceptTranscript(words: String) {
        if (stopped || paused) return
        val controls = MateControls.active
        if (controls?.awaitingConfirmation == true) {
            val clean = words.trim().lowercase(java.util.Locale.ROOT).trimEnd('.', '!', '?')
            if (clean in setOf("yes", "confirm", "run", "approve", "proceed", "do it")) {
                stopCapture()
                controls.resolveConfirmation(true)
                return
            }
            if (clean in setOf("no", "cancel", "stop", "deny", "never mind")) {
                stopCapture()
                controls.resolveConfirmation(false)
                return
            }
        }
        val wake = wakeCommand(words)
        val command = AgentParser.parse(words)
        if (readingAloud || app.speaker.speaking.value) {
            if (wake != null || command in listOf(AgentCommand.Stop, AgentCommand.StopReading) || parse(words) == Command.SLEEP)
                interrupt(words)
            return
        }
        val wasListening = commandMode
        if (wake == null && !wasListening) return
        stopCapture()
        if (parse(words) == Command.SLEEP) { sleepAfterReply(); return }
        if (command == AgentCommand.Utility("pause")) { pause(); return }
        if (command in listOf(AgentCommand.Stop, AgentCommand.StopReading)) { interrupt(words); return }
        if (wake != null) {
            Log.i("MateVoice", "Bro wake phrase detected")
            if (wake.isNotBlank()) { execute(wake); return }
            status.value = "On your command sir"
            app.speaker.say("On your command sir") { listen(true) }
            return
        }
        execute(words)
    }

    private fun execute(words: String) {
        if (stopped || paused) return
        status.value = "Running command…"
        app.diagnostics.note("Dispatching recognized command")
        val parsed = AgentParser.parse(words)
        val kind = if (parsed is AgentCommand.Facts) parsed.command.name else parsed.javaClass.simpleName
        Log.i("MateVoice", "Executing command: $kind")
        runningCommand = scope.launch {
            armInterruption(playback = false)
            val reply = try { CommandRunner(app).run(this@BroVoiceService, thread, words, fromVoice = true) }
                catch (e: CancellationException) { throw e }
                catch (_: Exception) { "I couldn’t complete that command. Please try again." }
            runningCommand = null
            if (!stopped && !paused && !app.reader.play(reply)) respond(reply)
        }
    }

    fun sleepAfterReply() {
        if (stopped) return
        stopped = true
        readingAloud = false
        pendingPlayback = false
        runningCommand?.cancel()
        runningCommand = null
        stopCapture()
        app.orchestrator.cancel()
        setActivation(false)
        app.diagnostics.clearTranscript()
        status.value = "Sleeping · Voice activation off"
        var finished = false
        fun finishSleep() {
            if (finished) return
            finished = true
            stopSelf()
        }
        scope.launch { delay(4000); finishSleep() }
        app.speaker.say("Voice activation off.") { finishSleep() }
    }

    fun respond(text: String, followUp: Boolean = true) {
        if (stopped || paused) return
        stopCapture()
        status.value = "Speaking…"
        MateControls.active?.showExecution("Speaking…")
        pendingPlayback = true
        app.speaker.say(text) {
            pendingPlayback = false
            MateControls.active?.showExecution(null)
            if (!stopped && !paused) listen(followUp)
        }
        if (!stopped && !paused && (pendingPlayback || app.speaker.speaking.value)) {
            armInterruption(playback = true)
        }
    }

    override fun onDestroy() {
        if (!stopped) {
            stopped = true
            setActivation(false)
            cancelTurn()
            status.value = "Voice activation off"
        }
        if (active === this) active = null
        if (::local.isInitialized) local.close()
        tone?.release()
        app.diagnostics.clearTranscript()
        serviceJob.complete()
        stopForeground(STOP_FOREGROUND_REMOVE)
        super.onDestroy()
    }
}
