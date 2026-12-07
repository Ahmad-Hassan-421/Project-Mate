package dev.mate.commands

import org.junit.Assert.*
import org.junit.Test

class VoiceTurnPolicyTest {
    @Test fun commandStartsAtFiveSecondsAndKeepsExplicitDurations() {
        assertEquals(5_000L, VoiceTurnPolicy.commandStart(null))
        assertEquals(10_000L, VoiceTurnPolicy.commandStart(10_000L))
        assertEquals(16_000L, VoiceTurnPolicy.commandStart(16_000L))
        assertEquals(30_000L, VoiceTurnPolicy.clarificationStart(null))
        assertEquals(5_000L, VoiceTurnPolicy.window(5_000L, 25_000L, false))
        assertEquals(25_000L, VoiceTurnPolicy.window(5_000L, 25_000L, true))

        val window = CommandListeningWindow()
        assertFalse(window.expired(125_000L))
        window.ready(1_000L)
        window.ready(2_000L)
        assertEquals(1L, window.remaining(5_999L))
        assertTrue(window.expired(6_000L))
        val ongoing = CommandListeningWindow()
        ongoing.ready(1_000L)
        ongoing.speech()
        assertFalse(ongoing.expired(20_000L))
    }

    @Test fun playbackAcceptsFreshInterruptionWithoutExecutingInlineSpeech() {
        assertNull(VoiceTurnPolicy.playbackInterruption("Turn on flashlight") { false })
        assertEquals("bro", VoiceTurnPolicy.playbackInterruption("Bro, turn on flashlight") { false })
        assertEquals("stop", VoiceTurnPolicy.playbackInterruption("Stop") { false })
        assertEquals("go to sleep", VoiceTurnPolicy.playbackInterruption("Go to sleep") { false })
        assertNull(VoiceTurnPolicy.playbackInterruption("Stop") { it == "stopped" })
        assertNull(VoiceTurnPolicy.playbackInterruption("Hey, Mate, turn on flashlight") { it == "mate" })
        assertNull(VoiceTurnPolicy.playbackInterruption("Go to sleep") { it == "voice activation off" })
    }

    @Test fun playbackTailDoesNotExtendTheCommandWindow() {
        assertEquals(0L, VoiceTurnPolicy.remainingPlaybackTail(1000L, null))
        assertEquals(120L, VoiceTurnPolicy.remainingPlaybackTail(1100L, 1000L))
        assertEquals(0L, VoiceTurnPolicy.remainingPlaybackTail(1220L, 1000L))
        assertEquals(0L, VoiceTurnPolicy.remainingPlaybackTail(800L, 1000L))
    }
}
