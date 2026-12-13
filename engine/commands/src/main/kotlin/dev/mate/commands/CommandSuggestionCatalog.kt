package dev.mate.commands

import java.util.Locale

data class CommandTemplate(
    val id: String,
    val category: String,
    val template: String,
    val hint: String
)

data class CommandHabitRecord(
    val habitKey: String,
    val displayCommand: String,
    val useCount: Int,
    val autofillCount: Int,
    val lastUsedAt: Long
)

data class CommandAutocompleteItem(
    val title: String,
    val fullPrompt: String,
    val category: String,
    val subtitle: String,
    val trainedScore: Int = 0
)

/**
 * Autocomplete engine powered strictly by user-trained command habits (empty preset catalog).
 * Supports multi-command chaining with "and" by completing only the active trailing clause.
 */
object CommandSuggestionCatalog {
    val templates: List<CommandTemplate> = emptyList()

    fun normalizeHabitKey(raw: String): String =
        raw.trim().lowercase(Locale.ROOT).replace(Regex("\\s+"), " ")

    fun suggest(
        rawInput: String,
        habits: List<CommandHabitRecord>,
        nowMs: Long = System.currentTimeMillis(),
        limit: Int = 5
    ): List<CommandAutocompleteItem> {
        val trimmed = rawInput.trimStart()
        if (trimmed.length < 2) return emptyList()

        val chainSplit = Regex("^(.+\\s+(?:and\\s+then|and|then)\\s+)([^\\n]*)$", RegexOption.IGNORE_CASE).matchEntire(trimmed)
        val prefix = chainSplit?.groupValues?.get(1).orEmpty()
        val clause = (chainSplit?.groupValues?.get(2) ?: trimmed).trimStart()
        if (clause.length < 2) return emptyList()
        val lower = clause.lowercase(Locale.ROOT)

        val candidates = mutableListOf<Pair<Int, CommandAutocompleteItem>>()
        for (h in habits) {
            val hLower = h.displayCommand.lowercase(Locale.ROOT)
            if (!hLower.contains(lower) || hLower == lower) continue
            val recencyBonus = if (nowMs - h.lastUsedAt < 7 * 24 * 3600_000L) 25 else 0
            val prefixBonus = if (hLower.startsWith(lower)) 40 else 0
            val score = 100 + h.useCount * 12 + h.autofillCount * 15 + recencyBonus + prefixBonus
            candidates += score to CommandAutocompleteItem(
                title = h.displayCommand,
                fullPrompt = prefix + h.displayCommand,
                category = "Trained",
                subtitle = "Used ${h.useCount}x · Autofilled ${h.autofillCount}x",
                trainedScore = score
            )
        }

        return candidates
            .sortedByDescending { it.first }
            .distinctBy { it.second.fullPrompt.lowercase(Locale.ROOT) }
            .take(limit)
            .map { it.second }
    }
}
