package dev.mate.commands

import java.util.Locale

data class CommandTemplate(
    val id: String,
    val category: String,
    val template: String,
    val hint: String
)

data class CommandHabitRecord(
    val habitKey: String,
    val displayCommand: String,
    val useCount: Int,
    val autofillCount: Int,
    val lastUsedAt: Long
)

data class CommandAutocompleteItem(
    val title: String,
    val fullPrompt: String,
    val category: String,
    val subtitle: String,
    val trainedScore: Int = 0
)

/**
 * Shared 100-command suggestion catalog + usage/autofill-trained autocomplete matcher.
 * Supports multi-command chaining with "and" by completing only the active trailing clause.
 */
object CommandSuggestionCatalog {
    val templates: List<CommandTemplate> = listOf(
        // 1. Communication & Messaging
        CommandTemplate("c1", "Communication", "Message [contact] on WhatsApp: ", "Send a message via an app"),
        CommandTemplate("c2", "Communication", "Call [contact] on WhatsApp", "Place a call via an app"),
        CommandTemplate("c3", "Communication", "Reply to [contact] with ", "Reply to an active notification"),
        CommandTemplate("c4", "Communication", "Summarize unread messages from ", "Summarize active messages"),
        CommandTemplate("c5", "Communication", "Auto-reply to [contact] with [text] until ", "Temporary auto-reply rule"),
        CommandTemplate("c6", "Communication", "Mute [contact] on WhatsApp for ", "Silence alerts temporarily"),
        CommandTemplate("c7", "Communication", "Block [contact] on ", "Add to Quiet Guard blocklist"),
        CommandTemplate("c8", "Communication", "Unblock [contact] on ", "Remove from Quiet Guard"),
        CommandTemplate("c9", "Communication", "Forward last message from [contact] to ", "Relay latest incoming message"),
        CommandTemplate("c10", "Communication", "Schedule message to [contact] on WhatsApp at [time]: ", "Send at a future time"),

        // 2. Recurring & Scheduled Automations
        CommandTemplate("r1", "Automation", "Run [task] daily at ", "Repeat once per day"),
        CommandTemplate("r2", "Automation", "Run [task] every Monday at ", "Repeat weekly on a day"),
        CommandTemplate("r3", "Automation", "Repeat [task] every ", "Repeat on an interval"),
        CommandTemplate("r4", "Automation", "Pause recurring ", "Temporarily pause a recurring job"),
        CommandTemplate("r5", "Automation", "Resume recurring ", "Resume a paused recurring job"),
        CommandTemplate("r6", "Automation", "Delete recurring ", "Remove a recurring automation"),
        CommandTemplate("r7", "Automation", "When [trigger], execute ", "Conditional trigger rule"),
        CommandTemplate("r8", "Automation", "When battery drops below 20%, run ", "Battery threshold trigger"),
        CommandTemplate("r9", "Automation", "When arriving at [location], run ", "Location arrival trigger"),
        CommandTemplate("r10", "Automation", "When connecting to wifi, run ", "Wi-Fi or Bluetooth trigger"),

        // 3. App Control & UI Interaction
        CommandTemplate("a1", "Apps & UI", "Open ", "Launch an installed app"),
        CommandTemplate("a2", "Apps & UI", "Close ", "Exit an active app"),
        CommandTemplate("a3", "Apps & UI", "Search [query] in ", "Search directly inside an app"),
        CommandTemplate("a4", "Apps & UI", "Post [content] to ", "Prepare and post content"),
        CommandTemplate("a5", "Apps & UI", "Like [target] in ", "React to an item on screen"),
        CommandTemplate("a6", "Apps & UI", "Save [item] from ", "Bookmark/save an on-screen item"),
        CommandTemplate("a7", "Apps & UI", "Share current screen to [contact] via ", "Share visible content"),
        CommandTemplate("a8", "Apps & UI", "Copy [text] from ", "Copy on-screen text to clipboard"),
        CommandTemplate("a9", "Apps & UI", "Fill [field] with ", "Populate a form input"),
        CommandTemplate("a10", "Apps & UI", "Watch [app] for [keyword] and notify me", "Monitor notifications for keyword"),

        // 4. System, Device & Connectivity
        CommandTemplate("s1", "System", "Toggle wifi off", "Wi-Fi, data, bluetooth, hotspot, flashlight"),
        CommandTemplate("s2", "System", "Set volume media to 50%", "Set media, ring, or alarm volume"),
        CommandTemplate("s3", "System", "Set brightness to 60%", "Set display brightness level"),
        CommandTemplate("s4", "System", "Turn Do Not Disturb on until ", "Enable timed Do Not Disturb"),
        CommandTemplate("s5", "System", "Switch sound profile to vibrate", "Silent, vibrate, or ring"),
        CommandTemplate("s6", "System", "Enable battery saver mode", "Open battery saver controls"),
        CommandTemplate("s7", "System", "Check battery status and estimated runtime", "Read level & remaining estimate"),
        CommandTemplate("s8", "System", "Clear background apps", "Free memory & background processes"),
        CommandTemplate("s9", "System", "Check available storage and RAM", "Inspect device disk and memory"),
        CommandTemplate("s10", "System", "Restart connectivity", "Reset Mate voice or network"),

        // 5. Agent Reporting, Memory & Autonomy
        CommandTemplate("m1", "Agent & Memory", "Report all actions taken today", "Audit log summary"),
        CommandTemplate("m2", "Agent & Memory", "Summarize completed and failed missions", "Mission outcome report"),
        CommandTemplate("m3", "Agent & Memory", "Show active background tasks", "Inspect running graphs, rules, timers"),
        CommandTemplate("m4", "Agent & Memory", "Remember that ", "Store a personal fact in vector memory"),
        CommandTemplate("m5", "Agent & Memory", "Recall [topic] from memory", "Retrieve matching memory & notes"),
        CommandTemplate("m6", "Agent & Memory", "Forget ", "Delete memories matching topic"),
        CommandTemplate("m7", "Agent & Memory", "Set autonomy level to ", "Choose T0, T1, or T2 autonomy"),
        CommandTemplate("m8", "Agent & Memory", "Pause all agent actions", "Halt background and voice execution"),
        CommandTemplate("m9", "Agent & Memory", "Resume all agent actions", "Restore normal execution"),
        CommandTemplate("m10", "Agent & Memory", "Ask for confirmation before ", "Require explicit approval for an action"),

        // 6. Productivity, Calendar & Tasks
        CommandTemplate("p1", "Productivity", "Set alarm for 7:00 am labeled ", "Create a labeled alarm"),
        CommandTemplate("p2", "Productivity", "Set timer for 10 minutes", "Start a countdown timer"),
        CommandTemplate("p3", "Productivity", "Remind me to [task] at ", "Set time or location reminder"),
        CommandTemplate("p4", "Productivity", "Add [event] to calendar on [date] at ", "Create a calendar event"),
        CommandTemplate("p5", "Productivity", "Read my schedule for today", "List agenda, reminders & commitments"),
        CommandTemplate("p6", "Productivity", "Reschedule [event] to ", "Move a scheduled task or event"),
        CommandTemplate("p7", "Productivity", "Create note: [title] - ", "Save a titled note to memory"),
        CommandTemplate("p8", "Productivity", "Append [text] to note ", "Add text to an existing note"),
        CommandTemplate("p9", "Productivity", "Add [item] to shopping list", "Append to a named checklist"),
        CommandTemplate("p10", "Productivity", "Summarize ", "Condense text or notifications"),

        // 7. Media, Camera & Content
        CommandTemplate("d1", "Media", "Play [song] on ", "Search & play media in an app"),
        CommandTemplate("d2", "Media", "Pause or resume media playback", "Toggle current playback"),
        CommandTemplate("d3", "Media", "Skip to next track", "Next or previous media track"),
        CommandTemplate("d4", "Media", "Take a screenshot and save to ", "Capture screen into Pictures folder"),
        CommandTemplate("d5", "Media", "Start screen recording for ", "Begin timed screen capture"),
        CommandTemplate("d6", "Media", "Stop screen recording", "Finish active screen recording"),
        CommandTemplate("d7", "Media", "Open camera in photo mode", "Launch camera for photo or video"),
        CommandTemplate("d8", "Media", "Find photos of ", "Search local MediaStore photos"),
        CommandTemplate("d9", "Media", "Delete 2 recent screenshots", "Confirm & delete recent screenshots"),
        CommandTemplate("d10", "Media", "Read [text] aloud", "Speak text via offline TTS"),

        // 8. Information, Web & Monitoring
        CommandTemplate("w1", "Web & Info", "Search web for ", "Query external search"),
        CommandTemplate("w2", "Web & Info", "Summarize webpage https://", "Fetch & summarize allowlisted URL"),
        CommandTemplate("w3", "Web & Info", "Track price of ", "Monitor price, score, or status"),
        CommandTemplate("w4", "Web & Info", "Alert me when [topic] updates", "Watch topic for updates"),
        CommandTemplate("w5", "Web & Info", "Translate [text] to ", "Translate via private LLM / fallback"),
        CommandTemplate("w6", "Web & Info", "Define ", "Look up word/term definition"),
        CommandTemplate("w7", "Web & Info", "Check weather for ", "Fetch weather forecast"),
        CommandTemplate("w8", "Web & Info", "Get directions to ", "Open navigation route"),
        CommandTemplate("w9", "Web & Info", "Check travel time to ", "Estimate trip duration"),
        CommandTemplate("w10", "Web & Info", "Convert 5 km to miles", "Offline unit conversion"),

        // 9. Finance, Shopping & Utilities
        CommandTemplate("f1", "Finance", "Log expense 25 for ", "Record an expense category"),
        CommandTemplate("f2", "Finance", "Log income 500 from ", "Record an income source"),
        CommandTemplate("f3", "Finance", "Summarize spending for this month", "Total expenses & income breakdown"),
        CommandTemplate("f4", "Finance", "Set bill reminder for [utility] on ", "Schedule bill payment alert"),
        CommandTemplate("f5", "Finance", "Track order from ", "Check order notifications or app"),
        CommandTemplate("f6", "Finance", "Split 120 between 4 people", "Split a bill evenly offline"),
        CommandTemplate("f7", "Finance", "Calculate ", "Evaluate arithmetic offline"),
        CommandTemplate("f8", "Finance", "Scan QR code", "Launch QR/receipt scanner"),
        CommandTemplate("f9", "Finance", "Find [product] under [price] on ", "Search filtered products"),
        CommandTemplate("f10", "Finance", "Alert me if spending exceeds ", "Set monthly spending threshold"),

        // 10. Focus, Privacy & Digital Wellbeing
        CommandTemplate("b1", "Wellbeing", "Start focus mode for 30 minutes", "DND + focus countdown"),
        CommandTemplate("b2", "Wellbeing", "Block [app] until ", "Temporarily restrict launching an app"),
        CommandTemplate("b3", "Wellbeing", "Limit [app] usage to 30 minutes daily", "Daily screen usage cap"),
        CommandTemplate("b4", "Wellbeing", "Show screen time report for today", "Inspect per-app screen usage"),
        CommandTemplate("b5", "Wellbeing", "Dismiss all notifications from ", "Clear notifications by app"),
        CommandTemplate("b6", "Wellbeing", "Hide sensitive notifications on lock screen", "Protect lock-screen privacy"),
        CommandTemplate("b7", "Wellbeing", "Lock [app] with authentication", "Require biometrics for an app"),
        CommandTemplate("b8", "Wellbeing", "Clear cache for ", "Open storage & cache controls"),
        CommandTemplate("b9", "Wellbeing", "Share my live location with [contact] for ", "Timed location sharing"),
        CommandTemplate("b10", "Wellbeing", "Trigger emergency protocol for ", "High-priority SOS dispatch")
    )

