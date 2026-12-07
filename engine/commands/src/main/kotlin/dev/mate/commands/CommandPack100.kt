package dev.mate.commands

import java.util.Locale

/**
 * Deterministic parser for all 100 generic & structured commands across 10 categories.
 * Runs before generic UI fallback regexes so multi-word actions don't get captured as screen clicks.
 */
internal object CommandPack100 {
    private val flags = setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)

    /** Matches recurring/timed pack rules that have trailing time phrases (must win before ScheduledChain). */
    fun parseTimedOrRecurring(raw: String): AgentCommand? {
        val text = raw.trim().replace(Regex("[.!?]+$"), "").trim()
        if (text.isBlank()) return null
        parseRecurring(text)?.let { return it }
        Regex("^schedule\\s+message\\s+to\\s+(.+?)\\s+on\\s+(.+?)\\s+(?:at|in)\\s+(.+?)\\s*:\\s+(.+)$", flags).matchEntire(text)?.let {
            val timeRaw = (if (text.contains(" in ", true) && !it.groupValues[3].startsWith("in ", true)) "in " else "at ") + it.groupValues[3].trim()
            val contact = it.groupValues[1].trim()
            val app = it.groupValues[2].trim()
            val msg = it.groupValues[4].trim()
            return AgentCommand.ScheduledChain(listOf("on $app, message $contact saying \"$msg\""), timeRaw, text)
        }
        Regex("^auto[- ]?reply\\s+to\\s+(.+?)\\s+with\\s+(.+?)\\s+until\\s+(.+)$", flags).matchEntire(text)?.let {
            return AgentCommand.MessagingRule("auto_reply", it.groupValues[1].trim(), text = it.groupValues[2].trim(), timeSpec = it.groupValues[3].trim())
        }
        Regex("^turn\\s+do\\s+not\\s+disturb\\s+(on|off)\\s+until\\s+(.+)$", flags).matchEntire(text)?.let {
            return AgentCommand.SystemSetting("dnd", "dnd", state = it.groupValues[1].lowercase(Locale.ROOT), until = it.groupValues[2].trim())
        }
        Regex("^block\\s+(.+?)\\s+until\\s+(.+)$", flags).matchEntire(text)?.let {
            return AgentCommand.WellbeingOp("app_block_until", target = it.groupValues[1].trim(), durationOrTime = it.groupValues[2].trim())
        }
        Regex("^set\\s+(?:an\\s+)?alarm\\s+for\\s+(.+?)\\s+labeled\\s+(.+)$", flags).matchEntire(text)?.let {
            return AgentCommand.CalendarOp("set_alarm_labeled", title = it.groupValues[2].trim(), timeSpec = it.groupValues[1].trim())
        }
        Regex("^add\\s+(.+?)\\s+to\\s+calendar\\s+(?:on\\s+(.+?)\\s+)?at\\s+(.+)$", flags).matchEntire(text)?.let {
            return AgentCommand.CalendarOp("add_event", title = it.groupValues[1].trim(), dateSpec = it.groupValues[2].trim().ifBlank { "today" }, timeSpec = it.groupValues[3].trim())
        }
        Regex("^reschedule\\s+(.+?)\\s+to\\s+(.+)$", flags).matchEntire(text)?.let {
            return AgentCommand.CalendarOp("reschedule", title = it.groupValues[1].trim(), timeSpec = it.groupValues[2].trim())
        }
        return null
    }

    fun parse(raw: String): AgentCommand? {
        val text = raw.trim().replace(Regex("[.!?]+$"), "").trim()
        if (text.isBlank()) return null

        parseCommunication(text)?.let { return it }
        parseRecurring(text)?.let { return it }
        parseAppUi(text)?.let { return it }
        parseSystem(text)?.let { return it }
        parseAgentAndMemory(text)?.let { return it }
        parseFinance(text)?.let { return it }
        parseProductivity(text)?.let { return it }
        parseMedia(text)?.let { return it }
        parseWebMonitor(text)?.let { return it }
        parseWellbeing(text)?.let { return it }

        return null
    }

    private fun parseCommunication(s: String): AgentCommand? {
        Regex("^summarize\\s+unread\\s+(?:messages?|chats?)\\s+(?:from|in)\\s+(.+)$", flags).matchEntire(s)?.let {
            return AgentCommand.MessagingRule("summarize_unread", it.groupValues[1].trim())
        }
        Regex("^auto[- ]?reply\\s+to\\s+(.+?)\\s+with\\s+(.+?)\\s+until\\s+(.+)$", flags).matchEntire(s)?.let {
            return AgentCommand.MessagingRule("auto_reply", it.groupValues[1].trim(), text = it.groupValues[2].trim(), timeSpec = it.groupValues[3].trim())
        }
        Regex("^auto[- ]?reply\\s+to\\s+(.+?)\\s+with\\s+(.+)$", flags).matchEntire(s)?.let {
            return AgentCommand.MessagingRule("auto_reply", it.groupValues[1].trim(), text = it.groupValues[2].trim())
        }
        Regex("^mute\\s+(.+?)\\s+on\\s+(.+?)\\s+for\\s+(.+)$", flags).matchEntire(s)?.let {
            return AgentCommand.MessagingRule("mute", it.groupValues[1].trim(), app = it.groupValues[2].trim(), timeSpec = it.groupValues[3].trim())
        }
        Regex("^forward\\s+(?:the\\s+)?last\\s+message\\s+from\\s+(.+?)\\s+to\\s+(.+)$", flags).matchEntire(s)?.let {
            return AgentCommand.MessagingRule("forward", it.groupValues[1].trim(), secondTarget = it.groupValues[2].trim())
        }
        Regex("^schedule\\s+message\\s+to\\s+(.+?)\\s+on\\s+(.+?)\\s+(?:at|in)\\s+(.+?)\\s*:\\s*(.+)$", flags).matchEntire(s)?.let {
            val timeRaw = (if (s.contains(" in ", true) && !it.groupValues[3].startsWith("in ", true)) "in " else "at ") + it.groupValues[3].trim()
            val contact = it.groupValues[1].trim()
            val app = it.groupValues[2].trim()
            val msg = it.groupValues[4].trim()
            val step = "on $app, message $contact saying \"$msg\""
            return AgentCommand.ScheduledChain(listOf(step), timeRaw, s)
        }
        Regex("^block\\s+(.+?)\\s+on\\s+(.+)$", flags).matchEntire(s)?.let {
            return AgentCommand.Ban("add", normalizeBanKind(it.groupValues[2].trim()), it.groupValues[1].trim())
        }
        Regex("^unblock\\s+(.+?)\\s+on\\s+(.+)$", flags).matchEntire(s)?.let {
            return AgentCommand.Ban("remove", normalizeBanKind(it.groupValues[2].trim()), it.groupValues[1].trim())
        }
        return null
    }

    private fun normalizeBanKind(app: String): String = when (app.lowercase(Locale.ROOT).trim()) {
        "phone", "calls", "sms" -> "phone"
        "whatsapp", "wa", "whats app" -> "whatsapp"
        "all", "both" -> "all"
        else -> app.lowercase(Locale.ROOT).trim()
    }

    private fun parseRecurring(s: String): AgentCommand? {
        Regex("^run\\s+(.+?)\\s+daily\\s+(?:at\\s+)?(.+)$", flags).matchEntire(s)?.let {
            return AgentCommand.RecurringTask("daily", it.groupValues[1].trim(), schedule = "daily at ${it.groupValues[2].trim()}")
        }
        Regex("^run\\s+(.+?)\\s+every\\s+(monday|tuesday|wednesday|thursday|friday|saturday|sunday)\\s+(?:at\\s+)?(.+)$", flags).matchEntire(s)?.let {
            return AgentCommand.RecurringTask("weekly", it.groupValues[1].trim(), schedule = "every ${it.groupValues[2].trim().lowercase(Locale.ROOT)} at ${it.groupValues[3].trim()}")
        }
        Regex("^repeat\\s+(.+?)\\s+every\\s+(.+)$", flags).matchEntire(s)?.let {
            return AgentCommand.RecurringTask("interval", it.groupValues[1].trim(), schedule = "every ${it.groupValues[2].trim()}")
        }
        Regex("^pause\\s+recurring\\s+(.+)$", flags).matchEntire(s)?.let {
            return AgentCommand.RecurringTask("pause", it.groupValues[1].trim())
        }
        Regex("^resume\\s+recurring\\s+(.+)$", flags).matchEntire(s)?.let {
            return AgentCommand.RecurringTask("resume", it.groupValues[1].trim())
        }
        Regex("^delete\\s+recurring\\s+(.+)$", flags).matchEntire(s)?.let {
            return AgentCommand.RecurringTask("delete", it.groupValues[1].trim())
        }
        Regex("^when\\s+battery\\s+(?:drops\\s+below|below|is\\s+under)\\s+(\\d{1,3})%?,\\s*(?:run|execute|do)\\s+(.+)$", flags).matchEntire(s)?.let {
            return AgentCommand.RecurringTask("when_battery", it.groupValues[2].trim(), trigger = "battery <= ${it.groupValues[1].trim()}")
        }
        Regex("^when\\s+(?:i\\s+)?arriv(?:e|ing)\\s+at\\s+(.+?),\\s*(?:run|execute|do)\\s+(.+)$", flags).matchEntire(s)?.let {
            return AgentCommand.RecurringTask("when_location", it.groupValues[2].trim(), trigger = "location == ${it.groupValues[1].trim()}")
        }
        Regex("^when\\s+connect(?:ing|ed)?\\s+to\\s+(wifi|wi-fi|bluetooth|.+?),\\s*(?:run|execute|do)\\s+(.+)$", flags).matchEntire(s)?.let {
            return AgentCommand.RecurringTask("when_connectivity", it.groupValues[2].trim(), trigger = "connectivity == ${it.groupValues[1].trim()}")
        }
        Regex("^when\\s+(.+?),\\s*(?:execute|run|do)\\s+(.+)$", flags).matchEntire(s)?.let {
            return AgentCommand.RecurringTask("when_trigger", it.groupValues[2].trim(), trigger = it.groupValues[1].trim())
        }
        return null
    }

    private fun parseAppUi(s: String): AgentCommand? {
        Regex("^find\\s+(.+?)\\s+under\\s+([$€£₹]?\\d+(?:\\.\\d+)?)\\s+on\\s+(.+)$", flags).matchEntire(s)?.let {
            return AgentCommand.AppUiOp("find_product_under", target = it.groupValues[1].trim(), content = it.groupValues[2].trim(), app = it.groupValues[3].trim())
        }
        Regex("^search\\s+(?:for\\s+)?(.+?)\\s+in\\s+(.+)$", flags).matchEntire(s)?.let {
            val app = it.groupValues[2].trim()
            if (!app.equals("notes", true) && !app.equals("my notes", true)) {
                return AgentCommand.Compound(listOf(AgentCommand.Open(app), AgentCommand.AppSearch(it.groupValues[1].trim())))
            }
        }
        Regex("^post\\s+(.+?)\\s+to\\s+(.+)$", flags).matchEntire(s)?.let {
            return AgentCommand.AppUiOp("post", app = it.groupValues[2].trim(), content = it.groupValues[1].trim())
        }
        Regex("^(?:like|react(?:\\s+to)?)\\s+(.+?)\\s+in\\s+(.+)$", flags).matchEntire(s)?.let {
            return AgentCommand.AppUiOp("react", target = it.groupValues[1].trim(), app = it.groupValues[2].trim())
        }
        Regex("^save\\s+(.+?)\\s+from\\s+(.+)$", flags).matchEntire(s)?.let {
            return AgentCommand.AppUiOp("save_item", target = it.groupValues[1].trim(), app = it.groupValues[2].trim())
        }
        Regex("^share\\s+(?:the\\s+)?current\\s+screen\\s+(?:with|to)\\s+(.+?)(?:\\s+(?:via|on)\\s+(.+))?$", flags).matchEntire(s)?.let {
            return AgentCommand.AppUiOp("share_screen", target = it.groupValues[1].trim(), app = it.groupValues[2].trim().ifBlank { null })
        }
        Regex("^copy\\s+(.+?)\\s+from\\s+(.+)$", flags).matchEntire(s)?.let {
            return AgentCommand.AppUiOp("copy_data", target = it.groupValues[1].trim(), app = it.groupValues[2].trim())
        }
        Regex("^fill\\s+(.+?)\\s+with\\s+(.+)$", flags).matchEntire(s)?.let {
            return AgentCommand.AppUiOp("fill_form", field = it.groupValues[1].trim(), content = it.groupValues[2].trim())
        }
        Regex("^watch\\s+(.+?)\\s+for\\s+(.+?)(?:\\s+and\\s+notify\\s+me)?$", flags).matchEntire(s)?.let {
            return AgentCommand.AppUiOp("watch_app", app = it.groupValues[1].trim(), target = it.groupValues[2].trim())
        }
        return null
    }

    private fun parseSystem(s: String): AgentCommand? {
        Regex("^(?:toggle|turn|switch)\\s+(wifi|wi-fi|data|mobile data|cellular|bluetooth|hotspot|flashlight|torch)\\s+(on|off)$", flags).matchEntire(s)?.let {
            val target = it.groupValues[1].lowercase(Locale.ROOT)
            val state = it.groupValues[2].lowercase(Locale.ROOT)
            return if (target in setOf("flashlight", "torch")) {
                AgentCommand.DeviceControl("flashlight_$state")
            } else {
                AgentCommand.SystemSetting("toggle", target, state = state)
            }
        }
        Regex("^turn\\s+(on|off)\\s+(wifi|wi-fi|data|mobile data|cellular|bluetooth|hotspot)$", flags).matchEntire(s)?.let {
            return AgentCommand.SystemSetting("toggle", it.groupValues[2].lowercase(Locale.ROOT), state = it.groupValues[1].lowercase(Locale.ROOT))
        }
        Regex("^set\\s+(?:volume\\s+(media|ring|ringer|alarm)|(media|ring|ringer|alarm)\\s+volume)\\s+to\\s+(\\d{1,3})%?$", flags).matchEntire(s)?.let {
            val stream = it.groupValues[1].ifBlank { it.groupValues[2] }.lowercase(Locale.ROOT)
            return AgentCommand.SystemSetting("set_volume", stream, value = it.groupValues[3])
        }
        Regex("^set\\s+brightness\\s+to\\s+(\\d{1,3})%?$", flags).matchEntire(s)?.let {
            return AgentCommand.SystemSetting("set_brightness", "brightness", value = it.groupValues[1])
        }
        Regex("^turn\\s+do\\s+not\\s+disturb\\s+(on|off)(?:\\s+until\\s+(.+))?$", flags).matchEntire(s)?.let {
            return AgentCommand.SystemSetting("dnd", "dnd", state = it.groupValues[1].lowercase(Locale.ROOT), until = it.groupValues[2].trim().ifBlank { null })
        }
        Regex("^(?:switch|set)\\s+(?:sound|audio|ringer)\\s+profile\\s+to\\s+(silent|vibrate|ring|normal)$", flags).matchEntire(s)?.let {
            return AgentCommand.SystemSetting("sound_profile", "ringer", state = it.groupValues[1].lowercase(Locale.ROOT))
        }
        if (s.matches(Regex("^(?:enable|turn on)\\s+battery\\s+saver(?:\\s+mode)?$", flags))) {
            return AgentCommand.SystemSetting("battery_saver", "battery_saver", state = "on")
        }
        if (s.matches(Regex("^check\\s+battery\\s+status\\s+and\\s+estimated\\s+runtime$", flags))) {
            return AgentCommand.SystemSetting("battery_runtime", "battery")
        }
        if (s.matches(Regex("^clear\\s+background\\s+apps$", flags))) {
            return AgentCommand.SystemSetting("clear_bg_apps", "apps")
        }
        if (s.matches(Regex("^check\\s+(?:available\\s+)?storage\\s+and\\s+ram$", flags))) {
            return AgentCommand.SystemSetting("storage_ram", "memory")
        }
        Regex("^restart\\s+(.+)$", flags).matchEntire(s)?.let {
            return AgentCommand.SystemSetting("restart", it.groupValues[1].trim())
        }
        return null
    }

    private fun parseAgentAndMemory(s: String): AgentCommand? {
        Regex("^report\\s+(?:all\\s+)?actions\\s+taken(?:\\s+(.+))?$", flags).matchEntire(s)?.let {
            return AgentCommand.AgentControlOp("report_actions", detail = it.groupValues[1].trim().ifBlank { "today" })
        }
        if (s.matches(Regex("^summarize\\s+completed\\s+and\\s+failed\\s+missions$", flags))) {
            return AgentCommand.AgentControlOp("summarize_missions")
        }
        if (s.matches(Regex("^show\\s+active\\s+background\\s+tasks$", flags))) {
            return AgentCommand.AgentControlOp("active_tasks")
        }
        Regex("^recall\\s+(.+?)(?:\\s+from\\s+memory)?$", flags).matchEntire(s)?.let {
            return AgentCommand.AgentControlOp("recall", target = it.groupValues[1].trim())
        }
        Regex("^forget\\s+(.+)$", flags).matchEntire(s)?.let {
            return AgentCommand.AgentControlOp("forget", target = it.groupValues[1].trim())
        }
        Regex("^set\\s+autonomy\\s+(?:level|tier)\\s+to\\s+(.+)$", flags).matchEntire(s)?.let {
            return AgentCommand.AgentControlOp("set_autonomy", target = it.groupValues[1].trim())
        }
        if (s.matches(Regex("^pause\\s+all\\s+agent\\s+actions$", flags))) {
            return AgentCommand.AgentControlOp("pause_all")
        }
        if (s.matches(Regex("^resume\\s+all\\s+agent\\s+actions$", flags))) {
            return AgentCommand.AgentControlOp("resume_all")
        }
        Regex("^ask\\s+for\\s+confirmation\\s+before\\s+(.+)$", flags).matchEntire(s)?.let {
            return AgentCommand.AgentControlOp("confirm_before", target = it.groupValues[1].trim())
        }
        return null
    }

    private fun parseProductivity(s: String): AgentCommand? {
        Regex("^set\\s+(?:an\\s+)?alarm\\s+for\\s+(.+?)\\s+labeled\\s+(.+)$", flags).matchEntire(s)?.let {
            return AgentCommand.CalendarOp("set_alarm_labeled", title = it.groupValues[2].trim(), timeSpec = it.groupValues[1].trim())
        }
        Regex("^remind\\s+me\\s+to\\s+(.+?)\\s+(?:at|when\\s+(?:i\\s+)?(?:reach|arrive\\s+at))\\s+(.+)$", flags).matchEntire(s)?.let { target ->
            val task = target.groupValues[1].trim()
            val locOrTime = target.groupValues[2].trim()
            val isTime = TimeScheduleParser.parseTimeSpec("at $locOrTime", 0L, java.time.ZoneOffset.UTC) > 0L ||
                locOrTime.matches(Regex(".*(?:am|pm|\\d:\\d\\d|minute|min|hour|hr|second|sec|tomorrow|today).*", RegexOption.IGNORE_CASE))
            return if (isTime) AgentCommand.Reminder("add", task, "at $locOrTime")
            else AgentCommand.RecurringTask("when_location", "remind me to $task", trigger = "location == $locOrTime")
        }
        Regex("^add\\s+(.+?)\\s+to\\s+calendar\\s+(?:on\\s+(.+?)\\s+)?at\\s+(.+)$", flags).matchEntire(s)?.let {
            return AgentCommand.CalendarOp("add_event", title = it.groupValues[1].trim(), dateSpec = it.groupValues[2].trim().ifBlank { "today" }, timeSpec = it.groupValues[3].trim())
        }
        Regex("^read\\s+(?:my\\s+)?schedule(?:\\s+for\\s+(.+))?$", flags).matchEntire(s)?.let {
            return AgentCommand.CalendarOp("read_schedule", dateSpec = it.groupValues[1].trim().ifBlank { "today" })
        }
        Regex("^reschedule\\s+(.+?)\\s+to\\s+(.+)$", flags).matchEntire(s)?.let {
            return AgentCommand.CalendarOp("reschedule", title = it.groupValues[1].trim(), timeSpec = it.groupValues[2].trim())
        }
        Regex("^create\\s+note\\s*:\\s*(.+?)\\s*(?:—|--|-|:)\\s*(.+)$", flags).matchEntire(s)?.let {
            return AgentCommand.Note("add", content = it.groupValues[2].trim(), title = it.groupValues[1].trim())
        }
        Regex("^append\\s+(.+?)\\s+to\\s+note\\s+(.+)$", flags).matchEntire(s)?.let {
            return AgentCommand.Note("append", content = it.groupValues[1].trim(), title = it.groupValues[2].trim())
        }
        Regex("^add\\s+(.+?)\\s+to\\s+(?:my\\s+|the\\s+)?(.+?\\s+list|list\\s+.+?)$", flags).matchEntire(s)?.let {
            return AgentCommand.ListOp("add_item", listName = it.groupValues[2].trim(), item = it.groupValues[1].trim())
        }
        Regex("^(?:show|read|list)\\s+(?:my\\s+|the\\s+)?(.+?\\s+list)$", flags).matchEntire(s)?.let {
            return AgentCommand.ListOp("show_list", listName = it.groupValues[1].trim())
        }
        Regex("^check\\s+off\\s+(.+?)\\s+(?:from|on)\\s+(?:my\\s+|the\\s+)?(.+)$", flags).matchEntire(s)?.let {
            return AgentCommand.ListOp("check_item", listName = it.groupValues[2].trim(), item = it.groupValues[1].trim())
        }
        Regex("^summarize\\s+(.+)$", flags).matchEntire(s)?.let {
            val target = it.groupValues[1].trim()
            if (target.startsWith("http://", true) || target.startsWith("https://", true) || target.startsWith("webpage ", true)) {
                val url = target.removePrefix("webpage ").trim()
                return AgentCommand.WebMonitorOp("summarize_url", url)
            }
            return AgentCommand.AgentControlOp("summarize_text", detail = target)
        }
        return null
    }

    private fun parseMedia(s: String): AgentCommand? {
        Regex("^play\\s+(.+?)\\s+on\\s+(.+)$", flags).matchEntire(s)?.let {
            return AgentCommand.MediaOp("play_search", target = it.groupValues[1].trim(), app = it.groupValues[2].trim())
        }
        if (s.matches(Regex("^pause\\s+or\\s+resume\\s+media(?:\\s+playback)?$", flags))) {
            return AgentCommand.MediaOp("toggle_playback")
        }
        Regex("^skip\\s+to\\s+(next|previous)\\s+(?:track|song)$", flags).matchEntire(s)?.let {
            val dir = it.groupValues[1].lowercase(Locale.ROOT)
            return AgentCommand.DeviceControl(if (dir == "next") "media_next" else "media_prev")
        }
        Regex("^take\\s+(?:a\\s+)?screenshot(?:\\s+and\\s+save\\s+(?:it\\s+)?to\\s+(.+))?$", flags).matchEntire(s)?.let {
            return AgentCommand.MediaOp("screenshot", detail = it.groupValues[1].trim().ifBlank { "Mate" })
        }
        Regex("^start\\s+screen\\s+recording(?:\\s+for\\s+(.+))?$", flags).matchEntire(s)?.let {
            return AgentCommand.MediaOp("screen_record_start", detail = it.groupValues[1].trim().ifBlank { null })
        }
        if (s.matches(Regex("^stop\\s+screen\\s+recording$", flags))) {
            return AgentCommand.MediaOp("screen_record_stop")
        }
        Regex("^open\\s+camera\\s+in\\s+(photo|video)\\s+mode$", flags).matchEntire(s)?.let {
            return AgentCommand.MediaOp("open_camera", detail = it.groupValues[1].lowercase(Locale.ROOT))
        }
        Regex("^find\\s+photos\\s+(?:of|from)\\s+(.+)$", flags).matchEntire(s)?.let {
            return AgentCommand.MediaOp("find_photos", target = it.groupValues[1].trim())
        }
        Regex("^delete\\s+(\\d+)\\s+recent\\s+screenshots?$", flags).matchEntire(s)?.let {
            return AgentCommand.MediaOp("delete_screenshots", count = it.groupValues[1].toIntOrNull() ?: 1)
        }
        Regex("^read\\s+(.+?)\\s+aloud$", flags).matchEntire(s)?.let {
            return AgentCommand.MediaOp("read_aloud", target = it.groupValues[1].trim())
        }
        Regex("^scan\\s+(.+)$", flags).matchEntire(s)?.let {
            return AgentCommand.MediaOp("scan", target = it.groupValues[1].trim())
        }
        return null
    }

    private fun parseWebMonitor(s: String): AgentCommand? {
        Regex("^search\\s+web\\s+for\\s+(.+)$", flags).matchEntire(s)?.let {
            return AgentCommand.Search(it.groupValues[1].trim())
        }
        Regex("^summarize\\s+webpage\\s+(.+)$", flags).matchEntire(s)?.let {
            return AgentCommand.WebMonitorOp("summarize_url", it.groupValues[1].trim())
        }
        Regex("^track\\s+(.+?)\\s+of\\s+(.+)$", flags).matchEntire(s)?.let {
            return AgentCommand.WebMonitorOp("track_monitor", queryOrUrl = it.groupValues[2].trim(), target = it.groupValues[1].trim())
        }
        Regex("^alert\\s+me\\s+when\\s+(.+?)\\s+updates?$", flags).matchEntire(s)?.let {
            return AgentCommand.WebMonitorOp("alert_topic", queryOrUrl = it.groupValues[1].trim())
        }
        Regex("^translate\\s+(.+?)\\s+(?:to|into)\\s+(.+)$", flags).matchEntire(s)?.let {
            return AgentCommand.WebMonitorOp("translate", queryOrUrl = it.groupValues[1].trim(), target = it.groupValues[2].trim())
        }
        Regex("^define\\s+(.+)$", flags).matchEntire(s)?.let {
            return AgentCommand.WebMonitorOp("define", queryOrUrl = it.groupValues[1].trim())
        }
        Regex("^check\\s+weather\\s+(?:for|in)\\s+(.+)$", flags).matchEntire(s)?.let {
            return AgentCommand.WebMonitorOp("weather", queryOrUrl = it.groupValues[1].trim())
        }
        Regex("^get\\s+directions\\s+to\\s+(.+)$", flags).matchEntire(s)?.let {
            return AgentCommand.WebMonitorOp("directions", queryOrUrl = it.groupValues[1].trim())
        }
        Regex("^check\\s+travel\\s+time\\s+to\\s+(.+)$", flags).matchEntire(s)?.let {
            return AgentCommand.WebMonitorOp("travel_time", queryOrUrl = it.groupValues[1].trim())
        }
        Regex("^track\\s+order\\s+from\\s+(.+)$", flags).matchEntire(s)?.let {
            return AgentCommand.WebMonitorOp("track_order", queryOrUrl = it.groupValues[1].trim())
        }
        return null
    }

    private fun parseFinance(s: String): AgentCommand? {
        Regex("^log\\s+expense\\s+(.+?)\\s+(?:for|on)\\s+(.+)$", flags).matchEntire(s)?.let {
            return AgentCommand.FinanceOp("log_expense", amount = it.groupValues[1].trim(), categoryOrSource = it.groupValues[2].trim())
        }
        Regex("^log\\s+income\\s+(.+?)\\s+(?:from|for)\\s+(.+)$", flags).matchEntire(s)?.let {
            return AgentCommand.FinanceOp("log_income", amount = it.groupValues[1].trim(), categoryOrSource = it.groupValues[2].trim())
        }
        Regex("^summarize\\s+spending(?:\\s+(?:for\\s+)?(.+))?$", flags).matchEntire(s)?.let {
            return AgentCommand.FinanceOp("summarize_spending", timeframe = it.groupValues[1].trim().ifBlank { "this month" })
        }
        Regex("^set\\s+bill\\s+reminder\\s+for\\s+(.+?)\\s+on\\s+(.+)$", flags).matchEntire(s)?.let {
            return AgentCommand.FinanceOp("bill_reminder", categoryOrSource = it.groupValues[1].trim(), timeframe = it.groupValues[2].trim())
        }
        Regex("^alert\\s+me\\s+if\\s+spending\\s+exceeds\\s+(.+)$", flags).matchEntire(s)?.let {
            return AgentCommand.FinanceOp("alert_limit", amount = it.groupValues[1].trim())
        }
        return null
    }

    private fun parseWellbeing(s: String): AgentCommand? {
        Regex("^start\\s+focus\\s+mode(?:\\s+for\\s+(.+))?$", flags).matchEntire(s)?.let {
            return AgentCommand.WellbeingOp("focus_start", durationOrTime = it.groupValues[1].trim().ifBlank { "30 minutes" })
        }
        Regex("^block\\s+(.+?)\\s+until\\s+(.+)$", flags).matchEntire(s)?.let {
            return AgentCommand.WellbeingOp("app_block_until", target = it.groupValues[1].trim(), durationOrTime = it.groupValues[2].trim())
        }
        Regex("^limit\\s+(.+?)\\s+usage\\s+to\\s+(.+?)(?:\\s+daily)?$", flags).matchEntire(s)?.let {
            return AgentCommand.WellbeingOp("app_limit_daily", target = it.groupValues[1].trim(), durationOrTime = it.groupValues[2].trim())
        }
        Regex("^show\\s+screen\\s+time\\s+(?:report\\s+)?(?:for\\s+(.+))?$", flags).matchEntire(s)?.let {
            return AgentCommand.WellbeingOp("screen_time_report", durationOrTime = it.groupValues[1].trim().ifBlank { "today" })
        }
        Regex("^dismiss\\s+all\\s+notifications\\s+from\\s+(.+)$", flags).matchEntire(s)?.let {
            return AgentCommand.WellbeingOp("dismiss_app_notifications", target = it.groupValues[1].trim())
        }
        if (s.matches(Regex("^hide\\s+sensitive\\s+notifications(?:\\s+on\\s+lock\\s+screen)?$", flags))) {
            return AgentCommand.WellbeingOp("hide_lockscreen_sensitive")
        }
        Regex("^lock\\s+(.+?)\\s+with\\s+authentication$", flags).matchEntire(s)?.let {
            return AgentCommand.WellbeingOp("app_lock_auth", target = it.groupValues[1].trim())
        }
        Regex("^clear\\s+cache\\s+for\\s+(.+)$", flags).matchEntire(s)?.let {
            return AgentCommand.WellbeingOp("clear_app_cache", target = it.groupValues[1].trim())
        }
        Regex("^share\\s+(?:my\\s+)?live\\s+location\\s+with\\s+(.+?)\\s+for\\s+(.+)$", flags).matchEntire(s)?.let {
            return AgentCommand.WellbeingOp("live_location_share", target = it.groupValues[1].trim(), durationOrTime = it.groupValues[2].trim())
        }
        Regex("^trigger\\s+emergency\\s+protocol\\s+for\\s+(.+)$", flags).matchEntire(s)?.let {
            return AgentCommand.WellbeingOp("emergency_protocol", target = it.groupValues[1].trim())
        }
        return null
    }
}
