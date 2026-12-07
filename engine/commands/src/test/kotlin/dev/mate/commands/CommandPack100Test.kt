package dev.mate.commands

import org.junit.Assert.*
import org.junit.Test

class CommandPack100Test {

    @Test
    fun parsesAll100CategoryCommandsCleanly() {
        val samples = listOf(
            // 1. Communication & Messaging
            "Message Sara on WhatsApp: Be right there" to AgentCommand.Communicate::class,
            "Call Alex on WhatsApp" to AgentCommand.Communicate::class,
            "Reply to Maya with Sounds good" to AgentCommand.Notifications::class,
            "Summarize unread messages from WhatsApp" to AgentCommand.MessagingRule::class,
            "Auto-reply to all with In a meeting until 5:00 pm" to AgentCommand.MessagingRule::class,
            "Mute Work Group on WhatsApp for 2 hours" to AgentCommand.MessagingRule::class,
            "Block +15550100 on phone" to AgentCommand.Ban::class,
            "Unblock +15550100 on phone" to AgentCommand.Ban::class,
            "Forward last message from Sara to Alex" to AgentCommand.MessagingRule::class,
            "Schedule message to Sara on WhatsApp at 5:00 pm: Ready now" to AgentCommand.ScheduledChain::class,

            // 2. Recurring & Scheduled Automations
            "Run check battery daily at 8:00 am" to AgentCommand.RecurringTask::class,
            "Run backup routine every Monday at 9:00 pm" to AgentCommand.RecurringTask::class,
            "Repeat check battery every 2 hours" to AgentCommand.RecurringTask::class,
            "Pause recurring backup" to AgentCommand.RecurringTask::class,
            "Resume recurring backup" to AgentCommand.RecurringTask::class,
            "Delete recurring backup" to AgentCommand.RecurringTask::class,
            "When evening starts, execute start focus mode for 30 minutes" to AgentCommand.RecurringTask::class,
            "When battery drops below 20%, run enable battery saver mode" to AgentCommand.RecurringTask::class,
            "When arriving at office, run switch sound profile to vibrate" to AgentCommand.RecurringTask::class,
            "When connecting to wifi, run resume all agent actions" to AgentCommand.RecurringTask::class,

            // 3. App Control & UI Interaction
            "Open Spotify" to AgentCommand.Open::class,
            "Close Spotify" to AgentCommand.Close::class,
            "Search kotlin coroutines in YouTube" to AgentCommand.Compound::class,
            "Post update to LinkedIn" to AgentCommand.AppUiOp::class,
            "Like first post in Instagram" to AgentCommand.AppUiOp::class,
            "Save article from Chrome" to AgentCommand.AppUiOp::class,
            "Share current screen to Sara via WhatsApp" to AgentCommand.AppUiOp::class,
            "Copy confirmation code from Messages" to AgentCommand.AppUiOp::class,
            "Fill email with user@example.com" to AgentCommand.AppUiOp::class,
            "Watch Slack for deploy alert and notify me" to AgentCommand.AppUiOp::class,

            // 4. System, Device & Connectivity
            "Toggle wifi off" to AgentCommand.SystemSetting::class,
            "Toggle flashlight on" to AgentCommand.DeviceControl::class,
            "Set volume media to 60%" to AgentCommand.SystemSetting::class,
            "Set brightness to 75%" to AgentCommand.SystemSetting::class,
            "Turn Do Not Disturb on until 8:00 am" to AgentCommand.SystemSetting::class,
            "Switch sound profile to vibrate" to AgentCommand.SystemSetting::class,
            "Enable battery saver mode" to AgentCommand.SystemSetting::class,
            "Check battery status and estimated runtime" to AgentCommand.SystemSetting::class,
            "Clear background apps" to AgentCommand.SystemSetting::class,
            "Check available storage and RAM" to AgentCommand.SystemSetting::class,
            "Restart connectivity" to AgentCommand.SystemSetting::class,

            // 5. Agent Reporting, Memory & Autonomy
            "Report all actions taken today" to AgentCommand.AgentControlOp::class,
            "Summarize completed and failed missions" to AgentCommand.AgentControlOp::class,
            "Show active background tasks" to AgentCommand.AgentControlOp::class,
            "Remember that my desk locker is 14B" to AgentCommand.Note::class,
            "Recall desk locker from memory" to AgentCommand.AgentControlOp::class,
            "Forget desk locker" to AgentCommand.AgentControlOp::class,
            "Set autonomy level to T1" to AgentCommand.AgentControlOp::class,
            "Pause all agent actions" to AgentCommand.AgentControlOp::class,
            "Resume all agent actions" to AgentCommand.AgentControlOp::class,
            "Ask for confirmation before external messages" to AgentCommand.AgentControlOp::class,

            // 6. Productivity, Calendar & Tasks
            "Set alarm for 6:30 am labeled Workout" to AgentCommand.CalendarOp::class,
            "Set timer for 10 minutes" to AgentCommand.DeviceControl::class,
            "Remind me to check build at 4:00 pm" to AgentCommand.Reminder::class,
            "Add Sprint Review to calendar on tomorrow at 11:00 am" to AgentCommand.CalendarOp::class,
            "Read my schedule for today" to AgentCommand.CalendarOp::class,
            "Reschedule Sprint Review to 2:00 pm" to AgentCommand.CalendarOp::class,
            "Create note: Release Checklist - Verify migrations and APK build" to AgentCommand.Note::class,
            "Append Run lint checks to note Release Checklist" to AgentCommand.Note::class,
            "Add coffee beans to shopping list" to AgentCommand.ListOp::class,
            "Summarize active notifications" to AgentCommand.AgentControlOp::class,

            // 7. Media, Camera & Content
            "Play lo-fi beats on Spotify" to AgentCommand.MediaOp::class,
            "Pause or resume media playback" to AgentCommand.MediaOp::class,
            "Skip to next track" to AgentCommand.DeviceControl::class,
            "Take a screenshot and save to Receipts" to AgentCommand.MediaOp::class,
            "Start screen recording for 2 minutes" to AgentCommand.MediaOp::class,
            "Stop screen recording" to AgentCommand.MediaOp::class,
            "Open camera in video mode" to AgentCommand.MediaOp::class,
            "Find photos of mountain" to AgentCommand.MediaOp::class,
            "Delete 3 recent screenshots" to AgentCommand.MediaOp::class,
            "Read quarterly report aloud" to AgentCommand.MediaOp::class,

            // 8. Information, Web & Monitoring
            "Search web for Jetpack Compose best practices" to AgentCommand.Search::class,
            "Summarize webpage https://example.com/article" to AgentCommand.WebMonitorOp::class,
            "Track price of Pixel 9" to AgentCommand.WebMonitorOp::class,
            "Alert me when Android 16 release updates" to AgentCommand.WebMonitorOp::class,
            "Translate Good morning to Spanish" to AgentCommand.WebMonitorOp::class,
            "Define idempotent" to AgentCommand.WebMonitorOp::class,
            "Check weather for Lahore" to AgentCommand.WebMonitorOp::class,
            "Get directions to Airport" to AgentCommand.WebMonitorOp::class,
            "Check travel time to Office" to AgentCommand.WebMonitorOp::class,
            "Convert 2500 MB to GB" to AgentCommand.Calculate::class,

            // 9. Finance, Shopping & Utilities
            "Log expense 24.50 for lunch" to AgentCommand.FinanceOp::class,
            "Log income 1500 from consulting" to AgentCommand.FinanceOp::class,
            "Summarize spending for this month" to AgentCommand.FinanceOp::class,
            "Set bill reminder for electricity on 15th" to AgentCommand.FinanceOp::class,
            "Track order from Amazon" to AgentCommand.WebMonitorOp::class,
            "Split 180 between 4 people" to AgentCommand.Calculate::class,
            "Calculate 15% of 420" to AgentCommand.Calculate::class,
            "Scan QR code" to AgentCommand.MediaOp::class,
            "Find mechanical keyboard under 80 on Amazon" to AgentCommand.AppUiOp::class,
            "Alert me if spending exceeds 500" to AgentCommand.FinanceOp::class,

            // 10. Focus, Privacy & Digital Wellbeing
            "Start focus mode for 45 minutes" to AgentCommand.WellbeingOp::class,
            "Block YouTube until 6:00 pm" to AgentCommand.WellbeingOp::class,
            "Limit Instagram usage to 30 minutes daily" to AgentCommand.WellbeingOp::class,
            "Show screen time report for today" to AgentCommand.WellbeingOp::class,
            "Dismiss all notifications from Chrome" to AgentCommand.WellbeingOp::class,
            "Hide sensitive notifications on lock screen" to AgentCommand.WellbeingOp::class,
            "Lock WhatsApp with authentication" to AgentCommand.WellbeingOp::class,
            "Clear cache for YouTube" to AgentCommand.WellbeingOp::class,
            "Share my live location with Sara for 1 hour" to AgentCommand.WellbeingOp::class,
            "Trigger emergency protocol for Emergency Contact" to AgentCommand.WellbeingOp::class
        )

        for ((phrase, expectedClass) in samples) {
            val parsed = AgentParser.parse(phrase)
            assertTrue("Expected ${expectedClass.simpleName} for \"$phrase\" but got ${parsed::class.simpleName}: $parsed",
                expectedClass.isInstance(parsed))
        }
    }

