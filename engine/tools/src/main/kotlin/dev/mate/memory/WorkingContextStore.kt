package dev.mate.memory

import dev.mate.commands.SessionMemory
import java.util.Locale

data class WorkingObservation(
    val toolId: String,
    val summary: String,
    val timestampMs: Long
)

/**
 * Layer 1 — Working Memory.
 * Tracks active thread context, last 5 tool observations, active screen package/summary,
 * and multi-turn pronoun/coreference resolution ("message him back", "remind me about that").
 */
class WorkingContextStore(
    val session: SessionMemory = SessionMemory(),
    private val maxObservations: Int = 5,
    private val ttlMs: Long = 300_000L
) {
    @Volatile var activeThreadId: String = ""
        private set
    @Volatile var activePackage: String = ""
        private set
    @Volatile var activeScreenSummary: String = ""
        private set
    @Volatile var lastTopicText: String? = null
        private set
    @Volatile var lastTopicAt: Long = 0L
        private set

    private val observations = ArrayDeque<WorkingObservation>(maxObservations)

    @Synchronized
    fun switchThread(threadId: String) {
        if (activeThreadId != threadId) {
            clear()
            activeThreadId = threadId
        }
    }

    @Synchronized
    fun clear() {
        session.clear()
        observations.clear()
        activePackage = ""
        activeScreenSummary = ""
        lastTopicText = null
        lastTopicAt = 0L
    }

    @Synchronized
    fun updateScreen(pkg: String, summary: String = "") {
        activePackage = pkg
        if (summary.isNotBlank()) activeScreenSummary = summary.take(240)
    }

    @Synchronized
    fun recordObservation(toolId: String, summary: String, nowMs: Long = System.currentTimeMillis()) {
        if (summary.isBlank()) return
        if (observations.size >= maxObservations) observations.removeFirst()
        observations.addLast(WorkingObservation(toolId, summary.take(180), nowMs))
        lastTopicText = summary.take(120)
        lastTopicAt = nowMs
    }

    @Synchronized
    fun recordTopic(topic: String, nowMs: Long = System.currentTimeMillis()) {
        if (topic.isNotBlank()) {
            lastTopicText = topic.take(120)
            lastTopicAt = nowMs
        }
    }

    @Synchronized
    fun recentObservations(): List<WorkingObservation> = observations.toList()

    @Synchronized
    fun resolveCoreference(raw: String, nowMs: Long = System.currentTimeMillis()): String {
        var resolved = raw
        val contact = session.lastContact
        if (!contact.isNullOrBlank() && nowMs - session.updatedAt <= ttlMs) {
            resolved = resolved.replace(
                Regex("^(message|text|whatsapp|reply to|call)\\s+(him|her|them)(?:\\s+back)?\\b", RegexOption.IGNORE_CASE)
            ) { m ->
                val verb = m.groupValues[1].lowercase(Locale.ROOT)
                if (verb == "reply to") "reply to $contact" else "$verb $contact"
            }
        }
        resolved = session.resolveCoreference(resolved, nowMs)
        val topic = lastTopicText
        if (!topic.isNullOrBlank() && nowMs - lastTopicAt <= ttlMs) {
            resolved = resolved.replace(
                Regex("^remind me(?:\\s+about)?\\s+(that|it)\\b", RegexOption.IGNORE_CASE)
            ) { "remind me to $topic" }
            resolved = resolved.replace(
                Regex("^(?:take a note|note)\\s+(?:of\\s+)?(that|it)$", RegexOption.IGNORE_CASE)
            ) { "take a note $topic" }
        }
        return resolved
    }
}
