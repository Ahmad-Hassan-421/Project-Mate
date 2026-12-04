package dev.mate.dag

enum class DagNodeType {
    TOOL_CALL,
    CONDITION_BRANCH,
    WAIT_EVENT,
    SUBAGENT_CALL,
    APPROVAL_GATE,
    USER_NOTIFY
}

enum class DagNodeStatus {
    PENDING,
    RUNNING,
    PAUSED_UNLOCK,
    AWAITING_APPROVAL,
    SUCCEEDED,
    FAILED,
    SKIPPED
}

enum class DagGraphStatus {
    PENDING,
    RUNNING,
    PAUSED_UNLOCK,
    AWAITING_APPROVAL,
    SUCCEEDED,
    FAILED,
    CANCELLED
}

data class DagNodeSpec(
    val id: String,
    val type: DagNodeType,
    val title: String,
    val dependsOn: List<String> = emptyList(),
    val toolOrSubagentId: String = "",
    val inputTemplateJson: String = "{}",
    val conditionExpr: String = "",
    val trueBranchNodes: List<String> = emptyList(),
    val falseBranchNodes: List<String> = emptyList(),
    val maxRetries: Int = 0,
    val retryDelayMs: Long = 250L,
    val requiresForegroundUi: Boolean = false,
    val status: DagNodeStatus = DagNodeStatus.PENDING,
    val retryCount: Int = 0,
    val outputPayloadJson: String = "",
    val errorDetail: String = ""
)

data class DagGraphSpec(
    val graphId: String,
    val title: String,
    val nodes: List<DagNodeSpec>,
    val status: DagGraphStatus = DagGraphStatus.PENDING,
    val summary: String = ""
)

interface DagStoreAdapter {
    suspend fun saveGraph(graph: DagGraphSpec)
    suspend fun loadGraph(graphId: String): DagGraphSpec?
    suspend fun updateNode(graphId: String, node: DagNodeSpec)
    suspend fun updateGraphStatus(graphId: String, status: DagGraphStatus, summary: String)
}

class InMemoryDagStoreAdapter : DagStoreAdapter {
    private val graphs = LinkedHashMap<String, DagGraphSpec>()

    override suspend fun saveGraph(graph: DagGraphSpec) = synchronized(graphs) {
        graphs[graph.graphId] = graph.copy(nodes = graph.nodes.map { it.copy() })
    }

    override suspend fun loadGraph(graphId: String): DagGraphSpec? = synchronized(graphs) {
        graphs[graphId]?.let { g -> g.copy(nodes = g.nodes.map { it.copy() }) }
    }

    override suspend fun updateNode(graphId: String, node: DagNodeSpec) = synchronized(graphs) {
        val g = graphs[graphId] ?: return@synchronized
        val updatedNodes = g.nodes.map { if (it.id == node.id) node.copy() else it }
        graphs[graphId] = g.copy(nodes = updatedNodes)
    }

    override suspend fun updateGraphStatus(graphId: String, status: DagGraphStatus, summary: String) = synchronized(graphs) {
        val g = graphs[graphId] ?: return@synchronized
        graphs[graphId] = g.copy(status = status, summary = summary)
    }
}
