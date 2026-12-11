package dev.mate.tools

import dev.mate.commands.AgentCommand
import dev.mate.commands.Understanding
import kotlinx.coroutines.withTimeoutOrNull

sealed interface GeminiRoute {
    data object Local : GeminiRoute
    data class Unavailable(val reason: GeminiFailure) : GeminiRoute
    data class Clarify(val question: String) : GeminiRoute
    data class Review(
        val command: AgentCommand,
        val description: String,
        val model: GeminiModel,
        val learning: Pair<String, String>? = null
    ) : GeminiRoute
}

/** The router offers a validated interpretation for review. It has no executor reference. */
class CommandUnderstandingRouter(
    private val client: GeminiRestClient,
    private val enabled: () -> Boolean,
    private val fallbackEnabled: () -> Boolean,
    private val registeredToolIds: () -> Set<String>,
    private val appPermitted: (String) -> Boolean,
    private val primaryModel: () -> GeminiModel = { GeminiModel.HYDROGEN },
    private val reasoningMode: () -> GeminiReasoningMode = { GeminiReasoningMode.ADAPTIVE },
    private val failoverClient: GroqFailoverClient? = null,
    private val recordResult: (GeminiModel, GeminiUsage?, GeminiFailure?) -> Unit = { _, _, _ -> }
) {
    suspend fun route(original: String, local: CommandInterpretation?, onSending: suspend () -> Unit = {}): GeminiRoute {
        if (!enabled() || local?.understanding !in setOf(Understanding.AMBIGUOUS, Understanding.UNRECOGNIZED)) return GeminiRoute.Local
        val input = GeminiCommandInput.minimize(original) ?: return GeminiRoute.Local
        val ids = GeminiCommandProposal.supportedTools(registeredToolIds())
        if (ids.isEmpty()) return GeminiRoute.Local
        return withTimeoutOrNull(16_000) { interpret(input, ids, onSending) } ?: GeminiRoute.Unavailable(GeminiFailure.TIMEOUT)
    }

    private suspend fun interpret(input: GeminiCommandInput, ids: Set<String>, onSending: suspend () -> Unit): GeminiRoute {
        val system = GeminiCommandProposal.instruction(ids)
        val schema = GeminiCommandProposal.schema(ids)
        val selected = primaryModel()
        val reasoning = reasoningMode()
        val (model, result) = request(input, selected, system, schema, reasoning, onSending).let { primary ->
            val reason = (primary as? GeminiRestResult.Failed)?.reason
            if (selected != GeminiModel.FLASH_LITE && fallbackEnabled() && enabled() && reason in fallbackReasons) {
                GeminiModel.FLASH_LITE to request(input, GeminiModel.FLASH_LITE, system, schema, reasoning, onSending)
            } else selected to primary
        }
        if (!enabled()) return GeminiRoute.Unavailable(GeminiFailure.DISABLED)
        if (result is GeminiRestResult.Failed) return GeminiRoute.Unavailable(result.reason)
        val generated = result as GeminiRestResult.Generated
        val validated = GeminiCommandProposal.validate(generated.structuredText, input, ids, appPermitted)
        recordResult(model, generated.usage, if (validated == null) GeminiFailure.INVALID_RESPONSE else null)
        return when (validated) {
            is GeminiCommandProposal.Validated.Plan -> GeminiRoute.Review(validated.command, validated.review, generated.model, validated.learning)
            is GeminiCommandProposal.Validated.Clarification -> GeminiRoute.Clarify(validated.question)
            null -> GeminiRoute.Unavailable(GeminiFailure.INVALID_RESPONSE)
        }
    }

    private suspend fun request(
        input: GeminiCommandInput,
        model: GeminiModel,
        instruction: String,
        schema: Map<String, Any?>,
        reasoning: GeminiReasoningMode,
        onSending: suspend () -> Unit
    ): GeminiRestResult {
        val result = if (failoverClient != null) {
            failoverClient.generateWithFailover(client, model, input.complex, instruction, input.text, schema, reasoning, onSending)
        } else {
            client.generate(model, input.complex, instruction, input.text, schema, reasoning, onSending)
        }
        if (result is GeminiRestResult.Failed) recordResult(model, null, result.reason)
        return result
    }

    private companion object {
        val fallbackReasons = setOf(GeminiFailure.MODEL_UNAVAILABLE, GeminiFailure.UNSUPPORTED_CONFIGURATION, GeminiFailure.SERVER)
    }
}
