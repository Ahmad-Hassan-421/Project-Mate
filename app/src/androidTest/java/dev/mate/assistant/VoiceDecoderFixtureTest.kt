package dev.mate.assistant

import android.os.SystemClock
import android.test.InstrumentationTestCase
import android.util.Log
import dev.mate.commands.Command
import dev.mate.commands.parse
import kotlinx.coroutines.*
import org.json.JSONArray
import org.json.JSONObject
import org.vosk.Model
import org.vosk.Recognizer
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.roundToInt
import kotlin.random.Random

@Suppress("DEPRECATION")
class VoiceDecoderFixtureTest : InstrumentationTestCase() {
    fun testBundledDecoderWithSyntheticUtterances() = runBlocking {
        val context = instrumentation.targetContext
        val modelPath = File(context.filesDir, "wake-model-v1")
        if (!File(modelPath, ".complete").isFile) {
            val owner = SupervisorJob()
            val listener = QuietWakeListener(context, CoroutineScope(owner + Dispatchers.Main.immediate))
            withContext(Dispatchers.Main) { listener.preload(); listener.close() }
            owner.complete()
            owner.join()
        }
        val source = instrumentation.context.assets
        val commands = listOf("battery" to Command.BATTERY, "time" to Command.TIME)
        Model(modelPath.absolutePath).use { model ->
            val bro = source.open("acoustic-bro.wav").use { it.readBytes() }
            val restricted = decode(model, samples(bro, 0), listOf("bro", "hey mate", "[unk]"))
            assertEquals("bro", restricted)
            for ((name, expected) in commands) {
                val sample = source.open("acoustic-$name.wav").use { it.readBytes() }
                val quiet = decode(model, samples(sample, 0))
                assertEquals("Synthetic $name: $quiet", expected, parse(quiet))
                val withNoise = decode(model, samples(sample, 110))
                Log.i("MateFixture", "Synthetic $name with added noise: ${parse(withNoise) == expected}")
            }
        }
    }

    private fun decode(model: Model, input: ShortArray, grammar: List<String>? = null): String {
        val started = SystemClock.elapsedRealtime()
        val recognizer = if (grammar == null) Recognizer(model, 16000f) else Recognizer(model, 16000f, JSONArray(grammar).toString())
        recognizer.use { decoder ->
            val padded = ShortArray(input.size + 16000)
            input.copyInto(padded, destinationOffset = 4800)
            val pieces = mutableListOf<String>()
            for (start in padded.indices step 480) {
                val chunk = padded.copyOfRange(start, (start + 480).coerceAtMost(padded.size))
                if (decoder.acceptWaveForm(chunk, chunk.size)) pieces += JSONObject(decoder.result).optString("text")
            }
            pieces += JSONObject(decoder.finalResult).optString("text")
            val result = pieces.filter(String::isNotBlank).joinToString(" ")
            Log.i("MateFixture", "Synthetic sample decoded in ${SystemClock.elapsedRealtime() - started} ms: $result")
            return result
        }
    }

    private fun samples(wav: ByteArray, noise: Int): ShortArray {
        val input = ByteBuffer.wrap(wav).order(ByteOrder.LITTLE_ENDIAN)
        val rate = input.getInt(24)
        var offset = 12
        while (offset + 8 < wav.size && String(wav, offset, 4, Charsets.US_ASCII) != "data") {
            val length = input.getInt(offset + 4)
            offset += 8 + length + (length % 2)
        }
        require(offset + 8 < wav.size && input.getShort(22).toInt() == 1 && input.getShort(34).toInt() == 16)
        val size = (input.getInt(offset + 4) / 2).coerceAtMost((wav.size - offset - 8) / 2)
        val pcm = ShortArray(size) { input.getShort(offset + 8 + it * 2) }
        val random = Random(6)
        return ShortArray((size * 16000.0 / rate).roundToInt()) { index ->
            val src = index * rate / 16000.0
            val start = src.toInt().coerceAtMost(pcm.lastIndex)
            val end = (start + 1).coerceAtMost(pcm.lastIndex)
            val value = pcm[start] + (pcm[end] - pcm[start]) * (src - start)
            (value.roundToInt() + random.nextInt(-noise, noise + 1)).coerceIn(-32768, 32767).toShort()
        }
    }
}
