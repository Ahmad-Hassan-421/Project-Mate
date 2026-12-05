package dev.mate.memory

import java.util.Locale
import kotlin.math.exp

data class MemoryRecord(
    val id: Long,
    val uuid: String,
    val type: String, // FACT | PREFERENCE | EPISODE | NOTE | LESSON
    val content: String,
    val embedding: ByteArray,
    val importanceScore: Float,
    val createdAt: Long,
    val updatedAt: Long,
    val lastAccessedAt: Long,
    val accessCount: Int,
    val originDeviceId: String,
    val privacyRedacted: Boolean
)

data class ScoredMemory(
    val record: MemoryRecord,
    val combinedScore: Double,
    val cosineSimilarity: Double,
    val recencyDecay: Double,
    val importanceWeight: Double,
    val keywordBoost: Double
)

/**
 * Layer 2 — Hybrid Vector & Entity Index.
 * CombinedScore = 0.65 * CosineSimilarity + 0.20 * RecencyDecay + 0.15 * ImportanceWeight + Entity/KeywordBoost.
 */
class LocalVectorIndex(
    private val embedder: LocalEmbeddingProvider = HybridTfIdfEmbeddingProvider()
) {
    fun embedToBytes(text: String): ByteArray =
        HybridTfIdfEmbeddingProvider.encodeVector(embedder.embed(text))

    fun rank(
        query: String,
        candidates: List<MemoryRecord>,
        topK: Int = 5,
        nowMs: Long = System.currentTimeMillis(),
        minScore: Double = 0.12,
        entityBindings: List<EntityAliasBinding> = emptyList()
    ): List<ScoredMemory> {
        if (query.isBlank() || candidates.isEmpty()) return emptyList()
        val expansion = SemanticQueryExpander.expand(query, entityBindings)
        val queryVec = if (embedder is EntityExpandedHybridEmbeddingProvider) {
            embedder.embedWithExpansion(query, entityBindings)
        } else if (expansion.expandedTokens.isEmpty()) {
            embedder.embed(query)
        } else {
            val baseVec = embedder.embed(query)
            val expVec = embedder.embed(expansion.expandedTokens.joinToString(" "))
            if (expVec.size == baseVec.size) {
                FloatArray(baseVec.size) { i -> baseVec[i] + (0.75f * expVec[i]) }
                    .let { HybridTfIdfEmbeddingProvider.normalizeL2(it) }
            } else baseVec
        }
        val queryTokens = tokenize(query)
        val expandedTokens = expansion.expandedTokens

        return candidates
            .asSequence()
            .filter { !it.privacyRedacted && it.content.isNotBlank() }
            .map { rec ->
                val vec = HybridTfIdfEmbeddingProvider.decodeVector(rec.embedding)
                val cos = if (vec.isEmpty()) {
                    HybridTfIdfEmbeddingProvider.cosineSimilarity(queryVec, embedder.embed(rec.content))
                } else {
                    HybridTfIdfEmbeddingProvider.cosineSimilarity(queryVec, vec)
                }.toDouble().coerceIn(0.0, 1.0)

                val ageDays = ((nowMs - rec.lastAccessedAt.coerceAtLeast(rec.createdAt)).coerceAtLeast(0L)) / 86_400_000.0
                val recencyDecay = exp(-ageDays / 30.0).coerceIn(0.0, 1.0)
                val importanceWeight = rec.importanceScore.toDouble().coerceIn(0.0, 1.0)

                val contentLower = rec.content.lowercase(Locale.ROOT)
                val exactHits = queryTokens.count { contentLower.contains(it) }
                val exactBoost = if (queryTokens.isNotEmpty()) {
                    (exactHits.toDouble() / queryTokens.size) * 0.15
                } else 0.0
                val expandedHits = expandedTokens.count { contentLower.contains(it) }
                val expandedBoost = if (expandedHits > 0) {
                    (expandedHits.coerceAtMost(3).toDouble() / 3.0) * 0.10
                } else 0.0
                val entityBoost = if (expansion.matchedEntityNames.any { contentLower.contains(it) }) 0.22 else 0.0
                val totalBoost = exactBoost + expandedBoost + entityBoost

                val combined = (0.65 * cos) + (0.20 * recencyDecay) + (0.15 * importanceWeight) + totalBoost
                ScoredMemory(
                    record = rec,
                    combinedScore = combined,
                    cosineSimilarity = cos,
                    recencyDecay = recencyDecay,
                    importanceWeight = importanceWeight,
                    keywordBoost = totalBoost
                )
            }
            .filter { (it.cosineSimilarity >= 0.14 || it.keywordBoost > 0.0) && (it.combinedScore >= minScore || it.keywordBoost > 0.0) }
            .sortedByDescending { it.combinedScore }
            .take(topK)
            .toList()
    }

    fun isNearDuplicate(a: MemoryRecord, b: MemoryRecord, similarityThreshold: Float = 0.92f): Boolean {
        if (a.content.trim().equals(b.content.trim(), ignoreCase = true)) return true
        val va = HybridTfIdfEmbeddingProvider.decodeVector(a.embedding)
        val vb = HybridTfIdfEmbeddingProvider.decodeVector(b.embedding)
        if (va.isEmpty() || vb.isEmpty()) return false
        return HybridTfIdfEmbeddingProvider.cosineSimilarity(va, vb) >= similarityThreshold
    }

    private fun tokenize(text: String): List<String> =
        text.lowercase(Locale.ROOT)
            .split(Regex("[^a-z0-9]+"))
            .filter { it.length >= 3 }
            .distinct()
}
