package dev.mate.dag

import dev.mate.commands.ExecutionOutcome
import dev.mate.commands.MessageEvidence
import dev.mate.tools.*
import kotlinx.coroutines.CancellationException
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
    val awaitingApprovalNodeId: String? = null,
    val nodeOutputs: Map<String, String> = emptyMap(),
    val messageEvidence: MessageEvidence? = null
) {
    val awaitingInput get() = status.awaitingInput
    val needsUnlock get() = status == DagGraphStatus.PAUSED_UNLOCK
}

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
    private val approvalGate: (suspend (DagNodeSpec, Map<String, Any?>, ToolExecutionContext) -> Boolean)? = null,
    private val executionGate: (suspend (DagNodeSpec, ToolExecutionContext) -> ToolResult?)? = null
) {
    private val foregroundUiMutex = Mutex()
    private class GraphLock(val mutex: Mutex = Mutex(), var users: Int = 0)
    private val graphLocks = mutableMapOf<String, GraphLock>()

    private suspend fun runExclusively(graphId: String, run: suspend () -> DagExecutionResult): DagExecutionResult {
        val lock = synchronized(graphLocks) {
            graphLocks.getOrPut(graphId) { GraphLock() }.also { it.users++ }
        }
        return try {
            lock.mutex.withLock { run() }
        } finally {
            synchronized(graphLocks) {
                lock.users--
                if (lock.users == 0) graphLocks.remove(graphId)
            }
        }
    }

    suspend fun submitAndRun(
        graph: DagGraphSpec,
        ctx: ToolExecutionContext,
        approvedNodeIds: Set<String> = emptySet(),
        preUiHook: (suspend (DagNodeSpec) -> Unit)? = null
    ): DagExecutionResult = runExclusively(graph.graphId) {
        val existing = store.loadGraph(graph.graphId)
        if (existing != null) {
            return@runExclusively DagExecutionResult(
                existing.graphId, existing.status, existing.summary.ifBlank { "Workflow already exists." },
                nodeOutputs = extractOutputs(existing.nodes)
            )
        }
        val validation = DagValidator.validate(graph)
        if (validation.isFailure) {
            val msg = validation.exceptionOrNull()?.message ?: "Invalid workflow graph."
            return@runExclusively DagExecutionResult(graph.graphId, DagGraphStatus.FAILED, msg)
        }
        store.saveGraph(graph)
        executeStoredGraph(graph.graphId, ctx, approvedNodeIds, preUiHook)
    }

    suspend fun resumeGraph(
        graphId: String,
        ctx: ToolExecutionContext,
        approvedNodeIds: Set<String> = emptySet(),
        rejectedNodeIds: Set<String> = emptySet(),
        expiredNodeIds: Set<String> = emptySet(),
        inputResult: ToolResult? = null,
        screenReviewResult: Pair<String, ToolResult>? = null,
        preUiHook: (suspend (DagNodeSpec) -> Unit)? = null
    ): DagExecutionResult = runExclusively(graphId) {
        val loaded = store.loadGraph(graphId)
            ?: return@runExclusively DagExecutionResult(graphId, DagGraphStatus.FAILED, "Workflow '$graphId' not found.")
        if (loaded.status in setOf(DagGraphStatus.EXPIRED, DagGraphStatus.CANCELLED)) {
            return@runExclusively DagExecutionResult(graphId, loaded.status, loaded.summary)
        }
        val validation = DagValidator.validate(loaded)
        if (validation.isFailure) {
            return@runExclusively DagExecutionResult(graphId, DagGraphStatus.FAILED, validation.exceptionOrNull()?.message ?: "Invalid workflow graph.")
        }

        val inputNode = loaded.nodes.singleOrNull { it.status.awaitingInput }
        for (node in loaded.nodes) {
            when {
                node.status == DagNodeStatus.AWAITING_APPROVAL && node.outputPayloadJson.isNotBlank() &&
                    node.id == screenReviewResult?.first -> {
                    saveToolOutcome(graphId, node, screenReviewResult.second, node.retryCount)
                }
                node.status == DagNodeStatus.AWAITING_APPROVAL && node.id in expiredNodeIds -> {
                    store.updateNode(graphId, node.copy(status = DagNodeStatus.EXPIRED, errorDetail = "Approval expired."))
                }
                node.status == DagNodeStatus.AWAITING_APPROVAL && node.id in rejectedNodeIds -> {
                    store.updateNode(
                        graphId,
                        node.copy(status = DagNodeStatus.CANCELLED, errorDetail = "Rejected by user.")
                    )
                }
                node.id == inputNode?.id && inputResult != null -> {
                    saveToolOutcome(graphId, node, inputResult, node.retryCount)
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
                node.status == DagNodeStatus.RUNNING -> {
                    val recorded = store.recoverDispatch(graphId, node.id)
                    if (recorded != null) {
                        saveToolOutcome(graphId, node, recorded, node.retryCount)
                    } else if (canReplayInterruptedNode(node)) {
                        store.updateNode(graphId, node.copy(status = DagNodeStatus.PENDING))
                    } else {
                        saveToolOutcome(graphId, node, ToolResult(
                            ExecutionOutcome.OUTCOME_UNKNOWN,
                            "The action was interrupted. Check the target before authorizing a new attempt."
                        ), node.retryCount)
                    }
                }
                node.status == DagNodeStatus.PAUSED_UNLOCK ||
                    ctx.scheduledChainId != null && node.status in setOf(
                        DagNodeStatus.WAITING_FOREGROUND, DagNodeStatus.WAITING_PERMISSIONS, DagNodeStatus.WAITING_NETWORK
                    ) -> {
                    val eligibility = executionGate?.invoke(node, ctx)
                    if (eligibility != null) {
                        saveToolOutcome(graphId, node, eligibility, node.retryCount)
                    } else if (node.status != DagNodeStatus.PAUSED_UNLOCK || !ctx.isDeviceLocked) {
                        store.updateNode(graphId, node.copy(status = DagNodeStatus.PENDING, errorDetail = ""))
                    }
                }
            }
        }
        executeStoredGraph(graphId, ctx, approvedNodeIds, preUiHook)
    }

    private fun canReplayInterruptedNode(node: DagNodeSpec): Boolean = when (node.type) {
        DagNodeType.SUBAGENT_CALL -> false
        DagNodeType.TOOL_CALL -> {
            val id = node.toolOrSubagentId
            id in setOf("cap:send_message", "cap:whatsapp_call", "comms.whatsapp",
                "comms.notification_reply", "comms.notifications") ||
                (toolRegistry.get(id)?.riskTier?.let { it < RiskTier.T2 } == true)
        }
        else -> true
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

            val uncertainty = graph.nodes.firstOrNull { it.status == DagNodeStatus.OUTCOME_UNKNOWN }
                ?: graph.nodes.firstOrNull { it.status.dispatched }
            if (uncertainty != null) {
                return finishGraph(graph, uncertainty.status, uncertainty)
            }
            val stopped = graph.nodes.firstOrNull {
                it.status in setOf(DagNodeStatus.FAILED, DagNodeStatus.CANCELLED, DagNodeStatus.EXPIRED,
                    DagNodeStatus.UNSUPPORTED, DagNodeStatus.PARTIALLY_COMPLETED)
            }
            if (stopped != null) {
                val partial = graph.nodes.any { it.status.verified || it.status == DagNodeStatus.SCHEDULED }
                return finishGraph(graph, if (partial) DagGraphStatus.PARTIALLY_COMPLETED else stopped.status, stopped)
            }
            val waiting = graph.nodes.firstOrNull { it.status.waiting }
            if (waiting != null) {
                return finishGraph(graph, waiting.status, waiting)
            }

            val ready = graph.nodes.filter { node ->
                node.status == DagNodeStatus.PENDING &&
                    node.dependsOn.all { depId -> nodeMap[depId]?.status?.satisfiesDependency() == true }
            }

            if (ready.isEmpty()) {
                val scheduled = graph.nodes.lastOrNull { it.status == DagNodeStatus.SCHEDULED }
                val completed = graph.nodes.lastOrNull { it.status.verified }
                return when {
                    graph.nodes.any { !it.status.satisfiesDependency() } ->
                        finishGraph(graph, DagGraphStatus.OUTCOME_UNKNOWN, fallback = "Workflow has unresolved steps.")
                    scheduled != null -> finishGraph(graph, DagGraphStatus.SCHEDULED, scheduled)
                    else -> finishGraph(graph, DagGraphStatus.SUCCEEDED, completed, "Workflow completed.")
                }
            }

            // Execute ready sibling wave concurrently (foreground UI nodes acquire foregroundUiMutex)
            coroutineScope {
                ready.map { node ->
                    async { executeSingleNode(graphId, node, nodeMap, ctx, approvedNodeIds, preUiHook) }
                }.awaitAll()
            }
        }
    }

    private fun DagNodeStatus.satisfiesDependency() =
        verified || this == DagNodeStatus.SKIPPED || this == DagNodeStatus.SCHEDULED

    private suspend fun finishGraph(
        graph: DagGraphSpec,
        status: DagGraphStatus,
        node: DagNodeSpec? = null,
        fallback: String = status.label
    ): DagExecutionResult {
        val summary = node?.errorDetail?.takeIf(String::isNotBlank)
            ?: node?.let { extractTextOutput(it.outputPayloadJson) }?.takeIf(String::isNotBlank)
            ?: fallback
        val message = if (status == DagGraphStatus.PARTIALLY_COMPLETED) "${status.label}. $summary" else summary
        store.updateGraphStatus(graph.graphId, status, message)
        val evidence = graph.nodes.mapNotNull {
            JsonCodec.parseObject(it.outputPayloadJson).getOrNull()?.get("messageEvidence")
                ?.let { name -> MessageEvidence.entries.firstOrNull { evidence -> evidence.name == name } }
        }.distinct().singleOrNull()
        return DagExecutionResult(
            graph.graphId, status, message,
            awaitingApprovalNodeId = node?.takeIf {
                status == DagGraphStatus.AWAITING_APPROVAL && it.outputPayloadJson.isBlank()
            }?.id,
            nodeOutputs = extractOutputs(graph.nodes),
            messageEvidence = evidence
        )
    }

    private suspend fun saveToolOutcome(graphId: String, node: DagNodeSpec, result: ToolResult, attempt: Int) {
        val evidence = JsonCodec.encode(mapOf(
            "output" to result.output,
            "success" to result.success,
            "outcome" to result.outcome.name,
            "messageEvidence" to result.messageEvidence?.name
        ))
        store.updateNode(graphId, node.copy(
            status = result.outcome,
            retryCount = attempt,
            outputPayloadJson = evidence,
            errorDetail = if (result.success) "" else result.output
        ))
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

        executionGate?.invoke(node, ctx)?.let { blocked ->
            saveToolOutcome(graphId, node, blocked, node.retryCount)
            return blocked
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
                    ToolResult(ExecutionOutcome.AWAITING_APPROVAL, reason)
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
                        return ToolResult(ExecutionOutcome.AWAITING_APPROVAL, reason)
                    }
                }
                val execCtx = ctx.copy(
                    workflowId = graphId,
                    workflowNodeId = node.id,
                    approvalId = ctx.approvalId.takeIf { node.id in approvedNodeIds },
                    extras = if (node.id in approvedNodeIds) ctx.extras + ("dagApproved" to true) else ctx.extras
                )
                val maxAttempts = node.maxRetries.coerceAtLeast(0) + 1
                var lastResult = ToolResult(false, "Execution did not run.")

                for (attempt in 0 until maxAttempts) {
                    if (node.requiresForegroundUi && execCtx.isDeviceLocked) {
                        val reason = "Unlock your phone before running ${node.title}."
                        store.updateNode(graphId, node.copy(status = DagNodeStatus.PAUSED_UNLOCK, errorDetail = reason))
                        return ToolResult(false, reason, needsUnlock = true)
                    }

                    lastResult = try {
                        if (node.requiresForegroundUi) {
                            foregroundUiMutex.withLock {
                                preUiHook?.invoke(node)
                                executionGate?.invoke(node, execCtx)
                                    ?: invokeToolOrSubagent(node, resolvedParams, execCtx)
                            }
                        } else {
                            executionGate?.invoke(node, execCtx)
                                ?: invokeToolOrSubagent(node, resolvedParams, execCtx)
                        }
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                        store.recoverDispatch(graphId, node.id) ?: if (canReplayInterruptedNode(node)) {
                            ToolResult(false, "${node.title} stopped before reporting a result.")
                        } else {
                            ToolResult(ExecutionOutcome.OUTCOME_UNKNOWN, "${node.title} stopped without reliable outcome evidence.")
                        }
                    }

                    if (lastResult.outcome != ExecutionOutcome.FAILED || attempt == maxAttempts - 1) {
                        saveToolOutcome(graphId, node, lastResult, attempt)
                        return lastResult
                    }

                    if (attempt < maxAttempts - 1) {
                        val nextRetry = attempt + 1
                        node = node.copy(status = DagNodeStatus.RUNNING, retryCount = nextRetry, errorDetail = lastResult.output)
                        store.updateNode(graphId, node)
                        val backoff = (node.retryDelayMs.coerceAtLeast(10L)) * (1L shl attempt)
                        delay(backoff.coerceAtMost(5000L))
                    }
                }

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
                ?: return ToolResult(ExecutionOutcome.UNSUPPORTED, "Subagent '${node.toolOrSubagentId}' is not registered.", errorCode = "SUBAGENT_MISSING")
            return sub.run(resolvedParams, ctx)
        }

        val target = node.toolOrSubagentId
        if (target.startsWith("cap:")) {
            val cap = target.removePrefix("cap:")
            val (_, res) = toolRegistry.executeCapability(cap, resolvedParams, ctx, allowUiFallback = true)
            return res
        }
        val tool = toolRegistry.get(target)
            ?: return ToolResult(ExecutionOutcome.UNSUPPORTED, "Tool '$target' is not registered.", errorCode = "TOOL_MISSING")
        val validated = tool.parameterSchema.validate(resolvedParams)
        if (validated.isFailure) {
            return ToolResult(false, validated.exceptionOrNull()?.message ?: "Invalid tool parameters.", errorCode = "INVALID_PARAMS")
        }
        if (tool.requiresNetwork && !ctx.allowNetwork) {
            return ToolResult(ExecutionOutcome.WAITING_NETWORK, "Network tool '${tool.id}' blocked in offline mode.", errorCode = "NETWORK_BLOCKED")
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
