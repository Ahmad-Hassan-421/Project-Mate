package dev.mate.memory

import java.util.Locale

data class EntityAliasBinding(
    val primaryName: String,
    val aliases: Set<String> = emptySet(),
    val kind: String = "ENTITY"
)

data class ExpandedQuery(
    val originalQuery: String,
    val expandedTokens: List<String>,
    val weightedTextForEmbedding: String,
    val matchedEntityNames: List<String> = emptyList()
)

/**
 * Expands user recall queries with offline domain synonyms, [EntityAliasBinding] relations,
 * and app nicknames so natural language references ("mom", "hospital", "music") match
 * concrete stored entities ("Mama G", "clinic appointment", "Spotify") cleanly.
 */
object SemanticQueryExpander {

    private val synonymGroups: List<Set<String>> = listOf(
        setOf("doctor", "clinic", "hospital", "appointment", "dentist", "pharmacy", "medicine", "tablets", "pills", "prescription", "checkup", "medical"),
        setOf("pay", "payment", "invoice", "bill", "electricity", "rent", "debt", "transfer", "fee", "salary"),
        setOf("mom", "mother", "mama", "mum"),
        setOf("dad", "father", "papa", "aba"),
        setOf("bro", "brother", "bhai"),
        setOf("sis", "sister", "baji"),
        setOf("study", "exam", "test", "quiz", "homework", "assignment", "project", "university", "college"),
        setOf("meeting", "schedule", "appointment", "deadline", "calendar", "session"),
        setOf("call", "phone", "ring", "dial", "missed"),
        setOf("message", "text", "chat", "sms", "whatsapp", "reply", "email"),
        setOf("flight", "ticket", "train", "bus", "taxi", "trip", "airport", "hotel", "booking"),
        setOf("music", "song", "audio", "playlist", "spotify", "track")
    )

    private val tokenToSynonyms: Map<String, Set<String>> by lazy {
        val map = HashMap<String, MutableSet<String>>()
        for (group in synonymGroups) {
            for (word in group) {
                val set = map.getOrPut(word) { LinkedHashSet() }
                group.filter { it != word }.forEach { set += it }
            }
        }
        map
    }

    fun expand(query: String, bindings: List<EntityAliasBinding> = emptyList()): ExpandedQuery {
        val clean = query.trim()
        val lower = clean.lowercase(Locale.ROOT)
        val baseTokens = tokenize(lower)
        val additions = LinkedHashSet<String>()
        val entityMatches = LinkedHashSet<String>()

        // 1. Expand offline domain synonyms
        for (tok in baseTokens) {
            tokenToSynonyms[tok]?.let { syns -> additions.addAll(syns) }
        }

        // 2. Expand entity bindings & app nicknames bi-directionally
        for (binding in bindings) {
            val primaryLower = binding.primaryName.trim().lowercase(Locale.ROOT)
            val aliasLowers = binding.aliases.map { it.trim().lowercase(Locale.ROOT) }.filter { it.isNotBlank() }
            if (primaryLower.isBlank() && aliasLowers.isEmpty()) continue

            val matchesPrimary = primaryLower.isNotBlank() &&
                (lower.contains(primaryLower) || tokenize(primaryLower).any { it in baseTokens })
            val matchesAlias = aliasLowers.any { al ->
                lower.contains(al) || tokenize(al).any { it in baseTokens }
            }

            if (matchesAlias && primaryLower.isNotBlank()) {
                entityMatches += primaryLower
                additions += primaryLower
                additions.addAll(tokenize(primaryLower))
            }
            if (matchesPrimary) {
                if (primaryLower.isNotBlank()) entityMatches += primaryLower
                aliasLowers.forEach { al ->
                    additions += al
                    additions.addAll(tokenize(al))
                }
            }
        }

        baseTokens.forEach { additions.remove(it) }
        val expandedList = additions.filter { it.length >= 2 }.take(24)
        val weightedText = if (expandedList.isEmpty()) clean else "$clean ${expandedList.joinToString(" ")}"
        return ExpandedQuery(
            originalQuery = clean,
            expandedTokens = expandedList,
            weightedTextForEmbedding = weightedText,
            matchedEntityNames = entityMatches.toList()
        )
    }

    fun tokenize(text: String): List<String> =
        text.lowercase(Locale.ROOT)
            .split(Regex("[^a-z0-9]+"))
            .filter { it.length >= 2 }
            .distinct()
}

/**
 * Combines base [LocalEmbeddingProvider] with weighted (0.75x) entity/synonym expansion vectors.
 */
class EntityExpandedHybridEmbeddingProvider(
    private val delegate: LocalEmbeddingProvider = HybridTfIdfEmbeddingProvider(),
    private val bindingsProvider: () -> List<EntityAliasBinding> = { emptyList() }
) : LocalEmbeddingProvider {
    override val dimensions: Int get() = delegate.dimensions

    override fun embed(text: String): FloatArray = embedWithExpansion(text, emptyList())

    fun embedWithExpansion(text: String, extraBindings: List<EntityAliasBinding> = emptyList()): FloatArray {
        val baseVec = delegate.embed(text)
        val bindings = (bindingsProvider() + extraBindings).distinct()
        val expanded = SemanticQueryExpander.expand(text, bindings)
        if (expanded.expandedTokens.isEmpty()) return baseVec

        val expVec = delegate.embed(expanded.expandedTokens.joinToString(" "))
        if (expVec.size != baseVec.size) return baseVec
        val merged = FloatArray(baseVec.size)
        for (i in merged.indices) {
            merged[i] = baseVec[i] + (0.75f * expVec[i])
        }
        return HybridTfIdfEmbeddingProvider.normalizeL2(merged)
    }
}
