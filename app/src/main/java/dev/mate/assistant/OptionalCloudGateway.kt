package dev.mate.assistant

import dev.mate.commands.*

/**
 * Provider-neutral opt-in cloud reasoning SPI.
 * Offline builds omit INTERNET in AndroidManifest.xml so enabled stays false.
 */
internal class OfflineCloudGateway(private val app: MateApp) : CloudReasoningGateway {
    override val enabled: Boolean = false

    override suspend fun ask(redactedPrompt: String, allowedTools: List<String>): CloudReasoningResult {
        val sanitized = redactedPrompt.replace(Regex("\\b\\d{6,}\\b"), "[number]").take(300)
        if (sanitized.isBlank()) return CloudReasoningResult("Ask a non-empty question.")
        return CloudReasoningResult(
            "Cloud AI is disabled in Mate's offline build (no internet permission). Say “tell me $sanitized” to ask Gemini on your phone."
        )
    }
}
