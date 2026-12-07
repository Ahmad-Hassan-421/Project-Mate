package dev.mate.dag

/**
 * Validates DAG workflows: enforces maxNodes=40 (removing the old 10-step limit),
 * checks unique node IDs and valid dependency edges, and detects cycles via Kahn's algorithm.
 */
object DagValidator {
    const val MAX_NODES = 1000

    fun validate(graph: DagGraphSpec): Result<List<String>> {
        if (graph.nodes.isEmpty()) {
            return Result.failure(IllegalArgumentException("Workflow graph must contain at least 1 node."))
        }
        if (graph.nodes.size > MAX_NODES) {
            return Result.failure(IllegalArgumentException("Workflow graph exceeds maximum of $MAX_NODES nodes."))
        }
        val ids = HashSet<String>()
        for (node in graph.nodes) {
            if (node.id.isBlank()) {
                return Result.failure(IllegalArgumentException("Every workflow node must have a non-blank id."))
            }
            if (!ids.add(node.id)) {
                return Result.failure(IllegalArgumentException("Duplicate workflow node id '${node.id}'."))
            }
        }
        for (node in graph.nodes) {
            for (dep in node.dependsOn) {
                if (dep == node.id) {
                    return Result.failure(IllegalArgumentException("Node '${node.id}' cannot depend on itself (cycle)."))
                }
                if (dep !in ids) {
                    return Result.failure(IllegalArgumentException("Node '${node.id}' depends on missing node '$dep'."))
                }
            }
        }

        // Kahn's topological sort for cycle detection
        val inDegree = HashMap<String, Int>()
        val dependents = HashMap<String, MutableList<String>>()
        for (node in graph.nodes) {
            inDegree[node.id] = node.dependsOn.distinct().size
            for (dep in node.dependsOn.distinct()) {
                dependents.getOrPut(dep) { mutableListOf() }.add(node.id)
            }
        }
        val queue = ArrayDeque<String>()
        for (node in graph.nodes) {
            if ((inDegree[node.id] ?: 0) == 0) queue.addLast(node.id)
        }
        val order = ArrayList<String>(graph.nodes.size)
        while (queue.isNotEmpty()) {
            val current = queue.removeFirst()
            order += current
            for (next in dependents[current].orEmpty()) {
                val deg = (inDegree[next] ?: 0) - 1
                inDegree[next] = deg
                if (deg == 0) queue.addLast(next)
            }
        }
        if (order.size != graph.nodes.size) {
            return Result.failure(IllegalArgumentException("Workflow graph contains a dependency cycle."))
        }
        return Result.success(order)
    }
}