    private val chainSplitter = Regex("^(.*?(?:,\\s*(?:(?:and\\s+then|then|and)\\s+)?|\\s*(?:;|->)\\s*|\\s+(?:and\\s+then|then|and)\\s+))([^,;]*)$", RegexOption.IGNORE_CASE)

    /**
     * Suggests up to [limit] autocomplete completions. When the user is chaining commands with
     * "and" / "then" / ";", preserves the prefix and predicts only the trailing clause.
     */
    fun suggest(
        rawInput: String,
        habits: List<CommandHabitRecord> = emptyList(),
        nowMs: Long = System.currentTimeMillis(),
        limit: Int = 6
    ): List<CommandAutocompleteItem> {
        val raw = rawInput.trimStart()
        if (raw.length < 2) return emptyList()

        val splitMatch = chainSplitter.matchEntire(raw)
        val chainPrefix = splitMatch?.groupValues?.get(1).orEmpty()
        val activeClause = (splitMatch?.groupValues?.get(2) ?: raw).trimStart()
        if (activeClause.isBlank() && chainPrefix.isBlank()) return emptyList()

        val query = activeClause.lowercase(Locale.ROOT)
        val candidates = LinkedHashMap<String, CommandAutocompleteItem>()

        // 1. User-trained habits (highest priority when matching prefix or tokens)
        if (query.isNotEmpty()) {
            val scoredHabits = habits.mapNotNull { h ->
                val lower = h.displayCommand.lowercase(Locale.ROOT)
                val matchScore = when {
                    lower == query -> 100
                    lower.startsWith(query) -> 70
                    query.length >= 3 && lower.contains(query) -> 40
                    else -> 0
                }
                if (matchScore == 0) return@mapNotNull null
                val ageDays = ((nowMs - h.lastUsedAt).coerceAtLeast(0L) / 86_400_000.0)
                val recencyBoost = (15.0 / (1.0 + ageDays)).toInt()
                val usageBoost = (h.useCount * 4 + h.autofillCount * 6).coerceAtMost(80)
                val totalScore = matchScore + recencyBoost + usageBoost
                h to totalScore
            }.sortedByDescending { it.second }

            for ((habit, score) in scoredHabits) {
                val fullPrompt = chainPrefix + habit.displayCommand
                val key = fullPrompt.lowercase(Locale.ROOT)
                if (key !in candidates) {
                    val used = habit.useCount + habit.autofillCount
                    candidates[key] = CommandAutocompleteItem(
                        title = habit.displayCommand,
                        fullPrompt = fullPrompt,
                        category = "Learned",
                        subtitle = if (used > 0) "Trained · used ${used}×" else "Recent habit",
                        trainedScore = score
                    )
                }
            }
        }

        // 2. Built-in 100-command templates
        val scoredTemplates = templates.mapNotNull { tpl ->
            val lower = tpl.template.lowercase(Locale.ROOT)
            val catLower = tpl.category.lowercase(Locale.ROOT)
            val hintLower = tpl.hint.lowercase(Locale.ROOT)
            val score = when {
                query.isEmpty() -> 15
                lower.startsWith(query) -> 60
                lower.split(' ').any { it.startsWith(query) && query.length >= 2 } -> 42
                query.length >= 3 && (lower.contains(query) || hintLower.contains(query) || catLower.contains(query)) -> 28
                else -> 0
            }
            if (score == 0) null else tpl to score
        }.sortedByDescending { it.second }

        for ((tpl, score) in scoredTemplates) {
            val fullPrompt = chainPrefix + tpl.template
            val key = fullPrompt.lowercase(Locale.ROOT)
            if (key !in candidates) {
                candidates[key] = CommandAutocompleteItem(
                    title = tpl.template.trim(),
                    fullPrompt = fullPrompt,
                    category = tpl.category,
                    subtitle = tpl.hint,
                    trainedScore = score
                )
            }
            if (candidates.size >= limit * 2) break
        }

        return candidates.values
            .sortedByDescending { it.trainedScore }
            .take(limit)
    }
}
