package dev.mate.tools

import dev.mate.network.HttpRequestSpec
import dev.mate.network.HttpResponseSpec
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

enum class GeminiModel(val id: String) {
    HYDROGEN("gemini-4-hydrogen"),
    FLASH_LITE("gemini-3.5-flash-lite")
}

enum class GeminiReasoningMode(val label: String) {
    ADAPTIVE("Adaptive"), LOW("Low"), MEDIUM("Medium");

    fun level(model: GeminiModel, complex: Boolean): String = when {
        this == MEDIUM || this == ADAPTIVE && complex -> "MEDIUM"
        this == ADAPTIVE && model == GeminiModel.FLASH_LITE -> "MINIMAL"
        else -> "LOW"
    }
}

enum class GeminiFailure {
    DISABLED, KEY_MISSING, KEY_UNAVAILABLE, AUTHENTICATION, ACCESS_DENIED, MODEL_UNAVAILABLE,
    UNSUPPORTED_CONFIGURATION, RATE_OR_QUOTA, USAGE_LIMIT, NETWORK_BLOCKED, NETWORK, TIMEOUT, SERVER, INVALID_RESPONSE
}

class GeminiUsageLimitReached : SecurityException("Gemini daily usage limit reached.")

data class GeminiUsage(val inputTokens: Long?, val outputTokens: Long?, val thinkingTokens: Long?)
data class GeminiRequestEvidence(
    val model: GeminiModel, val modelVersion: String?, val usage: GeminiUsage?, val failure: GeminiFailure?, val elapsedMs: Long
)

sealed interface GeminiRestResult {
    data class Generated(val model: GeminiModel, val structuredText: String, val usage: GeminiUsage, val modelVersion: String?) : GeminiRestResult
    data class Failed(val reason: GeminiFailure) : GeminiRestResult
}

