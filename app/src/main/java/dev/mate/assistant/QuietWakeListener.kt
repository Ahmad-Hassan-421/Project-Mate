package dev.mate.assistant

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import android.os.SystemClock
import dev.mate.commands.AgentCommand
import dev.mate.commands.AgentParser
import dev.mate.commands.Command
import dev.mate.commands.parse
import dev.mate.commands.wakeCommand
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONArray
import org.json.JSONObject
import org.vosk.Model
import org.vosk.Recognizer
import java.io.File
import kotlin.math.sqrt

internal enum class CaptureMode { Wake, Command, Interrupt, Barge }

/** One PCM stream per active window. A successor waits for the previous AudioRecord to release. */
internal class QuietWakeListener(private val context: Context, private val scope: CoroutineScope) {
    private var modelLoading: Deferred<Model>? = null
    private var recording: Job? = null
    private var generation = 0
    private val microphoneLock = Mutex()

    fun preload() {
        if (modelLoading == null) modelLoading = scope.async(Dispatchers.IO) {
            val directory = File(context.filesDir, "wake-model-v1")
            val complete = File(directory, ".complete")
            if (!complete.exists()) {
                copyAsset("wake-model", directory)
                complete.writeText("1")
            }
            Model(directory.absolutePath)
        }
    }

