package dev.mate.dag

import dev.mate.tools.ToolExecutionContext
import dev.mate.tools.ToolResult
import java.util.concurrent.ConcurrentHashMap

interface MateSubagent {
    val id: String
    val name: String
    val description: String
    suspend fun run(input: Map<String, Any?>, ctx: ToolExecutionContext): ToolResult
}

class SubagentRegistry {
    private val subagents = ConcurrentHashMap<String, MateSubagent>()

    fun register(subagent: MateSubagent) {
        subagents[subagent.id] = subagent
    }

    fun registerAll(items: Iterable<MateSubagent>) {
        items.forEach(::register)
    }

    fun get(id: String): MateSubagent? = subagents[id]

    fun all(): List<MateSubagent> = subagents.values.sortedBy { it.id }
}
