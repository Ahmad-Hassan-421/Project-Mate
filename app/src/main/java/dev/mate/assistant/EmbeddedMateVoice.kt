package dev.mate.assistant

import android.content.Context
import android.content.res.AssetManager
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.media.PlaybackParams
import android.os.Build
import android.os.SystemClock
import android.util.Log
import com.github.csukuangfj.piper.phonemize.piperPhonemizeInitialize
import com.github.csukuangfj.piper.phonemize.piperPhonemizeText
import com.k2fsa.sherpa.onnx.GenerationConfig
import com.k2fsa.sherpa.onnx.OfflineTts
import com.k2fsa.sherpa.onnx.getOfflineTtsConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File

internal class EmbeddedMateVoice(private val context: Context) {
    private val engineLock = Mutex()
    private var engine: OfflineTts? = null

    suspend fun prepare() = withContext(Dispatchers.IO) {
        engineLock.withLock {
            if (engine != null) return@withLock
            check("arm64-v8a" in Build.SUPPORTED_64_BIT_ABIS)
            val directory = File(context.noBackupFilesDir, "mate-voice-v1")
            val data = File(directory, "espeak-ng-data")
            val ready = File(directory, "ready")
            if (!ready.isFile) {
                unpack(context.assets, "espeak-ng-data", data)
                check(ready.createNewFile())
            }
            check(piperPhonemizeInitialize(data.absolutePath) >= 0) { "Unable to initialize the voice phonemizer" }
            val config = getOfflineTtsConfig(
                modelDir = "vits-piper-en_GB-southern_english_male-medium",
                modelName = "en_GB-southern_english_male-medium.onnx"
            )
            engine = OfflineTts(context.assets, config)
        }
    }

    suspend fun play(text: String, speed: Float, pitch: Float) = withContext(Dispatchers.IO) {
        engineLock.withLock {
            val synth = checkNotNull(engine)
            val result = checkNotNull(piperPhonemizeText(text, synth.lang().ifBlank { "en-gb" }))
            val sentences = try {
                Array(result.numSentences) { result.getPhonemes(it) }
            } finally {
                result.close()
            }
            ensureActive()
            val sampleRate = synth.sampleRate()
            val channel = AudioFormat.CHANNEL_OUT_MONO
            val encoding = AudioFormat.ENCODING_PCM_FLOAT
            val minimum = AudioTrack.getMinBufferSize(sampleRate, channel, encoding)
            check(minimum > 0)
            val audio = AudioTrack.Builder()
                .setAudioAttributes(AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_ASSISTANCE_ACCESSIBILITY)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
                .setAudioFormat(AudioFormat.Builder().setEncoding(encoding)
                    .setChannelMask(channel).setSampleRate(sampleRate).build())
                .setBufferSizeInBytes(maxOf(minimum, sampleRate / 5 * Float.SIZE_BYTES))
                .setTransferMode(AudioTrack.MODE_STREAM)
                .build()
            try {
                check(audio.state == AudioTrack.STATE_INITIALIZED)
                if (Build.VERSION.SDK_INT >= 31) audio.setStartThresholdInFrames(1)
                var frames = 0
                var playbackError: String? = null
                val generation = GenerationConfig(speed = speed, phonemeCodepoints = sentences)
                synth.generateWithConfigAndCallback("", generation) { samples ->
                    if (!isActive || playbackError != null) return@generateWithConfigAndCallback 0
                    if (samples.isEmpty()) return@generateWithConfigAndCallback 1
                    if (frames == 0) {
                        try {
                            audio.play()
                            if (pitch != 1f) audio.playbackParams = PlaybackParams().allowDefaults().setSpeed(1f).setPitch(pitch)
                        } catch (_: RuntimeException) {
                            playbackError = "Unable to start voice audio"
                            return@generateWithConfigAndCallback 0
                        }
                    }
                    var offset = 0
                    var progress = SystemClock.elapsedRealtime()
                    while (offset < samples.size && isActive) {
                        val count = audio.write(samples, offset, samples.size - offset, AudioTrack.WRITE_NON_BLOCKING)
                        if (count < 0) {
                            playbackError = "Unable to write voice audio"
                            break
                        }
                        if (count > 0) {
                            offset += count
                            frames += count
                            progress = SystemClock.elapsedRealtime()
                        } else {
                            if (SystemClock.elapsedRealtime() - progress >= 5000) {
                                playbackError = "Voice playback stalled"
                                break
                            }
                            Thread.sleep(8)
                        }
                    }
                    if (isActive && playbackError == null) 1 else 0
                }
                ensureActive()
                playbackError?.let { error(it) }
                check(frames > 0) { "The voice returned no audio" }
                val deadline = SystemClock.elapsedRealtime() + 5000
                while (audio.playbackHeadPosition < frames) {
                    ensureActive()
                    check(SystemClock.elapsedRealtime() < deadline) { "Voice playback did not finish" }
                    Thread.sleep(8)
                }
                Log.i("MateVoice", "Embedded voice played $frames frames at $sampleRate Hz")
            } finally {
                if (!isActive) runCatching { audio.pause(); audio.flush() }
                audio.release()
            }
        }
    }

    private fun unpack(assets: AssetManager, path: String, destination: File) {
        val entries = assets.list(path).orEmpty()
        if (entries.isEmpty()) {
            assets.open(path).use { source -> destination.outputStream().use { source.copyTo(it) } }
        } else {
            check(destination.isDirectory || destination.mkdirs())
            for (entry in entries) unpack(assets, "$path/$entry", File(destination, entry))
        }
    }

    companion object {
        const val name = "Mate · British English male"
    }
}
