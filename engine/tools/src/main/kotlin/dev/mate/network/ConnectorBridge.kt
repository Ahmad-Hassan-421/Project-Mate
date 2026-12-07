package dev.mate.network

import dev.mate.tools.*
import kotlinx.coroutines.CancellationException
import java.util.concurrent.ConcurrentHashMap

data class LanHealthResult(
    val ok: Boolean,
    val statusLabel: String,
    val latencyMs: Long,
    val modelCount: Int = 0,
    val detail: String
)

/**
 * OpenAI-compatible LAN / BYOK inference provider routed strictly through [SafeHttpClient].
 * Plugs into [LlmInferenceProvider] and seamlessly falls back to on-device SLM/heuristic when offline.
 */
class RemoteLlmProvider(
    private val endpointUrlProvider: () -> String,
    private val apiKeyProvider: (String) -> String,
    private val modelNameProvider: () -> String,
    private val httpClient: SafeHttpClient,
    private val timeoutMsProvider: () -> Int = { 15_000 },
    private val credentialsAvailable: () -> Boolean = { true }
) : LlmInferenceProvider {
    override val id: String = "remote-openai-compatible"
    override val displayName: String
        get() = "LAN LLM (${modelNameProvider().ifBlank { "llama3.2" }})"

    override val isAvailable: Boolean
        get() {
            val url = endpointUrlProvider().trim()
            return credentialsAvailable() && url.isNotBlank() && httpClient.gate.canAttempt(url)
        }

    internal fun chatCompletionsUrl(): String {
        val base = endpointUrlProvider().trim().trimEnd('/')
        require(base.isNotBlank()) { "Remote LLM endpoint is not configured." }
        return when {
            base.endsWith("/chat/completions", ignoreCase = true) -> base
            base.endsWith("/v1", ignoreCase = true) -> "$base/chat/completions"
            else -> "$base/v1/chat/completions"
        }
    }

    internal fun modelsHealthUrl(): String {
        val base = endpointUrlProvider().trim().trimEnd('/')
        require(base.isNotBlank()) { "Remote LLM endpoint is not configured." }
        return when {
            base.endsWith("/chat/completions", ignoreCase = true) -> base.removeSuffix("/chat/completions") + "/models"
            base.endsWith("/models", ignoreCase = true) -> base
            base.endsWith("/v1", ignoreCase = true) -> "$base/models"
            else -> "$base/v1/models"
        }
    }

    suspend fun testConnection(): LanHealthResult {
        val start = System.currentTimeMillis()
        val url = runCatching { modelsHealthUrl() }.getOrElse { e ->
            return LanHealthResult(false, "On-Device Fallback", 0L, detail = e.message ?: "Configure LAN URL first.")
        }
        return try {
            if (!credentialsAvailable()) {
                return LanHealthResult(false, "Credential unavailable", 0L, detail = "Enter the API key again in Mate.")
            }
            val headers = buildMap {
                val key = apiKeyProvider(url).trim()
                if (key.isNotBlank()) put("Authorization", "Bearer $key")
            }
            val resp = httpClient.execute(
                HttpRequestSpec(
                    url = url,
                    method = "GET",
                    headers = headers,
                    toolId = "$id.health",
                    timeoutMs = timeoutMsProvider().coerceIn(3_000, 60_000)
                )
            )
            val latency = (System.currentTimeMillis() - start).coerceAtLeast(1L)
            if (resp.statusCode in 200..299) {
                val root = JsonCodec.parseObject(resp.body).getOrNull()
                val data = root?.get("data") as? List<*>
                val count = data?.size ?: 0
                LanHealthResult(
                    ok = true,
                    statusLabel = "LAN LLM Active",
                    latencyMs = latency,
                    modelCount = count,
                    detail = if (count > 0) "Connected (${latency}ms · $count model(s) ready)" else "Connected (${latency}ms · healthy)"
                )
            } else {
                LanHealthResult(false, "On-Device Fallback", latency, detail = "Server returned HTTP ${resp.statusCode}; using fallback.")
            }
        } catch (e: NetworkBlockedByPrivacyException) {
            LanHealthResult(false, "On-Device Fallback", 0L, detail = e.message ?: "Blocked by Privacy Mode.")
        } catch (e: NetworkBlockedException) {
            LanHealthResult(false, "On-Device Fallback", 0L, detail = e.message ?: "Blocked by Network Mode.")
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            val latency = (System.currentTimeMillis() - start).coerceAtLeast(1L)
            val detail = if (credentialsAvailable()) "The connection failed. Check the endpoint and TLS configuration."
                else "Enter the API key again in Mate."
            LanHealthResult(false, "On-Device Fallback", latency, detail = detail)
        }
    }

    override suspend fun generate(request: LlmCompletionRequest): Result<String> = runCatching {
        check(credentialsAvailable()) { "Credential unavailable." }
        val targetUrl = chatCompletionsUrl()

        val payload = JsonCodec.encode(
            mapOf(
                "model" to modelNameProvider().ifBlank { "llama3.2" },
                "messages" to request.messages.map { mapOf("role" to it.role, "content" to it.content) },
                "temperature" to request.temperature,
                "max_tokens" to request.maxTokens
            )
        )
        val headers = buildMap {
            put("Content-Type", "application/json")
            val key = apiKeyProvider(targetUrl).trim()
            if (key.isNotBlank()) put("Authorization", "Bearer $key")
        }
        val resp = httpClient.execute(
            HttpRequestSpec(
                url = targetUrl,
                method = "POST",
                headers = headers,
                body = payload,
                toolId = id,
                timeoutMs = timeoutMsProvider().coerceIn(3_000, 60_000)
            )
        )
        require(resp.statusCode in 200..299) { "Remote LLM HTTP ${resp.statusCode}" }
        val root = JsonCodec.parseObject(resp.body).getOrThrow()
        @Suppress("UNCHECKED_CAST")
        val choices = root["choices"] as? List<Map<String, Any?>> ?: error("Missing choices in LLM response")
        @Suppress("UNCHECKED_CAST")
        val msg = choices.firstOrNull()?.get("message") as? Map<String, Any?> ?: error("Missing message")
        msg["content"]?.toString()?.takeIf { it.isNotBlank() } ?: error("Empty LLM response")
    }
}

