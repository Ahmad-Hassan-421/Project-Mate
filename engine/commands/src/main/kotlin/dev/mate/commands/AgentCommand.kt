package dev.mate.commands

sealed interface AgentCommand {
    data class Swipe(val direction: String) : AgentCommand
    data class Scroll(val direction: String, val small: Boolean = false) : AgentCommand
    data class Open(val name: String) : AgentCommand
    data class Close(val name: String) : AgentCommand
    data class Search(val query: String?) : AgentCommand
    data class Gemini(val query: String?) : AgentCommand
    data class Select(val label: String?) : AgentCommand
    data class ElementAction(val verb: String, val label: String) : AgentCommand
    data class Explore(val mode: String) : AgentCommand
    data class Type(val text: String?, val replace: Boolean = false, val field: String? = null) : AgentCommand
    data class ReadFrom(val target: String) : AgentCommand
    data class ReadChoice(val number: Int) : AgentCommand
    data class AppSearch(val query: String) : AgentCommand
    data class Communicate(val kind: CommunicationKind, val recipient: String, val message: String? = null, val app: String? = null) : AgentCommand
    data class Utility(val name: String) : AgentCommand
    data class Facts(val command: Command) : AgentCommand
    data class Compound(val actions: List<AgentCommand>) : AgentCommand
    data class ScheduledChain(val stepsRaw: List<String>, val timeSpec: String, val rawInput: String) : AgentCommand
    data class ScheduledBatch(val chains: List<ScheduledChain>) : AgentCommand
    data class Clarify(val question: String, val missing: Set<String> = emptySet()) : AgentCommand
    data class Ban(val action: String, val kind: String, val target: String = "") : AgentCommand
    data class Calculate(val expression: String) : AgentCommand
    data class Reminder(val action: String, val text: String? = null, val timeSpec: String? = null) : AgentCommand
    data class Note(val action: String, val content: String? = null, val query: String? = null, val title: String? = null) : AgentCommand
    data class Routine(val action: String, val name: String? = null, val stepsRaw: String? = null) : AgentCommand
    data class DeviceControl(val kind: String, val argument: String? = null) : AgentCommand
    data class Notifications(val action: String, val target: String? = null, val replyText: String? = null) : AgentCommand
    data class Alias(val action: String, val alias: String, val target: String? = null) : AgentCommand
    data class Goal(val objective: String, val targetLabel: String? = null, val scrollDirection: String? = null, val maxSteps: Int = 6) : AgentCommand
    data class CloudQuery(val prompt: String) : AgentCommand
    data class MessagingRule(val kind: String, val target: String, val app: String? = null, val text: String? = null, val timeSpec: String? = null, val secondTarget: String? = null) : AgentCommand
    data class RecurringTask(val action: String, val task: String, val schedule: String? = null, val trigger: String? = null) : AgentCommand
    data class AppUiOp(val action: String, val target: String? = null, val app: String? = null, val content: String? = null, val field: String? = null) : AgentCommand
    data class SystemSetting(val action: String, val target: String, val state: String? = null, val value: String? = null, val until: String? = null) : AgentCommand
    data class AgentControlOp(val action: String, val target: String? = null, val detail: String? = null) : AgentCommand
    data class CalendarOp(val action: String, val title: String? = null, val dateSpec: String? = null, val timeSpec: String? = null) : AgentCommand
    data class ListOp(val action: String, val listName: String, val item: String? = null) : AgentCommand
    data class MediaOp(val action: String, val target: String? = null, val app: String? = null, val detail: String? = null, val count: Int? = null) : AgentCommand
    data class WebMonitorOp(val action: String, val queryOrUrl: String, val target: String? = null, val detail: String? = null) : AgentCommand
    data class FinanceOp(val action: String, val amount: String? = null, val categoryOrSource: String? = null, val timeframe: String? = null) : AgentCommand
    data class WellbeingOp(val action: String, val target: String? = null, val durationOrTime: String? = null) : AgentCommand
    data class Unknown(val explanation: String) : AgentCommand
    data object Submit : AgentCommand
    data object Back : AgentCommand
    data object Home : AgentCommand
    data object Stop : AgentCommand
    data object StopReading : AgentCommand
    data object Read : AgentCommand
    data object ReadMore : AgentCommand
    data object Repeat : AgentCommand
}

