package dev.mate.assistant

import dev.mate.network.*
import dev.mate.tools.LlmCompletionRequest
import dev.mate.tools.LlmInferenceProvider
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * Coordinates the single mandatory [NetworkPolicyGate], [SafeHttpClient],
 * [RemoteLlmProvider], and [ConnectorRegistry] for MCP & web tools.
 */
internal class NetworkManager(private val app: MateApp) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    val gate: NetworkPolicyGate = NetworkPolicyGate(
        configProvider = { buildConfig() },
        auditLogger = { record ->
            scope.launch {
                app.autonomy.recordAudit(
                    toolId = record.toolId,
                    actionSummary = "${record.method} ${record.host} (out=${record.bytesOut}B, in=${record.bytesIn}B)",
                    riskTier = "T2",
                    policyDecision = if (record.allowed) "NET_ALLOWED" else "NET_BLOCKED",
                    outcomeStatus = record.reason
                )
            }
        }
    )

    val httpClient = SafeHttpClient(gate)

    val remoteLlmProvider = RemoteLlmProvider(
        endpointUrlProvider = { app.preferences.remoteLlmEndpoint },
        apiKeyProvider = { app.preferences.remoteLlmApiKey },
        modelNameProvider = { app.preferences.remoteLlmModel },
        httpClient = httpClient,
        timeoutMsProvider = { app.preferences.remoteLlmTimeoutSec * 1000 }
    )

    val connectors by lazy { ConnectorRegistry(httpClient, app.auton.toolRegistry) }

    fun currentMode(): NetworkMode =
        runCatching { NetworkMode.valueOf(app.preferences.networkMode) }.getOrDefault(NetworkMode.OFFLINE_ONLY)

    fun isNetworkEnabled(): Boolean =
        !app.preferences.privacyMode && currentMode() != NetworkMode.OFFLINE_ONLY

    fun statusBadge(): String = when {
        app.preferences.privacyMode -> "Privacy (Offline)"
        currentMode() == NetworkMode.OFFLINE_ONLY -> "Offline"
        currentMode() == NetworkMode.LOCAL_LAN_ONLY -> "LAN"
        else -> "Allowlist"
    }

    fun allowlistedHosts(): Set<String> = app.preferences.allowlistedHostsRaw
        .split(',', '\n', ' ')
        .map { it.trim().lowercase() }
        .filter { it.isNotBlank() }
        .toSet()

    fun addAllowlistedHost(host: String) {
        val clean = host.trim().lowercase()
        if (clean.isBlank()) return
        val updated = (allowlistedHosts() + clean).sorted()
        app.preferences.allowlistedHostsRaw = updated.joinToString(",")
    }

    fun removeAllowlistedHost(host: String) {
        val updated = allowlistedHosts().filterNot { it.equals(host.trim(), ignoreCase = true) }
        app.preferences.allowlistedHostsRaw = updated.joinToString(",")
    }

    private fun buildConfig(): NetworkPolicyConfig {
        val sensitive = buildSet {
            app.memoryEngine.workingContext.session.lastContact?.let { add(it) }
        }
        return NetworkPolicyConfig(
            mode = currentMode(),
            privacyMode = app.preferences.privacyMode,
            allowlistedHosts = allowlistedHosts(),
            sensitiveTerms = sensitive
        )
    }
}

/**
 * Tries primary providers in order (e.g., RemoteLlmProvider when opt-in enabled -> OnDeviceSlmProvider)
 * and lets LocalLlmEngine fall back to HeuristicFallbackProvider when none succeed.
 */
internal class ChainedLlmProvider(
    private val providers: List<LlmInferenceProvider>
) : LlmInferenceProvider {
    override val id: String = "chained-llm"
    override val displayName: String
        get() = providers.firstOrNull { it.isAvailable }?.displayName ?: "Local SLM"
    override val isAvailable: Boolean
        get() = providers.any { it.isAvailable }

    override suspend fun generate(request: LlmCompletionRequest): Result<String> {
        var lastError: Throwable? = null
        for (provider in providers) {
            if (!provider.isAvailable) continue
            val res = provider.generate(request)
            if (res.isSuccess) return res
            lastError = res.exceptionOrNull()
        }
        return Result.failure(lastError ?: IllegalStateException("No LLM provider available."))
    }

    override fun release() {
        providers.forEach { it.release() }
    }
}
