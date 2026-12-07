package dev.mate.tools

import dev.mate.commands.ExecutionOutcome
import dev.mate.commands.MessageEvidence

/** Risk classification assigned to each tool (enforced by AutonomyPolicyEngine in Phase 4). */
enum class RiskTier {
    /** Passive / read-only local query. */
    T0,
    /** Reversible local state change or non-external app navigation. */
    T1,
    /** External communication or persistent state mutation. */
    T2,
    /** High-risk, irreversible, or security-sensitive action. */
    T3
}

/**
 * Capability-first execution layer ordered from lowest fragility (native OS API)
 * to highest fragility (Accessibility UI automation fallback).
 */
enum class ExecutionLayer(val priority: Int) {
    NATIVE_API(0),
    INTENT_OR_PROVIDER(1),
    NOTIFICATION_ACTION(2),
    ACCESSIBILITY_UI_FALLBACK(3)
}

enum class ParamType { STRING, INT, BOOLEAN, LIST }

data class ToolParamSpec(
    val name: String,
    val type: ParamType,
    val required: Boolean = false,
    val description: String = "",
    val enumValues: List<String> = emptyList()
)

data class ToolSchema(val params: List<ToolParamSpec> = emptyList()) {
    fun validate(raw: Map<String, Any?>): Result<ToolParams> {
        val normalized = LinkedHashMap<String, Any?>()
        for (spec in params) {
            val value = raw[spec.name]
            if (value == null) {
                if (spec.required) {
                    return Result.failure(IllegalArgumentException("Missing required parameter '${spec.name}'."))
                }
                continue
            }
            val coerced: Any = when (spec.type) {
                ParamType.STRING -> value.toString()
                ParamType.INT -> when (value) {
                    is Number -> value.toInt()
                    is String -> value.toIntOrNull()
                        ?: return Result.failure(IllegalArgumentException("Parameter '${spec.name}' must be an integer."))
                    else -> return Result.failure(IllegalArgumentException("Parameter '${spec.name}' must be an integer."))
                }
                ParamType.BOOLEAN -> when (value) {
                    is Boolean -> value
                    is String -> value.toBooleanStrictOrNull()
                        ?: return Result.failure(IllegalArgumentException("Parameter '${spec.name}' must be a boolean."))
                    else -> return Result.failure(IllegalArgumentException("Parameter '${spec.name}' must be a boolean."))
                }
                ParamType.LIST -> when (value) {
                    is List<*> -> value.mapNotNull { it?.toString() }
                    is String -> if (value.isBlank()) emptyList() else listOf(value)
                    else -> return Result.failure(IllegalArgumentException("Parameter '${spec.name}' must be a list."))
                }
            }
            if (spec.enumValues.isNotEmpty() && coerced is String &&
                spec.enumValues.none { it.equals(coerced, ignoreCase = true) }
            ) {
                return Result.failure(
                    IllegalArgumentException("Parameter '${spec.name}' must be one of ${spec.enumValues.joinToString(", ")}.")
                )
            }
            normalized[spec.name] = coerced
        }
        // Preserve additional untyped extras passed internally (e.g. command objects / routing metadata)
        for ((k, v) in raw) {
            if (!normalized.containsKey(k) && v != null) normalized[k] = v
        }
        return Result.success(ToolParams(normalized))
    }

    fun compactDescription(): String = if (params.isEmpty()) "{}" else {
        params.joinToString(", ", "{", "}") { p ->
            val req = if (p.required) "*" else ""
            val opts = if (p.enumValues.isNotEmpty()) "[${p.enumValues.joinToString("|")}]" else p.type.name.lowercase()
            "${p.name}$req:$opts"
        }
    }
}

class ToolParams(private val values: Map<String, Any?> = emptyMap()) {
    fun string(key: String): String? = values[key]?.toString()
    fun requiredString(key: String): String =
        string(key)?.takeIf { it.isNotBlank() } ?: error("Missing parameter '$key'")
    fun int(key: String): Int? = (values[key] as? Number)?.toInt() ?: values[key]?.toString()?.toIntOrNull()
    fun boolean(key: String): Boolean? = (values[key] as? Boolean) ?: values[key]?.toString()?.toBooleanStrictOrNull()
    @Suppress("UNCHECKED_CAST")
    fun stringList(key: String): List<String> = when (val v = values[key]) {
        is List<*> -> v.mapNotNull { it?.toString() }
        is String -> if (v.isBlank()) emptyList() else listOf(v)
        else -> emptyList()
    }
    fun rawMap(): Map<String, Any?> = values
    fun canonicalKey(): String = values.entries
        .sortedBy { it.key }
        .joinToString("&") { "${it.key}=${it.value}" }

    companion object {
        fun of(vararg pairs: Pair<String, Any?>): ToolParams = ToolParams(pairs.toMap())
    }
}

data class ToolExecutionContext(
    val threadId: String,
    val requestId: String,
    val currentPackage: String,
    val privacyMode: Boolean,
    val isDeviceLocked: Boolean,
    val fromVoice: Boolean,
    val recentApp: String? = null,
    val scheduledRunId: String? = null,
    val allowNetwork: Boolean = false,
    val extras: Map<String, Any?> = emptyMap(),
    val workflowId: String? = null,
    val workflowNodeId: String? = null,
    val scheduledChainId: Long? = null,
    val approvalId: Long? = null,
    val scheduledForegroundAuthorized: Boolean = false,
    val scheduledDeadlineMs: Long = 0L
)

data class ToolResult(
    val outcome: ExecutionOutcome,
    val output: String,
    val data: Map<String, String> = emptyMap(),
    val errorCode: String? = null,
    val messageEvidence: MessageEvidence? = null
) {
    constructor(
        success: Boolean,
        output: String,
        dispatched: Boolean = false,
        data: Map<String, String> = emptyMap(),
        awaitingInput: Boolean = false,
        needsUnlock: Boolean = false,
        errorCode: String? = null
    ) : this(
        ExecutionOutcome.fromLegacy(success, dispatched, awaitingInput, needsUnlock),
        output, data, errorCode
    )

    val success get() = outcome.verified
    val dispatched get() = outcome.dispatched
    val awaitingInput get() = outcome.awaitingInput
    val needsUnlock get() = outcome == ExecutionOutcome.PAUSED_UNLOCK
}

data class ToolDescriptor(
    val id: String,
    val name: String,
    val description: String,
    val capabilities: Set<String>,
    val parameterSchema: ToolSchema,
    val riskTier: RiskTier,
    val executionLayer: ExecutionLayer,
    val requiresForeground: Boolean,
    val requiresNetwork: Boolean
)

/**
 * Strict contract implemented by every native, intent, notification, accessibility,
 * or remote connector capability in Mate.
 */
interface AgentTool {
    val id: String
    val name: String
    val description: String
    val capabilities: Set<String> get() = emptySet()
    val parameterSchema: ToolSchema
    val riskTier: RiskTier
    val executionLayer: ExecutionLayer
    val requiresForeground: Boolean
    val requiresNetwork: Boolean

    fun canExecute(params: ToolParams, ctx: ToolExecutionContext): Boolean = true

    suspend fun execute(params: ToolParams, ctx: ToolExecutionContext): ToolResult

    fun descriptor(): ToolDescriptor = ToolDescriptor(
        id = id,
        name = name,
        description = description,
        capabilities = capabilities,
        parameterSchema = parameterSchema,
        riskTier = riskTier,
        executionLayer = executionLayer,
        requiresForeground = requiresForeground,
        requiresNetwork = requiresNetwork
    )
}
