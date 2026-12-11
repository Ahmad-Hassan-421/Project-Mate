package dev.mate.assistant

import dev.mate.network.*
import dev.mate.tools.LlmCompletionRequest
import dev.mate.tools.LlmInferenceProvider
import dev.mate.tools.GeminiRestClient
import dev.mate.tools.GeminiUsageLimitReached
import dev.mate.tools.GroqFailoverClient
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicLong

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
    private val policyChanges = AtomicLong()
    val policyRevision get() = policyChanges.get()

    init {
        app.preferences.onNetworkPolicyChanged = {
            policyChanges.incrementAndGet()
            httpClient.cancelActiveRequests()
        }
    }

    val geminiClient = GeminiRestClient(
        send = { request ->
            if (request.authorizationCheck?.invoke() == false) throw NetworkBlockedException("Gemini is disabled by policy.")
            if (!app.geminiBrain.usage.reserve(app.preferences.geminiDailyLimit)) throw GeminiUsageLimitReached()
            app.geminiBrain.trackRequest { httpClient.execute(request) }
        },
        keyProvider = app.preferences::readGeminiApiKey,
        policyPermits = ::geminiPermitted,
        policyRevision = { policyRevision },
        observe = { app.geminiBrain.observe(it) }
    )

    fun geminiPermitted(): Boolean = app.preferences.geminiConsent && !app.preferences.privacyMode && !app.preferences.geminiOffline &&
        currentMode() == NetworkMode.ALLOWLISTED_CONNECTORS && GeminiRestClient.HOST in allowlistedHosts()

    fun groqPermitted(): Boolean = app.preferences.geminiConsent && app.preferences.groqFailoverEnabled &&
        !app.preferences.privacyMode && !app.preferences.geminiOffline &&
        currentMode() == NetworkMode.ALLOWLISTED_CONNECTORS && GroqFailoverClient.HOST in allowlistedHosts()

    val groqFailover = GroqFailoverClient(
        send = { request ->
            if (request.authorizationCheck?.invoke() == false) throw NetworkBlockedException("Groq failover is disabled by policy.")
            app.geminiBrain.trackRequest { httpClient.execute(request) }
        },
        keyProvider = app.preferences::readGroqApiKey,
        policyPermits = ::groqPermitted,
        modelProvider = { app.preferences.groqModel }
    )

    fun cancelGeminiRequests() {
        policyChanges.incrementAndGet()
        httpClient.cancelActiveRequests(GeminiRestClient.TOOL_ID)
    }

    val remoteLlmProvider = RemoteLlmProvider(
        endpointUrlProvider = { app.preferences.remoteLlmEndpoint },
        apiKeyProvider = app.preferences::readRemoteLlmApiKey,
        modelNameProvider = { app.preferences.remoteLlmModel },
        httpClient = httpClient,
        timeoutMsProvider = { app.preferences.remoteLlmTimeoutSec * 1000 },
        credentialsAvailable = { app.preferences.remoteLlmCredentialStatus != ApiKeyVault.Status.UNAVAILABLE }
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
        val endpoint = runCatching { java.net.URI(app.preferences.remoteLlmEndpoint) }.getOrNull()
        val privatePorts = endpoint?.host?.lowercase(java.util.Locale.ROOT)?.trim('[', ']')
            ?.takeIf(NetworkPolicyGate::isLanOrLoopbackHost)
            ?.let { host -> endpoint.port.takeIf { it in 1..65535 }?.let { mapOf(host to setOf(it)) } }
            .orEmpty()
        return NetworkPolicyConfig(
            mode = currentMode(),
            privacyMode = app.preferences.privacyMode,
            allowlistedHosts = allowlistedHosts(),
            sensitiveTerms = sensitive,
            privatePortsByHost = privatePorts
        )
    }
}
