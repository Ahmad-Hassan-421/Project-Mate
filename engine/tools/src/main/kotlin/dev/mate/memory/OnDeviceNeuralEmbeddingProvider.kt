package dev.mate.memory

import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Locale

/**
 * Pluggable lazy on-device neural / quantized embedding provider with strict low-RAM
 * discipline:
 * - Scans app-scoped model directories (`models/embedder/`) without bundling weights in the APK.
 * - Verifies RAM headroom before loading weights.
 * - Evicts cached weight tables on idle timeout (`90s`) or `onTrimMemory`.
 * - Falls back deterministically to [EntityExpandedHybridEmbeddingProvider] when missing or tight on RAM.
 */
class OnDeviceNeuralEmbeddingProvider(
    private val modelDirsProvider: () -> List<File>,
    private val ramHeadroomChecker: () -> Boolean,
    private val fallback: EntityExpandedHybridEmbeddingProvider,
    private val idleUnloadMs: Long = 90_000L,
    private val clockMs: () -> Long = { System.currentTimeMillis() }
) : LocalEmbeddingProvider {

    companion object {
        private const val MAGIC_QVEC = "MQEV1"
        private val candidateNames = setOf("embedder.qvec", "model.qvec", "model.onnx", "embedder.onnx", "model.bin")

        /** Encodes a compact int8-quantized token embedding table (`MQEV1`) for on-device storage & testing. */
        fun encodeQuantizedTable(dimensions: Int, tokenVectors: Map<String, FloatArray>): ByteArray {
            val baos = ByteArrayOutputStream()
            DataOutputStream(baos).use { out ->
                out.write(MAGIC_QVEC.toByteArray(Charsets.US_ASCII))
                out.writeInt(dimensions)
                out.writeInt(tokenVectors.size)
                for ((token, rawVec) in tokenVectors) {
                    val keyBytes = token.lowercase(Locale.ROOT).toByteArray(Charsets.UTF_8)
                    out.writeShort(keyBytes.size)
                    out.write(keyBytes)
                    val norm = HybridTfIdfEmbeddingProvider.normalizeL2(rawVec.copyOf(dimensions))
                    for (i in 0 until dimensions) {
                        val q = (norm[i] * 127f).toInt().coerceIn(-127, 127)
                        out.writeByte(q)
                    }
                }
            }
            return baos.toByteArray()
        }
    }

    private class LoadedQvecTable(
        val file: File,
        val dims: Int,
        val vectors: Map<String, FloatArray>
    )

    @Volatile
    private var loadedTable: LoadedQvecTable? = null

    @Volatile
    private var lastUsedMs: Long = 0L

    override val dimensions: Int
        get() = loadedTable?.dims ?: fallback.dimensions

    fun discoverModelFile(): File? {
        return modelDirsProvider().asSequence()
            .filter { it.exists() && it.isDirectory }
            .flatMap { it.listFiles()?.asSequence().orEmpty() }
            .firstOrNull { file ->
                file.isFile && file.length() > 16L &&
                    (file.name.lowercase(Locale.ROOT) in candidateNames || file.extension.lowercase(Locale.ROOT) in setOf("qvec", "onnx", "tflite"))
            }
    }

    fun isNeuralActive(): Boolean = loadedTable != null || (discoverQvecFile() != null && ramHeadroomChecker())

    fun modeLabel(): String = when {
        loadedTable != null -> "Neural On-Device (${loadedTable!!.file.name})"
        discoverModelFile() != null && !ramHeadroomChecker() -> "Hybrid Entity-Expanded Fallback (low RAM)"
        discoverQvecFile() != null -> "Neural On-Device (lazy · ${discoverQvecFile()!!.name})"
        else -> "Hybrid Entity-Expanded Fallback"
    }

    fun statusSummary(): String {
        val model = discoverModelFile()
        return when {
            loadedTable != null -> "Neural On-Device · ${loadedTable!!.file.name} loaded (${loadedTable!!.vectors.size} tokens)"
            model == null -> "Hybrid Entity-Expanded Fallback · drop embedder.qvec/.onnx in models/embedder/"
            !ramHeadroomChecker() -> "Hybrid Entity-Expanded Fallback · ${model.name} paused due to RAM pressure"
            else -> "Neural On-Device (${model.name} ready) · Fallback armed"
        }
    }

    override fun embed(text: String): FloatArray {
        unloadIfIdle()
        val table = ensureLoadedIfEligible()
        if (table != null && table.dims == fallback.dimensions) {
            lastUsedMs = clockMs()
            val neuralVec = embedWithTable(text, table)
            val hasNeuralSignal = neuralVec.any { it != 0f }
            if (hasNeuralSignal) {
                val fb = fallback.embed(text)
                val blended = FloatArray(table.dims) { i -> (0.7f * neuralVec[i]) + (0.3f * fb[i]) }
                return HybridTfIdfEmbeddingProvider.normalizeL2(blended)
            }
        }
        return fallback.embed(text)
    }

    fun unloadIfIdle(): Boolean {
        val current = loadedTable ?: return false
        if (clockMs() - lastUsedMs >= idleUnloadMs) {
            if (loadedTable === current) {
                loadedTable = null
                return true
            }
        }
        return false
    }

    fun evict(): Boolean {
        val hadLoaded = loadedTable != null
        loadedTable = null
        return hadLoaded
    }

    private fun discoverQvecFile(): File? = discoverModelFile()?.takeIf {
        it.extension.equals("qvec", ignoreCase = true) || hasQvecMagic(it)
    }

    private fun hasQvecMagic(file: File): Boolean = runCatching {
        file.inputStream().use { ins ->
            val buf = ByteArray(5)
            ins.read(buf) == 5 && buf.decodeToString() == MAGIC_QVEC
        }
    }.getOrDefault(false)

    @Synchronized
    private fun ensureLoadedIfEligible(): LoadedQvecTable? {
        if (!ramHeadroomChecker()) {
            loadedTable = null
            return null
        }
        loadedTable?.let { return it }
        val file = discoverQvecFile() ?: return null
        val parsed = runCatching { loadQvecTable(file) }.getOrNull() ?: return null
        loadedTable = parsed
        lastUsedMs = clockMs()
        return parsed
    }

    private fun loadQvecTable(file: File): LoadedQvecTable? {
        DataInputStream(file.inputStream().buffered()).use { input ->
            val header = ByteArray(5)
            input.readFully(header)
            if (header.decodeToString() != MAGIC_QVEC) return null
            val dims = input.readInt()
            val count = input.readInt()
            if (dims <= 0 || dims > 2048 || count <= 0 || count > 100_000) return null

            val vectors = HashMap<String, FloatArray>(count)
            val rawBytes = ByteArray(dims)
            for (i in 0 until count) {
                val len = input.readUnsignedShort()
                val keyBytes = ByteArray(len)
                input.readFully(keyBytes)
                input.readFully(rawBytes)
                val vec = FloatArray(dims) { d -> rawBytes[d].toFloat() / 127f }
                vectors[String(keyBytes, Charsets.UTF_8)] = HybridTfIdfEmbeddingProvider.normalizeL2(vec)
            }
            return LoadedQvecTable(file, dims, vectors)
        }
    }

    private fun embedWithTable(text: String, table: LoadedQvecTable): FloatArray {
        val out = FloatArray(table.dims)
        val tokens = SemanticQueryExpander.tokenize(text)
        var matched = 0
        for (tok in tokens) {
            val vec = table.vectors[tok] ?: continue
            for (i in out.indices) out[i] += vec[i]
            matched++
        }
        return if (matched > 0) HybridTfIdfEmbeddingProvider.normalizeL2(out) else out
    }
}
