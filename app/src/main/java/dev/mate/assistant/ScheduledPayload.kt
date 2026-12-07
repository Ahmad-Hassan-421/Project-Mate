package dev.mate.assistant

import dev.mate.commands.AgentCommand
import dev.mate.commands.AgentParser
import dev.mate.commands.CommunicationKind
import org.json.JSONArray
import org.json.JSONObject

/** Versioned payload in the existing steps column. Old newline-delimited schedules remain readable. */
internal object ScheduledPayload {
    private const val prefix = "mate-steps-v1:"

    fun encode(raw: List<String>, commands: List<AgentCommand>): String {
        val steps = JSONArray()
        for ((index, command) in commands.withIndex()) {
            when (command) {
                is AgentCommand.Communicate -> steps.put(JSONObject().put("kind", command.kind.name).put("recipient", command.recipient)
                    .put("message", command.message ?: JSONObject.NULL).put("app", command.app ?: JSONObject.NULL))
                is AgentCommand.Ban -> steps.put(JSONObject().put("ban", command.action).put("kind", command.kind).put("target", command.target))
                is AgentCommand.AppSearch -> steps.put("search here for ${command.query}")
                else -> steps.put(raw[index])
            }
        }
        return prefix + steps
    }

    fun decode(payload: String): List<AgentCommand> {
        if (!payload.startsWith(prefix)) return payload.lineSequence().filter(String::isNotBlank).map(AgentParser::parse).toList()
        return runCatching {
            val steps = JSONArray(payload.removePrefix(prefix))
            List(steps.length()) { i ->
                when (val value = steps.get(i)) {
                    is String -> AgentParser.parse(value)
                    is JSONObject -> if (value.has("ban")) {
                        AgentCommand.Ban(value.getString("ban"), value.getString("kind"), value.optString("target", ""))
                    } else {
                        AgentCommand.Communicate(CommunicationKind.valueOf(value.getString("kind")),
                            value.getString("recipient"), value.optional("message"), value.optional("app"))
                    }
                    else -> error("Invalid scheduled step")
                }
            }
        }.getOrDefault(emptyList())
    }

    fun isSupported(command: AgentCommand): Boolean = when (command) {
        is AgentCommand.Unknown, is AgentCommand.Clarify, is AgentCommand.ScheduledChain, is AgentCommand.ScheduledBatch,
        is AgentCommand.Compound, is AgentCommand.Routine, is AgentCommand.Notifications -> false
        is AgentCommand.Ban -> command.action in setOf("add", "remove") && command.target.isNotBlank()
        is AgentCommand.Communicate -> command.kind in setOf(CommunicationKind.Message, CommunicationKind.OpenContact)
        is AgentCommand.Search -> command.query != null
        is AgentCommand.Gemini -> command.query != null
        is AgentCommand.Select -> command.label != null
        is AgentCommand.Type -> command.text != null
        AgentCommand.Stop, AgentCommand.StopReading -> false
        else -> true
    }

    fun hasOutgoingAction(commands: List<AgentCommand>): Boolean = commands.any {
        it is AgentCommand.Communicate && it.kind == CommunicationKind.Message ||
            it is AgentCommand.Notifications && it.action == "reply"
    }

    fun deadline(chain: ScheduledChainEntity): Long = when {
        chain.expiresAtMs > 0 -> chain.expiresAtMs
        hasOutgoingAction(decode(chain.stepsRaw)) -> chain.triggerAtMs + 15 * 60_000L
        else -> 0L
    }

    private fun JSONObject.optional(key: String): String? = if (isNull(key)) null else getString(key)
}
