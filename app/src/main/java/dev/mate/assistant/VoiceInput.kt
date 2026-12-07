package dev.mate.assistant

import android.Manifest
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.speech.*
import dev.mate.commands.AgentCommand
import dev.mate.commands.AgentParser
import kotlinx.coroutines.*
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver

@Composable
fun VoiceInput(enabled: Boolean, compact: Boolean = false, thread: String = "", onCommand: (String) -> Unit) {
    val context = LocalContext.current
    val owner = LocalLifecycleOwner.current
    val latest by rememberUpdatedState(onCommand)
    var status by remember { mutableStateOf("") }
    var listening by remember { mutableStateOf(false) }
    var heard by remember { mutableStateOf("") }
    val app = context.applicationContext as MateApp
    val session = remember { VoiceSession(context) }
    val ownerJob = remember { SupervisorJob() }
    val offline = remember { QuietWakeListener(app, CoroutineScope(ownerJob + Dispatchers.Main.immediate)) }
    val scope = rememberCoroutineScope()
    var openingJob by remember { mutableStateOf<Job?>(null) }
    val speaking by app.speaker.speaking.collectAsState()
    fun stop() {
        openingJob?.cancel()
        openingJob = null
        session.stop()
        offline.stop()
        listening = false
        status = ""
    }
    fun listen() {
        val clarification = app.orchestrator.awaitingVoiceClarification(thread)
        val timeout = app.preferences.voiceStartWindow(clarification)
        var readyAt: Long? = null
        val ready = {
            if (readyAt == null) readyAt = android.os.SystemClock.elapsedRealtime()
            status = if (clarification) "Waiting for your clarification" else "Ready. Say your command."
        }
        val failure: (String, Int) -> Unit = { reason, _ -> listening = false; status = reason; app.diagnostics.fail(reason) }
        val result: (String) -> Unit = { phrase ->
            if (AgentParser.parse(phrase) != AgentCommand.Utility("heard")) app.diagnostics.finalTranscript(phrase)
            heard = if (app.preferences.privacyMode) "" else "Heard “$phrase”"
            listening = false
            status = ""
            latest(phrase)
        }
        val partial: (String) -> Unit = { heard = if (app.preferences.privacyMode) "" else "Hearing “$it”" }
        fun startOffline(remaining: Long = timeout) = offline.start(CaptureMode.Command, ready, { text, _ -> result(text) }, failure,
            remaining, app.preferences.silenceMs, partial, app.diagnostics::note)
        stop()
        app.speaker.stop()
        listening = true
        heard = ""
        status = "Opening microphone…"
        openingJob = scope.launch {
            delay(app.speaker.remainingPlaybackTail())
            if (app.speaker.speaking.value) { stop(); return@launch }
            if (app.preferences.recognizer != "local" && Build.VERSION.SDK_INT >= 31 && SpeechRecognizer.isOnDeviceRecognitionAvailable(context)) {
                session.start(result, { reason, code ->
                    val elapsed = readyAt?.let { android.os.SystemClock.elapsedRealtime() - it } ?: 0L
                    val remaining = timeout - elapsed
                    if (code == 9 || remaining <= 350) failure(reason, code) else startOffline(remaining)
                }, ready, { status = "Processing speech…" }, timeoutMs = timeout, partial = partial)
            } else startOffline()
        }
    }
    LaunchedEffect(enabled) { if (!enabled) stop() }
    LaunchedEffect(speaking) { if (speaking && listening) stop() }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted && enabled && !BroVoiceService.enabled.value && owner.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) listen()
        else status = "Microphone unavailable. You can type your command."
    }
    DisposableEffect(owner) {
        val observer = LifecycleEventObserver { _, event -> if (event == Lifecycle.Event.ON_STOP) stop() }
        owner.lifecycle.addObserver(observer)
        onDispose {
            owner.lifecycle.removeObserver(observer)
            session.stop()
            offline.close()
            ownerJob.complete()
        }
    }
    if (compact) {
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            if (listening) {
                FilledTonalButton(
                    onClick = { stop() },
                    shape = RoundedCornerShape(50),
                    colors = ButtonDefaults.filledTonalButtonColors(
                        containerColor = MateCoral.copy(alpha = 0.22f),
                        contentColor = MateCoral
                    ),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                    modifier = Modifier.heightIn(min = 34.dp)
                ) { Text("Stop", maxLines = 1) }
            } else {
                FilledTonalButton(
                    enabled = enabled,
                    onClick = { permission.launch(Manifest.permission.RECORD_AUDIO) },
                    shape = RoundedCornerShape(50),
                    colors = ButtonDefaults.filledTonalButtonColors(
                        containerColor = MateSurfaceHigh,
                        contentColor = MateCyan
                    ),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                    modifier = Modifier.heightIn(min = 34.dp)
                ) { Text("Speak", maxLines = 1) }
            }
            val liveNote = when {
                !app.preferences.privacyMode && heard.isNotEmpty() -> heard
                status.isNotEmpty() -> status
                !enabled && BroVoiceService.enabled.collectAsState().value -> "Wake listening…"
                else -> ""
            }
            if (liveNote.isNotEmpty()) {
                Text(
                    liveNote,
                    style = MaterialTheme.typography.labelSmall,
                    color = MateCyan,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    } else {
        Row {
            if (listening) TextButton(onClick = { stop() }) { Text("Stop listening") }
            else {
                TextButton(enabled = enabled, onClick = {
                    permission.launch(Manifest.permission.RECORD_AUDIO)
                }) { Text("Speak") }
            }
        }
        if (status.isNotEmpty()) Text(status, style = MaterialTheme.typography.labelMedium)
        else if (!enabled && BroVoiceService.enabled.collectAsState().value) Text("Voice activation is listening.", style = MaterialTheme.typography.labelSmall)
        if (!app.preferences.privacyMode && heard.isNotEmpty()) Text(heard, style = MaterialTheme.typography.labelMedium)
    }
}

internal class VoiceSession(private val context: Context) {
    private var recognizer: SpeechRecognizer? = null
    private val handler = android.os.Handler(android.os.Looper.getMainLooper())
    private var generation = 0
    private var window: dev.mate.commands.CommandListeningWindow? = null
    private var deadlineTask: Runnable? = null
    private var installedLanguages: List<String>? = null
    fun stop() {
        generation++
        handler.removeCallbacksAndMessages(null)
        deadlineTask = null
        val old=recognizer; recognizer=null; old?.destroy()
        window=null
    }
    fun start(result: (String) -> Unit, failure: (String, Int) -> Unit, ready: () -> Unit,
        processing: () -> Unit, speechStarted: () -> Unit = {},
        timeoutMs: Long = (context.applicationContext as MateApp).preferences.commandStartMs,
        partial: (String) -> Unit = {},
        alternatives: (List<String>) -> Unit = {}) {
        stop()
        if(Build.VERSION.SDK_INT<31) return failure("On-device speech needs Android 12 or later.",12)
        val token=generation
        val timing=dev.mate.commands.CommandListeningWindow(timeoutMs)
        window=timing
        fun fail(message: String,code: Int) { if(token==generation) { stop(); failure(message,code) } }
        fun begin() {
            if(token!=generation) return
            try {
                val client=SpeechRecognizer.createOnDeviceSpeechRecognizer(context)
                recognizer=client
                client.setRecognitionListener(object: RecognitionListener {
                    private fun current()=token==generation && recognizer===client
                    private fun reportError(code: Int) {
                        if(!current()) return
                        if (code == 12 || code == 13) installedLanguages = null
                        fail(when(code) {
                            12,13 -> "Install an English offline speech model in Android voice settings."
                            6,7 -> "No speech recognized."
                            else -> "Voice input unavailable (code $code). You can type instead."
                        },code)
                    }
                    override fun onResults(data: Bundle?) {
                        if(!current()) return
                        val results = data?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION).orEmpty()
                        val text = results.firstOrNull()
                        alternatives(results.drop(1))
                        if(text.isNullOrBlank()) reportError(7) else { stop(); result(text) }
                    }
                    override fun onError(error: Int) { reportError(error) }
                    override fun onReadyForSpeech(params: Bundle?) {
                        if(!current()) return
                        timing.ready(android.os.SystemClock.elapsedRealtime())
                        ready()
                        deadlineTask?.let(handler::removeCallbacks)
                        val timeout=Runnable {
                            if(token==generation && !timing.speechStarted) fail("Command window ended.",6)
                        }
                        deadlineTask=timeout
                        handler.postDelayed(timeout,timing.remaining(android.os.SystemClock.elapsedRealtime()).coerceAtMost(timeoutMs))
                    }
                    override fun onBeginningOfSpeech() {
                        if(!current()) return
                        timing.speech()
                        deadlineTask?.let(handler::removeCallbacks)
                        speechStarted()
                        // A separate watchdog bounds an utterance after speech starts.
                        handler.postDelayed({ if(token==generation) fail("Speech recognition did not finish.",5) },120000)
                    }
                    override fun onEndOfSpeech() { if(current()) processing() }
                    override fun onRmsChanged(rmsdB: Float) {}
                    override fun onBufferReceived(buffer: ByteArray?) {}
                    override fun onPartialResults(partialResults: Bundle?) {
                    if (current()) partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                        ?.firstOrNull()?.takeIf(String::isNotBlank)?.let(partial)
                }
                    override fun onEvent(eventType: Int,params: Bundle?) {}
                })
                val preferences = (context.applicationContext as MateApp).preferences
                val request = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                    putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL,RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                    val silence = preferences.silenceMs
                    putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS,silence)
                    putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS,silence+800)
                    putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
                    putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 4)
                    if (Build.VERSION.SDK_INT >= 33) {
                        val dynamic = linkedSetOf(
                            "up", "down", "left", "right", "back", "stop reading", "show names",
                            "check battery", "what time is it", "go to sleep",
                            "open WhatsApp", "open Spotify", "open Instagram", "open NayaPay",
                            "read my notifications", "turn on flashlight", "turn off flashlight"
                        )
                        if (!preferences.privacyMode) {
                            runCatching {
                                InstalledApps(context).all().take(15).forEach { dynamic.add("open ${it.label}") }
                            }
                            MateControls.active?.explorer?.understanding?.snapshot?.value?.elements
                                ?.filter { it.actionable && it.displayName != null }
                                ?.take(12)
                                ?.forEach { dynamic.add(it.name) }
                        }
                        putStringArrayListExtra(RecognizerIntent.EXTRA_BIASING_STRINGS, ArrayList(dynamic.take(40)))
                    }
                }
                fun startListening(languages: List<String>?) {
                    if (token != generation || recognizer !== client) return
                    val preferred = preferences.language
                    val language = languages?.firstOrNull { it.equals(preferred, ignoreCase = true) }
                        ?: languages?.firstOrNull { it.substringBefore('-').equals(preferred.substringBefore('-'), ignoreCase = true) }
                        ?: preferred
                    if (languages != null && language !in languages) {
                        fail("Install an English offline speech model in Android voice settings.", 13)
                        return
                    }
                    try {
                        android.util.Log.i("MateVoice", "Android on-device recognition language: $language")
                        client.startListening(request.putExtra(RecognizerIntent.EXTRA_LANGUAGE, language))
                    } catch (_: RuntimeException) {
                        fail("Could not open the on-device microphone session.", 5)
                    }
                }
                val cached = installedLanguages
                if (Build.VERSION.SDK_INT >= 33 && cached == null) {
                    val supportRequest = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
                        .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                    client.checkRecognitionSupport(supportRequest, context.mainExecutor, object : RecognitionSupportCallback {
                        override fun onSupportResult(support: RecognitionSupport) {
                            if (token != generation || recognizer !== client) return
                            installedLanguages = support.installedOnDeviceLanguages
                            startListening(installedLanguages)
                        }

                        override fun onError(error: Int) { startListening(null) }
                    })
                } else startListening(cached)
            } catch(e: RuntimeException) { fail("Could not open the on-device microphone session.",5) }
        }
        begin()
        // Readiness has its own timeout and does not consume the command-start window.
        handler.postDelayed({ if(token==generation && timing.remaining(android.os.SystemClock.elapsedRealtime())==Long.MAX_VALUE && !timing.speechStarted) fail("Microphone did not become ready.",5) },10000)
    }
}
