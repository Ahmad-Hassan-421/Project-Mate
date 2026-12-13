package dev.mate.assistant

import dev.mate.network.HttpRequestSpec
import dev.mate.network.SafeHttpClient
import dev.mate.tools.JsonCodec
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import java.net.URI

internal data class CloudSyncState(
    val connected: Boolean = false,
    val activeProvider: String = "offline",
    val dailySpentUsd: Double = 0.0,
    val dailyBudgetUsd: Double = 5.0,
    val pendingApprovalsCount: Int = 0,
    val activeTasksCount: Int = 0,
    val artifactsCount: Int = 0,
    val lastSyncSummary: String = "Cloud sync disabled"
)

internal data class CloudApprovalItem(
    val id: String,
    val actionType: String,
    val destination: String,
    val payloadPreview: String
)

internal data class CloudTaskItem(
    val id: String,
    val title: String,
    val status: String
)

internal data class CloudArtifactItem(
    val id: String,
    val title: String,
    val type: String,
    val version: Long,
    val content: String
)

/**
 * Syncs mobile workspace with Mate Cloud API (Render FastAPI) strictly through [SafeHttpClient] / [NetworkPolicyGate].
 */
internal class CloudSyncClient(
    private val app: MateApp,
    private val httpClient: SafeHttpClient
) {
    private val _state = MutableStateFlow(CloudSyncState())
    val state = _state.asStateFlow()

    private val _tasks = MutableStateFlow<List<CloudTaskItem>>(emptyList())
    val tasks = _tasks.asStateFlow()

    private val _approvals = MutableStateFlow<List<CloudApprovalItem>>(emptyList())
    val approvals = _approvals.asStateFlow()

    private val _artifacts = MutableStateFlow<List<CloudArtifactItem>>(emptyList())
    val artifacts = _artifacts.asStateFlow()

    fun isConfiguredAndPermitted(): Boolean {
        if (!app.preferences.cloudSyncEnabled) return false
        if (!app.network.isNetworkEnabled()) return false
        val base = cleanBaseUrl() ?: return false
        val host = runCatching { URI(base).host?.lowercase() }.getOrNull() ?: return false
        return app.network.currentMode() == dev.mate.network.NetworkMode.ALLOWLISTED_CONNECTORS &&
            host in app.network.allowlistedHosts()
    }

    suspend fun refresh(): CloudSyncState = withContext(Dispatchers.IO) {
        val base = cleanBaseUrl()
        if (!isConfiguredAndPermitted() || base == null) {
            val disabled = CloudSyncState(lastSyncSummary = "Cloud sync off or host not allowlisted")
            _state.value = disabled
            return@withContext disabled
        }
        return@withContext runCatching {
            val wsResp = request("GET", "$base/api/workspace")
            val tskResp = request("GET", "$base/api/tasks")
            val aprResp = request("GET", "$base/api/approvals?status=pending")
            val artResp = request("GET", "$base/api/artifacts")

            val ws = JsonCodec.parseStrictObject(wsResp).getOrDefault(emptyMap())
            val llm = ws["llm"] as? Map<*, *>
            val user = ws["user"] as? Map<*, *>

            val tskRoot = JsonCodec.parseStrictObject(tskResp).getOrDefault(emptyMap())
            val parsedTasks = ((tskRoot["tasks"] as? List<*>) ?: emptyList<Any>()).mapNotNull { row ->
                val m = row as? Map<*, *> ?: return@mapNotNull null
                CloudTaskItem(
                    id = m["id"]?.toString() ?: return@mapNotNull null,
                    title = m["title"]?.toString() ?: "Task",
                    status = m["status"]?.toString() ?: "active"
                )
            }

            val aprRoot = JsonCodec.parseStrictObject(aprResp).getOrDefault(emptyMap())
            val parsedApprovals = ((aprRoot["approvals"] as? List<*>) ?: emptyList<Any>()).mapNotNull { row ->
                val m = row as? Map<*, *> ?: return@mapNotNull null
                CloudApprovalItem(
                    id = m["id"]?.toString() ?: return@mapNotNull null,
                    actionType = m["action_type"]?.toString() ?: "action",
                    destination = m["destination"]?.toString() ?: "external",
                    payloadPreview = m["payload_preview"]?.toString() ?: ""
                )
            }

            val artRoot = JsonCodec.parseStrictObject(artResp).getOrDefault(emptyMap())
            val parsedArtifacts = ((artRoot["artifacts"] as? List<*>) ?: emptyList<Any>()).mapNotNull { row ->
                val m = row as? Map<*, *> ?: return@mapNotNull null
                CloudArtifactItem(
                    id = m["id"]?.toString() ?: return@mapNotNull null,
                    title = m["title"]?.toString() ?: "Deliverable",
                    type = m["type"]?.toString() ?: "brief",
                    version = (m["version"] as? Number)?.toLong() ?: 1L,
                    content = m["content"]?.toString() ?: ""
                )
            }

            _tasks.value = parsedTasks
            _approvals.value = parsedApprovals
            _artifacts.value = parsedArtifacts

            val next = CloudSyncState(
                connected = true,
                activeProvider = llm?.get("active_provider")?.toString() ?: "gemini",
                dailySpentUsd = (user?.get("daily_spent_usd") as? Number)?.toDouble() ?: 0.0,
                dailyBudgetUsd = (user?.get("token_budget_daily") as? Number)?.toDouble() ?: 5.0,
                pendingApprovalsCount = parsedApprovals.size,
                activeTasksCount = parsedTasks.count { it.status != "done" },
                artifactsCount = parsedArtifacts.size,
                lastSyncSummary = "Synced cleanly"
            )
            _state.value = next
            next
        }.getOrElse { err ->
            val failed = _state.value.copy(connected = false, lastSyncSummary = err.message ?: "Sync failed")
            _state.value = failed
            failed
        }
    }

    suspend fun sendCloudMessage(text: String): String? = withContext(Dispatchers.IO) {
        val base = cleanBaseUrl() ?: return@withContext null
        if (!isConfiguredAndPermitted()) return@withContext null
        val body = JsonCodec.encode(mapOf("agent_id" to "agt_primary", "channel_id" to "chn_general", "content" to text))
        val raw = request("POST", "$base/api/messages", body)
        val root = JsonCodec.parseStrictObject(raw).getOrNull() ?: return@withContext null
        val reply = root["reply"] as? Map<*, *> ?: return@withContext null
        refresh()
        reply["content"]?.toString()
    }

    suspend fun completeTask(taskId: String): Boolean = withContext(Dispatchers.IO) {
        val base = cleanBaseUrl() ?: return@withContext false
        if (!isConfiguredAndPermitted()) return@withContext false
        runCatching {
            request("POST", "$base/api/tasks/$taskId/complete", "{}")
            refresh()
            true
        }.getOrDefault(false)
    }

    suspend fun decideApproval(approvalId: String, approve: Boolean): Boolean = withContext(Dispatchers.IO) {
        val base = cleanBaseUrl() ?: return@withContext false
        if (!isConfiguredAndPermitted()) return@withContext false
        val body = JsonCodec.encode(mapOf("decision" to if (approve) "approved" else "rejected"))
        runCatching {
            request("POST", "$base/api/approvals/$approvalId/decide", body)
            refresh()
            true
        }.getOrDefault(false)
    }

    suspend fun createArtifact(title: String, content: String, type: String = "brief"): Boolean = withContext(Dispatchers.IO) {
        val base = cleanBaseUrl() ?: return@withContext false
        if (!isConfiguredAndPermitted()) return@withContext false
        val body = JsonCodec.encode(mapOf("title" to title, "content" to content, "type" to type, "channel_id" to "chn_general"))
        runCatching {
            request("POST", "$base/api/artifacts", body)
            refresh()
            true
        }.getOrDefault(false)
    }

    suspend fun editArtifact(artifactId: String, content: String, title: String? = null): Boolean = withContext(Dispatchers.IO) {
        val base = cleanBaseUrl() ?: return@withContext false
        if (!isConfiguredAndPermitted()) return@withContext false
        val map = buildMap<String, Any?> {
            put("content", content)
            if (title != null) put("title", title)
        }
        runCatching {
            request("PATCH", "$base/api/artifacts/$artifactId", JsonCodec.encode(map))
            refresh()
            true
        }.getOrDefault(false)
    }

    private suspend fun request(method: String, url: String, body: String? = null): String {
        val resp = httpClient.execute(
            HttpRequestSpec(
                url = url,
                method = method,
                headers = mapOf("Content-Type" to "application/json"),
                body = body,
                toolId = "cloud.sync",
                timeoutMs = 10_000,
                maxRequestBytes = 32 * 1024,
                maxResponseBytes = 256 * 1024,
                authorizationCheck = ::isConfiguredAndPermitted
            )
        )
        if (resp.statusCode !in 200..299) throw IllegalStateException("HTTP ${resp.statusCode}")
        return resp.body
    }

    private fun cleanBaseUrl(): String? {
        val raw = app.preferences.backendUrl.trim().trimEnd('/')
        if (!raw.startsWith("https://") && !raw.startsWith("http://")) return null
        return raw
    }
}
