package dev.mate.commands

/** Pluggable on-device SLM hook (optional; validates all outputs through AgentParser). */
interface LocalLanguageModelEngine {
    fun complete(systemPrompt: String, userPrompt: String): String?
}

/** Provider-neutral opt-in cloud reasoning boundary (must redact inputs & validate outputs). */
data class CloudReasoningResult(val answer: String?, val proposedCommand: String? = null)

interface CloudReasoningGateway {
    val enabled: Boolean
    suspend fun ask(redactedPrompt: String, allowedTools: List<String>): CloudReasoningResult
}

/** Deterministic semantic NLU + optional local SLM fallback for natural phrasing. */
object SemanticIntentEngine {
    private val flags = setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)

    fun parseAlias(raw: String): AgentCommand.Alias? {
        val noEndPunct = raw.trim().replace(Regex("[.!?]+$"), "").trim()
        Regex("^nickname\\s+(.+?)\\s+(?:as|to)\\s+(.+)$", flags).matchEntire(noEndPunct)?.let {
            return AgentCommand.Alias("app", it.groupValues[2].trim(), it.groupValues[1].trim())
        }
        Regex("^(?:call\\s+this\\s+(?:button|control|element)\\s+\"?([^\"]+)\"?|call\\s+(.+?)\\s+as\\s+\"?([^\"]+)\"?|(?:rename|alias)\\s+(?:this\\s+(?:button|control|element)|(.+?))\\s+(?:(?:as|to)\\s+)?\"?([^\"]+)\"?)$", flags)
            .matchEntire(noEndPunct)?.let { m ->
                val alias = listOf(m.groupValues[1], m.groupValues[3], m.groupValues[5]).firstOrNull { it.isNotBlank() }?.trim().orEmpty()
                val target = listOf(m.groupValues[2], m.groupValues[4]).firstOrNull { it.isNotBlank() }?.trim()?.ifBlank { null }
                if (alias.isNotBlank() && alias.length <= 60) return AgentCommand.Alias("control", alias, target)
            }
        return null
    }

    fun parseSemantic(raw: String): AgentCommand? {
        val cleaned = raw.trim()
            .replace(Regex("^(?:hey[ ,]+mate|mate|bro)[ ,.!?]+", RegexOption.IGNORE_CASE), "")
            .replace(Regex("^(?:(?:please|can you|could you|would you)\\s+)+", RegexOption.IGNORE_CASE), "")
            .trim()
        val noEndPunct = cleaned.replace(Regex("[.!?]+$"), "").trim()
        if (noEndPunct.isBlank()) return null

        // 0. 100-command pack (exact structured commands before generic fallbacks)
        CommandPack100.parse(noEndPunct)?.let { return it }

        // 1. Offline calculator, bill split & unit conversion
        if (OfflineCalculator.evaluate(noEndPunct) != null) {
            return AgentCommand.Calculate(noEndPunct)
        }

        // 2. Explicit Cloud AI query
        Regex("^(?:ask cloud ai|cloud ai|ask ai)(?: about|:)?\\s+(.+)$", flags).matchEntire(noEndPunct)?.let {
            return AgentCommand.CloudQuery(it.groupValues[1].trim())
        }

        // 3. Aliases & App Nicknames
        parseAlias(noEndPunct)?.let { return it }

        // 4. Reminders
        Regex("^(?:show|list|read|what are)(?: my)? reminders$", RegexOption.IGNORE_CASE).matchEntire(noEndPunct)?.let {
            return AgentCommand.Reminder("list")
        }
        Regex("^(?:complete|finish|done with|delete|remove|clear)(?: reminder)?\\s+(.+)$", RegexOption.IGNORE_CASE).matchEntire(noEndPunct)?.let {
            val target = it.groupValues[1].trim()
            if (noEndPunct.contains("reminder", true)) {
                val act = if (noEndPunct.startsWith("complete", true) || noEndPunct.startsWith("finish", true) || noEndPunct.startsWith("done", true)) "complete" else "delete"
                return AgentCommand.Reminder(act, text = target)
            }
        }
        Regex("^remind me\\s+(?:in\\s+(.+?)\\s+to\\s+(.+)|at\\s+(.+?)\\s+to\\s+(.+)|to\\s+(.+?)\\s+(?:in|at)\\s+(.+)|to\\s+(.+))$", flags)
            .matchEntire(noEndPunct)?.let { m ->
                return when {
                    m.groupValues[1].isNotBlank() -> AgentCommand.Reminder("add", m.groupValues[2].trim(), "in " + m.groupValues[1].trim())
                    m.groupValues[3].isNotBlank() -> AgentCommand.Reminder("add", m.groupValues[4].trim(), "at " + m.groupValues[3].trim())
                    m.groupValues[5].isNotBlank() -> AgentCommand.Reminder("add", m.groupValues[5].trim(), m.groupValues[6].trim())
                    else -> AgentCommand.Reminder("add", m.groupValues[7].trim(), null)
                }
            }

        // 5. Notes
        Regex("^(?:show|list|read)(?: my)? notes$", RegexOption.IGNORE_CASE).matchEntire(noEndPunct)?.let {
            return AgentCommand.Note("list")
        }
        Regex("^(?:find|search)(?: my)? notes?(?: for| about)?\\s+(.+)$", RegexOption.IGNORE_CASE).matchEntire(noEndPunct)?.let {
            return AgentCommand.Note("search", query = it.groupValues[1].trim())
        }
        Regex("^delete(?: the)? note(?:s)?(?: about)?\\s+(.+)$", RegexOption.IGNORE_CASE).matchEntire(noEndPunct)?.let {
            return AgentCommand.Note("delete", query = it.groupValues[1].trim())
        }
        Regex("^(?:take a note|save note|note(?: that)?|remember that)(?: saying|:)?\\s+(.+)$", flags).matchEntire(noEndPunct)?.let {
            return AgentCommand.Note("add", content = it.groupValues[1].trim())
        }

        // 6. Routines
        Regex("^(?:show|list)(?: my)? routines$", RegexOption.IGNORE_CASE).matchEntire(noEndPunct)?.let {
            return AgentCommand.Routine("list")
        }
        Regex("^(?:create|save|add) routine\\s+(.+?)\\s+(?:as|to|:)\\s+(.+)$", flags).matchEntire(noEndPunct)?.let {
            return AgentCommand.Routine("create", name = it.groupValues[1].trim(), stepsRaw = it.groupValues[2].trim())
        }
        Regex("^(?:run|start|execute) routine\\s+(.+)$", RegexOption.IGNORE_CASE).matchEntire(noEndPunct)?.let {
            return AgentCommand.Routine("run", name = it.groupValues[1].trim())
        }
        Regex("^delete routine\\s+(.+)$", RegexOption.IGNORE_CASE).matchEntire(noEndPunct)?.let {
            return AgentCommand.Routine("delete", name = it.groupValues[1].trim())
        }

        // 7. Device & Media Controls
        when (noEndPunct.lowercase(java.util.Locale.ROOT)) {
            "turn on flashlight", "flashlight on", "turn on torch", "torch on", "enable flashlight" -> return AgentCommand.DeviceControl("flashlight_on")
            "turn off flashlight", "flashlight off", "turn off torch", "torch off", "disable flashlight" -> return AgentCommand.DeviceControl("flashlight_off")
            "flashlight", "torch", "toggle flashlight", "toggle torch" -> return AgentCommand.DeviceControl("flashlight_toggle")
            "play music", "resume music", "resume playback", "play media" -> return AgentCommand.DeviceControl("media_play")
            "pause music", "pause playback", "pause media", "stop music" -> return AgentCommand.DeviceControl("media_pause")
            "next track", "next song", "skip song", "skip track" -> return AgentCommand.DeviceControl("media_next")
            "previous track", "previous song", "last song" -> return AgentCommand.DeviceControl("media_prev")
            "volume up", "turn up volume", "louder", "increase volume" -> return AgentCommand.DeviceControl("volume_up")
            "volume down", "turn down volume", "quieter", "lower volume", "decrease volume" -> return AgentCommand.DeviceControl("volume_down")
            "mute", "mute volume", "mute sound" -> return AgentCommand.DeviceControl("volume_mute")
        }
        Regex("^set (?:a )?timer(?: for)?\\s+(.+)$", RegexOption.IGNORE_CASE).matchEntire(noEndPunct)?.let {
            return AgentCommand.DeviceControl("set_timer", it.groupValues[1].trim())
        }
        Regex("^set (?:an )?alarm(?: for)?\\s+(.+)$", RegexOption.IGNORE_CASE).matchEntire(noEndPunct)?.let {
            return AgentCommand.DeviceControl("set_alarm", it.groupValues[1].trim())
        }

        // 8. Notifications
        Regex("^(?:read|check|show)(?: my)? notifications$", RegexOption.IGNORE_CASE).matchEntire(noEndPunct)?.let {
            return AgentCommand.Notifications("read")
        }
        Regex("^reply to\\s+(.+?)\\s+(?:saying|with)\\s+(.+)$", flags).matchEntire(noEndPunct)?.let {
            return AgentCommand.Notifications("reply", target = it.groupValues[1].trim(), replyText = it.groupValues[2].trim())
        }

        // 9.5 Banned People management
        when (noEndPunct.lowercase(java.util.Locale.ROOT)) {
            "show banned people", "banned people", "list banned people", "banned list" -> return AgentCommand.Ban("list", "all")
            "show banned calls", "banned calls", "banned call records" -> return AgentCommand.Ban("records", "all")
        }
        Regex("^(?:add|put)\\s+(.+?)\\s+(?:to|in|on|into)\\s+(?:my\\s+|the\\s+)?(?:banned|ban|blocked|block)(?:\\s+(?:list|people|contacts))?(?:\\s+(?:on|for|in)\\s+(phone|whatsapp|both|all))?$", RegexOption.IGNORE_CASE)
            .matchEntire(noEndPunct)?.let { m ->
                val rawKind = m.groupValues[2].lowercase(java.util.Locale.ROOT).ifBlank { "all" }
                val kind = if (rawKind == "both") "all" else rawKind
                return AgentCommand.Ban("add", kind, m.groupValues[1].trim())
            }
        Regex("^ban\\s+(?:(phone|whatsapp|both|all)\\s+)?(.+?)(?:\\s+(?:on|for|in)\\s+(phone|whatsapp|both|all))?$", RegexOption.IGNORE_CASE)
            .matchEntire(noEndPunct)?.let { m ->
                val rawKind = m.groupValues[1].ifBlank { m.groupValues[3] }.lowercase(java.util.Locale.ROOT).ifBlank { "all" }
                val kind = if (rawKind == "both") "all" else rawKind
                return AgentCommand.Ban("add", kind, m.groupValues[2].trim())
            }
        Regex("^(?:remove|delete|take)\\s+(.+?)\\s+from\\s+(?:my\\s+|the\\s+)?(?:banned|ban|blocked|block)(?:\\s+(?:list|people|contacts))?(?:\\s+(?:on|for|in)\\s+(phone|whatsapp|both|all))?$", RegexOption.IGNORE_CASE)
            .matchEntire(noEndPunct)?.let { m ->
                val rawKind = m.groupValues[2].lowercase(java.util.Locale.ROOT).ifBlank { "all" }
                val kind = if (rawKind == "both") "all" else rawKind
                return AgentCommand.Ban("remove", kind, m.groupValues[1].trim())
            }
        Regex("^unban\\s+(?:(phone|whatsapp|both|all)\\s+)?(.+?)(?:\\s+(?:on|for|in)\\s+(phone|whatsapp|both|all))?$", RegexOption.IGNORE_CASE)
            .matchEntire(noEndPunct)?.let { m ->
                val rawKind = m.groupValues[1].ifBlank { m.groupValues[3] }.lowercase(java.util.Locale.ROOT).ifBlank { "all" }
                val kind = if (rawKind == "both") "all" else rawKind
                return AgentCommand.Ban("remove", kind, m.groupValues[2].trim())
            }

        // 10. Closed-loop Goal Execution ("scroll down until you find X", "find and click X")
        Regex("^scroll\\s+(up|down)\\s+until\\s+(?:you\\s+)?(?:find|see)\\s+(.+)$", RegexOption.IGNORE_CASE).matchEntire(noEndPunct)?.let {
            return AgentCommand.Goal(noEndPunct, targetLabel = it.groupValues[2].trim(), scrollDirection = it.groupValues[1].lowercase())
        }
        Regex("^find\\s+(?:and\\s+(?:click|tap|select|open)\\s+)?(.+?)(?:\\s+and\\s+(?:click|tap|select)(?:\\s+it)?)?$", RegexOption.IGNORE_CASE)
            .matchEntire(noEndPunct)?.let {
                val target = it.groupValues[1].trim()
                if (target.isNotBlank() && !noEndPunct.startsWith("find note", true)) {
                    return AgentCommand.Goal(noEndPunct, targetLabel = target, scrollDirection = "up")
                }
            }

        return null
    }

    /** Optional local SLM translation validated strictly against AgentParser. */
    fun inferWithLlm(raw: String, llm: LocalLanguageModelEngine?): AgentCommand? {
        if (llm == null) return null
        val prompt = "Translate the user request into one short supported Mate command or UNKNOWN. Request: $raw"
        val proposed = llm.complete("You are Mate's local command translator.", prompt)?.trim() ?: return null
        if (proposed.equals("UNKNOWN", true) || proposed.isBlank()) return null
        val parsed = AgentParser.parse(proposed)
        return parsed.takeUnless { it is AgentCommand.Unknown }
    }
}
