package dev.mate.tools

import dev.mate.commands.ExecutionOutcome
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

/**
 * Central capability-first registry for all Mate tools.
 * Resolves capabilities by ExecutionLayer priority (NATIVE_API -> INTENT_OR_PROVIDER ->
 * NOTIFICATION_ACTION -> ACCESSIBILITY_UI_FALLBACK) so fragile UI automation is only
 * used when higher-reliability native capabilities cannot fulfill the request.
 */
class ToolRegistry {
    private val tools = ConcurrentHashMap<String, AgentTool>()

    fun register(tool: AgentTool) {
        tools[tool.id] = tool
    }

    fun registerAll(items: Iterable<AgentTool>) {
        items.forEach(::register)
    }

    fun unregister(id: String): AgentTool? = tools.remove(id)

    fun unregisterByPrefix(prefix: String): Int {
        val matching = tools.keys.filter { it.startsWith(prefix) }
        matching.forEach { tools.remove(it) }
        return matching.size
    }

    fun get(id: String): AgentTool? = tools[id]

    fun all(): List<AgentTool> = tools.values.sortedWith(
        compareBy<AgentTool> { it.executionLayer.priority }.thenBy { it.id }
    )

    fun descriptors(): List<ToolDescriptor> = all().map { it.descriptor() }

    /**
     * Returns all tools advertising [capability], sorted by ExecutionLayer priority
     * (NATIVE_API first, ACCESSIBILITY_UI_FALLBACK last).
     */
    fun findByCapability(
        capability: String,
        allowUiFallback: Boolean = true,
        allowNetwork: Boolean = true
    ): List<AgentTool> {
        val key = capability.trim().lowercase(Locale.ROOT)
        return tools.values
            .filter { tool ->
                tool.capabilities.any { it.equals(key, ignoreCase = true) } &&
                    (allowUiFallback || tool.executionLayer != ExecutionLayer.ACCESSIBILITY_UI_FALLBACK) &&
                    (allowNetwork || !tool.requiresNetwork)
            }
            .sortedWith(compareBy<AgentTool> { it.executionLayer.priority }.thenBy { it.id })
    }

    /**
     * Resolves the highest-priority eligible tool for [capability] given [params] and [ctx].
     */
    fun resolveCapability(
        capability: String,
        params: ToolParams,
        ctx: ToolExecutionContext,
        allowUiFallback: Boolean = true
    ): AgentTool? = findByCapability(capability, allowUiFallback, allowNetwork = ctx.allowNetwork)
        .firstOrNull { tool ->
            (!tool.requiresForeground || !ctx.isDeviceLocked) && tool.canExecute(params, ctx)
        }

    /**
     * Executes [capability] using capability-first fallback across layers:
     * tries NATIVE_API -> INTENT_OR_PROVIDER -> NOTIFICATION_ACTION -> ACCESSIBILITY_UI_FALLBACK.
     */
    suspend fun executeCapability(
        capability: String,
        rawParams: Map<String, Any?>,
        ctx: ToolExecutionContext,
        allowUiFallback: Boolean = true,
        avoidToolIds: Set<String> = emptySet()
    ): Pair<AgentTool?, ToolResult> {
        val candidates = findByCapability(capability, allowUiFallback, allowNetwork = ctx.allowNetwork)
            .filterNot { it.id in avoidToolIds }
        if (candidates.isEmpty()) {
            if (!ctx.allowNetwork && findByCapability(capability, allowUiFallback).any { it.id !in avoidToolIds }) {
                return null to ToolResult(ExecutionOutcome.WAITING_NETWORK, "Capability '$capability' requires network access.")
            }
            return null to ToolResult(
                outcome = ExecutionOutcome.UNSUPPORTED,
                output = "No registered tool provides capability '$capability'.",
                errorCode = "CAPABILITY_UNAVAILABLE"
            )
        }

        var lastFailure: Pair<AgentTool?, ToolResult>? = null
        for (tool in candidates) {
            val validated = tool.parameterSchema.validate(rawParams)
            if (validated.isFailure) {
                lastFailure = tool to ToolResult(
                    success = false,
                    output = validated.exceptionOrNull()?.message ?: "Invalid parameters.",
                    errorCode = "INVALID_PARAMS"
                )
                continue
            }
            val params = validated.getOrThrow()
            if (!tool.canExecute(params, ctx)) {
                continue
            }
            if (tool.requiresForeground && ctx.isDeviceLocked) {
                lastFailure = tool to ToolResult(
                    success = false,
                    output = "Unlock your phone before running ${tool.name}.",
                    needsUnlock = true,
                    errorCode = "DEVICE_LOCKED"
                )
                continue
            }
            val result = tool.execute(params, ctx)
            if (result.outcome !in setOf(ExecutionOutcome.FAILED, ExecutionOutcome.WAITING_PERMISSIONS)) {
                return tool to result
            }
            lastFailure = tool to result
        }
        return lastFailure ?: (null to ToolResult(
            success = false,
            output = "No eligible tool could execute capability '$capability'.",
            errorCode = "NO_ELIGIBLE_TOOL"
        ))
    }

    fun search(query: String, maxResults: Int = 8, allowNetwork: Boolean = true): List<ToolDescriptor> {
        val tokens = query.lowercase(Locale.ROOT)
            .split(Regex("[^a-z0-9_]+"))
            .filter { it.length >= 2 }
        if (tokens.isEmpty()) return descriptors().filter { allowNetwork || !it.requiresNetwork }.take(maxResults)
        return all()
            .filter { allowNetwork || !it.requiresNetwork }
            .map { tool ->
                val haystack = buildString {
                    append(tool.id).append(' ')
                    append(tool.name).append(' ')
                    append(tool.description).append(' ')
                    append(tool.capabilities.joinToString(" "))
                }.lowercase(Locale.ROOT)
                val hits = tokens.count { haystack.contains(it) }
                val layerBonus = (4 - tool.executionLayer.priority) * 0.1
                tool to (hits + layerBonus)
            }
            .sortedByDescending { it.second }
            .take(maxResults)
            .map { it.first.descriptor() }
    }
}
