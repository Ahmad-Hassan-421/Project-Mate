package dev.mate.dag

import dev.mate.commands.AgentCommand
import dev.mate.commands.CommunicationKind
import dev.mate.tools.AutonReasonerV2
import dev.mate.tools.ExecutionLayer
import dev.mate.tools.JsonCodec
import dev.mate.tools.ToolRegistry

/**
 * Converts ordered/compound commands (up to 40 steps), routines, and scheduled sequences
 * into persistent [DagGraphSpec] definitions.
 */
object DagBuilder {
    fun fromCommands(
        graphId: String,
        title: String,
        commands: List<AgentCommand>,
        reasonerV2: AutonReasonerV2,
        registry: ToolRegistry,
        initialExpectedApp: String? = null
    ): DagGraphSpec {
        var expectedApp = initialExpectedApp
        val nodes = ArrayList<DagNodeSpec>(commands.size)

        commands.forEachIndexed { idx, rawStep ->
            val step = if (rawStep is AgentCommand.Communicate && rawStep.app == null && expectedApp != null) {
                rawStep.copy(app = expectedApp)
            } else rawStep

            if (step is AgentCommand.Open) {
                expectedApp = step.name
            } else if (step is AgentCommand.Close || step == AgentCommand.Home || step == AgentCommand.Back) {
                expectedApp = null
            }

            val (toolId, capability) = reasonerV2.mapCommandToTarget(step)
            val targetId = capability?.let { "cap:$it" } ?: (toolId ?: "assistant.utility")
            val paramsMap = reasonerV2.paramsForCommand(step, step.javaClass.simpleName)
                .filterKeys { it != "command" }

            val requiresUi = if (toolId != null) {
                registry.get(toolId)?.requiresForeground == true ||
                    registry.get(toolId)?.executionLayer == ExecutionLayer.ACCESSIBILITY_UI_FALLBACK
            } else {
                step is AgentCommand.Communicate && step.kind != CommunicationKind.Dial
            }

            val nodeId = "n${idx + 1}"
            val deps = if (idx == 0) emptyList() else listOf("n$idx")
            nodes += DagNodeSpec(
                id = nodeId,
                type = DagNodeType.TOOL_CALL,
                title = describeNodeTitle(step),
                dependsOn = deps,
                toolOrSubagentId = targetId,
                inputTemplateJson = JsonCodec.encode(paramsMap),
                maxRetries = if (requiresUi) 1 else 0,
                requiresForegroundUi = requiresUi
            )
        }
        return DagGraphSpec(graphId = graphId, title = title.take(100), nodes = nodes)
    }

    private fun describeNodeTitle(step: AgentCommand): String = when (step) {
        is AgentCommand.Open -> "Open ${step.name}"
        is AgentCommand.Close -> "Close ${step.name}"
        is AgentCommand.Communicate -> "${step.kind.name} ${step.recipient}"
        is AgentCommand.Note -> "Note (${step.action})"
        is AgentCommand.Reminder -> "Reminder (${step.action})"
        is AgentCommand.DeviceControl -> "Device (${step.kind})"
        is AgentCommand.Ban -> "Guard (${step.action} ${step.target})"
        else -> step.javaClass.simpleName
    }
}