    @SuppressLint("MissingPermission")
    fun start(mode: CaptureMode, ready: () -> Unit, result: (String, List<String>) -> Unit,
        failure: (String, Int) -> Unit, timeoutMs: Long = 10_000, silenceMs: Long = 1200,
        partial: (String) -> Unit = {}, stage: (String) -> Unit = {}, allowed: (String) -> Boolean = { true },
        acceptCommand: (String, List<String>) -> Boolean = { _, _ -> true }) {
        stop()
        val previous = recording
        val token = generation
        preload()
        val pending = checkNotNull(modelLoading)
        recording = scope.launch(Dispatchers.IO) {
            previous?.join()
            val outcome = try {
                microphoneLock.withLock {
                    capture(pending.await(), mode, timeoutMs, silenceMs, ready, partial, stage, allowed, acceptCommand)
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                Failure("Could not open the local microphone.", 5)
            }
            withContext(Dispatchers.Main.immediate) {
                if (token != generation) return@withContext
                when (outcome) {
                    is Heard -> result(outcome.text, outcome.alternatives)
                    is Failure -> failure(outcome.message, outcome.code)
                }
            }
        }
    }

    private sealed interface Outcome
    private data class Heard(val text: String, val alternatives: List<String> = emptyList()) : Outcome
    private data class Failure(val message: String, val code: Int) : Outcome

    @SuppressLint("MissingPermission")
    private suspend fun capture(model: Model, mode: CaptureMode, timeoutMs: Long, silenceMs: Long,
        ready: () -> Unit, partial: (String) -> Unit, stage: (String) -> Unit, allowed: (String) -> Boolean,
        acceptCommand: (String, List<String>) -> Boolean): Outcome {
        val rate = 16000
        val duplex = mode == CaptureMode.Barge
        val source = if (duplex) MediaRecorder.AudioSource.VOICE_COMMUNICATION else MediaRecorder.AudioSource.VOICE_RECOGNITION
        val minimum = AudioRecord.getMinBufferSize(rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        check(minimum > 0)
        val microphone = AudioRecord(source, rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, minimum.coerceAtLeast(3200))
        var echo: AcousticEchoCanceler? = null
        try {
            check(microphone.state == AudioRecord.STATE_INITIALIZED)
            if (duplex) {
                if (!AcousticEchoCanceler.isAvailable()) return Failure("Echo cancellation unavailable.", 5)
                echo = AcousticEchoCanceler.create(microphone.audioSessionId) ?: return Failure("Echo cancellation unavailable.", 5)
                check(echo.setEnabled(true) == android.media.audiofx.AudioEffect.SUCCESS)
            }
            val grammar = if (mode == CaptureMode.Interrupt) JSONArray(listOf("stop", "stop reading", "go to sleep", "bro", "hey mate", "[unk]")).toString() else null
            val recognizer = if (grammar == null) Recognizer(model, rate.toFloat()) else Recognizer(model, rate.toFloat(), grammar)
            val limited = when (mode) {
                CaptureMode.Wake, CaptureMode.Barge -> listOf("bro", "hey mate")
                CaptureMode.Command -> listOf("up", "down", "left", "right", "back", "stop", "sleep", "search",
                    "enter", "type", "read", "show names", "hide names", "check battery", "battery level",
                    "what time is it", "what time it is", "tell me the time", "what is the time", "today's date", "what day is it")
                CaptureMode.Interrupt -> emptyList()
            }.takeIf { it.isNotEmpty() }?.let { Recognizer(model, rate.toFloat(), JSONArray(it + "[unk]").toString()) }
            limited.use { secondary ->
            secondary?.setWords(true)
            recognizer.use { decoder ->
                decoder.setWords(true)
                if (mode == CaptureMode.Command) decoder.setMaxAlternatives(3)
                val samples = ShortArray(480)
                microphone.startRecording()
                check(microphone.recordingState == AudioRecord.RECORDSTATE_RECORDING)
                val openedAt = SystemClock.elapsedRealtime()
                var windowStart = openedAt
                var rejectedRetryUsed = false
                withContext(Dispatchers.Main.immediate) { ready() }
                var firstSpeech = 0L
                var lastLoud = 0L
                var lastPartialAt = 0L
                var lastPartial = ""
                var ambient = 65.0
                var limitedResult: JSONObject? = null
                var limitedAt = 0L
                while (currentCoroutineContext().isActive) {
                    val count = microphone.read(samples, 0, samples.size)
                    check(count >= 0)
                    if (count == 0) continue
                    val now = SystemClock.elapsedRealtime()
                    if (mode == CaptureMode.Command) {
                        val rms = sqrt((0 until count).sumOf { samples[it].toDouble() * samples[it] } / count)
                        if (rms > maxOf(125.0, ambient * 3.0)) {
                            lastLoud = now
                        } else if (firstSpeech == 0L) ambient = .95 * ambient + .05 * rms
                    }
                    val limitedEndpoint = secondary?.acceptWaveForm(samples, count) == true
                    if (limitedEndpoint) {
                        limitedResult = JSONObject(checkNotNull(secondary).result)
                        limitedAt = now
                    }
                    val endpoint = decoder.acceptWaveForm(samples, count)
                    if (limitedEndpoint && !endpoint && mode in setOf(CaptureMode.Wake, CaptureMode.Barge)) {
                        val restricted = checkNotNull(limitedResult)
                        val keyword = restricted.optString("text")
                        val partialText = JSONObject(decoder.partialResult).optString("partial")
                        if (keyword in setOf("bro", "hey mate") && confident(restricted, .83) &&
                            partialText.split(' ').size <= 2 && withContext(Dispatchers.Main.immediate) { allowed(keyword) })
                            return Heard(keyword)
                    }
                    if (!endpoint && mode == CaptureMode.Command && now - lastPartialAt >= 100) {
                        lastPartialAt = now
                        val text = JSONObject(decoder.partialResult).optString("partial")
                        if (text.isNotBlank() && text != lastPartial) {
                            if (firstSpeech == 0L) {
                                firstSpeech = now
                                withContext(Dispatchers.Main.immediate) { stage("First transcript · ${now - openedAt} ms after ready") }
                            }
                            lastPartial = text
                            withContext(Dispatchers.Main.immediate) { partial(text) }
                        }
                    }
                    val forcedEnd = mode == CaptureMode.Command && firstSpeech != 0L &&
                        ((lastLoud != 0L && now - lastLoud >= silenceMs) || now - firstSpeech >= 60_000)
                    if (endpoint || forcedEnd) {
                        val json = JSONObject(if (forcedEnd) decoder.finalResult else decoder.result)
                        if (forcedEnd && secondary != null) {
                            limitedResult = JSONObject(secondary.finalResult)
                            limitedAt = now
                        }
                        val alternate = limitedResult?.takeIf { now - limitedAt < 700 }?.let { restricted ->
                            restricted.optString("text").takeIf { "[unk]" !in it && confident(restricted, .83) }
                        }
                        if (mode == CaptureMode.Command) {
                            val choices = json.optJSONArray("alternatives")
                            val transcripts = if (choices == null) listOf(json.optString("text"))
                                else (0 until choices.length()).map { choices.getJSONObject(it).optString("text") }
                            val words = transcripts.filter(String::isNotBlank)
                            val main = words.firstOrNull()
                            val short = alternate?.takeIf {
                                if (main == null) true else {
                                    val parsed = AgentParser.parse(main)
                                    val fact = parse(it) in setOf(Command.BATTERY, Command.TIME, Command.DATE)
                                    val incomplete = (parsed is AgentCommand.Search && parsed.query == null) ||
                                        (parsed is AgentCommand.Gemini && parsed.query == null)
                                    val limit = if (fact) it.split(' ').size + 1 else 2
                                    (parsed is AgentCommand.Unknown || (fact && incomplete)) && main.split(' ').size <= limit
                                }
                            }
                            if (short != null || words.isNotEmpty()) {
                                withContext(Dispatchers.Main.immediate) {
                                    stage(if (lastLoud == 0L) "Final transcript" else "Final transcript · ${now - lastLoud} ms after last detected sound")
                                }
                                val primary = short ?: words.first()
                                val alternatives = if (short == null) words.drop(1) else emptyList()
                                if (withContext(Dispatchers.Main.immediate) { acceptCommand(primary, alternatives) })
                                    return Heard(primary, alternatives)
                            }
                            if (forcedEnd) { decoder.reset(); secondary?.reset() }
                            if (!rejectedRetryUsed) {
                                rejectedRetryUsed = true
                                windowStart = now
                            }
                            firstSpeech = 0L
                            lastLoud = 0L
                            lastPartial = ""
                            limitedResult = null
                        } else {
                            val phrase = json.optString("text").trim()
                            val interruption = phrase in setOf("stop", "stop reading", "go to sleep")
                            val isWake = wakeCommand(phrase) != null && "[unk]" !in phrase
                            val eligible = when (mode) {
                                CaptureMode.Wake -> isWake
                                CaptureMode.Barge -> isWake || interruption
                                CaptureMode.Interrupt -> interruption
                                else -> false
                            }
                            val candidate = when {
                                eligible && confident(json, if (mode == CaptureMode.Wake) .87 else .80) -> phrase
                                isWake && confidentPrefix(json, phrase) -> {
                                    val order = wakeCommand(phrase).orEmpty()
                                    val parsed = AgentParser.parse(order)
                                    if (parsed !is AgentCommand.Unknown && parsed !is AgentCommand.Communicate &&
                                        confident(json, .68)) phrase
                                    else if (phrase.startsWith("hey mate")) "hey mate" else "bro"
                                }
                                else -> alternate?.takeIf { it in setOf("bro", "hey mate") && phrase.split(' ').size <= 2 }
                            }
                            if (candidate != null && withContext(Dispatchers.Main.immediate) { allowed(candidate) })
                                return Heard(candidate)
                        }
                    }
                    if (mode == CaptureMode.Command && firstSpeech == 0L && now - windowStart >= timeoutMs &&
                        (lastLoud == 0L || now - lastLoud > 500 || now - windowStart >= timeoutMs + 1500))
                        return Failure("Command window ended.", 6)
                }
                throw CancellationException()
            }
            }
        } finally {
            echo?.release()
            runCatching { microphone.stop() }
            microphone.release()
        }
    }

    private fun confidentPrefix(result: JSONObject, phrase: String): Boolean {
        val words = result.optJSONArray("result") ?: return false
        val count = if (phrase.startsWith("hey mate")) 2 else 1
        return words.length() >= count && (0 until count).all { words.getJSONObject(it).optDouble("conf") >= .87 }
    }

    private fun confident(result: JSONObject, threshold: Double): Boolean {
        val words = result.optJSONArray("result") ?: return false
        return words.length() > 0 && (0 until words.length()).all { words.getJSONObject(it).optDouble("conf") >= threshold }
    }

    fun stop() {
        generation++
        recording?.cancel()
    }

    suspend fun awaitStopped() { recording?.join(); microphoneLock.withLock {} }

    private fun copyAsset(asset: String, output: File) {
        val children = context.assets.list(asset).orEmpty()
        if (children.isEmpty()) {
            output.parentFile?.mkdirs()
            context.assets.open(asset).use { input -> output.outputStream().use { input.copyTo(it) } }
        } else {
            output.mkdirs()
            children.forEach { copyAsset("$asset/$it", File(output, it)) }
        }
    }

    fun close() {
        stop()
        val pending = modelLoading
        val previous = recording
        scope.launch {
            previous?.join()
            microphoneLock.withLock { runCatching { pending?.await()?.close() } }
        }
    }
}
