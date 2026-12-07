package dev.mate.commands

/** Bounded spoken patterns. Captured names and reminder text retain the user's spelling. */
internal object SpokenCommandPatterns {
    private val flags = setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)
    private val sequence = Regex("^(?:pehle|pahl[ea]|پہلے)\\s+(.+?)[,،]?\\s+(?:phir|پھر)\\s+(.+)$", flags)
    private val torch = Regex("^(?:zara |ذرا )?(?:torch|flashlight|ٹارچ)\\s+(on|off|آن|بند)\\s+(?:k(?:ar|er|r)?\\s*d[eo]|کر\\s*دو)$", flags)
    private val battery = Regex("^(?:mer[ai] )?(?:phone|battery)(?: ki)?\\s+kitn[ai] (?:charge|battery)(?: hai)?$|^(?:میرے فون کی |میرے فون میں )?بیٹری کتنی (?:ہے|باقی ہے)$", flags)
    private val home = Regex("^(?:home screen (?:par|pe) (?:wapas )?(?:a\\s*jao|jao)|ہوم اسکرین پر (?:واپس )?جاؤ)$", flags)
    private val open = Regex("^(.{1,100}?)\\s+(?:khol(?:o| do)|کھولو|کھول دو)$", flags)
    private val reminder = Regex("^(?:i need you to\\s+remind me (?:to|about)|remind me about) (.+?)\\s+(${TimeScheduleParser.timeExpression})$", flags)
    private val localReminder = Regex("^(?:mujhe|مجھے) (.+?) (?:in|after) (.+?) (?:yaad dila\\s*do|یاد دلا دو)$", flags)

    fun orderedSteps(input: String): List<String>? = sequence.matchEntire(input)?.groupValues?.drop(1)?.map(String::trim)

    fun interpret(input: String, parseStep: (String) -> AgentCommand): AgentCommand? {
        orderedSteps(input)?.let { instructions ->
            val steps = instructions.map(parseStep)
            if (steps.any { it is AgentCommand.Unknown || it is AgentCommand.Clarify || it is AgentCommand.ScheduledChain || it is AgentCommand.ScheduledBatch }) {
                return AgentCommand.Clarify("What should I do first, and what should I do next?")
            }
            return AgentCommand.Compound(steps.flatMap { if (it is AgentCommand.Compound) it.actions else listOf(it) })
        }
        val phrase = input.trimEnd('.', '!', '?', '؟', '۔')
        torch.matchEntire(phrase)?.let {
            return AgentCommand.DeviceControl(if (it.groupValues[1].equals("on", true) || it.groupValues[1] == "آن") "flashlight_on" else "flashlight_off")
        }
        if (battery.matches(phrase)) return AgentCommand.Facts(Command.BATTERY)
        if (home.matches(phrase)) return AgentCommand.Home
        open.matchEntire(phrase)?.let { return AgentCommand.Open(it.groupValues[1]) }
        reminder.matchEntire(phrase)?.let { return timedReminder(it.groupValues[1], it.groupValues[2]) }
        localReminder.matchEntire(phrase)?.let { return timedReminder(it.groupValues[1], "in ${it.groupValues[2]}") }
        return null
    }

    private fun timedReminder(text: String, time: String): AgentCommand =
        if (TimeScheduleParser.parseTimeSpec(time, 0L, java.time.ZoneOffset.UTC) > 0L) {
            AgentCommand.Reminder("add", text, time)
        } else {
            AgentCommand.Clarify("When should I remind you? Give a valid future time.", setOf("time"))
        }
}
