package dev.mate.assistant

import dev.mate.commands.CommandAutocompleteItem
import dev.mate.commands.CommandHabitRecord
import dev.mate.commands.CommandSuggestionCatalog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.Locale

/**
 * Trains local command autocomplete habits from executed commands and tapped autofills,
 * merging them with the 100-command template catalog in real time.
 */
internal object CommandAutocompleteEngine {

    fun suggest(
        rawInput: String,
        entities: List<CommandHabitEntity>,
        nowMs: Long = System.currentTimeMillis(),
        limit: Int = 6
    ): List<CommandAutocompleteItem> {
        val records = entities.map {
            CommandHabitRecord(
                habitKey = it.habitKey,
                displayCommand = it.displayCommand,
                useCount = it.useCount,
                autofillCount = it.autofillCount,
                lastUsedAt = it.lastUsedAt
            )
        }
        return CommandSuggestionCatalog.suggest(rawInput, records, nowMs, limit)
    }

    suspend fun recordHabit(app: MateApp, rawCommand: String, isAutofill: Boolean) {
        if (app.preferences.privacyMode) return
        val cleaned = rawCommand.trim().replace(Regex("\\s+"), " ")
        if (cleaned.length !in 3..220) return
        // Avoid training raw uncompleted template placeholders like [contact] or [time]
        if (!isAutofill && (cleaned.contains('[') && cleaned.contains(']'))) return
        val key = cleaned.lowercase(Locale.ROOT)
        withContext(Dispatchers.IO) {
            val dao = app.tasksStore.tasks()
            val existing = dao.findCommandHabit(key)
            val now = System.currentTimeMillis()
            val updated = if (existing == null) {
                CommandHabitEntity(
                    habitKey = key,
                    displayCommand = cleaned.take(200),
                    useCount = if (isAutofill) 0 else 1,
                    autofillCount = if (isAutofill) 1 else 0,
                    lastUsedAt = now
                )
            } else {
                existing.copy(
                    displayCommand = cleaned.take(200),
                    useCount = existing.useCount + if (isAutofill) 0 else 1,
                    autofillCount = existing.autofillCount + if (isAutofill) 1 else 0,
                    lastUsedAt = now
                )
            }
            dao.upsertCommandHabit(updated)
        }
    }
}
