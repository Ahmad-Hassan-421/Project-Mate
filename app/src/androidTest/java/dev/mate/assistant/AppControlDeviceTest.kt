package dev.mate.assistant

import android.content.Intent
import android.test.InstrumentationTestCase
import android.view.accessibility.AccessibilityNodeInfo
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import java.util.UUID

@Suppress("DEPRECATION")
class AppControlDeviceTest : InstrumentationTestCase() {
    private fun controls(): MateControls {
        // Connect without suppressing the user's enabled accessibility service.
        automation
        val until = android.os.SystemClock.elapsedRealtime() + 45000
        while (MateControls.active == null && android.os.SystemClock.elapsedRealtime() < until) Thread.sleep(100)
        return MateControls.active ?: error("Mate accessibility service is not enabled")
    }
    private fun command(text: String): String = runBlocking(Dispatchers.Main) {
        CommandRunner(instrumentation.targetContext.applicationContext as MateApp)
            .run(instrumentation.targetContext, thread, text)
    }
    private val thread = UUID.randomUUID().toString()
    override fun tearDown() {
        val app = instrumentation.targetContext.applicationContext as MateApp
        app.store.openHelper.writableDatabase.execSQL("DELETE FROM exchanges WHERE threadId = ?", arrayOf(thread))
        super.tearDown()
    }
    fun testInstalledAppsDirectLaunchAndClose() {
        controls()
        val catalog = InstalledApps(instrumentation.targetContext)
        val apps = catalog.all()
        assertTrue("No installed launchable apps", apps.isNotEmpty())
        assertTrue(apps.all { catalog.matches(it.packageName).size == 1 })
        for (name in listOf("setting", "settings", "com.android.settings", "Settings app")) {
            assertEquals("I dont have access to open this app", command("open $name"))
        }
        val calculator = apps.firstOrNull { it.label.contains("calculator", true) } ?: error("Calculator missing")
        val second = apps.firstOrNull { it.label.equals("Chrome", true) }
            ?: apps.firstOrNull { it.label.equals("YouTube", true) } ?: error("Second launch-test app missing")
        for (app in listOf(calculator, second)) {
            assertTrue(command("open ${app.label}").startsWith("Opened "))
            instrumentation.runOnMainSync { assertEquals(app.packageName, controls().currentPackage()) }
            assertEquals("Returned to the home screen.", command("close app"))
        }
    }
    private val automation get() = instrumentation.getUiAutomation(android.app.UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES)
    private fun screenText(text: String): AccessibilityNodeInfo? =
        runBlocking(Dispatchers.Main) {
            MateControls.active?.applicationRoot()?.findAccessibilityNodeInfosByText(text)
                ?.firstOrNull { it.text?.toString()?.equals(text, true) == true }
        }
    private fun waitText(text: String) {
        val until = android.os.SystemClock.elapsedRealtime() + 7000
        while (screenText(text) == null && android.os.SystemClock.elapsedRealtime() < until) Thread.sleep(100)
        assertNotNull("Screen did not show $text", screenText(text))
    }
    private fun screenCommand(text: String) {
        val response = command(text)
        assertFalse(response, response.startsWith("No accessible element"))
        val app = instrumentation.targetContext.applicationContext as MateApp
        runBlocking {
            withTimeout(8000) {
                val records = app.store.exchanges().observe().first { rows -> rows.lastOrNull { it.threadId == thread }?.answer != WAITING }
                val result = records.last { it.threadId == thread }
                assertTrue("Action failed: " + result.answer, result.completed)
            }
        }
    }
    fun testClickScrollAndSwipeThroughReview() {
        controls()
        val fixture = Intent().setClassName("dev.mate.assistant.test", "dev.mate.assistant.ControlFixtureActivity")
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
        instrumentation.context.startActivity(fixture)
        waitText("Page 1")
        // Only the current test window is used. No personal app content is inspected.
        screenCommand("swipe right")
        waitText("Page 2")
        screenCommand("swipe left")
        waitText("Page 1")
        screenCommand("click Mark")
        waitText("Marked")
        screenCommand("scroll up")
        fun scrolled(node: AccessibilityNodeInfo): Boolean {
            if (node.contentDescription?.toString()?.startsWith("Scroll position ") == true &&
                node.contentDescription.toString() != "Scroll position 0") return true
            return (0 until node.childCount).any { node.getChild(it)?.let(::scrolled) == true }
        }
        val until = android.os.SystemClock.elapsedRealtime() + 4000
        while (android.os.SystemClock.elapsedRealtime() < until && automation.rootInActiveWindow?.let(::scrolled) != true) Thread.sleep(100)
        assertTrue("Scroll position did not change", automation.rootInActiveWindow?.let(::scrolled) == true)
        command("close app")
    }
}
