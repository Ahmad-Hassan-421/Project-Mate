package dev.mate.commands

import java.time.Clock
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Locale

enum class Command(val title: String) {
    TIME("Local time"), DATE("Today's date"), BATTERY("Battery status"),
    HELLO("Greeting"), HELP("Command guide"), SLEEP("Voice activation off"), UNKNOWN("Unrecognized request")
}

// A bare wake phrase returns an empty command, so the voice UI can listen again.
fun wakeCommand(input: String): String? =
    Regex("^(?:bro|hey[ ,]+mate)\\b[ ,.!?]*(.*)$", RegexOption.IGNORE_CASE)
        .matchEntire(input.trim())?.groupValues?.get(1)

fun parse(input: String): Command {
    val words = input.trim().lowercase(Locale.ROOT).replace('’', '\'')
        .replace(Regex("[.,!?]+"), " ").trim().replace(Regex("\\s+"), " ")
        .removePrefix("bro ").removePrefix("hey mate ").removePrefix("mate ").trim()
    return when (words) {
        "time", "tell time", "what time", "what time is it", "what time it is",
        "what is the time", "what's the time", "what is the time now",
        "what time is it now", "what time it is now",
        "tell me time", "tell me the time", "tell me what time it is",
        "can you tell me the time", "can you tell me what time it is" -> Command.TIME
        "date", "today's date", "what's the date", "what is today's date", "what day is it" -> Command.DATE
        "battery", "battery status", "check battery", "check the battery", "check my battery",
        "battery level", "what is my battery level", "what's my battery level" -> Command.BATTERY
        "bro", "hey mate", "hey", "hi", "hello" -> Command.HELLO
        "help", "what can you do" -> Command.HELP
        "go to sleep", "go sleep", "sleep", "sleep now", "stop listening", "go to sleep mate", "go sleep mate" -> Command.SLEEP
        else -> Command.UNKNOWN
    }
}

fun alternateSpokenFact(hypotheses: List<String>): String? = hypotheses
    .map { it to parse(it) }
    .filter { (_, command) -> command in setOf(Command.TIME, Command.DATE, Command.BATTERY) }
    .distinctBy { (_, command) -> command }
    .singleOrNull()?.first

data class Battery(val percent: Int, val charging: Boolean?)
data class Reply(
    val body: String,
    val outcome: ExecutionOutcome,
    val messageEvidence: MessageEvidence? = null
) {
    constructor(body: String, completed: Boolean = true, dispatched: Boolean = false) :
        this(body, ExecutionOutcome.fromLegacy(completed, dispatched))

    val completed get() = outcome.verified
    val dispatched get() = outcome.dispatched
}

fun answer(command: Command, clock: Clock, locale: Locale, battery: () -> Battery?): Reply {
    val now = ZonedDateTime.now(clock)
    return when (command) {
        Command.TIME -> Reply("It’s " + now.format(DateTimeFormatter.ofLocalizedTime(FormatStyle.SHORT).withLocale(locale)) + ".")
        Command.DATE -> Reply(now.format(DateTimeFormatter.ofLocalizedDate(FormatStyle.FULL).withLocale(locale)))
        Command.BATTERY -> battery()?.let {
            val state = when (it.charging) { true -> "charging"; false -> "on battery"; null -> "charging status unavailable" }
            Reply("Battery is ${it.percent}% · $state.")
        } ?: Reply("Android couldn’t report the battery level.", false)
        Command.HELLO -> Reply("Hello! I’m Mate. Ask me the time, today’s date or your battery level.")
        Command.HELP -> Reply("Try left, right, up, down, back, home, select a label, type your text, or enter. Say search for a question to use Google, or tell me a question to use Gemini. Read screen, read more, repeat, stop and go to sleep are supported. Settings commands remain blocked.")
        Command.SLEEP -> Reply("Voice activation off.")
        Command.UNKNOWN -> Reply("I don’t recognize that command yet. Type “help” to see what I can do.", false)
    }
}
