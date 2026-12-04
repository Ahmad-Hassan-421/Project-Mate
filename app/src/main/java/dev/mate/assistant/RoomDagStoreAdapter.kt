package dev.mate.assistant

import dev.mate.dag.*
import dev.mate.tools.JsonCodec

/** Room-backed [DagStoreAdapter] persisting task graphs & nodes across crashes and reboots. */
internal class RoomDagStoreAdapter(private val app: MateApp) : DagStoreAdapter {
    private val dao get() = app.tasksStore.tasks()

    override suspend fun saveGraph(graph: DagGraphSpec) {
        saveGraphWithChain(graph, scheduledChainId = null)
    }

    suspend fun saveGraphWithChain(graph: DagGraphSpec, scheduledChainId: Long?) {
        val now = System.currentTimeMillis()
        dao.insertGraph(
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
        return DagGraphSpec(
            graphId = g.graphId,
            title = g.title,
            nodes = nodes,
            status = runCatching { DagGraphStatus.valueOf(g.status) }.getOrDefault(DagGraphStatus.PENDING),
            summary = g.summary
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
        status = runCatching { DagNodeStatus.valueOf(status) }.getOrDefault(DagNodeStatus.PENDING),
        retryCount = retryCount,
        outputPayloadJson = outputPayloadJson,
        errorDetail = errorDetail
    )

    private fun decodeStringList(json: String): List<String> =
        JsonCodec.parseArray(json).getOrNull()?.mapNotNull { it?.toString() }.orEmpty()
}
