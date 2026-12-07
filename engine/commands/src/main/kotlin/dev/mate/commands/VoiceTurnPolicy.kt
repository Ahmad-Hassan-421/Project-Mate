package dev.mate.commands

import java.util.Locale

object VoiceTurnPolicy {
    const val DEFAULT_COMMAND_START_MS = 5_000L
    const val DEFAULT_CLARIFICATION_START_MS = 30_000L
    const val PLAYBACK_TAIL_MS = 220L

    fun commandStart(saved: Long?): Long = (saved ?: DEFAULT_COMMAND_START_MS).coerceIn(5_000L, 20_000L)
    fun clarificationStart(saved: Long?): Long = (saved ?: DEFAULT_CLARIFICATION_START_MS).coerceIn(5_000L, 45_000L)

    fun window(commandMs: Long, clarificationMs: Long, awaitingClarification: Boolean): Long =
        if (awaitingClarification) clarificationStart(clarificationMs) else commandStart(commandMs)

    /** Playback may accept an interruption but must never dispatch its captured command text. */
    fun playbackInterruption(heard: String, isInSpokenOutput: (String) -> Boolean): String? {
        val phrase = heard.trim().lowercase(Locale.ROOT).trimEnd('.', '?', '!')
        val wake = wakeCommand(phrase)
        val interrupt = when {
            wake != null -> if (phrase.startsWith("hey")) "hey mate" else "bro"
            phrase == "stop" || phrase == "stop reading" -> phrase
            parse(phrase) == Command.SLEEP -> "go to sleep"
            else -> return null
        }
        val echoWords = when (interrupt) {
            "stop", "stop reading" -> listOf("stop", "stopped", "stopping")
            "go to sleep" -> listOf("sleep", "sleeping", "stop listening", "voice activation off")
            "hey mate" -> listOf("hey mate", "mate")
            else -> listOf(interrupt, "brother")
        }
        return interrupt.takeUnless { echoWords.any(isInSpokenOutput) }
    }

    fun remainingPlaybackTail(nowMs: Long, finishedAtMs: Long?): Long = finishedAtMs?.let {
        if (nowMs < it) 0L else (PLAYBACK_TAIL_MS - (nowMs - it)).coerceAtLeast(0)
    } ?: 0L
}
