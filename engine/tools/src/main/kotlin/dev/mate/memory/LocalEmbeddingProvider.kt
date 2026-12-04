package dev.mate.memory

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Locale
import kotlin.math.abs
import kotlin.math.sqrt

/**
 * Pluggable embedding interface for Layer 2 semantic vector memory.
 */
interface LocalEmbeddingProvider {
    val dimensions: Int
    fun embed(text: String): FloatArray
}

/**
 * Zero-dependency deterministic on-device embedder combining weighted word unigrams,
 * word bigrams, and character 3-grams/4-grams into an L2-normalized Float32 vector.
 * Works with zero external model binaries and low RAM (< 1 KB per call).
 */
class HybridTfIdfEmbeddingProvider(override val dimensions: Int = 256) : LocalEmbeddingProvider {
    private val stopWords = setOf(
        "the", "a", "an", "is", "are", "was", "were", "to", "of", "in", "on", "at",
        "for", "and", "or", "with", "that", "this", "it", "my", "me", "i", "you", "what"
    )

    override fun embed(text: String): FloatArray {
        val vec = FloatArray(dimensions)
        val normalized = text.lowercase(Locale.ROOT)
            .replace(Regex("[^a-z0-9\\s]"), " ")
            .trim()
        if (normalized.isEmpty()) return vec

        val allWords = normalized.split(Regex("\\s+")).filter { it.isNotBlank() }
        val words = allWords.filterNot { it in stopWords }.ifEmpty { allWords }
        for (word in words) {
            val weight = 1.6f
            addFeature(vec, "w:$word", weight)
            if (word.length >= 3) {
                val padded = "^$word$"
                for (i in 0..padded.length - 3) {
                    addFeature(vec, "c3:${padded.substring(i, i + 3)}", 0.55f)
                }
                if (padded.length >= 4) {
                    for (i in 0..padded.length - 4) {
                        addFeature(vec, "c4:${padded.substring(i, i + 4)}", 0.45f)
                    }
                }
            }
        }
        for (i in 0 until words.size - 1) {
            addFeature(vec, "bi:${words[i]}_${words[i + 1]}", 1.2f)
        }
        return normalizeL2(vec)
    }

    private fun addFeature(vec: FloatArray, feature: String, weight: Float) {
        val h = fnv1a32(feature)
        val idx = abs(h) % dimensions
        val sign = if ((h ushr 31) == 0) 1f else -1f
        vec[idx] += sign * weight
    }

    private fun fnv1a32(s: String): Int {
        var hash = -2128831035
        for (ch in s) {
            hash = hash xor ch.code
            hash *= 16777619
        }
        return hash
    }

    companion object {
        fun normalizeL2(vec: FloatArray): FloatArray {
            var sumSq = 0.0
            for (v in vec) sumSq += v * v
            if (sumSq <= 1e-12) return vec
            val inv = (1.0 / sqrt(sumSq)).toFloat()
            for (i in vec.indices) vec[i] *= inv
            return vec
        }

        fun encodeVector(vec: FloatArray): ByteArray {
            val buf = ByteBuffer.allocate(vec.size * 4).order(ByteOrder.LITTLE_ENDIAN)
            for (v in vec) buf.putFloat(v)
            return buf.array()
        }

        fun decodeVector(bytes: ByteArray): FloatArray {
            if (bytes.isEmpty() || bytes.size % 4 != 0) return FloatArray(0)
            val buf = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
            val out = FloatArray(bytes.size / 4)
            for (i in out.indices) out[i] = buf.float
            return out
        }

        fun cosineSimilarity(a: FloatArray, b: FloatArray): Float {
            if (a.isEmpty() || a.size != b.size) return 0f
            var dot = 0.0
            var na = 0.0
            var nb = 0.0
            for (i in a.indices) {
                dot += a[i] * b[i]
                na += a[i] * a[i]
                nb += b[i] * b[i]
            }
            if (na <= 1e-12 || nb <= 1e-12) return 0f
            return (dot / (sqrt(na) * sqrt(nb))).toFloat().coerceIn(-1f, 1f)
        }
    }
}
