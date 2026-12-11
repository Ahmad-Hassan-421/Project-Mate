package dev.mate.tools

import dev.mate.network.HttpRequestSpec
import dev.mate.network.HttpResponseSpec
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.io.IOException
import java.net.SocketTimeoutException

/**
 * Automatic Gemini-primary -> Groq OpenAI-compatible failover routed strictly through [HttpRequestSpec].
 * Respects Privacy Mode and OFFLINE_ONLY unconditionally, and restores Gemini cleanly after cooldown.
 */
class GroqFailoverClient(
    private val send: suspend (HttpRequestSpec) -> HttpResponseSpec,
    private val keyProvider: () -> String,
    private val policyPermits: () -> Boolean,
    private val modelProvider: () -> String = { DEFAULT_MODEL },
    private val clock: () -> Long = System::currentTimeMillis
) {
    @Volatile
    private var geminiCooldownUntilMs: Long = 0L

    @Volatile
    var lastFailoverReason: String? = null
        private set

    fun isUsingGroqFailover(): Boolean = clock() < geminiCooldownUntilMs

    fun resetCooldown() {
        geminiCooldownUntilMs = 0L
        lastFailoverReason = null
    }

    suspend fun generateWithFailover(
        geminiClient: GeminiRestClient,
        model: GeminiModel,
        complex: Boolean,
        instruction: String,
        input: String,
        schema: Map<String, Any?>,
        reasoning: GeminiReasoningMode = GeminiReasoningMode.ADAPTIVE,
        onSending: suspend () -> Unit = {}
    ): GeminiRestResult {
        if (!policyPermits()) return GeminiRestResult.Failed(GeminiFailure.DISABLED)

        val now = clock()
        if (now >= geminiCooldownUntilMs) {
            val primary = geminiClient.generate(model, complex, instruction, input, schema, reasoning, onSending)
            if (primary is GeminiRestResult.Generated) {
                geminiCooldownUntilMs = 0L
                lastFailoverReason = null
                return primary
            }
            val failed = primary as GeminiRestResult.Failed
            if (failed.reason !in RECOVERABLE_FAILOVER_REASONS) {
                return failed
            }
            lastFailoverReason = failed.reason.name
            geminiCooldownUntilMs = now + cooldownMsFor(failed.reason)
        }

        // Automatic Groq fallback while Gemini is throttled/unavailable
        return executeGroq(instruction, input, schema, model, onSending)
    }

    private suspend fun executeGroq(
        instruction: String,
        input: String,
        schema: Map<String, Any?>,
        logicalModel: GeminiModel,
        onSending: suspend () -> Unit
    ): GeminiRestResult {
        if (!policyPermits()) return GeminiRestResult.Failed(GeminiFailure.DISABLED)
        val key = try {
            keyProvider()
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (_: Exception) {
            return GeminiRestResult.Failed(GeminiFailure.KEY_UNAVAILABLE)
        }
        if (key.isBlank()) return GeminiRestResult.Failed(GeminiFailure.KEY_MISSING)

        val groqModel = modelProvider().trim().ifEmpty { DEFAULT_MODEL }
        val systemPrompt = "$instruction\nReturn strictly valid JSON matching schema: ${JsonCodec.encode(schema)}"
        val body = JsonCodec.encode(
            mapOf(
                "model" to groqModel,
                "messages" to listOf(
                    mapOf("role" to "system", "content" to systemPrompt),
                    mapOf("role" to "user", "content" to input)
                ),
                "temperature" to 0.1,
                "response_format" to mapOf("type" to "json_object")
            )
        )
        onSending()
        val response = try {
            send(
                HttpRequestSpec(
                    url = "https://$HOST/openai/v1/chat/completions",
                    method = "POST",
                    headers = mapOf(
                        "Authorization" to "Bearer $key",
                        "Content-Type" to "application/json"
                    ),
                    body = body,
                    toolId = TOOL_ID,
                    requiredHttpsHost = HOST,
                    timeoutMs = 12_000,
                    maxRequestBytes = 24 * 1024,
                    maxResponseBytes = 64 * 1024,
                    authorizationCheck = policyPermits
                )
            )
        } catch (timeout: TimeoutCancellationException) {
            currentCoroutineContext().ensureActive()
            return GeminiRestResult.Failed(GeminiFailure.TIMEOUT)
        } catch (_: SocketTimeoutException) {
            return GeminiRestResult.Failed(GeminiFailure.TIMEOUT)
        } catch (_: SecurityException) {
            return GeminiRestResult.Failed(GeminiFailure.NETWORK_BLOCKED)
        } catch (_: IOException) {
            return GeminiRestResult.Failed(GeminiFailure.NETWORK)
        }

        if (response.statusCode != 200) {
            return GeminiRestResult.Failed(
                when (response.statusCode) {
                    401 -> GeminiFailure.AUTHENTICATION
                    403 -> GeminiFailure.ACCESS_DENIED
                    429 -> GeminiFailure.RATE_OR_QUOTA
                    in 500..599 -> GeminiFailure.SERVER
                    else -> GeminiFailure.INVALID_RESPONSE
                }
            )
        }

        val root = JsonCodec.parseStrictObject(response.body).getOrNull()
            ?: return GeminiRestResult.Failed(GeminiFailure.INVALID_RESPONSE)
        val choice = (root["choices"] as? List<*>)?.firstOrNull() as? Map<*, *>
            ?: return GeminiRestResult.Failed(GeminiFailure.INVALID_RESPONSE)
        val message = choice["message"] as? Map<*, *>
            ?: return GeminiRestResult.Failed(GeminiFailure.INVALID_RESPONSE)
        val text = (message["content"] as? String)?.trim()?.takeIf { it.isNotEmpty() }
            ?: return GeminiRestResult.Failed(GeminiFailure.INVALID_RESPONSE)

        val usageMap = root["usage"] as? Map<*, *>
        val usage = GeminiUsage(
            inputTokens = (usageMap?.get("prompt_tokens") as? Number)?.toLong(),
            outputTokens = (usageMap?.get("completion_tokens") as? Number)?.toLong(),
            thinkingTokens = null
        )
        return GeminiRestResult.Generated(logicalModel, text, usage, "groq:$groqModel")
    }

    private fun cooldownMsFor(reason: GeminiFailure): Long = when (reason) {
        GeminiFailure.AUTHENTICATION, GeminiFailure.ACCESS_DENIED -> 300_000L
        GeminiFailure.RATE_OR_QUOTA -> 90_000L
        else -> 60_000L
    }

    companion object {
        const val HOST = "api.groq.com"
        const val TOOL_ID = "brain.groq"
        const val DEFAULT_MODEL = "llama-3.3-70b-versatile"
        val RECOVERABLE_FAILOVER_REASONS = setOf(
            GeminiFailure.RATE_OR_QUOTA,
            GeminiFailure.SERVER,
            GeminiFailure.TIMEOUT,
            GeminiFailure.MODEL_UNAVAILABLE,
            GeminiFailure.AUTHENTICATION,
            GeminiFailure.ACCESS_DENIED
        )
    }
}
