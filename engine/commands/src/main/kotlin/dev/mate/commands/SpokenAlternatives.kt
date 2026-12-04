package dev.mate.commands

/** Resolve an ASR alternative only when every eligible hypothesis points to one safe intent. */
fun alternateSpokenControl(hypotheses: List<String>): String? = hypotheses
    .map { it to AgentParser.parse(it) }
    .filter { (_, command) ->
        when (command) {
            is AgentCommand.Facts -> command.command in setOf(Command.TIME, Command.DATE, Command.BATTERY)
            is AgentCommand.Scroll, is AgentCommand.Swipe -> true
            is AgentCommand.Explore -> command.mode in setOf("names", "hide names", "show", "hide", "refresh")
            AgentCommand.Back, AgentCommand.Home, AgentCommand.Read, AgentCommand.Stop, AgentCommand.StopReading -> true
            else -> false
        }
    }.distinctBy { (_, command) -> command }
    .singleOrNull()?.first
