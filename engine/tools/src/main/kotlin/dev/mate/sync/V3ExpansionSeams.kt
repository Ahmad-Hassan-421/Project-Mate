package dev.mate.sync

import dev.mate.tools.ToolExecutionContext
import dev.mate.tools.ToolParams
import dev.mate.tools.ToolResult

/**
 * Future v3.0 Laptop / Companion Expansion Seams (interfaces + no-op default bindings only).
 * No desktop companion daemons or P2P sync implementations are included in v2.0.
 */
data class SyncDeltaEnvelope(
    val entityType: String,
    val uuid: String,
    val updatedAt: Long,
    val originDeviceId: String,
    val payloadJson: String
)

interface DeviceSyncTransport {
    val isConnected: Boolean
    suspend fun pushDeltas(deltas: List<SyncDeltaEnvelope>): Result<Int>
    suspend fun pullDeltas(sinceTimestampMs: Long): Result<List<SyncDeltaEnvelope>>
}

interface RemoteComputeDelegate {
    val isRemoteComputeAvailable: Boolean
    suspend fun offloadPrompt(prompt: String, capabilityHints: List<String>): Result<String>
}

interface CrossDeviceToolProxy {
    suspend fun invokeRemoteTool(
        targetDeviceId: String,
        toolId: String,
        params: ToolParams,
        ctx: ToolExecutionContext
    ): ToolResult
}

class NoOpDeviceSyncTransport : DeviceSyncTransport {
    override val isConnected: Boolean = false
    override suspend fun pushDeltas(deltas: List<SyncDeltaEnvelope>): Result<Int> = Result.success(0)
    override suspend fun pullDeltas(sinceTimestampMs: Long): Result<List<SyncDeltaEnvelope>> = Result.success(emptyList())
}

class NoOpRemoteComputeDelegate : RemoteComputeDelegate {
    override val isRemoteComputeAvailable: Boolean = false
    override suspend fun offloadPrompt(prompt: String, capabilityHints: List<String>): Result<String> =
        Result.failure(UnsupportedOperationException("Remote compute is disabled in v2.0 Mobile."))
}

class NoOpCrossDeviceToolProxy : CrossDeviceToolProxy {
    override suspend fun invokeRemoteTool(
        targetDeviceId: String,
        toolId: String,
        params: ToolParams,
        ctx: ToolExecutionContext
    ): ToolResult = ToolResult(false, "Cross-device execution is reserved for v3.0.", errorCode = "V3_NOT_ENABLED")
}

data class V3ExpansionBindings(
    val syncTransport: DeviceSyncTransport = NoOpDeviceSyncTransport(),
    val computeDelegate: RemoteComputeDelegate = NoOpRemoteComputeDelegate(),
    val toolProxy: CrossDeviceToolProxy = NoOpCrossDeviceToolProxy()
)
