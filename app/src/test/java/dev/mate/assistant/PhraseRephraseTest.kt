package dev.mate.assistant

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PhraseRephraseTest {
    @Test fun unrelatedFollowUpIsNotALesson() {
        assertFalse(isPlausibleRephrase("remind me to test mate in 30 minutes", "show my reminders"))
        assertFalse(isPlausibleRephrase("create note mate test this is a test note", "show my notes"))
        assertFalse(isPlausibleRephrase("remember that my test fruit is pineapple", "recall pineapple from memory"))
    }

    @Test fun typoAndRewordingAreLessons() {
        assertTrue(isPlausibleRephrase("opn camera", "open camera"))
        assertTrue(isPlausibleRephrase("remind me to call mum at 5", "remind me to call mum at 5 pm"))
        assertTrue(isPlausibleRephrase("turn wifi of", "turn wifi off"))
    }
}
