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

    @Synchronized
    fun clear() {
        lastApp = null
        lastContact = null
        lastQuery = null
        lastSelectedLabel = null
        lastScreenItems = emptyList()
        updatedAt = 0L
        appAt = 0L
    }

    @Synchronized
    fun recordApp(appName: String, now: Long) {
        if (appName.isNotBlank()) { lastApp = appName; updatedAt = now; appAt = now }
    }

    @Synchronized
    fun recentApp(now: Long): String? = lastApp?.takeIf { now - appAt in 0..ttlMs }

    @Synchronized
    fun recordContact(contact: String, now: Long) {
        if (contact.isNotBlank()) { lastContact = contact; updatedAt = now }
    }

    @Synchronized
    fun recordQuery(query: String, now: Long) {
        if (query.isNotBlank()) { lastQuery = query; updatedAt = now }
    }

    @Synchronized
    fun recordSelection(label: String, now: Long) {
        if (label.isNotBlank()) { lastSelectedLabel = label; updatedAt = now }
    }

    @Synchronized
    fun recordScreenItems(items: List<String>, now: Long) {
        lastScreenItems = items.filter(String::isNotBlank).take(12)
        updatedAt = now
    }

    @Synchronized
    fun resolveCoreference(raw: String, now: Long): String {
        if (now - updatedAt > ttlMs) return raw
        var out = raw
        val contact = lastContact
        if (!contact.isNullOrBlank()) {
            out = out.replace(Regex("^(send|message|call|open contact)\\s+(him|her|them)\\b(?![\\p{L}])", RegexOption.IGNORE_CASE)) {
                val verb = it.groupValues[1]
                val rest = out.substring(it.range.last + 1).trimStart()
                val delimiter = if (' ' in contact && verb.lowercase(java.util.Locale.ROOT) in setOf("send", "message") &&
                    !rest.startsWith("saying ", true)) " saying" else ""
                "$verb $contact$delimiter"
            }
        }
        val app = lastApp
        if (!app.isNullOrBlank()) {
            out = out.replace(Regex("^(open|close|launch|reopen)\\s+(it|that app)$", RegexOption.IGNORE_CASE)) {
                "${it.groupValues[1]} $app"
            }
        }
        val items = lastScreenItems
        if (items.isNotEmpty()) {
            val ordinals = mapOf("first" to 0, "1st" to 0, "second" to 1, "2nd" to 1, "third" to 2, "3rd" to 2, "fourth" to 3, "fifth" to 4)
            out = out.replace(Regex("^(select|click|tap|press|open)\\s+(?:the\\s+)?(first|1st|second|2nd|third|3rd|fourth|fifth)(?:\\s+(?:one|item|button|option))?$", RegexOption.IGNORE_CASE)) { m ->
                val idx = ordinals[m.groupValues[2].lowercase()] ?: -1
                val label = items.getOrNull(idx)
                if (label != null) "${m.groupValues[1]} $label" else m.value
            }
        }
        val query = lastQuery
        if (!query.isNullOrBlank()) {
            out = out.replace(Regex("^(search|google|search google)\\s+(?:for\\s+)?(it|that)$", RegexOption.IGNORE_CASE)) {
                "${it.groupValues[1]} $query"
            }
        }
        return out
    }
}
