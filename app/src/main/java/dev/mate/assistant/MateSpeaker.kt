package dev.mate.assistant

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.speech.tts.Voice
import android.util.Log
import dev.mate.commands.VoiceTurnPolicy
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import java.util.Locale
import java.util.UUID

class MateSpeaker(context: Context) {
    private val appContext = context.applicationContext
    private val preferences = AgentPreferences(appContext)
    private val main = Handler(Looper.getMainLooper())
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val embedded = EmbeddedMateVoice(appContext)
    private var embeddedPlayback: Job? = null
    internal var embeddedActive = false
        private set
    val voices = MutableStateFlow<List<String>>(emptyList())
    val speaking = MutableStateFlow(false)
    val available = MutableStateFlow(false)
    private var current: String? = null
    private var speakingText = ""
    private var completion: (() -> Unit)? = null
    private var waiting: Pair<String, () -> Unit>? = null
    private var engine: TextToSpeech? = null
    private var initialized = false
    private var generation = 0
    private var lastPlaybackEnd: Long? = null
    private val audioManager = appContext.getSystemService(AudioManager::class.java)
    private var focusRequest: AudioFocusRequest? = null

    private fun requestSpeechFocus() {
        if (focusRequest != null) return
        val attrs = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_ASSISTANCE_ACCESSIBILITY)
            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
            .build()
        val req = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
            .setAudioAttributes(attrs)
            .setAcceptsDelayedFocusGain(false)
            .setOnAudioFocusChangeListener {}
            .build()
        if (audioManager?.requestAudioFocus(req) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED) {
            focusRequest = req
        }
    }

    private fun abandonSpeechFocus() {
        focusRequest?.let { runCatching { audioManager?.abandonAudioFocusRequest(it) } }
        focusRequest = null
    }

    init { initialize(preferences.ttsEngine) }

    internal fun containsSpokenKeyword(keyword: String): Boolean {
        if (keyword.isBlank()) return false
        val last = keyword.last()
        return if (last.isLetterOrDigit()) {
            Regex("(?<![\\p{L}\\p{N}])${Regex.escape(keyword)}(?![\\p{L}\\p{N}])", RegexOption.IGNORE_CASE)
                .containsMatchIn(speakingText)
        } else {
            speakingText.contains(keyword, true)
        }
    }

    internal fun remainingPlaybackTail(): Long =
        VoiceTurnPolicy.remainingPlaybackTail(SystemClock.elapsedRealtime(), lastPlaybackEnd)

    private fun initialize(selection: String) {
        engine?.shutdown()
        engine = null
        initialized = false
        embeddedActive = false
        available.value = false
        voices.value = emptyList()
        val token = ++generation
        if (selection == "sherpa") {
            scope.launch {
                try {
                    embedded.prepare()
                    if (token != generation) return@launch
                    embeddedActive = true
                    initialized = true
                    refreshVoices()
                    drainWaiting()
                } catch (e: Exception) {
                    if (e is CancellationException) throw e
                    useSystemVoice(token, e)
                } catch (e: LinkageError) {
                    useSystemVoice(token, e)
                }
            }
            return
        }
        val listener = TextToSpeech.OnInitListener { code ->
            main.post {
                if (token != generation) return@post
                val client = engine ?: return@post
                initialized = true
                if (code == TextToSpeech.SUCCESS) {
                    client.setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ASSISTANCE_ACCESSIBILITY)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
                    client.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                        override fun onStart(id: String?) {}
                        override fun onDone(id: String?) { main.post { finish(id) } }
                        @Deprecated("Framework callback")
                        override fun onError(id: String?) { main.post { finish(id) } }
                    })
                    refreshVoices()
                }
                drainWaiting()
            }
        }
        engine = TextToSpeech(appContext, listener)
    }

    private fun useSystemVoice(token: Int, cause: Throwable) {
        if (token != generation) return
        Log.w("MateVoice", "Built-in voice unavailable (${cause.javaClass.simpleName}). Using Android speech.")
        initialize("system")
    }

    private fun drainWaiting() {
        val queued = waiting ?: return
        waiting = null
        speak(queued.first, queued.second)
    }

    private fun candidates(): List<Voice> {
        val locale = Locale.forLanguageTag(preferences.language)
        return engine?.voices.orEmpty().filter {
            it.locale.language == locale.language && (!preferences.offlineVoice || !it.isNetworkConnectionRequired) &&
                TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED !in it.features.orEmpty()
        }.sortedWith(compareByDescending<Voice> { it.locale == locale }
            .thenBy { it.isNetworkConnectionRequired }.thenByDescending { it.quality }.thenBy { it.name })
    }

    internal fun refreshVoices() {
        if (!initialized) return
        if (embeddedActive) {
            voices.value = listOf(EmbeddedMateVoice.name)
            available.value = true
            return
        }
        val options = candidates()
        voices.value = options.map { it.name }
        available.value = options.isNotEmpty()
    }

    internal fun changeEngine() {
        if (!speaking.value) initialize(preferences.ttsEngine)
    }

    private fun finish(id: String?) {
        if (id == null || id != current) return
        current = null
        embeddedPlayback = null
        lastPlaybackEnd = SystemClock.elapsedRealtime()
        speaking.value = false
        speakingText = ""
        abandonSpeechFocus()
        val callback = completion
        completion = null
        callback?.invoke()
    }

    fun say(text: String, done: () -> Unit = {}) {
        stop()
        if (!initialized) { waiting = text to done; return }
        speak(text, done)
    }

    private fun speak(text: String, done: () -> Unit) {
        if (text.isBlank()) { done(); return }
        requestSpeechFocus()
        if (embeddedActive) {
            speakEmbedded(text, done)
            return
        }
        val client = engine
        val options = candidates()
        val voice = options.firstOrNull { it.name == preferences.voice } ?: options.firstOrNull()
        if (client == null || voice == null || client.setVoice(voice) != TextToSpeech.SUCCESS) {
            available.value = false
            abandonSpeechFocus()
            done()
            return
        }
        client.setSpeechRate(preferences.speed)
        client.setPitch(preferences.pitch)
        val id = UUID.randomUUID().toString()
        current = id
        completion = done
        speaking.value = true
        speakingText = text
        val chunks = chunks(text, TextToSpeech.getMaxSpeechInputLength() - 100)
        for ((index, chunk) in chunks.withIndex()) {
            val utterance = if (index == chunks.lastIndex) id else "$id-$index"
            if (client.speak(chunk, if (index == 0) TextToSpeech.QUEUE_FLUSH else TextToSpeech.QUEUE_ADD, null, utterance) == TextToSpeech.ERROR) {
                client.stop()
                finish(id)
                break
            }
        }
        val timeout = (text.length * 100L / preferences.speed).toLong().coerceIn(15000, 240000)
        main.postDelayed({ if (current == id) { client.stop(); finish(id) } }, timeout)
    }

    private fun speakEmbedded(text: String, done: () -> Unit) {
        val id = UUID.randomUUID().toString()
        current = id
        completion = done
        speaking.value = true
        speakingText = text
        val speed = preferences.speed
        val pitch = preferences.pitch
        val token = generation
        embeddedPlayback = scope.launch {
            try {
                for (chunk in chunks(text, 480)) embedded.play(chunk, speed, pitch)
                finish(id)
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                retryWithSystemVoice(id, text, done, token, e)
            } catch (e: LinkageError) {
                retryWithSystemVoice(id, text, done, token, e)
            }
        }
    }

    private fun retryWithSystemVoice(id: String, text: String, done: () -> Unit, token: Int, cause: Throwable) {
        if (current != id) return
        stop()
        waiting = text to done
        useSystemVoice(token, cause)
    }

    private fun chunks(text: String, limit: Int): List<String> {
        val chunks = mutableListOf<String>()
        var remaining = text
        while (remaining.length > limit) {
            val cut = remaining.lastIndexOf(' ', limit).takeIf { it > limit / 2 } ?: limit
            chunks.add(remaining.substring(0, cut))
            remaining = remaining.substring(cut).trimStart()
        }
        chunks.add(remaining)
        return chunks
    }

    fun stop() {
        if (speaking.value) lastPlaybackEnd = SystemClock.elapsedRealtime()
        embeddedPlayback?.cancel()
        embeddedPlayback = null
        waiting = null
        current = null
        completion = null
        speaking.value = false
        speakingText = ""
        abandonSpeechFocus()
        engine?.stop()
    }
}
