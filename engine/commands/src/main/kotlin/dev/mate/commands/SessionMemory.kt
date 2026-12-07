package dev.mate.commands

/** Bounded in-memory working context for multi-turn coreference resolution. */
class SessionMemory(private val ttlMs: Long = 300_000L) {
    @Volatile var lastApp: String? = null; private set
    @Volatile var lastContact: String? = null; private set
    @Volatile var lastQuery: String? = null; private set
    @Volatile var lastSelectedLabel: String? = null; private set
    @Volatile var lastScreenItems: List<String> = emptyList(); private set
    @Volatile var updatedAt: Long = 0L; private set
    private var appAt = 0L
    private var contactAt = 0L
    private var queryAt = 0L
    private var screenAt = 0L
    private var replayAt = 0L
    private var replayStep: String? = null

    @Synchronized
    fun clear() {
        lastApp = null
        lastContact = null
        lastQuery = null
        lastSelectedLabel = null
        lastScreenItems = emptyList()
        updatedAt = 0L
        appAt = 0L
        contactAt = 0L
        queryAt = 0L
        screenAt = 0L
        replayAt = 0L
        replayStep = null
    }

    @Synchronized
    fun recordApp(appName: String, now: Long) {
        if (appName.isNotBlank()) { lastApp = appName; updatedAt = now; appAt = now }
    }

    @Synchronized
    fun recentApp(now: Long): String? = lastApp?.takeIf { now - appAt in 0..ttlMs }

    @Synchronized
    fun recordContact(contact: String, now: Long) {
        if (contact.isNotBlank()) { lastContact = contact; updatedAt = now; contactAt = now }
    }

    @Synchronized
    fun recordQuery(query: String, now: Long) {
        if (query.isNotBlank()) { lastQuery = query; updatedAt = now; queryAt = now }
    }

    @Synchronized
    fun recordSelection(label: String, now: Long) {
        if (label.isNotBlank()) { lastSelectedLabel = label; updatedAt = now }
    }

    @Synchronized
    fun recordScreenItems(items: List<String>, now: Long) {
        lastScreenItems = items.filter(String::isNotBlank).take(12)
        updatedAt = now
        screenAt = now
    }

    /** A follow-up can repeat the most recent verified, read-only device fact. */
    @Synchronized
    fun recordCommandResult(command: AgentCommand, outcome: ExecutionOutcome, now: Long) {
        replayAt = now
        replayStep = if (outcome.verified && command is AgentCommand.Facts) when (command.command) {
            Command.TIME -> "time"
            Command.DATE -> "date"
            Command.BATTERY -> "battery status"
            else -> null
        } else null
    }

    @Synchronized
    fun resolveReplay(input: String, now: Long): AgentCommand? {
        val match = repeatRequest.matchEntire(input) ?: return null
        val previous = replayStep?.takeIf { now - replayAt in 0..ttlMs }
            ?: return AgentCommand.Clarify("Which action should I repeat? Give the command again.", setOf("previous action"))
        val time = match.groupValues[1].takeIf(String::isNotBlank) ?: return AgentParser.parse(previous)
        if (TimeScheduleParser.parseTimeSpec(time, now) <= now)
            return AgentCommand.Clarify("When should I repeat the action? Give a valid future time.", setOf("time"))
        return AgentCommand.ScheduledChain(listOf(previous), time, input)
    }

    @Synchronized
    fun resolveCoreference(raw: String, now: Long): String {
        var out = raw
        val contact = lastContact?.takeIf { now - contactAt in 0..ttlMs }
        if (!contact.isNullOrBlank()) {
            out = out.replace(contactReference) {
                val verb = it.groupValues[1]
                val rest = out.substring(it.range.last + 1).trimStart()
                val delimiter = if (rest.isNotBlank() && ' ' in contact && verb.lowercase(java.util.Locale.ROOT) in setOf("send", "message", "text", "whatsapp") &&
                    !rest.startsWith("saying ", true)) " saying" else ""
                "$verb $contact$delimiter"
            }
        }
        val app = recentApp(now)
        if (!app.isNullOrBlank()) {
            out = out.replace(appReference) {
                val verb = it.groupValues[1]
                "${if (verb.equals("reopen", true)) "open" else verb} $app"
            }
        }
        val items = lastScreenItems
        if (items.isNotEmpty() && now - screenAt in 0..ttlMs) {
            val ordinals = mapOf("first" to 0, "1st" to 0, "second" to 1, "2nd" to 1, "third" to 2, "3rd" to 2, "fourth" to 3, "fifth" to 4)
            out = out.replace(Regex("^(select|click|tap|press|open)\\s+(?:the\\s+)?(first|1st|second|2nd|third|3rd|fourth|fifth)(?:\\s+(?:one|item|button|option))?$", RegexOption.IGNORE_CASE)) { m ->
                val idx = ordinals[m.groupValues[2].lowercase()] ?: -1
                val label = items.getOrNull(idx)
                if (label != null) "${m.groupValues[1]} $label" else m.value
            }
        }
        val query = lastQuery?.takeIf { now - queryAt in 0..ttlMs }
        if (!query.isNullOrBlank()) {
            out = out.replace(queryReference) {
                "${it.groupValues[1]} $query"
            }
        }
        return out
    }

    companion object {
        private val contactReference = Regex("^(send|message|text|whatsapp|reply to|call|dial|open contact)\\s+(him|her|them)\\b(?![\\p{L}])(?:\\s+back(?=\\s+saying\\b))?", RegexOption.IGNORE_CASE)
        internal val appReference = Regex("^(open|close|launch|reopen)\\s+(it|that app)$", RegexOption.IGNORE_CASE)
        internal val queryReference = Regex("^(search|google|search google)\\s+(?:for\\s+)?(it|that)$", RegexOption.IGNORE_CASE)
        internal val repeatRequest = Regex("^(?:do (?:that|it) again|repeat (?:the|my) last action)(?:\\s+(.+))?$", RegexOption.IGNORE_CASE)
    }
}
