package dev.mate.tools

import java.util.Locale

data class LlmMessage(
    val role: String, // "system" | "user" | "assistant"
    val content: String
)

data class LlmCompletionRequest(
    val messages: List<LlmMessage>,
    val maxTokens: Int = 384,
    val temperature: Float = 0.1f,
    val stopSequences: List<String> = emptyList()
)

interface LlmInferenceProvider {
    val id: String
    val displayName: String
    val isAvailable: Boolean
    suspend fun generate(request: LlmCompletionRequest): Result<String>
    fun release() {}
}

/**
 * Deterministic structured ReAct planner used automatically when no local SLM binary
 * is installed or when available RAM is below the safety threshold.
 */
class HeuristicFallbackProvider : LlmInferenceProvider {
    override val id: String = "heuristic-fallback"
    override val displayName: String = "Auton Heuristic Planner"
    override val isAvailable: Boolean = true

    override suspend fun generate(request: LlmCompletionRequest): Result<String> {
        val lastUser = request.messages.lastOrNull { it.role == "user" }?.content.orEmpty()
        val query = extractMarker(lastUser, "USER_QUERY:") ?: lastUser
        val availableIds = extractToolIds(request.messages.joinToString("\n") { it.content })
        val observations = request.messages
            .filter { it.role == "user" && it.content.contains("OBSERVATION:") }
            .mapNotNull { extractMarker(it.content, "OBSERVATION:") }

        // If we already executed at least one tool and got a clear observation, finalize cleanly.
        if (observations.isNotEmpty()) {
            val latest = observations.last()
            val priorAttemptedTools = request.messages
                .filter { it.role == "assistant" }
                .mapNotNull { JsonCodec.parseObject(it.content).getOrNull()?.get("tool")?.toString() }
            // If latest observation failed and there's a secondary capability hint, only finalize if no obvious fallback.
            if (latest.startsWith("SUCCESS:") || observations.size >= 2 || priorAttemptedTools.size >= 2) {
                val cleanText = latest
                    .removePrefix("SUCCESS:")
                    .removePrefix("FAILED:")
                    .trim()
                return Result.success(
                    JsonCodec.encode(
                        mapOf(
                            "thought" to "Tool execution produced an observation; delivering final response.",
                            "action" to "final_response",
                            "response" to cleanText.ifBlank { "Done." }
                        )
                    )
                )
            }
        }

        val q = query.trim().lowercase(Locale.ROOT)
        // Heuristic intent -> tool mapping for indirect / conversational utterances
        val pick: Triple<String, Map<String, Any?>, String>? = when {
            (q.contains("dark") || q.contains("torch") || q.contains("flashlight") || q.contains("light on")) &&
                !q.contains("off") && "device.flashlight" in availableIds ->
                Triple("device.flashlight", mapOf("action" to "on"), "User wants light; turning on flashlight via native API.")
            (q.contains("light off") || q.contains("flashlight off") || q.contains("torch off")) &&
                "device.flashlight" in availableIds ->
                Triple("device.flashlight", mapOf("action" to "off"), "Turning off flashlight via native API.")
            (q.contains("battery") || q.contains("charge") || q.contains("power level")) &&
                "facts.device_info" in availableIds ->
                Triple("facts.device_info", mapOf("fact" to "battery"), "Checking device battery natively.")
            (q.contains("what time") || q.contains("current time") || q.contains("clock")) &&
                "facts.device_info" in availableIds ->
                Triple("facts.device_info", mapOf("fact" to "time"), "Reading local time.")
            (q.contains("today's date") || q.contains("what date") || q.contains("what day")) &&
                "facts.device_info" in availableIds ->
                Triple("facts.device_info", mapOf("fact" to "date"), "Reading local date.")
            (q.contains("quiet") || q.contains("louder") || q.contains("too loud") || q.contains("mute")) &&
                "device.volume" in availableIds -> {
                val act = if (q.contains("louder")) "up" else if (q.contains("mute")) "mute" else "down"
                Triple("device.volume", mapOf("action" to act), "Adjusting media volume natively.")
            }
            (q.contains("notification") || q.contains("missed anything") || q.contains("who messaged")) &&
                "comms.notifications" in availableIds ->
                Triple("comms.notifications", mapOf("action" to "read"), "Reading active notifications.")
            (q.contains("on my screen") || q.contains("what can i click") || q.contains("buttons")) &&
                "ui.explore" in availableIds ->
                Triple("ui.explore", mapOf("mode" to "read"), "Inspecting accessible screen controls.")
            (q.contains("my notes") || q.contains("show notes") || q.contains("find note")) &&
                "tasks.note" in availableIds ->
                Triple("tasks.note", mapOf("action" to "list"), "Listing saved local notes.")
            (q.contains("my reminders") || q.contains("show reminders") || q.contains("upcoming")) &&
                "tasks.reminder" in availableIds ->
                Triple("tasks.reminder", mapOf("action" to "list"), "Listing active local reminders.")
            (q.contains("banned") && (q.contains("call") || q.contains("who"))) &&
                "guard.ban" in availableIds ->
                Triple("guard.ban", mapOf("action" to if (q.contains("call")) "records" else "list", "kind" to "all"), "Listing Quiet Guard records.")
            else -> null
        }

        if (pick != null) {
            return Result.success(
                JsonCodec.encode(
                    mapOf(
                        "thought" to pick.third,
                        "action" to "tool_call",
                        "tool" to pick.first,
                        "params" to pick.second
                    )
                )
            )
        }

        return Result.success(
            JsonCodec.encode(
                mapOf(
                    "thought" to "No deterministic tool matched this open-ended request.",
                    "action" to "final_response",
                    "response" to "I couldn’t map “${query.take(100)}” to a verified local action yet. Try phrasing it directly or say help for commands."
                )
            )
        )
    }

