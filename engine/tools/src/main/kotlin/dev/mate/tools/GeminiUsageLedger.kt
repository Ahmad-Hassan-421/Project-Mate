package dev.mate.tools

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

data class GeminiUsageSummary(
    val localCommands: Long = 0,
    val assistedCommands: Long = 0,
    val interpretations: Long = 0,
    val clarifications: Long = 0,
    val failedRequests: Long = 0,
    val lastModel: String = "",
    val latencyMs: Long? = null,
    val inputTokens: Long? = null,
    val outputTokens: Long? = null,
    val thinkingTokens: Long? = null,
    val lastSuccessfulConnectionMs: Long = 0,
    val budgetDay: String = "",
    val attempts: Int = 0
) {
    fun encode() = JsonCodec.encode(mapOf(
        "local" to localCommands, "assisted" to assistedCommands, "interpretations" to interpretations,
        "clarifications" to clarifications, "failed" to failedRequests, "model" to lastModel,
        "latencyMs" to latencyMs, "inputTokens" to inputTokens, "outputTokens" to outputTokens, "thinkingTokens" to thinkingTokens,
        "lastConnection" to lastSuccessfulConnectionMs, "budgetDay" to budgetDay, "attempts" to attempts
    ))

    companion object {
        fun decode(data: String): GeminiUsageSummary {
            val fields = JsonCodec.parseStrictObject(data).getOrNull() ?: return GeminiUsageSummary()
            fun count(key: String) = (fields[key] as? Long)?.takeIf { it >= 0L }
            val model = (fields["model"] as? String)?.takeIf { label -> label.length <= 80 &&
                GeminiModel.entries.any { label == it.id || label.startsWith("${it.id}-") } && label.all { it.isLetterOrDigit() || it in ".-_" } }.orEmpty()
            return GeminiUsageSummary(count("local") ?: 0, count("assisted") ?: 0, count("interpretations") ?: 0,
                count("clarifications") ?: 0, count("failed") ?: 0, model, count("latencyMs"), count("inputTokens"),
                count("outputTokens"), count("thinkingTokens"), count("lastConnection") ?: 0,
                (fields["budgetDay"] as? String)?.takeIf { it.length <= 16 }.orEmpty(),
                count("attempts")?.coerceAtMost(100L)?.toInt() ?: 0)
        }
    }
}

/** Counts only local metadata and reserves a durable slot before a provider request. */
class GeminiUsageLedger(
    initial: GeminiUsageSummary,
    private val day: () -> String,
    private val persist: (GeminiUsageSummary, durable: Boolean) -> Boolean
) {
    private val state = MutableStateFlow(initial)
    val summary = state.asStateFlow()

    @Synchronized
    fun reserve(limit: Int): Boolean {
        val current = state.value
        val today = day()
        val attempts = current.attempts.takeIf { current.budgetDay == today } ?: 0
        if (attempts >= limit.coerceIn(1, 100)) return false
        val updated = current.copy(budgetDay = today, attempts = attempts + 1)
        if (!persist(updated, true)) return false
        state.value = updated
        return true
    }

    fun attemptsToday(stats: GeminiUsageSummary = state.value): Int = stats.attempts.takeIf { stats.budgetDay == day() } ?: 0

    fun localCommand() = update { copy(localCommands = localCommands.plusOne()) }

    fun route(result: GeminiRoute) = when (result) {
        is GeminiRoute.Review -> update { copy(assistedCommands = assistedCommands.plusOne(), interpretations = interpretations.plusOne()) }
        is GeminiRoute.Clarify -> update { copy(assistedCommands = assistedCommands.plusOne(), clarifications = clarifications.plusOne()) }
        else -> Unit
    }

    fun native(result: GeminiRequestEvidence) {
        if (result.failure in unattempted) return
        update {
            if (result.failure != null) copy(failedRequests = failedRequests.plusOne(), latencyMs = result.elapsedMs)
            else copy(lastModel = result.modelVersion ?: result.model.id, latencyMs = result.elapsedMs,
                inputTokens = result.usage?.inputTokens, outputTokens = result.usage?.outputTokens, thinkingTokens = result.usage?.thinkingTokens)
        }
    }

    fun verifiedConnection(nowMs: Long) = update { copy(lastSuccessfulConnectionMs = nowMs) }

    @Synchronized
    private fun update(change: GeminiUsageSummary.() -> GeminiUsageSummary) {
        val next = state.value.change()
        persist(next, false)
        state.value = next
    }

    private fun Long.plusOne() = coerceAtMost(Long.MAX_VALUE - 1) + 1

    private val unattempted = setOf(GeminiFailure.DISABLED, GeminiFailure.KEY_MISSING, GeminiFailure.KEY_UNAVAILABLE, GeminiFailure.USAGE_LIMIT)
}
