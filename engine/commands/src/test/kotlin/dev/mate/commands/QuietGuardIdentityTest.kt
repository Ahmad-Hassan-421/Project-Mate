package dev.mate.commands

import org.junit.Assert.*
import org.junit.Test

class QuietGuardIdentityTest {
    private data class Contact(val name: String, val number: String)
    private val matched = Contact("Ali Khan", "+923001234567")
    private val similarName = Contact("Ali Khanna", "+923001234568")
    private val sameSuffix = Contact("Elsewhere", "+193001234567")

    @Test
    fun fullPhoneNumbersMatchExactlyAndShortSuffixesNeverMatch() {
        val entries = listOf(matched, similarName, sameSuffix)
        val incoming = QuietGuardIdentity.dialable("+92 300-123-4567")
        assertEquals(matched, QuietGuardIdentity.byNumber(incoming, entries, Contact::number))
        assertNull(QuietGuardIdentity.byNumber("3001234567", entries, Contact::number))
        assertNull(QuietGuardIdentity.dialable("Caller +92 3001234567"))
        assertNull(QuietGuardIdentity.byNumber(incoming, entries + matched, Contact::number))
    }

    @Test
    fun labelRequiresAUniqueVerifiedContactAndExactName() {
        val entries = listOf(matched, similarName)
        fun match(label: String, numbers: Set<String>) =
            QuietGuardIdentity.byVerifiedLabel(label, entries, numbers, Contact::name, Contact::number)
        assertEquals(matched, match("Ali Khan", setOf(matched.number)))
        assertNull(match("Ali", setOf(matched.number)))
        assertNull(match("Ali Khanna", setOf(matched.number)))
        assertNull(match("Ali Khan", setOf(matched.number, similarName.number)))
        assertNull(match("Ali Khan", emptySet()))
    }

    @Test
    fun audioRestorationPreservesIndependentModeChanges() {
        assertTrue(QuietGuardIdentity.canRestoreAudio(prior = 2, current = 0, applied = 0))
        assertFalse(QuietGuardIdentity.canRestoreAudio(prior = 2, current = 1, applied = 0))
        assertFalse(QuietGuardIdentity.canRestoreAudio(prior = -1, current = 0, applied = 0))
    }
}