    private fun extractMarker(text: String, marker: String): String? {
        val idx = text.indexOf(marker)
        if (idx < 0) return null
        val after = text.substring(idx + marker.length).trim()
        val cutAt = listOfNotNull(
            after.indexOf("\n\n").takeIf { it >= 0 },
            after.indexOf("\nUSER_QUERY:").takeIf { it >= 0 },
            after.indexOf("\nOBSERVATION:").takeIf { it >= 0 }
        ).minOrNull()
        return (if (cutAt != null) after.substring(0, cutAt) else after).trim()
    }

    private fun extractToolIds(text: String): Set<String> {
        val matches = Regex("- ([a-z0-9_]+\\.[a-z0-9_]+)\\b").findAll(text)
        return matches.map { it.groupValues[1] }.toSet()
    }
}

/**
 * Coordinates pluggable local SLM inference with idle unloading, memory-pressure eviction,
 * and automatic deterministic fallback to [HeuristicFallbackProvider].
 */
class LocalLlmEngine(
    private val primaryProvider: LlmInferenceProvider? = null,
    private val fallbackProvider: LlmInferenceProvider = HeuristicFallbackProvider(),
    private val idleUnloadMs: Long = 90_000L,
    private val clockMs: () -> Long = System::currentTimeMillis
) {
    @Volatile
    private var lastUsedAtMs: Long = 0L

    @Volatile
    private var evictedForMemory: Boolean = false

    @Volatile
    private var primaryLastSucceeded: Boolean = false

    fun isUsingPrimaryModel(): Boolean = primaryLastSucceeded && !evictedForMemory

    suspend fun generate(request: LlmCompletionRequest): Pair<String, String> {
        val now = clockMs()
        val primary = primaryProvider
        if (!evictedForMemory && primary != null && primary.isAvailable) {
            lastUsedAtMs = now
            val res = runCatching { primary.generate(request) }.getOrElse { Result.failure(it) }
            (res.exceptionOrNull() as? kotlinx.coroutines.CancellationException)?.let { throw it }
            if (res.isSuccess) {
                primaryLastSucceeded = true
                return res.getOrThrow() to primary.displayName
            }
        }
        primaryLastSucceeded = false
        val fb = fallbackProvider.generate(request).getOrThrow()
        return fb to fallbackProvider.displayName
    }

    fun unloadIfIdle(nowMs: Long = clockMs()): Boolean {
        val primary = primaryProvider ?: return false
        if (lastUsedAtMs > 0L && nowMs - lastUsedAtMs >= idleUnloadMs) {
            primary.release()
            lastUsedAtMs = 0L
            primaryLastSucceeded = false
            return true
        }
        return false
    }

    fun evictOnMemoryPressure() {
        evictedForMemory = true
        lastUsedAtMs = 0L
        primaryLastSucceeded = false
        primaryProvider?.release()
    }

    fun allowPrimaryReload() {
        evictedForMemory = false
    }
}
