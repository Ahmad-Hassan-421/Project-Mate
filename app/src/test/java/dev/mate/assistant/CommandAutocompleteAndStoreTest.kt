package dev.mate.assistant

import org.junit.Assert.*
import org.junit.Test

class CommandAutocompleteAndStoreTest {

    @Test
    fun autocompleteMergesTrainedHabitsWithCatalogAndPreservesAndChains() {
        val now = 2_000_000_000L
        val habits = listOf(
            CommandHabitEntity(
                habitKey = "start focus mode for 45 minutes",
                displayCommand = "Start focus mode for 45 minutes",
                useCount = 3,
                autofillCount = 4,
                lastUsedAt = now
            )
        )
        val first = CommandAutocompleteEngine.suggest("start foc", habits, nowMs = now)
        assertTrue(first.isNotEmpty())
        assertEquals("Start focus mode for 45 minutes", first.first().fullPrompt)
        assertEquals("Learned", first.first().category)

        val chained = CommandAutocompleteEngine.suggest("toggle wifi off and start foc", habits, nowMs = now)
        assertTrue(chained.isNotEmpty())
        assertEquals("toggle wifi off and Start focus mode for 45 minutes", chained.first().fullPrompt)
    }

    @Test
    fun financeAndWellbeingTemplatesAreSearchableFromCatalog() {
        val spend = CommandAutocompleteEngine.suggest("summarize spend", emptyList())
        assertTrue(spend.any { it.fullPrompt.contains("Summarize spending", ignoreCase = true) })

        val dnd = CommandAutocompleteEngine.suggest("turn do not", emptyList())
        assertTrue(dnd.any { it.fullPrompt.contains("Turn Do Not Disturb", ignoreCase = true) })
    }
}