object AgentParser {
    fun parseMatched(raw: String, fuzzy: Boolean, threshold: Double, margin: Double): AgentCommand =
        interpretMatched(raw, fuzzy, threshold, margin).command

    internal fun interpretMatched(raw: String, fuzzy: Boolean, threshold: Double, margin: Double): LocalParse {
        var provider = InterpretationProvider.RULES
        val command = parseLocal(raw) { provider = InterpretationProvider.HEURISTIC }
        val parsed = LocalParse(command, provider)
        if (command !is AgentCommand.Unknown || !fuzzy) return parsed
        val parts = raw.trim().split(Regex("\\s+"), limit = 2)
        if (parts.size != 2) return parsed
        val heads = listOf("open", "launch", "click", "tap", "select", "choose", "scroll", "swipe")
        val match = FuzzyMatchEngine.rank(parts[0], heads.map { MatchCandidate(it, listOf(it)) },
            threshold = threshold, margin = margin).selected ?: return parsed
        val candidate = parse(match.candidate.id + " " + parts[1])
        return if (candidate is AgentCommand.Unknown) parsed else LocalParse(candidate, InterpretationProvider.HEURISTIC)
    }

    private val compoundLookahead = "(?:open|launch|start|click|tap|press|select|choose|type|write|replace|scroll|swipe|go|enable|disable|check|uncheck|expand|collapse|close|search|read|back|home|enter|submit|repeat|stop|message|whatsapp|text|send|dial|remind|note|turn|pause|play|next|previous|skip|volume|mute|unmute|ban|unban|add|remove|put|show|list|call|reply|summarize|auto-reply|block|unblock|forward|schedule|run|delete|resume|when|post|like|react|save|share|copy|fill|watch|toggle|set|switch|clear|restart|report|remember|recall|forget|ask|reschedule|create|append|take|find|translate|define|track|alert|get|convert|log|split|calculate|compute|scan|limit|dismiss|hide|lock|trigger)"
    private val screenshotSaveGuard = Regex("^take\\s+(?:a\\s+)?screenshot$", RegexOption.IGNORE_CASE)
    private val saveToGuard = Regex("^save\\s+(?:it\\s+)?to\\b", RegexOption.IGNORE_CASE)
    private val geminiQuestionCue = Regex("^(?:what|who|where|when|why|how|which|whether|if|information|details|meaning|definition|weather|news)\\b", RegexOption.IGNORE_CASE)
    private val scheduleFlags = setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)
    private val trailingSchedule = Regex("^(.+?)\\s+(${TimeScheduleParser.timeExpression})[.!?]*$", scheduleFlags)
    private val leadingSchedule = Regex("^(${TimeScheduleParser.timeExpression})\\s*,?\\s+(?:then\\s+)?(.+)$", scheduleFlags)
    private val multiTimedBoundary = Regex("(${TimeScheduleParser.timeExpression})\\s*(?:,\\s*(?:(?:and then|then|and)\\s+)?|\\s*(?:;|\\n)\\s*|\\s+(?:and then|then|and)\\s+)(.+)$", scheduleFlags)
    private val unsupportedDelay = Regex("\\b(?:in|after|with)\\s+[\\p{L}\\d -]{1,32}\\s+(?:seconds?|secs?|minutes?|mins?|hours?|hrs?|days?|weeks?)\\b|\\bfrom now[.!?]*$", RegexOption.IGNORE_CASE)
    private val separator = Regex("(?:,\\s*(?:(?:and then|then|and)\\s+)?|\\s*(?:;|->)\\s*|\\s+(?:and then|then|and)\\s+)(?=$compoundLookahead\\b)", RegexOption.IGNORE_CASE)
    private val literalHead = Regex("^(?:type|enter|input|write|dictate|append|replace|note|remember|take a note|add (?:a )?note|create note|search|google|ask|cloud ai|tell me)\\b", RegexOption.IGNORE_CASE)

    fun splitChain(raw: String): List<String> {
        val steps = mutableListOf<String>()
        var start = 0
        var scanned = 0
        var closingQuote: Char? = null
        for (boundary in separator.findAll(raw)) {
            while (scanned < boundary.range.first) {
                val char = raw[scanned++]
                if (char == closingQuote) closingQuote = null
                else if (closingQuote == null) closingQuote = when (char) {
                    '"' -> '"'
                    '“' -> '”'
                    else -> null
                }
            }
            if (closingQuote != null) continue
            val before = raw.substring(start, boundary.range.first).trim()
            val after = raw.substring(boundary.range.last + 1).trim()
            if (screenshotSaveGuard.matches(before) && saveToGuard.containsMatchIn(after)) continue
            if (before.equals("find", true) && after.matches(Regex("^(?:click|tap|select|press|open)\\b.*", RegexOption.IGNORE_CASE))) continue
            if (before.startsWith("when ", true) && boundary.value.trimStart().startsWith(",")) continue
            val seg = raw.substring(start)
            if (CommunicationPolicy.startsMessage(seg) && seg.contains(" saying ", true) &&
                !seg.contains('"') && !seg.contains('”') && !seg.contains(':')) break
            steps.add(before)
            start = boundary.range.last + 1
        }
        return (steps + raw.substring(start).trim()).filter(String::isNotBlank)
    }

    fun parseChainSteps(pieces: List<String>): List<AgentCommand> = parseChainSteps(pieces, ::parse)

    private fun parseChainSteps(pieces: List<String>, parseStep: (String) -> AgentCommand): List<AgentCommand> = pieces.mapIndexed { index, piece ->
        val command = parseStep(piece)
        if (index > 0 && command is AgentCommand.Search && command.query != null &&
            piece.startsWith("search", true) && !piece.startsWith("search google", true)) {
            AgentCommand.AppSearch(command.query)
        } else command
    }

    private fun splitTimedClauses(input: String): List<String> {
        val clauses = mutableListOf<String>()
        var remaining = input.trim()
        while (remaining.isNotBlank() && clauses.size < 500) {
            if (CommunicationPolicy.startsMessage(remaining) && remaining.contains(" saying ", true) &&
                !(remaining.endsWith('"') || remaining.endsWith('”'))) break
            var match = multiTimedBoundary.find(remaining) ?: break
            if (match.groups[1]!!.range.first == 0) {
                match = multiTimedBoundary.find(remaining, match.groups[1]!!.range.last + 1) ?: break
            }
            val firstClause = remaining.substring(0, match.groups[1]!!.range.last + 1).trim()
            val rest = match.groupValues[2].trim()
            if (firstClause.isBlank() || rest.isBlank()) break
            clauses += firstClause
            remaining = rest
        }
        if (remaining.isNotBlank()) clauses += remaining
        return clauses
    }

    private fun extractSingleScheduledChain(input: String, onHeuristic: () -> Unit): AgentCommand? {
        if (input.startsWith("remind me", true) || input.startsWith("i need you to remind me", true) || input.startsWith("set alarm", true) ||
            input.startsWith("set an alarm", true) || input.startsWith("set timer", true) ||
            input.startsWith("set a timer", true) || input.startsWith("type ", true) ||
            input.startsWith("enter ", true) || input.startsWith("write ", true)) return null
        val isLeading = leadingSchedule.matchEntire(input) != null
        val matchPair: Pair<String, String>? = leadingSchedule.matchEntire(input)?.let {
            it.groupValues[2].trim() to it.groupValues[1].trim()
        } ?: trailingSchedule.matchEntire(input)?.let {
            it.groupValues[1].trim() to it.groupValues[2].trim()
        }
        val (body, timeSpec) = matchPair ?: return null
        val ordered = SpokenCommandPatterns.orderedSteps(body)
        if (ordered != null) onHeuristic()
        val steps = ordered?.flatMap(::splitChain) ?: splitChain(body)
        if (steps.isEmpty() || steps.size > 500) return null
        if (!isLeading) {
            val last = steps.last()
            if (CommunicationPolicy.startsMessage(last) && last.contains(" saying ", true) &&
                !(last.endsWith('"') || last.endsWith('”'))) return null
            val message = (CommunicationPolicy.parse(last) as? AgentCommand.Communicate)?.message
            if (message != null && Regex("\\b(?:arrive|meet|leave|be there|see you|be back|call you|back)$",
                    RegexOption.IGNORE_CASE).containsMatchIn(message)) {
                return AgentCommand.Clarify("Is “$timeSpec” when I should send it, or part of the message? Put the exact message in quotes.")
            }
        }
        val parsed = parseChainSteps(steps) { parseLocal(it, onHeuristic) }
        if (parsed.any { it is AgentCommand.Unknown || it is AgentCommand.Clarify || it is AgentCommand.ScheduledChain || it is AgentCommand.ScheduledBatch })
            return AgentCommand.Clarify("Give a supported command with all required details and a valid time.")
        if (TimeScheduleParser.parseTimeSpec(timeSpec, 0L, java.time.ZoneOffset.UTC) <= 0L)
            return AgentCommand.Clarify("Give a valid future time for the workflow.")
        return AgentCommand.ScheduledChain(steps, timeSpec, input)
    }

    private fun extractScheduledChain(input: String, onHeuristic: () -> Unit): AgentCommand? {
        val timedClauses = splitTimedClauses(input)
        if (timedClauses.size >= 2) {
            val parsedClauses = timedClauses.mapNotNull { extractSingleScheduledChain(it, onHeuristic) }
            if (parsedClauses.size == timedClauses.size && parsedClauses.all { it is AgentCommand.ScheduledChain }) {
                return AgentCommand.ScheduledBatch(parsedClauses.filterIsInstance<AgentCommand.ScheduledChain>())
            }
        }
        return extractSingleScheduledChain(input, onHeuristic)
    }

    fun parse(raw: String): AgentCommand = parseLocal(raw) {}

    internal fun prepare(raw: String): String = raw.trim()
        .replace(Regex("^(?:hey[ ,]+mate|mate|bro)[ ,.!?]+", RegexOption.IGNORE_CASE), "")
        .replace(Regex("^(?:(?:please|can you|could you|would you)\\s+)+", RegexOption.IGNORE_CASE), "")
        .trim()

    private fun parseLocal(raw: String, onHeuristic: () -> Unit): AgentCommand {
        val trimmed = raw.trim()
        val prepared = prepare(raw)
        if (prepared.isEmpty() && trimmed.replace(Regex("[.!?]+$"), "")
                .matches(Regex("^(?:hey[ ,]+mate|mate|bro)$", RegexOption.IGNORE_CASE))) {
            return AgentCommand.Facts(Command.HELLO)
        }
        CommandRegistry.exact(prepared)?.let { return it }
        SemanticIntentEngine.parseAlias(prepared)?.let { return it }
        val prePieces = splitChain(prepared)
        if (prePieces.size < 2) {
            CommandPack100.parseTimedOrRecurring(prepared)?.let {
                onHeuristic()
                return it
            }
        }
        extractScheduledChain(prepared, onHeuristic)?.let { return it }
        if (prePieces.size >= 2 && CommunicationPolicy.startsMessage(prePieces.first()) &&
            (prePieces.first().contains(':') || prePieces.first().contains('"') || prePieces.first().contains('”'))) {
            val commands = parseChainSteps(prePieces) { parseLocal(it, onHeuristic) }
            commands.filterIsInstance<AgentCommand.Clarify>().firstOrNull()?.let { return it }
            if (commands.none { it is AgentCommand.Unknown }) return AgentCommand.Compound(commands)
        }
        val spoken = if (CommunicationPolicy.startsMessage(prepared) || literalHead.containsMatchIn(prepared)) null else
            SpokenCommandPatterns.interpret(prepared, ::parse)
        if (spoken != null) {
            onHeuristic()
            return spoken
        }
        val lastStep = prePieces.lastOrNull().orEmpty()
        if (CommunicationPolicy.startsMessage(lastStep) && !lastStep.contains(" saying ", true) &&
            !lastStep.contains('"') && !lastStep.contains('“') && unsupportedDelay.containsMatchIn(lastStep))
            return AgentCommand.Clarify("Specify a supported time, or put the exact message in quotes if the time words belong in it.")
        CommunicationPolicy.parse(prepared)?.let {
            if (it is AgentCommand.Communicate && CommunicationPolicy.recipientKey(it.recipient) in setOf("him", "her", "them"))
                return AgentCommand.Clarify("Which contact did you mean?", setOf("recipient"))
            return it
        }
        if (CommunicationPolicy.startsMessage(prepared)) return AgentCommand.Clarify("Specify the recipient and the exact message. For a full name, put ‘saying’ before the message.", setOf("recipient or message"))
        if (prePieces.size < 2) {
            CommandPack100.parse(prepared)?.let {
                onHeuristic()
                return it
            }
        }
        val flags = setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)
        Regex("^in (.+?) (?:enter|type|write|input) (.+)$", flags).matchEntire(prepared)?.let {
            return AgentCommand.Type(it.groupValues[2], field = it.groupValues[1])
        }
        Regex("^(?:select|tap|choose|press) (?:number )?(\\d+|one|two|three|four|five|six|seven|eight|nine|ten) and (?:type|enter|write|input) (.+)$", flags).matchEntire(prepared)?.let {
            return AgentCommand.Type(it.groupValues[2], field = it.groupValues[1])
        }
        Regex("^(type|enter|write|input|put|replace) (.+) in (.+)$", flags).matchEntire(prepared)?.let {
            val replace = it.groupValues[1].equals("replace", true)
            val textPart = it.groupValues[2]
            val fieldPart = it.groupValues[3]
            val splitField = Regex("^(.+?)\\s*(?:,\\s*(?:(?:and then|then|and)\\s+)?|\\s+(?:and then|then|and)\\s+)($compoundLookahead\\b.*)$", flags)
                .matchEntire(fieldPart)
            if (splitField != null) {
                val trailing = parse(splitField.groupValues[2])
                if (trailing !is AgentCommand.Unknown) {
                    val first = AgentCommand.Type(textPart, replace, splitField.groupValues[1].trim())
                    return if (trailing is AgentCommand.Compound) AgentCommand.Compound(listOf(first) + trailing.actions)
                    else AgentCommand.Compound(listOf(first, trailing))
                }
            }
            return AgentCommand.Type(textPart, replace, fieldPart)
        }
        Regex("^(type|write|dictate|append|replace|enter|input)(?: text)?(?: with)?\\s+(.+)$", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)).matchEntire(prepared)?.let {
            return AgentCommand.Type(it.groupValues[2], it.groupValues[1].equals("replace", true))
        }
        val input = prepared.replace(Regex("[.!?]+$"), "").trim()
        if (SessionMemory.appReference.matches(input)) return AgentCommand.Clarify("Which app did you mean?", setOf("app"))
        if (SessionMemory.queryReference.matches(input)) return AgentCommand.Clarify("What should I search for?", setOf("query"))
        if (SessionMemory.repeatRequest.matches(input)) return AgentCommand.Clarify("Which action should I repeat? Give the command again.", setOf("previous action"))
        val key = input.lowercase(java.util.Locale.ROOT).replace(Regex("\\s+"), " ")
        Regex("^(?:(?:start|continue) reading|read) from (?:the (?:word|phrase) )?(.+)$", RegexOption.IGNORE_CASE)
            .matchEntire(input)?.let { return AgentCommand.ReadFrom(it.groupValues[1]) }
        if (key.startsWith("from ")) spokenNumber(key.removePrefix("from "))?.let { return AgentCommand.ReadChoice(it) }
        if (key.startsWith("open ")) spokenNumber(key.removePrefix("open "))?.let { return AgentCommand.Select(it.toString()) }
        val fact = dev.mate.commands.parse(input)
        if (fact != Command.UNKNOWN) return AgentCommand.Facts(fact)
        when (key) {
            "tell me what you'll do", "tell me what you’ll do", "tell me what you will do", "what are you going to do" -> return AgentCommand.Utility("preview")
            "what can you see", "what is on my screen", "what's on my screen", "what can i click", "show available actions", "read buttons", "tell me the options", "what commands can i say", "what can i select" -> return AgentCommand.Explore("read")
            "read more options" -> return AgentCommand.Explore("more")
            "read all buttons" -> return AgentCommand.Explore("all")
            "what is at the bottom", "what's at the bottom" -> return AgentCommand.Explore("bottom")
            "show buttons", "show numbered buttons" -> return AgentCommand.Explore("show")
            "hide buttons", "hide numbered buttons" -> return AgentCommand.Explore("hide")
            "refresh buttons", "refresh screen" -> return AgentCommand.Explore("refresh")
            "read numbered buttons" -> return AgentCommand.Explore("numbered")
            "what should i say" -> return AgentCommand.Explore("suggest")
            "screen explorer", "open screen explorer" -> return AgentCommand.Explore("panel")
            "stop", "cancel", "cancel task" -> return AgentCommand.Stop
            "stop reading", "stop speaking", "be quiet" -> return AgentCommand.StopReading
            "back", "go back" -> return AgentCommand.Back
            "home", "go home", "go to home" -> return AgentCommand.Home
            "enter", "submit" -> return AgentCommand.Submit
            "read", "read it", "read screen", "read the screen", "read what's on screen", "read what’s on screen", "read this page", "start reading" -> return AgentCommand.Read
            "read more", "continue reading" -> return AgentCommand.ReadMore
            "repeat", "repeat that" -> return AgentCommand.Repeat
            "pause" -> return AgentCommand.Utility("pause")
            "undo that", "undo it" -> return AgentCommand.Utility("undo")
            "what did i say", "what did you just hear" -> return AgentCommand.Utility("heard")
            "select", "choose", "click", "tap" -> return AgentCommand.Select(null)
            "type", "dictate", "write" -> return AgentCommand.Type(null)
            "search", "google", "search google" -> return AgentCommand.Search(null)
            "check", "see", "view", "look for", "tell me", "i want to know" -> return AgentCommand.Gemini(null)
        }
        val pieces = prePieces
        if (pieces.size >= 2) {
            val commands = parseChainSteps(pieces) { parseLocal(it, onHeuristic) }
            commands.filterIsInstance<AgentCommand.Clarify>().firstOrNull()?.let { return it }
            if (commands.none { it is AgentCommand.Unknown }) return AgentCommand.Compound(commands)
            if (commands.all { it is AgentCommand.Unknown }) {
                return AgentCommand.Unknown("I couldn’t identify a supported instruction. Say help for examples.")
            }
            return AgentCommand.Clarify("One of the steps is unclear. Give each action separately or specify a supported sequence.")
        }
        Regex("^search (?:here|this app)(?: for)? (.+)$", RegexOption.IGNORE_CASE)
            .matchEntire(input)?.let { return AgentCommand.AppSearch(it.groupValues[1]) }
        Regex("^search(?: for)? (.+?) (?:in|on) (whats ?app)$", RegexOption.IGNORE_CASE)
            .matchEntire(input)?.let { return AgentCommand.Compound(listOf(AgentCommand.Open(it.groupValues[2]), AgentCommand.AppSearch(it.groupValues[1]))) }
        val searchPatterns = listOf(
            "^search(?: google)?(?: for)? (.+)$", "^google (.+)$", "^look up (.+?)(?: on google)?$")
        for (pattern in searchPatterns) Regex(pattern, RegexOption.IGNORE_CASE).matchEntire(input)?.let {
            return AgentCommand.Search(it.groupValues[1])
        }
        if (!key.startsWith("check this ") && !key.startsWith("check the ")) {
            Regex("^(tell me|check|see|view|look for|i want to know)( what gemini says about)?( about)? (.+)$", RegexOption.IGNORE_CASE)
                .matchEntire(input)?.let { match ->
                    val verb = match.groupValues[1].lowercase(java.util.Locale.ROOT)
                    val hasCue = match.groupValues[2].isNotBlank() || match.groupValues[3].isNotBlank()
                    val topic = match.groupValues[4].trim()
                    if (verb in setOf("tell me", "i want to know") || hasCue || geminiQuestionCue.containsMatchIn(topic)) {
                        return AgentCommand.Gemini(topic)
                    }
                    if (verb in setOf("view", "see")) return AgentCommand.Select(topic)
                }
        }
        Regex("^(?:go |swipe )?(left|right)$", RegexOption.IGNORE_CASE).matchEntire(key)?.let {
            return AgentCommand.Swipe(it.groupValues[1])
        }
        Regex("^(?:go |scroll )?(up|down|dawn)(?: (?:a little|slightly))?$", RegexOption.IGNORE_CASE).matchEntire(key)?.let {
            return AgentCommand.Scroll(it.groupValues[1].replace("dawn", "down"), key.endsWith("little") || key.endsWith("slightly"))
        }
        if (key == "check my notifications") return AgentCommand.Notifications("read")
        Regex("^(enable|disable|check|uncheck|expand|collapse) (.+)$", RegexOption.IGNORE_CASE).matchEntire(input)?.let {
            return AgentCommand.ElementAction(it.groupValues[1].lowercase(java.util.Locale.ROOT), it.groupValues[2])
        }
        Regex("^(?:select|choose|click|tap|press|go to)(?: on)? (.+)$", RegexOption.IGNORE_CASE).matchEntire(input)?.let {
            val label = it.groupValues[1].replace(Regex("^the | (?:icon|button)$", RegexOption.IGNORE_CASE), "").trim()
            return AgentCommand.Select(label)
        }
        SemanticIntentEngine.parseSemantic(raw)?.let {
            onHeuristic()
            return it
        }
        phoneAction(input)?.let { a -> return when (a.verb) {
            "open" -> AgentCommand.Open(a.target.replace(Regex(" for me$", RegexOption.IGNORE_CASE), ""))
            "close" -> AgentCommand.Close(a.target)
            "swipe" -> AgentCommand.Swipe(a.target)
            "scroll" -> AgentCommand.Scroll(a.target)
            "click" -> AgentCommand.Select(a.target)
            else -> AgentCommand.Unknown("Unsupported action.")
        } }
        return AgentCommand.Unknown("I couldn’t identify a supported instruction. Say help for examples.")
    }
}

fun spokenNumber(raw: String): Int? {
    val label = raw.trim().lowercase(java.util.Locale.ROOT).removePrefix("number ")
    return label.toIntOrNull() ?: when (label) {
        "one", "first", "first one" -> 1
        "two", "second", "second one" -> 2
        "three", "third", "third one" -> 3
        "four" -> 4
        "five" -> 5
        "six" -> 6
        "seven" -> 7
        "eight" -> 8
        "nine" -> 9
        "ten" -> 10
        else -> null
    }
}
