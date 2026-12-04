package dev.mate.assistant

import android.content.Intent
import android.test.InstrumentationTestCase
import dev.mate.commands.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import java.util.UUID

@Suppress("DEPRECATION")
class Prompt03DeviceTest : InstrumentationTestCase() {
    private val thread = UUID.randomUUID().toString()
    private val app get() = instrumentation.targetContext.applicationContext as MateApp
    private val automation get() = instrumentation.getUiAutomation(android.app.UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES)
    private fun ready() {
        automation
        val until = android.os.SystemClock.elapsedRealtime() + 120000
        while (MateControls.active == null && android.os.SystemClock.elapsedRealtime() < until) Thread.sleep(100)
        assertNotNull("Enable Mate screen controls", MateControls.active)
    }
    private fun run(text: String, id: String = UUID.randomUUID().toString()): String =
        runBlocking(Dispatchers.Main) { app.orchestrator.run(instrumentation.targetContext, thread, text, id) }
    override fun tearDown() {
        app.store.openHelper.writableDatabase.execSQL("DELETE FROM exchanges WHERE threadId = ?", arrayOf(thread))
        super.tearDown()
    }
    fun testAHistoryAndUniversalText() {
        ready()
        val version = app.store.openHelper.readableDatabase.version
        assertEquals(2, version)
        val id = UUID.randomUUID().toString()
        val first = run("check battery", id)
        assertEquals(first, run("check battery", id))
        val fixture = Intent().setClassName("dev.mate.assistant.test", "dev.mate.assistant.ControlFixtureActivity")
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
        instrumentation.context.startActivity(fixture)
        Thread.sleep(1500)
        assertEquals("Text entered.", run("type search for better results"))
        assertEquals("Text entered.", run("type Hello, world!"))
        val content = runBlocking(Dispatchers.Main) { AccessibilityEngine(MateControls.active!!).value(AccessibilityEngine(MateControls.active!!).field()) }
        assertEquals("search for better results Hello, world!", content)
        assertEquals("Text entered.", run("replace with fresh text"))
        assertEquals("Say the text to enter.", run("type"))
        assertEquals("Text entered.", run("Search for better results and open Chrome"))
        val literal = runBlocking(Dispatchers.Main) { AccessibilityEngine(MateControls.active!!).value(AccessibilityEngine(MateControls.active!!).field()) }
        assertEquals("fresh text Search for better results and open Chrome", literal)
        assertEquals("Selected Mark.", run("select the Mark button"))
        assertTrue(run("left").contains("Swiped left"))
        assertTrue(run("right").contains("Swiped right"))
        assertEquals("I dont have access to open this app", run("open Settings and select Notifications"))
        run("home")
    }
    fun testDAdapterMetadata() {
        ready()
        for (pkg in listOf("com.google.android.googlequicksearchbox", "com.google.android.apps.bard")) {
            val intent = app.packageManager.getLaunchIntentForPackage(pkg)!!
            instrumentation.runOnMainSync { MateControls.active!!.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
            Thread.sleep(4000)
            instrumentation.runOnMainSync {
                val controls = MateControls.active!!
                val root = controls.rootInActiveWindow
                val nodes = root?.let(controls::nodes).orEmpty()
                val hints = nodes.filter { it.isEditable }.map { "${it.className} id=${it.viewIdResourceName} hint=${it.hintText} desc=${it.contentDescription}" }
                val labels = listOf("Gemini", "Search", "Send", "Use Gemini", "Sign in", "I agree", "Continue", "Try again")
                    .filter { word -> nodes.any { it.text?.toString()?.equals(word, true) == true || it.contentDescription?.toString()?.equals(word, true) == true } }
                android.util.Log.i("Prompt03Probe", "App=$pkg foreground=${root?.packageName} fields=$hints controls=$labels")
            }
        }
    }
    fun testEGeminiComposer() {
        ready()
        runBlocking(Dispatchers.Main) {
            val engine = AccessibilityEngine(MateControls.active!!)
            val adapter = GeminiAppController(app, engine)
            adapter.prepare(instrumentation.targetContext)
            adapter.enter("what is a computer")
            val nodes = engine.nodes(engine.root(adapter.packages))
            nodes.filter { it.isVisibleToUser && (it.isEditable || it.isClickable || it.viewIdResourceName?.contains("robin") == true) }
                .take(80).forEach { node ->
                    val safeLabel = listOf("Send", "Send message", "Send prompt", "Stop", "Copy", "Search").firstOrNull {
                        node.text?.toString()?.equals(it, true) == true || node.contentDescription?.toString()?.equals(it, true) == true
                    }
                    android.util.Log.i("Prompt03Composer", "id=${node.viewIdResourceName} editable=${node.isEditable} clickable=${node.isClickable} label=$safeLabel textLength=${node.text?.length ?: 0}")
                }
            engine.type("", true, adapter.packages)
        }
    }
    fun testFCompletionMetadata() { probeCompletionMetadata() }
    private fun probeCompletionMetadata() {
        ready()
        instrumentation.runOnMainSync {
            val controls = MateControls.active!!
            val root = controls.rootInActiveWindow ?: return@runOnMainSync
            controls.nodes(root).forEach { node ->
                val desc = node.contentDescription?.toString().orEmpty()
                if (Regex("send|stop|copy|good response|bad response|read aloud|submit", RegexOption.IGNORE_CASE).containsMatchIn(desc)) {
                    android.util.Log.i("Prompt03Completion", "id=${node.viewIdResourceName} desc=${desc.take(90)} visible=${node.isVisibleToUser} enabled=${node.isEnabled} clickable=${node.isClickable}")
                }
                if (node.viewIdResourceName?.contains("robin_text") == true) {
                    android.util.Log.i("Prompt03Completion", "responseTextLength=${node.text?.length} actions=" + node.actionList.map { it.label ?: it.id })
                }
            }
        }
    }
    fun testGQueryContextAndExplicitSubmit() {
        ready()
        val original = app.preferences.autoSubmit
        app.preferences.autoSubmit = false
        try {
            assertTrue(run("search").startsWith("Say your question"))
            assertEquals("Say your question.", run("type"))
            assertEquals("Question entered. Say enter to submit.", run("what is a database"))
            val id = UUID.randomUUID().toString()
            val result = run("enter", id)
            assertTrue(result, result.startsWith("Google results."))
            val again = run("enter", id)
            assertTrue(again.isNotBlank())
            assertEquals(1, runBlocking { app.store.exchanges().observe().first().count { it.requestId == id } })
            assertTrue(run("repeat").isNotBlank())
            assertTrue(run("search").startsWith("Say your question"))
            assertEquals("Stopped.", run("stop"))
            assertFalse(app.orchestrator.awaitingInput)
        } finally { app.preferences.autoSubmit = original }
    }
    fun testHGenericSubmitConfirmation() {
        ready()
        val fixture = Intent().setClassName("dev.mate.assistant.test", "dev.mate.assistant.ControlFixtureActivity")
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
        instrumentation.context.startActivity(fixture)
        Thread.sleep(1000)
        run("type local unsent draft")
        runBlocking {
            val execution = async(Dispatchers.Default) { run("enter") }
            val until = android.os.SystemClock.elapsedRealtime() + 7000
            var button: android.view.accessibility.AccessibilityNodeInfo? = null
            while (button == null && android.os.SystemClock.elapsedRealtime() < until) {
                button = automation.rootInActiveWindow?.findAccessibilityNodeInfosByText("Run")?.firstOrNull {
                    it.text?.toString()?.equals("Run", true) == true
                }
                delay(100)
            }
            assertNotNull("Submission must request confirmation", button)
            button!!.performAction(android.view.accessibility.AccessibilityNodeInfo.ACTION_CLICK)
            val result = execution.await()
            assertEquals("Submitted.", result)
        }
    }
    fun testBGoogleSearch() {
        ready()
        val result = run("Search for what is wood")
        android.util.Log.i("Prompt03Test", "Google answer available=" + result.startsWith("Google results."))
        assertTrue(result, result.startsWith("Google results."))
        assertFalse("Reading included empty placeholder", result.contains("No readable"))
        assertFalse("Account header leaked into reading", result.contains("Signed in", true))
        assertFalse("Email leaked into reading", result.contains("@"))
    }
    fun testCGeminiQuery() {
        ready()
        val result = run("Tell me what is a computer")
        android.util.Log.i("Prompt03Test", "Gemini answer available=" + result.startsWith("Gemini answer."))
        assertTrue(result, result.startsWith("Gemini answer."))
    }
}
