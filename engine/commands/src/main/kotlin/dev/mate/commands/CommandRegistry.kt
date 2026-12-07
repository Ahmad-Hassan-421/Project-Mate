package dev.mate.commands

import java.util.Locale

data class CommandFeature(
    val category: String,
    val phrases: List<String>,
    val description: String,
    val access: String = "Available in Mate",
    internal val command: AgentCommand? = null
)

object CommandRegistry {
    private const val screen = "Requires Mate screen controls"
    private const val communication = "Requires an unlocked screen, verified recipient and confirmation unless fast actions are enabled"

    val features = listOf(
        CommandFeature("Voice", listOf("Bro", "Hey Mate"), "Wake Mate when Voice Activation is on.", "Requires microphone access"),
        CommandFeature("Voice", listOf("Go to sleep", "Stop listening"), "Turn Voice Activation off and release the microphone."),
        CommandFeature("Voice", listOf("Pause Mate"), "Pause interactions. Resume from Mate.", command = AgentCommand.Utility("pause")),
        CommandFeature("Voice", listOf("Stop", "Stop reading"), "Cancel speech or a running task."),
        CommandFeature("Voice", listOf("What did you hear?"), "Show the previous final transcript for this session.", command = AgentCommand.Utility("heard")),
        CommandFeature("Voice", listOf("Why didn't that work?", "Why didn’t that work?"), "Explain the last observed failure.", command = AgentCommand.Utility("why")),
        CommandFeature("Navigation", listOf("Open Spotify", "Close app"), "Open an installed app or leave the current app.", screen),
        CommandFeature("Navigation", listOf("Back", "Home"), "Use Android Back or Home.", screen),
        CommandFeature("Navigation", listOf("Up", "Down", "Left", "Right"), "Move vertically in a feed or horizontally between pages.", screen),
        CommandFeature("Navigation", listOf("Where am I?", "Where am I in the app?"), "Name the current app and describe its available controls.", screen, AgentCommand.Utility("where")),
        CommandFeature("Screen", listOf("Show names"), "Show the names of recognizable controls.", screen, AgentCommand.Explore("names")),
        CommandFeature("Screen", listOf("Hide names"), "Remove name labels.", screen, AgentCommand.Explore("hide names")),
        CommandFeature("Screen", listOf("Refresh names"), "Rebuild labels for the current screen.", screen, AgentCommand.Explore("names")),
        CommandFeature("Screen", listOf("Show buttons", "Hide buttons", "Refresh buttons"), "Show, remove or refresh numbered targets.", screen),
        CommandFeature("Screen", listOf("Click Search", "Tap 2", "Select Profile", "Press Home"), "Activate a named or numbered control.", screen),
        CommandFeature("Screen", listOf("Enable notifications", "Expand details"), "Use available accessibility state actions.", screen),
        CommandFeature("Screen", listOf("Screen Explorer", "What can I click?", "Read more options"), "Inspect current accessible controls.", screen),
        CommandFeature("Text", listOf("Type hello", "In 2 enter 39", "Replace 51 in Roll Number"), "Enter literal text and select fields by label or number.", screen),
        CommandFeature("Text", listOf("Enter"), "Submit the active field after the applicable review.", screen),
        CommandFeature("Search & reading", listOf("Search for a computer", "Tell me what a computer is"), "Use Google or Gemini and read the available answer.", screen),
        CommandFeature("Search & reading", listOf("Search here for 505"), "Use the active app’s search input.", screen),
        CommandFeature("Search & reading", listOf("Read it", "Read from hello", "From 2", "Read more", "Repeat"), "Read screen content and select a reading position.", screen),
        CommandFeature("Search & reading", listOf("Save reading position"), "Save an in-memory marker for the current document.", screen, AgentCommand.Utility("bookmark")),
        CommandFeature("Search & reading", listOf("Resume reading"), "Resume from a verifiable saved marker.", screen, AgentCommand.Utility("resume")),
        CommandFeature("Communication", listOf("Open contact Example"), "Find an exact, unique WhatsApp contact.", screen),
        CommandFeature("Communication", listOf("Send Example a WhatsApp message saying Hello", "Message Example helo", "Search for Example in WhatsApp"), "Send literal text to a verified WhatsApp recipient or search WhatsApp without sending.", communication),
        CommandFeature("Communication", listOf("Open WhatsApp and select Example and call", "Dial 5550100"), "Start a supported WhatsApp voice call or open the phone dialer.", communication),
        CommandFeature("Assistant", listOf("What will you do?"), "Preview a staged action without executing it.", command = AgentCommand.Utility("preview")),
        CommandFeature("Assistant", listOf("Undo", "Undo last action"), "Reverse the last action when its original state can still be verified.", screen, AgentCommand.Utility("undo")),
        CommandFeature("Assistant", listOf("Check battery", "What time is it?", "Today's date", "Help"), "Read local device information or list commands."),
        CommandFeature("Assistant", listOf("What is 25% of 480?", "Convert 5 km to miles"), "Calculate math expressions and unit conversions offline."),
        CommandFeature("Tasks", listOf("Remind me in 15 minutes to check oven", "Show my reminders"), "Create, list, and manage local offline reminders."),
        CommandFeature("Tasks", listOf("Take a note gate code is 4412", "Show my notes", "Find note about gate"), "Save, list, and search private on-device notes."),
        CommandFeature("Tasks", listOf("Create routine morning as check battery and today's date", "Run routine morning", "Show routines"), "Save and run multi-step local routines."),
        CommandFeature("Device", listOf("Turn on flashlight", "Turn off flashlight", "Pause music", "Next track", "Volume up", "Set timer for 5 minutes"), "Control torch, media playback, volume, timers, and alarms locally."),
        CommandFeature("Communication", listOf("Read my notifications", "Reply to Example saying On my way"), "Read active notifications and reply via opt-in notification access.", "Requires notification access"),
        CommandFeature("Tasks", listOf("Open WhatsApp and send Example helo in 1 minute", "Send Example helo after one minute", "Check battery in 10 minutes"), "Schedule ordered commands. Scheduled app actions wait for unlock and screen controls."),
        CommandFeature("Communication", listOf("Ban phone 5550100", "Ban whatsapp Example", "Show banned people", "Show banned calls"), "Manage Banned People for Phone and WhatsApp calls/messages and inspect call records."),
        CommandFeature("Screen", listOf("Scroll down until you find Details", "Find and click Logout"), "Use closed-loop scrolling and verification to reach an off-screen target.", screen),
        CommandFeature("Screen", listOf("Call this button Play", "Nickname Spotify as music"), "Teach custom spoken aliases for controls and apps.")
    )

    val extendedCategories: Map<String, List<CommandTemplate>>
        get() = CommandSuggestionCatalog.templates.groupBy { it.category }

    private fun key(phrase: String) = phrase.lowercase(Locale.ROOT).trim().trimEnd('.', '!', '?')
    private val exact = features.flatMap { entry -> entry.command?.let { value -> entry.phrases.map { key(it) to value } }.orEmpty() }.toMap()
    internal fun exact(phrase: String) = exact[key(phrase)]
}

