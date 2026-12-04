package dev.mate.commands

import org.junit.Assert.*
import org.junit.Test
import java.time.*
import java.util.Locale

class CommandsTest {
    @Test fun alternateSpeechResolvesOnlyOneSafeIntent() {
        assertEquals("scroll up", alternateSpokenControl(listOf("scroll up", "up", "cup")))
        assertNull(alternateSpokenControl(listOf("up", "down")))
        assertNull(alternateSpokenControl(listOf("check battery", "up")))
        assertNull(alternateSpokenControl(listOf("enter", "call Example", "go to sleep")))
    }
    @Test fun broWakePhrase() {
        assertEquals("", wakeCommand("Bro."))
        assertEquals("what time it is?", wakeCommand("BRO, what time it is?"))
        assertEquals(Command.TIME, parse("Bro, what time it is?"))
        assertEquals(PhoneAction("open", "Calculator"), phoneAction("Bro open Calculator"))
        assertNull(wakeCommand("brother"))
        assertNull(wakeCommand("Mate"))
        assertEquals("", wakeCommand("Hey Mate"))
        assertNull(wakeCommand("ask my mate"))
    }
    private val clock = Clock.fixed(Instant.parse("2026-10-31T21:00:00Z"), ZoneId.of("Asia/Karachi"))
    @Test fun voicePrefixAndWhitespace() {
        assertEquals(Command.TIME, parse(" Bro, WHAT  time is it?! "))
        assertEquals(Command.DATE, parse("Today’s date."))
        assertEquals(Command.UNKNOWN, parse("delete battery history"))
    }
    @Test fun localMidnightBoundary() {
        assertTrue(answer(Command.DATE, clock, Locale.US) { null }.body.contains("November 1"))
        assertTrue(answer(Command.TIME, clock, Locale.US) { null }.body.contains("2:00"))
    }
    @Test fun spokenTimeQuestions() {
        listOf("What time it is", "Bro, what time it is?", "Hey Mate, what time it is?",
            "What is the time now?", "Tell me what time it is",
            "Can you tell me the time?").forEach { input ->
            assertEquals(input, Command.TIME, parse(input))
            assertTrue(answer(parse(input), clock, Locale.US) { null }.body.contains("2:00"))
        }
        assertEquals(Command.UNKNOWN, parse("change the time"))
        assertEquals(Command.UNKNOWN, parse("what time is my appointment"))
    }
    @Test fun sleepCommand() {
        assertEquals(Command.SLEEP, parse("Go to sleep."))
        assertEquals(Command.SLEEP, parse("Bro, go to sleep"))
        assertEquals(Command.UNKNOWN, parse("tell me about sleep"))
    }
    @Test fun batteryEvidence() {
        assertFalse(answer(Command.BATTERY, clock, Locale.US) { null }.completed)
        assertEquals("Battery is 37% · charging.", answer(Command.BATTERY, clock, Locale.US) { Battery(37, true) }.body)
    }
    @Test fun alternateSpeechRequiresOneExactFact() {
        assertEquals("what time is it", alternateSpokenFact(listOf("what time is it", "tell me the time")))
        assertEquals("check the battery", alternateSpokenFact(listOf("check the battery", "delete battery history")))
        assertNull(alternateSpokenFact(listOf("what time is it", "today's date")))
        assertNull(alternateSpokenFact(listOf("go to sleep", "open Spotify", "type today")))
    }
}