/** Native, stateless Gemini calls. The caller supplies only minimized command data. */
class GeminiRestClient(
    private val send: suspend (HttpRequestSpec) -> HttpResponseSpec,
    private val keyProvider: () -> String,
    private val policyPermits: () -> Boolean,
    private val policyRevision: () -> Long = { 0L },
    private val observe: (GeminiRequestEvidence) -> Unit = {}
) {
    suspend fun generate(
        model: GeminiModel,
        complex: Boolean,
        instruction: String,
        input: String,
        schema: Map<String, Any?>,
        reasoning: GeminiReasoningMode = GeminiReasoningMode.ADAPTIVE,
        onSending: suspend () -> Unit = {}
    ): GeminiRestResult {
        val started = System.nanoTime()
        val result = execute(model, complex, instruction, input, schema, reasoning, onSending)
        val generated = result as? GeminiRestResult.Generated
        observe(GeminiRequestEvidence(model, generated?.modelVersion, generated?.usage,
            (result as? GeminiRestResult.Failed)?.reason, (System.nanoTime() - started) / 1_000_000L))
        return result
    }

    private suspend fun execute(
        model: GeminiModel,
        complex: Boolean,
        instruction: String,
        input: String,
        schema: Map<String, Any?>,
        reasoning: GeminiReasoningMode,
        onSending: suspend () -> Unit
    ): GeminiRestResult {
        val revision = policyRevision()
        fun authorized() = policyPermits() && policyRevision() == revision
        if (!authorized()) return GeminiRestResult.Failed(GeminiFailure.DISABLED)
        val key = try {
            keyProvider()
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (_: Exception) {
            return GeminiRestResult.Failed(GeminiFailure.KEY_UNAVAILABLE)
        }
        if (key.isBlank()) return GeminiRestResult.Failed(GeminiFailure.KEY_MISSING)
        if (!authorized()) return GeminiRestResult.Failed(GeminiFailure.DISABLED)
        val thinking = reasoning.level(model, complex)
        val body = JsonCodec.encode(mapOf(
            "systemInstruction" to mapOf("parts" to listOf(mapOf("text" to instruction))),
            "contents" to listOf(mapOf("role" to "user", "parts" to listOf(mapOf("text" to input)))),
            "generationConfig" to mapOf(
                "candidateCount" to 1,
                "maxOutputTokens" to if (complex) 2048 else 1024,
                "responseMimeType" to "application/json",
                "responseJsonSchema" to schema,
                "thinkingConfig" to mapOf("thinkingLevel" to thinking)
            )
        ))
        onSending()
        if (!authorized()) return GeminiRestResult.Failed(GeminiFailure.DISABLED)
        val response = try {
            send(HttpRequestSpec(
                url = "https://$HOST/v1beta/models/${model.id}:generateContent",
                method = "POST",
                headers = mapOf("x-goog-api-key" to key, "Content-Type" to "application/json"),
                body = body,
                toolId = TOOL_ID,
                requiredHttpsHost = HOST,
                timeoutMs = if (complex) 10_000 else 7_000,
                maxRequestBytes = 24 * 1024,
                maxResponseBytes = 64 * 1024,
                authorizationCheck = ::authorized
            ))
        } catch (timeout: TimeoutCancellationException) {
            currentCoroutineContext().ensureActive()
            return GeminiRestResult.Failed(GeminiFailure.TIMEOUT)
        } catch (cancel: CancellationException) {
            currentCoroutineContext().ensureActive()
            if (!authorized()) return GeminiRestResult.Failed(GeminiFailure.DISABLED)
            throw cancel
        } catch (_: GeminiUsageLimitReached) {
            return GeminiRestResult.Failed(GeminiFailure.USAGE_LIMIT)
        } catch (_: SecurityException) {
            return GeminiRestResult.Failed(if (authorized()) GeminiFailure.NETWORK_BLOCKED else GeminiFailure.DISABLED)
        } catch (_: java.net.SocketTimeoutException) {
            return GeminiRestResult.Failed(GeminiFailure.TIMEOUT)
        } catch (_: java.io.IOException) {
            return GeminiRestResult.Failed(GeminiFailure.NETWORK)
        }
        currentCoroutineContext().ensureActive()
        if (!authorized()) return GeminiRestResult.Failed(GeminiFailure.DISABLED)
        if (response.statusCode != 200) return GeminiRestResult.Failed(classifyError(response))
        return parseCandidate(model, response.body) ?: GeminiRestResult.Failed(GeminiFailure.INVALID_RESPONSE)
    }

    private fun classifyError(response: HttpResponseSpec): GeminiFailure {
        val error = JsonCodec.parseStrictObject(response.body).getOrNull()?.get("error") as? Map<*, *>
        val details = error?.get("details") as? List<*>
        val reasons = details.orEmpty().mapNotNull { (it as? Map<*, *>)?.get("reason") as? String }
        return when {
            response.statusCode == 401 || "API_KEY_INVALID" in reasons -> GeminiFailure.AUTHENTICATION
            response.statusCode == 403 -> GeminiFailure.ACCESS_DENIED
            response.statusCode == 404 -> GeminiFailure.MODEL_UNAVAILABLE
            response.statusCode == 400 -> GeminiFailure.UNSUPPORTED_CONFIGURATION
            response.statusCode == 429 -> GeminiFailure.RATE_OR_QUOTA
            response.statusCode in 500..599 -> GeminiFailure.SERVER
            else -> GeminiFailure.INVALID_RESPONSE
        }
    }

    private fun parseCandidate(model: GeminiModel, body: String): GeminiRestResult.Generated? {
        val root = JsonCodec.parseStrictObject(body).getOrNull() ?: return null
        val candidate = (root["candidates"] as? List<*>)?.singleOrNull() as? Map<*, *> ?: return null
        if (candidate["finishReason"] != "STOP") return null
        val content = candidate["content"] as? Map<*, *> ?: return null
        val parts = content["parts"] as? List<*> ?: return null
        if (parts.size !in 1..16) return null
        val text = buildString {
            for (part in parts) {
                val fields = part as? Map<*, *> ?: return null
                if (fields.keys.any { it !in setOf("text", "thought", "thoughtSignature") }) return null
                if (fields["thought"] == true) continue
                append(fields["text"] as? String ?: return null)
            }
        }.trim().takeIf { it.isNotEmpty() && it.length <= 12_000 } ?: return null
        val metadata = root["usageMetadata"] as? Map<*, *>
        fun tokens(name: String) = (metadata?.get(name) as? Long)?.takeIf { it >= 0L }
        val version = (root["modelVersion"] as? String)?.takeIf { it == model.id ||
            it.startsWith("${model.id}-") && it.length <= 80 && it.all { char -> char.isLetterOrDigit() || char in ".-_" } }
        return GeminiRestResult.Generated(model, text,
            GeminiUsage(tokens("promptTokenCount"), tokens("candidatesTokenCount"), tokens("thoughtsTokenCount")), version)
    }

    companion object {
        const val HOST = "generativelanguage.googleapis.com"
        const val TOOL_ID = "brain.gemini"
    }
}

sealed interface GeminiConnectionCheck {
    data class Verified(val model: GeminiModel, val modelVersion: String?) : GeminiConnectionCheck
    data class Failed(val reason: GeminiFailure) : GeminiConnectionCheck
}

suspend fun GeminiRestClient.testConnection(model: GeminiModel): GeminiConnectionCheck {
    val schema = mapOf("type" to "object", "properties" to mapOf("connected" to mapOf("type" to "boolean")),
        "required" to listOf("connected"), "additionalProperties" to false)
    return when (val result = generate(model, false, "Return the test fixture JSON with connected set to true.",
        "Synthetic Mate connection test.", schema, GeminiReasoningMode.LOW)) {
        is GeminiRestResult.Failed -> GeminiConnectionCheck.Failed(result.reason)
        is GeminiRestResult.Generated -> if (JsonCodec.parseStrictObject(result.structuredText).getOrNull() == mapOf("connected" to true)) {
            GeminiConnectionCheck.Verified(result.model, result.modelVersion)
        } else GeminiConnectionCheck.Failed(GeminiFailure.INVALID_RESPONSE)
    }
}
