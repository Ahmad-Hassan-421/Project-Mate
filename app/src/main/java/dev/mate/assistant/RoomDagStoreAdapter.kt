package dev.mate.assistant

import androidx.room.withTransaction
import dev.mate.dag.*
import dev.mate.tools.JsonCodec
import dev.mate.tools.ToolResult

/** Room-backed [DagStoreAdapter] persisting task graphs & nodes across crashes and reboots. */
internal class RoomDagStoreAdapter(private val app: MateApp) : DagStoreAdapter {
    private val dao get() = app.tasksStore.tasks()

    override suspend fun saveGraph(graph: DagGraphSpec) {
        saveGraphWithChain(graph, scheduledChainId = null)
    }

    suspend fun saveGraphWithChain(graph: DagGraphSpec, scheduledChainId: Long?) {
        app.tasksStore.withTransaction {
            insertGraphAndNodes(graph, scheduledChainId)
        }
    }

    private suspend fun insertGraphAndNodes(graph: DagGraphSpec, scheduledChainId: Long?) {
        val now = System.currentTimeMillis()
        val inserted = dao.insertGraph(
            TaskGraphEntity(
                graphId = graph.graphId,
                title = graph.title,
                status = graph.status.name,
                summary = graph.summary,
                scheduledChainId = scheduledChainId,
                createdAt = now,
                updatedAt = now,
                originDeviceId = DeviceIdentity.id(app)
            )
        )
        if (inserted == -1L) return
        val entities = graph.nodes.map { node ->
            TaskNodeEntity(
                graphId = graph.graphId,
                nodeId = node.id,
                nodeType = node.type.name,
                title = node.title,
                dependsOnJson = JsonCodec.encode(node.dependsOn),
                toolOrSubagentId = node.toolOrSubagentId,
                inputTemplateJson = node.inputTemplateJson,
                conditionExpr = node.conditionExpr,
                trueBranchJson = JsonCodec.encode(node.trueBranchNodes),
                falseBranchJson = JsonCodec.encode(node.falseBranchNodes),
                status = node.status.name,
                retryCount = node.retryCount,
                maxRetries = node.maxRetries,
                retryDelayMs = node.retryDelayMs,
                requiresForegroundUi = node.requiresForegroundUi,
                outputPayloadJson = node.outputPayloadJson,
                errorDetail = node.errorDetail,
                updatedAt = now
            )
        }
        dao.insertNodes(entities)
    }

    override suspend fun loadGraph(graphId: String): DagGraphSpec? {
        val g = dao.findGraph(graphId) ?: return null
        val nodes = dao.findNodesForGraph(graphId).map { it.toSpec() }
        val status = runCatching { DagGraphStatus.valueOf(g.status) }.getOrDefault(DagGraphStatus.OUTCOME_UNKNOWN)
        val unverifiedLegacySuccess = status == DagGraphStatus.SUCCEEDED &&
            nodes.any { it.status == DagNodeStatus.OUTCOME_UNKNOWN }
        return DagGraphSpec(
            graphId = g.graphId,
            title = g.title,
            nodes = nodes,
            status = if (unverifiedLegacySuccess) DagGraphStatus.OUTCOME_UNKNOWN else status,
            summary = if (unverifiedLegacySuccess) "An earlier step lacks reliable outcome evidence." else g.summary
        )
    }

    override suspend fun updateNode(graphId: String, node: DagNodeSpec) {
        dao.updateTaskNodeState(
            graphId = graphId,
            nodeId = node.id,
            status = node.status.name,
            retryCount = node.retryCount,
            outputPayloadJson = node.outputPayloadJson,
            errorDetail = node.errorDetail,
            updatedAt = System.currentTimeMillis()
        )
    }

    override suspend fun updateGraphStatus(graphId: String, status: DagGraphStatus, summary: String) {
        dao.updateGraphStatus(
            graphId = graphId,
            status = status.name,
            summary = summary,
            updatedAt = System.currentTimeMillis()
        )
    }

    override suspend fun recoverDispatch(graphId: String, nodeId: String): ToolResult? =
        app.dispatches.priorResult(graphId, nodeId)?.let {
            ToolResult(it.outcome, it.body, messageEvidence = it.messageEvidence)
        }

    private fun TaskNodeEntity.toSpec() = DagNodeSpec(
        id = nodeId,
        type = runCatching { DagNodeType.valueOf(nodeType) }.getOrDefault(DagNodeType.TOOL_CALL),
        title = title,
        dependsOn = decodeStringList(dependsOnJson),
        toolOrSubagentId = toolOrSubagentId,
        inputTemplateJson = inputTemplateJson,
        conditionExpr = conditionExpr,
        trueBranchNodes = decodeStringList(trueBranchJson),
        falseBranchNodes = decodeStringList(falseBranchJson),
        maxRetries = maxRetries,
        retryDelayMs = retryDelayMs,
        requiresForegroundUi = requiresForegroundUi,
        status = compatibleOutcome(),
        retryCount = retryCount,
        outputPayloadJson = outputPayloadJson,
        errorDetail = errorDetail
    )

    private fun TaskNodeEntity.compatibleOutcome(): DagNodeStatus {
        val saved = runCatching { DagNodeStatus.valueOf(status) }.getOrDefault(DagNodeStatus.OUTCOME_UNKNOWN)
        if (saved != DagNodeStatus.SUCCEEDED) return saved
        val result = JsonCodec.parseObject(outputPayloadJson).getOrNull().orEmpty()
        val args = JsonCodec.parseObject(inputTemplateJson).getOrNull().orEmpty()
        val legacyExternal = when (toolOrSubagentId) {
            "cap:send_message", "cap:whatsapp_call", "comms.notification_reply" -> true
            "comms.whatsapp" -> !args["kind"].toString().equals("OpenContact", ignoreCase = true)
            "comms.notifications" -> args["action"] == "reply"
            else -> false
        }
        return if (result["success"] == false || (result["outcome"] == null && legacyExternal)) {
            DagNodeStatus.OUTCOME_UNKNOWN
        } else saved
    }

    private fun decodeStringList(json: String): List<String> =
        JsonCodec.parseArray(json).getOrNull()?.mapNotNull { it?.toString() }.orEmpty()
}
