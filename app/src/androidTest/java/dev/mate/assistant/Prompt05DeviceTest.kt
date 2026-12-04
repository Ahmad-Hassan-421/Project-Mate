package dev.mate.assistant

import android.content.Intent
import android.os.SystemClock
import android.test.InstrumentationTestCase
import android.view.accessibility.AccessibilityWindowInfo
import kotlinx.coroutines.*
import java.util.UUID

@Suppress("DEPRECATION")
class Prompt05DeviceTest : InstrumentationTestCase() {
    private val app get() = instrumentation.targetContext.applicationContext as MateApp
    private val thread = UUID.randomUUID().toString()
    private val automation get() = instrumentation.getUiAutomation(android.app.UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES)
    private fun main(block: () -> Unit) { instrumentation.runOnMainSync(block) }
    private fun command(text: String) = runBlocking(Dispatchers.Main) {
        app.orchestrator.run(instrumentation.targetContext, thread, text)
    }

    private fun ready() {
        automation
        val expires = SystemClock.elapsedRealtime() + 25000
        while (MateControls.active == null && SystemClock.elapsedRealtime() < expires) Thread.sleep(100)
        assertNotNull("Enable Mate screen controls.", MateControls.active)
    }
    private fun fixture() {
        ready()
        instrumentation.context.startActivity(Intent().setClassName("dev.mate.assistant.test",
            "dev.mate.assistant.ControlFixtureActivity").putExtra("phase05", true)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK))
        Thread.sleep(1000)
    }
    private fun elements() = runBlocking(Dispatchers.Main) {
        val engine = AccessibilityEngine(MateControls.active!!)
        engine.nodes(engine.root())
    }
    private fun overlayHas(label: String): Boolean {
        val expiry = SystemClock.elapsedRealtime() + 4000
        do {
            val found = runBlocking(Dispatchers.Main) {
                val service = MateControls.active!!
                service.windows.filter { it.type == AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY }
                    .any { window -> window.root?.let(service::nodes)?.any { it.text?.toString()?.contains(label) == true } == true }
            }
            if (found) return true
            Thread.sleep(90)
        } while (SystemClock.elapsedRealtime() < expiry)
        return false
    }
    private fun screenshot(name: String) {
        android.os.ParcelFileDescriptor.AutoCloseInputStream(
            automation.executeShellCommand("screencap -p /data/local/tmp/mate05-$name.png")
        ).use { it.readBytes() }
    }
    override fun tearDown() {
        main { app.orchestrator.cancel(); app.diagnostics.display("", "", ""); MateControls.active?.explorer?.hide() }
        app.store.openHelper.writableDatabase.execSQL("DELETE FROM exchanges WHERE threadId = ?", arrayOf(thread))
        super.tearDown()
    }

    fun testMultipleFieldsAndExplicitDictation() {
        fixture()
        val offer = command("Type 39")
        assertTrue(offer, offer.startsWith("Choose an input field"))
        assertTrue(overlayHas("Choose input field"))
        screenshot("field-picker")
        assertEquals("Text entered.", command("In 2 enter 39"))
        assertTrue(elements().any { it.isEditable && it.contentDescription.toString() == "Roll Number" && it.text.toString() == "39" })
        assertEquals("Text entered.", command("Enter Amina in Name"))
        assertTrue(elements().any { it.isEditable && it.contentDescription.toString() == "Name" && it.text.toString() == "Amina" })
        assertEquals("Text entered.", command("Replace 51 in Roll Number"))
        assertTrue(elements().any { it.isEditable && it.contentDescription.toString() == "Roll Number" && it.text.toString() == "51" })
    }

    fun testReadFromDuplicateAndInterruption() {
        fixture()
        val offer = command("Read from hello")
        assertTrue(offer, offer.startsWith("I found several"))
        assertTrue(overlayHas("Choose where to start"))
        assertTrue(overlayHas("‹hello› second"))
        screenshot("read-from")
        val reply = command("From 2")
        assertEquals("Reading the screen.", reply)
        main { app.speak(reply) }
        val expires = SystemClock.elapsedRealtime() + 12000
        var second = false
        while (!second && SystemClock.elapsedRealtime() < expires) {
            main { second = app.speaker.containsSpokenKeyword("hello second.") }
            Thread.sleep(75)
        }
        assertTrue("Expected TTS to start at the selected occurrence.", second)
        assertEquals("Stopped.", command("Stop"))
        main { assertFalse(app.reader.running); assertFalse(app.speaker.speaking.value) }
    }

    fun testVoiceInterruptionOpensNextCommandWindow() {
        ready()
        val context = instrumentation.targetContext
        val service = Intent(context, BroVoiceService::class.java)
        instrumentation.startActivitySync(Intent(context, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK))
        fun awaitStatus(expected: String) {
            val deadline = SystemClock.elapsedRealtime() + 30000
            while (BroVoiceService.status.value != expected && SystemClock.elapsedRealtime() < deadline)
                Thread.sleep(50)
            assertEquals(expected, BroVoiceService.status.value)
        }
        try {
            main { context.startForegroundService(service) }
            awaitStatus("Listening for Bro…")
            fixture()
            val reply = command("Read it")
            main { app.speak(reply) }
            awaitStatus("Reading aloud")
            main {
                BroVoiceService.active!!.acceptTranscript("Bro")
                assertFalse(app.reader.running)
                assertEquals("Yes sir", BroVoiceService.status.value)
            }
            awaitStatus("Ready for your next command")
        } finally {
            main { context.stopService(service) }
        }
    }

    fun testQuickControlsAndScrollableTranscript() {
        fixture()
        val prior = app.preferences.showFloatingTranscript
        app.preferences.showFloatingTranscript = true
        try {
        main { MateControls.active!!.review() }
        assertTrue(overlayHas("QUICK CONTROLS"))
        assertTrue(overlayHas("Read screen"))
        screenshot("quick")
        main {
            MateControls.active!!.assistantPanel.dismissTemporary()
            app.diagnostics.display("Listening", (1..48).joinToString(" ") { "Recognized word $it." }, "")
        }
        Thread.sleep(350)
        assertTrue(overlayHas("Recognized word 48."))
        assertTrue(runBlocking(Dispatchers.Main) {
            val service = MateControls.active!!
            service.windows.filter { it.type == AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY }
                .any { window -> window.root?.let(service::nodes)?.any { it.isScrollable } == true }
        })
        screenshot("transcript")
        } finally { app.preferences.showFloatingTranscript = prior }
    }

    fun testNamedAppVariantsAndSettingsDenial() {
        ready()
        assertEquals("I dont have access to open this app", command("Open my settings"))
        val reply = command("Can you open what's app")
        assertTrue(reply, reply.startsWith("Opened") || reply.endsWith("already open."))
        assertTrue(runBlocking(Dispatchers.Main) { MateControls.active!!.currentPackage() == "com.whatsapp" })
        assertTrue(command("Open WhatsApp").endsWith("already open."))
        assertTrue(command("Open what's up").endsWith("already open."))
        assertTrue(command("Open what sap").endsWith("already open."))
        val partial = command("Launch Insta")
        assertTrue(partial, partial.startsWith("Opened") || partial.endsWith("already open."))
        assertTrue(runBlocking(Dispatchers.Main) { MateControls.active!!.currentPackage() == "com.instagram.android" })
    }

    fun testProtectedNayaPayCommandsAndWindow() {
        fixture()
        val before = runBlocking(Dispatchers.Main) { MateControls.active!!.currentPackage() }
        assertNotNull(before)
        for (phrase in listOf("Open NayaPay", "Open the Naya Pay app for me", "Launch com.nayapay.app",
            "Tap NayaPay", "Tap the NayaPay icon", "Open NayaPay then scroll up", "Open Settings")) {
            assertEquals(phrase, AppAccessPolicy.denial, command(phrase))
            assertEquals(phrase, before, runBlocking(Dispatchers.Main) { MateControls.active!!.currentPackage() })
        }
        main {
            val node = android.view.accessibility.AccessibilityNodeInfo.obtain()
            try {
                node.packageName = "com.nayapay.app"
                assertFalse(MateControls.active!!.allowed(node))
            } finally { node.recycle() }
        }
    }
    private fun awaitLabel(predicate: (android.view.accessibility.AccessibilityNodeInfo) -> Boolean): Boolean {
        val end = SystemClock.elapsedRealtime() + 6000
        while (SystemClock.elapsedRealtime() < end) {
            if (elements().any(predicate)) return true
            Thread.sleep(130)
        }
        return false
    }

    private fun selfChatVisible() = elements().any { it.isEditable &&
        (it.viewIdResourceName.orEmpty().endsWith("/entry") ||
            it.hintText?.toString()?.equals("message", true) == true) }

    fun testWhatsAppSelfChatVerbs() {
        ready()
        assertTrue(command("Open WhatsApp").let { it.startsWith("Opened") || it.endsWith("already open.") })
        Thread.sleep(1000)
        if (selfChatVisible()) { command("Back"); Thread.sleep(450) }
        for (phrase in listOf("Open Myself", "Select My_Self", "Tap My Self", "Click Myself", "Open My_Self You")) {
            val result = command(phrase)
            assertTrue("$phrase failed: $result", result.startsWith("Selected"))
            assertTrue("Expected WhatsApp's composer to appear.", awaitLabel {
                it.isEditable && (it.viewIdResourceName.orEmpty().endsWith("/entry") ||
                    it.hintText?.toString()?.equals("message", true) == true)
            })
            command("Back")
            Thread.sleep(450)
        }
    }

    fun testSpotifyAppLocalSearch() {
        ready()
        val wasEnabled = app.diagnostics.enabled
        try {
            main { app.diagnostics.enabled = true }
            val result = command("Open Spotify and search for 505")
            assertEquals(app.diagnostics.stages.value.joinToString(" · "), "Text entered.", result)
            assertTrue(awaitLabel { it.isEditable && it.text?.toString() == "505" })
        } finally {
            main { app.diagnostics.enabled = wasEnabled }
        }
    }

    fun testInstagramThreeForwardAndBackward() {
        ready()
        assertTrue(command("Open Instagram").let { it.startsWith("Opened") || it.endsWith("already open.") })
        Thread.sleep(1000)
        for (direction in listOf("Up", "Up", "Up", "Down", "Down", "Down")) {
            val result = command(direction)
            assertTrue("$direction: $result", result.startsWith("Scrolled", true))
        }
    }

    fun testContinuousReadingAdvancesAndStops() {
        fixture()
        val savedSpeed = app.preferences.speed
        app.preferences.speed = 1.5f
        try {
            val reply = command("Read it")
            assertEquals("Reading the screen.", reply)
            main { app.speak(reply) }
            assertTrue("Reader never reached the off-screen passages.", awaitLabel {
                it.isVisibleToUser && it.text?.toString() == "Page passage 17."
            } || waitForLastPassage())
            assertEquals("Stopped.", command("Stop"))
            main { assertFalse(app.reader.running) }
        } finally {
            main { app.reader.stop() }
            app.preferences.speed = savedSpeed
        }
    }

    private fun waitForLastPassage(): Boolean {
        val end = SystemClock.elapsedRealtime() + 28000
        while (SystemClock.elapsedRealtime() < end) {
            if (elements().any { it.isVisibleToUser && it.text?.toString() == "Page passage 17." }) return true
            Thread.sleep(250)
        }
        return false
    }
}