/**
 * Lightweight MCP-over-HTTP/SSE client discovering tools (`tools/list`) and executing (`tools/call`)
 * dynamically inside [ToolRegistry], strictly enforcing [SafeHttpClient] & [NetworkPolicyGate].
 */
class McpConnectorClient(
    val connectorId: String,
    val baseUrl: String,
    private val httpClient: SafeHttpClient,
    private val toolRegistry: ToolRegistry
) {
    private val prefix = "mcp.$connectorId."

    suspend fun discoverAndRegister(): Result<List<AgentTool>> = runCatching {
        val body = JsonCodec.encode(
            mapOf(
                "jsonrpc" to "2.0",
                "id" to "list-1",
                "method" to "tools/list",
                "params" to emptyMap<String, Any?>()
            )
        )
        val resp = httpClient.execute(
            HttpRequestSpec(
                url = baseUrl,
                method = "POST",
                headers = mapOf("Accept" to "application/json, text/event-stream"),
                body = body,
                toolId = "mcp.$connectorId.discover"
            )
        )
        require(resp.statusCode in 200..299) { "MCP discovery HTTP ${resp.statusCode}" }
        val jsonText = extractJsonFromJsonOrSse(resp.body)
        val root = JsonCodec.parseObject(jsonText).getOrThrow()
        @Suppress("UNCHECKED_CAST")
        val resultObj = (root["result"] as? Map<String, Any?>) ?: root
        @Suppress("UNCHECKED_CAST")
        val rawTools = resultObj["tools"] as? List<Map<String, Any?>> ?: emptyList()

        unregisterAll()
        val registered = rawTools.mapNotNull { entry ->
            val name = entry["name"]?.toString()?.trim()?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
            val desc = entry["description"]?.toString()?.ifBlank { null } ?: "MCP tool $name"
            @Suppress("UNCHECKED_CAST")
            val annotations = entry["annotations"] as? Map<String, Any?>
            val destructive = annotations?.get("destructiveHint") as? Boolean ?: false
            val readOnly = annotations?.get("readOnlyHint") as? Boolean ?: false
            val tier = when {
                destructive -> RiskTier.T3
                readOnly -> RiskTier.T2
                else -> RiskTier.T2
            }
            val tool = createDynamicTool(name, desc, tier)
            toolRegistry.register(tool)
            tool
        }
        registered
    }

    fun unregisterAll(): Int = toolRegistry.unregisterByPrefix(prefix)

    private fun createDynamicTool(remoteName: String, desc: String, tier: RiskTier): AgentTool = object : AgentTool {
        override val id = "$prefix$remoteName"
        override val name = remoteName
        override val description = desc
        override val capabilities = setOf("mcp_tool", remoteName)
        override val parameterSchema = ToolSchema()
        override val riskTier = tier
        override val executionLayer = ExecutionLayer.INTENT_OR_PROVIDER
        override val requiresForeground = false
        override val requiresNetwork = true

        override suspend fun execute(params: ToolParams, ctx: ToolExecutionContext): ToolResult {
            val rpc = JsonCodec.encode(
                mapOf(
                    "jsonrpc" to "2.0",
                    "id" to "call-${System.currentTimeMillis()}",
                    "method" to "tools/call",
                    "params" to mapOf(
                        "name" to remoteName,
                        "arguments" to params.rawMap().filterKeys { it != "command" && it != "raw" }
                    )
                )
            )
            return runCatching {
                val resp = httpClient.execute(
                    HttpRequestSpec(
                        url = baseUrl,
                        method = "POST",
                        headers = mapOf("Accept" to "application/json, text/event-stream"),
                        body = rpc,
                        toolId = id
                    )
                )
                if (resp.statusCode !in 200..299) {
                    ToolResult(false, "MCP tool '$remoteName' returned HTTP ${resp.statusCode}.")
                } else {
                    val jsonText = extractJsonFromJsonOrSse(resp.body)
                    val parsed = JsonCodec.parseObject(jsonText).getOrNull()
                    @Suppress("UNCHECKED_CAST")
                    val resObj = parsed?.get("result") as? Map<String, Any?>
                        ?: return@runCatching ToolResult(false, "The MCP server returned an invalid tool result.")
                    @Suppress("UNCHECKED_CAST")
                    val contentList = resObj["content"] as? List<Map<String, Any?>>
                    val text = contentList?.mapNotNull { it["text"]?.toString() }?.joinToString("\n")?.ifBlank { null }
                        ?: resp.body.take(400)
                    val isErr = resObj["isError"] as? Boolean ?: false
                    ToolResult(!isErr, text)
                }
            }.getOrElse { ex ->
                if (ex is CancellationException) throw ex
                ToolResult(false, "MCP call could not be completed.", errorCode = "MCP_BLOCKED_OR_FAILED")
            }
        }
    }

    private fun extractJsonFromJsonOrSse(raw: String): String {
        val trimmed = raw.trim()
        if (trimmed.startsWith("{")) return trimmed
        val dataLines = trimmed.lineSequence()
            .filter { it.startsWith("data:") }
            .map { it.removePrefix("data:").trim() }
            .filter { it.startsWith("{") }
            .toList()
        return dataLines.lastOrNull() ?: trimmed
    }
}

