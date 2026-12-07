package dev.mate.commands

enum class InterpretationProvider(val label: String) {
    RULES("Local rules"),
    HEURISTIC("Local heuristics"),
    LEARNED_PHRASE("Learned phrase"),
    LOCAL_INFERENCE("Local model inference"),
    GEMINI("Gemini assistance")
}

enum class Understanding {
    UNDERSTOOD, MISSING_INFORMATION, AMBIGUOUS, UNRECOGNIZED
}

internal data class LocalParse(val command: AgentCommand, val provider: InterpretationProvider)
