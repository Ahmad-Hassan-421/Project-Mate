package dev.mate.dag

import dev.mate.tools.*
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

data class DagExecutionResult(
    val graphId: String,
    val status: DagGraphStatus,
    val summary: String,
    val awaitingInput: Boolean = false,
    val needsUnlock: Boolean = false,
    val awaitingApprovalNodeId: String? = null,
    val nodeOutputs: Map<String, String> = emptyMap()
)

/**
 * Persistent, resumable DAG workflow scheduler.
 * - Executes independent non-UI sibling nodes concurrently.
 * - Serializes foreground UI nodes under [foregroundUiMutex].
 * - Supports IF/ELSE branching, exponential retry backoff, crash/unlock resume,
 *   and specialized subagents.
 */
class DagExecutionEngine(
    private val store: DagStoreAdapter,
    private val toolRegistry: ToolRegistry,
    private val subagentRegistry: SubagentRegistry = SubagentRegistry(),
    private val notifyCallback: suspend (String, String) -> Unit = { _, _ -> },
    private val approvalGate: (suspend (DagNodeSpec, Map<String, Any?>, ToolExecutionContext) -> Boolean)? = null
) {
    private val foregroundUiMutex = Mutex()

    suspend fun submitAndRun(
        graph: DagGraphSpec,
        ctx: ToolExecutionContext,
        approvedNodeIds: Set<String> = emptySet(),
        preUiHook: (suspend (DagNodeSpec) -> Unit)? = null
    ): DagExecutionResult {
        val validation = DagValidator.validate(graph)
        if (validation.isFailure) {
            val msg = validation.exceptionOrNull()?.message ?: "Invalid workflow graph."
            return DagExecutionResult(graph.graphId, DagGraphStatus.FAILED, msg)
        }
        store.saveGraph(graph)
        return executeStoredGraph(graph.graphId, ctx, approvedNodeIds, preUiHook)
    }

    suspend fun resumeGraph(
        graphId: String,
        ctx: ToolExecutionContext,
        approvedNodeIds: Set<String> = emptySet(),
        rejectedNodeIds: Set<String> = emptySet(),
        preUiHook: (suspend (DagNodeSpec) -> Unit)? = null
    ): DagExecutionResult {
        val loaded = store.loadGraph(graphId)
            ?: return DagExecutionResult(graphId, DagGraphStatus.FAILED, "Workflow '$graphId' not found.")
        val validation = DagValidator.validate(loaded)
        if (validation.isFailure) {
            return DagExecutionResult(graphId, DagGraphStatus.FAILED, validation.exceptionOrNull()?.message ?: "Invalid workflow graph.")
        }

        // Recover any nodes left RUNNING across process death, or resume paused unlock/approval gates
        for (node in loaded.nodes) {
            when {
                node.id in rejectedNodeIds -> {
                    store.updateNode(
                        graphId,
                        node.copy(status = DagNodeStatus.FAILED, errorDetail = "Rejected by user.")
                    )
                }
                node.status == DagNodeStatus.AWAITING_APPROVAL && node.id in approvedNodeIds -> {
                    val nextStatus = if (node.type == DagNodeType.APPROVAL_GATE) {
                        DagNodeStatus.SUCCEEDED
                    } else {
                        DagNodeStatus.PENDING
                    }
                    val outJson = if (nextStatus == DagNodeStatus.SUCCEEDED) {
                        JsonCodec.encode(mapOf("output" to "Approved", "success" to true))
                    } else node.outputPayloadJson
                    store.updateNode(
                        graphId,
                        node.copy(status = nextStatus, outputPayloadJson = outJson, errorDetail = "")
                    )
                }
                node.status == DagNodeStatus.RUNNING ||
                    (node.status == DagNodeStatus.PAUSED_UNLOCK && !ctx.isDeviceLocked) -> {
                    store.updateNode(graphId, node.copy(status = DagNodeStatus.PENDING))
                }
            }
        }
        return executeStoredGraph(graphId, ctx, approvedNodeIds, preUiHook)
    }

    private suspend fun executeStoredGraph(
        graphId: String,
        ctx: ToolExecutionContext,
        approvedNodeIds: Set<String>,
        preUiHook: (suspend (DagNodeSpec) -> Unit)?
    ): DagExecutionResult {
        store.updateGraphStatus(graphId, DagGraphStatus.RUNNING, "Running workflow…")

        while (true) {
            val graph = store.loadGraph(graphId)
                ?: return DagExecutionResult(graphId, DagGraphStatus.FAILED, "Workflow disappeared during execution.")
            val nodeMap = graph.nodes.associateBy { it.id }

            // Check if any node explicitly failed or paused
            val failed = graph.nodes.firstOrNull { it.status == DagNodeStatus.FAILED }
            if (failed != null) {
                val msg = failed.errorDetail.ifBlank { "${failed.title} failed." }
                store.updateGraphStatus(graphId, DagGraphStatus.FAILED, msg)
                return DagExecutionResult(graphId, DagGraphStatus.FAILED, msg, nodeOutputs = extractOutputs(graph.nodes))
            }
            val pausedUnlock = graph.nodes.firstOrNull { it.status == DagNodeStatus.PAUSED_UNLOCK }
            if (pausedUnlock != null) {
                val msg = pausedUnlock.errorDetail.ifBlank { "Waiting for phone unlock." }
                store.updateGraphStatus(graphId, DagGraphStatus.PAUSED_UNLOCK, msg)
                return DagExecutionResult(graphId, DagGraphStatus.PAUSED_UNLOCK, msg, needsUnlock = true, nodeOutputs = extractOutputs(graph.nodes))
            }
            val pausedApproval = graph.nodes.firstOrNull { it.status == DagNodeStatus.AWAITING_APPROVAL }
            if (pausedApproval != null) {
                val msg = pausedApproval.errorDetail.ifBlank { "Awaiting approval for ${pausedApproval.title}." }
                store.updateGraphStatus(graphId, DagGraphStatus.AWAITING_APPROVAL, msg)
                return DagExecutionResult(
                    graphId,
                    DagGraphStatus.AWAITING_APPROVAL,
                    msg,
                    awaitingApprovalNodeId = pausedApproval.id,
                    nodeOutputs = extractOutputs(graph.nodes)
                )
            }

            // Collect ready PENDING nodes whose dependencies are all terminal (SUCCEEDED or SKIPPED)
            val ready = graph.nodes.filter { node ->
                node.status == DagNodeStatus.PENDING &&
                    node.dependsOn.all { depId ->
                        val depStatus = nodeMap[depId]?.status
                        depStatus == DagNodeStatus.SUCCEEDED || depStatus == DagNodeStatus.SKIPPED
                    }
            }

            if (ready.isEmpty()) {
                val allTerminal = graph.nodes.all { it.status == DagNodeStatus.SUCCEEDED || it.status == DagNodeStatus.SKIPPED }
                return if (allTerminal) {
                    val lastOutput = graph.nodes.lastOrNull { it.status == DagNodeStatus.SUCCEEDED }
                        ?.let { extractTextOutput(it.outputPayloadJson) }
                        ?.ifBlank { null }
                        ?: "Workflow completed."
                    store.updateGraphStatus(graphId, DagGraphStatus.SUCCEEDED, lastOutput)
                    DagExecutionResult(graphId, DagGraphStatus.SUCCEEDED, lastOutput, nodeOutputs = extractOutputs(graph.nodes))
                } else {
                    val msg = "Workflow stalled with unresolved pending nodes."
                    store.updateGraphStatus(graphId, DagGraphStatus.FAILED, msg)
                    DagExecutionResult(graphId, DagGraphStatus.FAILED, msg, nodeOutputs = extractOutputs(graph.nodes))
                }
            }

            // Execute ready sibling wave concurrently (foreground UI nodes acquire foregroundUiMutex)
            val waveResults = coroutineScope {
                ready.map { node ->
                    async { executeSingleNode(graphId, node, nodeMap, ctx, approvedNodeIds, preUiHook) }
                }.awaitAll()
            }

            // If any node requested interactive input, pause cleanly
            val interactive = waveResults.firstOrNull { it.awaitingInput }
            if (interactive != null) {
                return DagExecutionResult(
                    graphId,
                    DagGraphStatus.PAUSED_UNLOCK,
                    interactive.output,
                    awaitingInput = true,
                    nodeOutputs = extractOutputs(store.loadGraph(graphId)?.nodes.orEmpty())
                )
            }
        }
    }

    private suspend fun executeSingleNode(
        graphId: String,
        initialNode: DagNodeSpec,
        nodeMap: Map<String, DagNodeSpec>,
        ctx: ToolExecutionContext,
        approvedNodeIds: Set<String>,
        preUiHook: (suspend (DagNodeSpec) -> Unit)?
    ): ToolResult {
        var node = initialNode
        // If any dependency was SKIPPED (from an unchosen branch), and ALL dependencies were SKIPPED, skip this node too
        if (node.dependsOn.isNotEmpty() && node.dependsOn.all { nodeMap[it]?.status == DagNodeStatus.SKIPPED }) {
            store.updateNode(graphId, node.copy(status = DagNodeStatus.SKIPPED))
            return ToolResult(true, "Skipped")
        }

        store.updateNode(graphId, node.copy(status = DagNodeStatus.RUNNING))

        return when (node.type) {
            DagNodeType.CONDITION_BRANCH -> {
                val matched = evaluateCondition(node.conditionExpr, nodeMap)
                val toSkip = if (matched) node.falseBranchNodes else node.trueBranchNodes
                for (skipId in toSkip) {
                    nodeMap[skipId]?.let { target ->
                        if (target.status == DagNodeStatus.PENDING) {
                            store.updateNode(graphId, target.copy(status = DagNodeStatus.SKIPPED))
                        }
                    }
                }
                val outJson = JsonCodec.encode(mapOf("output" to matched.toString(), "success" to true, "branch" to if (matched) "true" else "false"))
                store.updateNode(graphId, node.copy(status = DagNodeStatus.SUCCEEDED, outputPayloadJson = outJson))
                ToolResult(true, if (matched) "Condition true" else "Condition false")
            }

            DagNodeType.WAIT_EVENT -> {
                val params = parseResolvedParams(node.inputTemplateJson, nodeMap)
                val eventKind = params["event"]?.toString()?.lowercase() ?: "unlock"
                if (eventKind == "unlock" && ctx.isDeviceLocked) {
                    val reason = "Unlock your phone before continuing ${node.title}."
                    store.updateNode(graphId, node.copy(status = DagNodeStatus.PAUSED_UNLOCK, errorDetail = reason))
                    ToolResult(false, reason, needsUnlock = true)
                } else {
                    val delayMs = (params["delayMs"] as? Number)?.toLong()?.coerceIn(0L, 5000L) ?: 0L
                    if (delayMs > 0L) delay(delayMs)
                    val outJson = JsonCodec.encode(mapOf("output" to "Event satisfied", "success" to true))
                    store.updateNode(graphId, node.copy(status = DagNodeStatus.SUCCEEDED, outputPayloadJson = outJson))
                    ToolResult(true, "Event satisfied")
                }
            }

            DagNodeType.APPROVAL_GATE -> {
                if (node.id in approvedNodeIds) {
                    val outJson = JsonCodec.encode(mapOf("output" to "Approved", "success" to true))
                    store.updateNode(graphId, node.copy(status = DagNodeStatus.SUCCEEDED, outputPayloadJson = outJson))
                    ToolResult(true, "Approved")
                } else {
                    val reason = "Awaiting approval: ${node.title}"
                    store.updateNode(graphId, node.copy(status = DagNodeStatus.AWAITING_APPROVAL, errorDetail = reason))
                    ToolResult(false, reason)
                }
            }

            DagNodeType.USER_NOTIFY -> {
                val params = parseResolvedParams(node.inputTemplateJson, nodeMap)
                val message = params["message"]?.toString() ?: node.title
                notifyCallback(node.title, message)
                val outJson = JsonCodec.encode(mapOf("output" to message, "success" to true))
                store.updateNode(graphId, node.copy(status = DagNodeStatus.SUCCEEDED, outputPayloadJson = outJson))
                ToolResult(true, message)
            }

            DagNodeType.TOOL_CALL, DagNodeType.SUBAGENT_CALL -> {
                val resolvedParams = parseResolvedParams(node.inputTemplateJson, nodeMap)
                if (node.id !in approvedNodeIds && approvalGate != null) {
                    val allowed = approvalGate.invoke(node, resolvedParams, ctx)
                    if (!allowed) {
                        val reason = "Awaiting approval for ${node.title}."
                        store.updateNode(
                            graphId,
                            node.copy(status = DagNodeStatus.AWAITING_APPROVAL, errorDetail = reason)
                        )
                        return ToolResult(false, reason)
                    }
                }
                val execCtx = if (node.id in approvedNodeIds) {
                    ctx.copy(extras = ctx.extras + ("dagApproved" to true))
                } else ctx
                val maxAttempts = node.maxRetries.coerceAtLeast(0) + 1
                var lastResult = ToolResult(false, "Execution did not run.")

                for (attempt in 0 until maxAttempts) {
                    if (node.requiresForegroundUi && execCtx.isDeviceLocked) {
                        val reason = "Unlock your phone before running ${node.title}."
                        store.updateNode(graphId, node.copy(status = DagNodeStatus.PAUSED_UNLOCK, errorDetail = reason))
                        return ToolResult(false, reason, needsUnlock = true)
                    }

                    lastResult = if (node.requiresForegroundUi) {
                        foregroundUiMutex.withLock {
                            preUiHook?.invoke(node)
                            invokeToolOrSubagent(node, resolvedParams, execCtx)
                        }
                    } else {
                        invokeToolOrSubagent(node, resolvedParams, execCtx)
                    }

                    if (lastResult.needsUnlock) {
                        store.updateNode(graphId, node.copy(status = DagNodeStatus.PAUSED_UNLOCK, errorDetail = lastResult.output))
                        return lastResult
                    }
                    if (lastResult.success || lastResult.awaitingInput || lastResult.dispatched) {
                        val outJson = JsonCodec.encode(mapOf("output" to lastResult.output, "success" to lastResult.success))
                        store.updateNode(
                            graphId,
                            node.copy(status = DagNodeStatus.SUCCEEDED, retryCount = attempt, outputPayloadJson = outJson, errorDetail = "")
                        )
                        return lastResult
                    }

                    if (attempt < maxAttempts - 1) {
                        val nextRetry = attempt + 1
                        node = node.copy(retryCount = nextRetry, errorDetail = lastResult.output)
                        store.updateNode(graphId, node)
                        val backoff = (node.retryDelayMs.coerceAtLeast(10L)) * (1L shl attempt)
                        delay(backoff.coerceAtMost(5000L))
                    }
                }

                store.updateNode(
                    graphId,
                    node.copy(status = DagNodeStatus.FAILED, retryCount = maxAttempts - 1, errorDetail = lastResult.output)
                )
                lastResult
            }
        }
    }

    private suspend fun invokeToolOrSubagent(
        node: DagNodeSpec,
        resolvedParams: Map<String, Any?>,
        ctx: ToolExecutionContext
    ): ToolResult {
        if (node.type == DagNodeType.SUBAGENT_CALL) {
            val sub = subagentRegistry.get(node.toolOrSubagentId)
                ?: return ToolResult(false, "Subagent '${node.toolOrSubagentId}' is not registered.", errorCode = "SUBAGENT_MISSING")
            return sub.run(resolvedParams, ctx)
        }

        val target = node.toolOrSubagentId
        if (target.startsWith("cap:")) {
            val cap = target.removePrefix("cap:")
            val (_, res) = toolRegistry.executeCapability(cap, resolvedParams, ctx, allowUiFallback = true)
            return res
        }
        val tool = toolRegistry.get(target)
            ?: return ToolResult(false, "Tool '$target' is not registered.", errorCode = "TOOL_MISSING")
        val validated = tool.parameterSchema.validate(resolvedParams)
        if (validated.isFailure) {
            return ToolResult(false, validated.exceptionOrNull()?.message ?: "Invalid tool parameters.", errorCode = "INVALID_PARAMS")
        }
        if (tool.requiresNetwork && !ctx.allowNetwork) {
            return ToolResult(false, "Network tool '${tool.id}' blocked in offline mode.", errorCode = "NETWORK_BLOCKED")
        }
        return tool.execute(validated.getOrThrow(), ctx)
    }

    private fun parseResolvedParams(templateJson: String, nodeMap: Map<String, DagNodeSpec>): Map<String, Any?> {
        val rawMap = JsonCodec.parseObject(templateJson).getOrElse { emptyMap() }
        if (rawMap.isEmpty()) return emptyMap()
        return rawMap.mapValues { (_, v) ->
            if (v is String) resolveTemplateString(v, nodeMap) else v
        }
    }

    private fun resolveTemplateString(text: String, nodeMap: Map<String, DagNodeSpec>): String {
        val regex = Regex("\\{\\{([a-zA-Z0-9_.-]+)\\.(output|success)\\}\\}")
        return regex.replace(text) { m ->
            val refId = m.groupValues[1]
            val field = m.groupValues[2]
            val refNode = nodeMap[refId] ?: return@replace ""
            val parsed = JsonCodec.parseObject(refNode.outputPayloadJson).getOrNull()
            when (field) {
                "success" -> (parsed?.get("success")?.toString() ?: (refNode.status == DagNodeStatus.SUCCEEDED).toString())
                else -> parsed?.get("output")?.toString().orEmpty()
            }
        }
    }

    private fun evaluateCondition(expr: String, nodeMap: Map<String, DagNodeSpec>): Boolean {
        val resolved = resolveTemplateString(expr, nodeMap).trim()
        if (resolved.equals("true", ignoreCase = true)) return true
        if (resolved.equals("false", ignoreCase = true) || resolved.isEmpty()) return false

        Regex("^(.+?)\\s+contains\\s+(.+)$", RegexOption.IGNORE_CASE).matchEntire(resolved)?.let { m ->
            return m.groupValues[1].trim().contains(m.groupValues[2].trim().trim('"', '\''), ignoreCase = true)
        }
        Regex("^(.+?)\\s*(==|!=|>=|<=|>|<)\\s*(.+)$").matchEntire(resolved)?.let { m ->
            val left = m.groupValues[1].trim().trim('"', '\'')
            val op = m.groupValues[2]
            val right = m.groupValues[3].trim().trim('"', '\'')
            val ln = left.toDoubleOrNull()
            val rn = right.toDoubleOrNull()
            return when (op) {
                "==" -> left.equals(right, ignoreCase = true)
                "!=" -> !left.equals(right, ignoreCase = true)
                ">" -> ln != null && rn != null && ln > rn
                "<" -> ln != null && rn != null && ln < rn
                ">=" -> ln != null && rn != null && ln >= rn
                "<=" -> ln != null && rn != null && ln <= rn
                else -> false
            }
        }
        return resolved.isNotBlank()
    }

    private fun extractTextOutput(payloadJson: String): String {
        val obj = JsonCodec.parseObject(payloadJson).getOrNull() ?: return ""
        return obj["output"]?.toString().orEmpty()
    }

    private fun extractOutputs(nodes: List<DagNodeSpec>): Map<String, String> =
        nodes.associate { it.id to extractTextOutput(it.outputPayloadJson) }
}