/**
 * Built-in opt-in connectors (Web Fetch summary & Webhook REST) + dynamic MCP server registry.
 */
class ConnectorRegistry(
    private val httpClient: SafeHttpClient,
    private val toolRegistry: ToolRegistry
) {
    private val mcpClients = ConcurrentHashMap<String, McpConnectorClient>()

    fun registerBuiltInNetworkTools() {
        toolRegistry.register(webFetchTool())
        toolRegistry.register(webhookTool())
    }

    suspend fun connectMcpServer(connectorId: String, baseUrl: String): Result<List<AgentTool>> {
        val client = McpConnectorClient(connectorId, baseUrl, httpClient, toolRegistry)
        val res = client.discoverAndRegister()
        if (res.isSuccess) mcpClients[connectorId] = client
        return res
    }

    fun disconnectMcpServer(connectorId: String): Int {
        val client = mcpClients.remove(connectorId)
        return client?.unregisterAll() ?: toolRegistry.unregisterByPrefix("mcp.$connectorId.")
    }

    private fun webFetchTool(): AgentTool = object : AgentTool {
        override val id = "net.web_fetch"
        override val name = "Web Fetch & Summary"
        override val description = "Fetch a read-only web page or JSON endpoint through the zero-trust network gate."
        override val capabilities = setOf("web_fetch")
        override val parameterSchema = ToolSchema(listOf(ToolParamSpec("url", ParamType.STRING, required = true)))
        override val riskTier = RiskTier.T2
        override val executionLayer = ExecutionLayer.INTENT_OR_PROVIDER
        override val requiresForeground = false
        override val requiresNetwork = true

        override suspend fun execute(params: ToolParams, ctx: ToolExecutionContext): ToolResult {
            val url = params.requiredString("url")
            return runCatching {
                val resp = httpClient.execute(HttpRequestSpec(url = url, method = "GET", toolId = id))
                val stripped = resp.body
                    .replace(Regex("<script[^>]*>.*?</script>", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)), " ")
                    .replace(Regex("<[^>]+>"), " ")
                    .replace(Regex("\\s+"), " ")
                    .trim()
                    .take(600)
                if (resp.statusCode in 200..299) ToolResult(true, stripped.ifBlank { "Fetched empty response." })
                else ToolResult(false, "Connector returned HTTP ${resp.statusCode}.")
            }.getOrElse { ex ->
                if (ex is CancellationException) throw ex
                ToolResult(false, "Web fetch could not be completed.", errorCode = "NETWORK_BLOCKED")
            }
        }
    }

    private fun webhookTool(): AgentTool = object : AgentTool {
        override val id = "net.webhook"
        override val name = "Webhook / REST Connector"
        override val description = "Send an opt-in REST request to an allowlisted host or local LAN endpoint."
        override val capabilities = setOf("webhook_rest")
        override val parameterSchema = ToolSchema(
            listOf(
                ToolParamSpec("url", ParamType.STRING, required = true),
                ToolParamSpec("method", ParamType.STRING, required = false, enumValues = listOf("GET", "POST", "PUT")),
                ToolParamSpec("body", ParamType.STRING, required = false)
            )
        )
        override val riskTier = RiskTier.T2
        override val executionLayer = ExecutionLayer.INTENT_OR_PROVIDER
        override val requiresForeground = false
        override val requiresNetwork = true

        override suspend fun execute(params: ToolParams, ctx: ToolExecutionContext): ToolResult {
            val url = params.requiredString("url")
            val method = params.string("method") ?: "POST"
            val body = params.string("body")
            return runCatching {
                val resp = httpClient.execute(HttpRequestSpec(url = url, method = method, body = body, toolId = id))
                ToolResult(resp.statusCode in 200..299, "Connector returned HTTP ${resp.statusCode}.")
            }.getOrElse { ex ->
                if (ex is CancellationException) throw ex
                ToolResult(false, "Webhook could not be completed.", errorCode = "NETWORK_BLOCKED")
            }
        }
    }
}