    @Test
    fun supportsUnlimitedChainingWithAndWithoutSplittingPayloadText() {
        val longChain = listOf(
            "turn wifi off",
            "set brightness to 50%",
            "set volume media to 40%",
            "switch sound profile to vibrate",
            "check available storage and RAM",
            "remember that gate code is 9921",
            "log expense 18 for coffee",
            "add milk to shopping list",
            "start focus mode for 20 minutes",
            "dismiss all notifications from Chrome",
            "read my schedule for today",
            "check battery status and estimated runtime",
            "take a screenshot and save to Work",
            "open camera in photo mode",
            "resume all agent actions"
        ).joinToString(" and ")

        val parsed = AgentParser.parse(longChain)
        assertTrue("Expected Compound command, got $parsed", parsed is AgentCommand.Compound)
        assertEquals(15, (parsed as AgentCommand.Compound).actions.size)

        val msgChain = AgentParser.parse("Message Sara on WhatsApp: Hello and check battery and turn off flashlight")
        assertTrue("Expected Compound from colon message chain, got $msgChain", msgChain is AgentCommand.Compound)
        assertEquals(3, (msgChain as AgentCommand.Compound).actions.size)
    }

    @Test
    fun offlineCalculatorSplitsBillsAndConvertsExtendedUnits() {
        assertEquals("180 split 4 ways is 45 each.", OfflineCalculator.evaluate("Split 180 between 4 people"))
        assertEquals("2048 MB is 2 GB.", OfflineCalculator.evaluate("Convert 2048 MB to GB"))
        assertEquals("5 L is 5000 ml.", OfflineCalculator.evaluate("Convert 5 L to ml"))
        assertEquals("100 km/h is 62.1371 mph.", OfflineCalculator.evaluate("Convert 100 km/h to mph"))
    }

    @Test
    fun trainedAutocompleteRanksHabitsFirstAndPreservesChainPrefix() {
        val habits = listOf(
            CommandHabitRecord("h1", "Log expense 15 for lunch", useCount = 4, autofillCount = 2, lastUsedAt = 1_000_000L),
            CommandHabitRecord("h2", "Log expense 20 for coffee", useCount = 1, autofillCount = 0, lastUsedAt = 900_000L)
        )
        val direct = CommandSuggestionCatalog.suggest("log exp", habits, nowMs = 1_000_000L)
        assertTrue(direct.isNotEmpty())
        assertEquals("Log expense 15 for lunch", direct.first().fullPrompt)
        assertEquals("Learned", direct.first().category)

        val chained = CommandSuggestionCatalog.suggest("turn wifi off and log exp", habits, nowMs = 1_000_000L)
        assertEquals("turn wifi off and Log expense 15 for lunch", chained.first().fullPrompt)
    }
}
