package dev.mate.assistant

import org.junit.Assert.*
import org.junit.Test

class CommandAutocompleteAndStoreTest {

    @Test
    fun autocompleteSuggestsUserTrainedHabitsAndPreservesAndChains() {
        val now = 2_000_000_000L
        val habits = listOf(
            CommandHabitEntity(
                habitKey = "daily morning briefing",
                displayCommand = "Daily morning briefing",
                useCount = 3,
                autofillCount = 4,
                lastUsedAt = now
            )
        )
        val first = CommandAutocompleteEngine.suggest("daily mor", habits, nowMs = now)
        assertTrue(first.isNotEmpty())
        assertEquals("Daily morning briefing", first.first().fullPrompt)
        assertEquals("Trained", first.first().category)

        val chained = CommandAutocompleteEngine.suggest("sync workspace and daily mor", habits, nowMs = now)
        assertTrue(chained.isNotEmpty())
        assertEquals("sync workspace and Daily morning briefing", chained.first().fullPrompt)
    }
}
