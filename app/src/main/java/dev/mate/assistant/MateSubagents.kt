package dev.mate.assistant

import dev.mate.commands.AutonReasoner
import dev.mate.commands.OfflineCalculator
import dev.mate.dag.MateSubagent
import dev.mate.dag.SubagentRegistry
import dev.mate.tools.ToolExecutionContext
import dev.mate.tools.ToolRegistry
import dev.mate.tools.ToolResult

/**
 * Registers specialized Phase 3 domain subagents:
 * - [CommSubagent]: Contacts, WhatsApp/notification messaging, dialer, and banned-contact checks.
 * - [ScreenSubagent]: MateControls + ML Kit OCR + GoalPlanner + STRATEGY_AVOID checks.
 * - [KnowledgeSubagent]: 3-layer MemoryEngine recall, notes, commitments, and offline calculator.
 */
internal object MateSubagents {
    fun registerAll(app: MateApp, registry: SubagentRegistry, tools: ToolRegistry) {
        registry.registerAll(
            listOf(
                CommSubagent(app, tools),
                ScreenSubagent(app, tools),
                KnowledgeSubagent(app, tools)
            )
        )
    }
}

private class CommSubagent(
    private val app: MateApp,
    private val tools: ToolRegistry
) : MateSubagent {
    override val id = "subagent.comm"
    override val name = "Communication Subagent"
    override val description = "Coordinates contacts, notification replies, WhatsApp messaging/calls, dialer, and banned-contact checks."

    override suspend fun run(input: Map<String, Any?>, ctx: ToolExecutionContext): ToolResult {
        val recipient = input["recipient"]?.toString()?.trim().orEmpty()
        if (recipient.isNotBlank()) {
            val banned = BannedPeopleManager(app)
            val isBanned = banned.findBannedWhatsApp(recipient) != null || banned.findBannedPhone(recipient) != null
            if (isBanned && input["allowBanned"] != true) {
                return ToolResult(
                    success = false,
                    output = "$recipient is in Quiet Guard (Banned People). Unban first or confirm explicitly.",
                    errorCode = "RECIPIENT_BANNED"
                )
            }
        }
        val kind = input["kind"]?.toString()?.lowercase().orEmpty()
        return when (kind) {
            "dial" -> tools.executeCapability("dial_phone", input, ctx).second
            "notifications", "read" -> tools.executeCapability("read_notifications", input, ctx).second
            else -> tools.executeCapability("send_message", input, ctx).second
        }
    }
}

private class ScreenSubagent(
    private val app: MateApp,
    private val tools: ToolRegistry
) : MateSubagent {
    override val id = "subagent.screen"
    override val name = "Screen Automation Subagent"
    override val description = "Runs Accessibility + ML Kit OCR screen actions, GoalPlanner, and STRATEGY_AVOID fallbacks."

    override suspend fun run(input: Map<String, Any?>, ctx: ToolExecutionContext): ToolResult {
        val controls = MateControls.active
            ?: return ToolResult(false, "Enable Mate screen controls first.", errorCode = "NO_ACCESSIBILITY")
        val target = input["label"]?.toString()?.trim().orEmpty()
        if (target.isNotBlank()) {
            val avoid = app.tasksStore.tasks().findLesson(
                AutonReasoner.KIND_STRATEGY_AVOID,
                "select:${target.lowercase()}",
                controls.currentPackage().orEmpty()
            )
            if (avoid != null && avoid.failCount >= 1) {
                return tools.executeCapability(
                    "ui_goal",
                    mapOf("objective" to "find and click $target", "targetLabel" to target, "scrollDirection" to "up", "maxSteps" to 5),
                    ctx
                ).second
            }
            return tools.executeCapability("ui_select", input, ctx).second
        }
        return tools.executeCapability("screen_explore", input, ctx).second
    }
}

private class KnowledgeSubagent(
    private val app: MateApp,
    private val tools: ToolRegistry
) : MateSubagent {
    override val id = "subagent.knowledge"
    override val name = "Knowledge & Memory Subagent"
    override val description = "Queries 3-layer vector memory, notes, open commitments, and offline math."

    override suspend fun run(input: Map<String, Any?>, ctx: ToolExecutionContext): ToolResult {
        val query = input["query"]?.toString()?.trim().orEmpty()
        if (query.isBlank()) return ToolResult(false, "Provide a query for KnowledgeSubagent.")
        OfflineCalculator.evaluate(query)?.let { return ToolResult(true, it) }

        if (app.preferences.privacyMode) {
            return ToolResult(false, "Memory lookup is disabled while Privacy Mode is active.")
        }
        val hits = app.memoryEngine.recallSemantic(query, topK = 3)
        if (hits.isNotEmpty()) {
            return ToolResult(true, hits.joinToString("\n") { "• ${it.record.content}" })
        }
        val notes = app.memoryEngine.searchNotesSemantic(query, limit = 3)
        if (notes.isNotEmpty()) {
            return ToolResult(true, notes.joinToString("\n") { "• ${it.content}" })
        }
        return tools.executeCapability("device_info", mapOf("fact" to "help"), ctx).second
    }
}
