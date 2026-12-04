package dev.mate.assistant

import android.app.UiAutomation
import android.content.Intent
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.test.InstrumentationTestCase
import android.view.accessibility.AccessibilityNodeInfo as Node
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import java.util.UUID

@Suppress("DEPRECATION")
class Prompt06DeviceTest : InstrumentationTestCase() {
    private val app get() = instrumentation.targetContext.applicationContext as MateApp
    private val automation get() = instrumentation.getUiAutomation(UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES)
    private val thread = UUID.randomUUID().toString()
    private fun main(block: () -> Unit) = instrumentation.runOnMainSync(block)
    private fun command(raw: String) = runBlocking(Dispatchers.Main) {
        app.orchestrator.run(instrumentation.targetContext, thread, raw)
    }
    private fun ready() {
        automation
        val expires = SystemClock.elapsedRealtime() + 30_000
        while (MateControls.active == null && SystemClock.elapsedRealtime() < expires) Thread.sleep(120)
        assertNotNull("Mate screen controls is unavailable", MateControls.active)
    }
    private fun fixture() {
        ready()
        instrumentation.context.startActivity(Intent().setClassName("dev.mate.assistant.test",
            "dev.mate.assistant.ControlFixtureActivity").putExtra("phase05", true)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK))
        Thread.sleep(1100)
    }
    private fun awaitNode(label: String): Node? {
        val until = SystemClock.elapsedRealtime() + 10_000
        do {
            val root = automation.rootInActiveWindow
            if (root != null) {
                val found = MateControls.active?.nodes(root)?.firstOrNull {
                    it.isVisibleToUser && (it.text?.toString() == label || it.contentDescription?.toString()?.contains(label) == true)
                }
                if (found != null) return found
            }
            Thread.sleep(120)
        } while (SystemClock.elapsedRealtime() < until)
        return null
    }
    private fun click(label: String) {
        val item = awaitNode(label)
        assertNotNull(label, item)
        val target = generateSequence(item!!) { it.parent }.take(8).firstOrNull { it.isClickable }
        assertTrue(label, target?.performAction(Node.ACTION_CLICK) == true)
    }
    private fun scrollTo(text: String) {
        for (attempt in 0 until 12) {
            val root = automation.rootInActiveWindow
            if (root != null && MateControls.active?.nodes(root)?.any {
                    it.isVisibleToUser && (it.text?.toString() == text || it.contentDescription?.toString()?.contains(text) == true)
                } == true) return
            val bounds = android.graphics.Rect()
            root?.getBoundsInScreen(bounds)
            val x = bounds.centerX()
            val bottom = bounds.top + (bounds.height() * .78f).toInt()
            val top = bounds.top + (bounds.height() * .38f).toInt()
            ParcelFileDescriptor.AutoCloseInputStream(automation.executeShellCommand("input swipe $x $bottom $x $top 360")).use { it.readBytes() }
            Thread.sleep(250)
        }
    }

    private fun screenshot(name: String) {
        ParcelFileDescriptor.AutoCloseInputStream(automation.executeShellCommand("screencap -p /data/local/tmp/mate06-$name.png")).use { it.readBytes() }
    }

    fun testNameOverlayAndSafeTextUndo() {
        ready()
        instrumentation.context.startActivity(Intent().setClassName("dev.mate.assistant.test",
            "dev.mate.assistant.ExplorerFixtureActivity").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK))
        Thread.sleep(1100)
        val previous = app.preferences.privacyMode
        try {
            app.preferences.privacyMode = false
            val names = command("Show names")
            assertTrue(names, names.startsWith("Showing names"))
            Thread.sleep(350)
            screenshot("names")
            assertEquals("Name labels hidden.", command("Hide names"))
            assertTrue(command("Show buttons").startsWith("Showing"))
            assertEquals("Numbered buttons hidden.", command("Hide buttons"))
            fixture()
            assertEquals("Text entered.", command("Enter TestValue in Roll Number"))
            assertEquals("Restored the previous text.", command("Undo"))
            assertTrue(command("Where am I?").startsWith("You’re in"))
        } finally { app.preferences.privacyMode = previous }
    }

    fun testSettingsFeaturesAndCommunicationConsent() {
        ready()
        val previous = app.preferences.fastCommunication
        app.preferences.fastCommunication = false
        try {
            val context = instrumentation.targetContext
            instrumentation.startActivitySync(Intent(context, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK))
            click("Mate settings")
            assertNotNull(awaitNode("Voice & listening"))
            screenshot("settings")
            val switch = "Send Messages & Calls toggle"
            scrollTo(switch)
            click(switch)
            assertNotNull(awaitNode("Enable fast communication?"))
            click("Cancel")
            assertFalse(app.preferences.fastCommunication)
            click(switch)
            click("Enable")
            assertTrue(app.preferences.fastCommunication)
            click(switch)
            assertFalse(app.preferences.fastCommunication)
            scrollTo("Features")
            click("Features")
            assertNotNull(awaitNode("Find a command"))
            screenshot("features")
            val search = MateControls.active!!.nodes(automation.rootInActiveWindow).single { it.isVisibleToUser && it.isEditable }
            val filter = android.os.Bundle().apply { putCharSequence(Node.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, "undo") }
            assertTrue(search.performAction(Node.ACTION_SET_TEXT, filter))
            assertNotNull(awaitNode("Undo · Undo last action"))
            click("‹  Back to settings")
            assertNotNull(awaitNode("Voice & listening"))
            assertFalse(app.preferences.fastCommunication)
        } finally { app.preferences.fastCommunication = previous }
    }

    fun testInstagramReelsVerticalNavigation() {
        ready()
        val opened = command("Open Instagram")
        assertTrue(opened, opened.startsWith("Opened") || opened.endsWith("already open."))
        val reels = command("Select Reels")
        assertTrue(reels, reels.startsWith("Selected") || reels.contains("already selected"))
        Thread.sleep(1000)
        for (direction in listOf("Up", "Up", "Up", "Down", "Down", "Down")) {
            val result = command(direction)
            assertTrue("$direction: $result", result.startsWith("Scrolled", true))
            assertEquals("com.instagram.android", MateControls.active?.currentPackage())
        }
    }

    fun testAutomaticGoogleAndGeminiReading() {
        ready()
        val preferences = app.preferences
        val previous = preferences.autoSubmit
        try {
            preferences.autoSubmit = true
            for ((query, expected) in listOf("Search for what is a computer" to "Google results", "Tell me what is a computer" to "Gemini answer")) {
                val response = command(query)
                assertTrue(response, response.startsWith(expected))
                main { app.speak(response); assertTrue("Completed result should start continuous speech", app.reader.running) }
                val deadline = SystemClock.elapsedRealtime() + 8000
                while (!app.speaker.speaking.value && SystemClock.elapsedRealtime() < deadline) Thread.sleep(100)
                assertTrue("The installed voice should start speaking", app.speaker.speaking.value)
                main { app.orchestrator.cancel() }
                Thread.sleep(350)
            }
        } finally { preferences.autoSubmit = previous }
    }

    fun testPrivacyTranscriptAndReadingBookmark() {
        fixture()
        val previous = app.preferences.privacyMode
        try {
            app.preferences.privacyMode = true
            main { app.orchestrator.clearSensitiveState(); app.diagnostics.finalTranscript("SYNTHETIC PRIVATE"); app.diagnostics.display("Recognized", "SYNTHETIC PRIVATE") }
            assertTrue(app.diagnostics.transcript.value.heard.isBlank())
            assertTrue(command("What did you hear?").startsWith("No previous"))
            assertTrue(command("Show names").contains("Privacy Mode"))
            app.preferences.privacyMode = false
            val read = command("Read it")
            main { app.speak(read) }
            Thread.sleep(1100)
            assertTrue(command("Save reading position").startsWith("Saved"))
            assertEquals("Resuming from the saved position.", command("Resume reading"))
        } finally { app.preferences.privacyMode = previous; main { app.orchestrator.clearSensitiveState() } }
    }

    fun testPreviewDiagnosticsAndPause() {
        fixture()
        val context = instrumentation.targetContext
        val service = Intent(context, BroVoiceService::class.java)
        val priorPrivacy = app.preferences.privacyMode
        try {
            app.preferences.privacyMode = false
            main { app.diagnostics.finalTranscript("Synthetic test phrase") }
            assertEquals("I heard: Synthetic test phrase", command("What did you hear?"))
            command("select")
            assertTrue(app.orchestrator.awaitingInput)
            assertTrue(command("What will you do?").contains("select", true))
            assertTrue(app.orchestrator.awaitingInput)
            command("stop")
            assertFalse(app.orchestrator.awaitingInput)
            command("zqx random unsupported instruction")
            assertFalse(command("Why didn't that work?").startsWith("No recent"))

            instrumentation.startActivitySync(Intent(context, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK))
            main { context.startForegroundService(service) }
            val until = SystemClock.elapsedRealtime() + 15_000
            while (BroVoiceService.status.value != "Listening for Bro…" && SystemClock.elapsedRealtime() < until)
                Thread.sleep(100)
            assertEquals("Listening for Bro…", BroVoiceService.status.value)
            assertEquals("Paused. Resume from Mate.", command("Pause Mate"))
            assertTrue(app.preferences.lastActivationState)
            main { BroVoiceService.active!!.acceptTranscript("Bro") }
            assertTrue(BroVoiceService.status.value.startsWith("Paused"))
            main { BroVoiceService.active!!.resume() }
            val resumeUntil = SystemClock.elapsedRealtime() + 8_000
            while (BroVoiceService.status.value != "Listening for Bro…" && SystemClock.elapsedRealtime() < resumeUntil)
                Thread.sleep(100)
            assertEquals("Listening for Bro…", BroVoiceService.status.value)
        } finally {
            app.preferences.privacyMode = priorPrivacy
            main { context.stopService(service); app.diagnostics.clearPrivateState() }
        }
    }

    override fun tearDown() {
        main { app.orchestrator.cancel(); MateControls.active?.explorer?.hide() }
        app.store.openHelper.writableDatabase.execSQL("DELETE FROM exchanges WHERE threadId = ?", arrayOf(thread))
        super.tearDown()
    }
}
