package dev.mate.assistant

import android.test.InstrumentationTestCase
import kotlinx.coroutines.*
import java.util.UUID
import dev.mate.commands.FuzzyMatchEngine

/** Actual installed app inspection; personal screen labels are never written to the log. */
@Suppress("DEPRECATION")
class ScreenAppDeviceTest: InstrumentationTestCase() {
    private val app get()=instrumentation.targetContext.applicationContext as MateApp
    private val thread=UUID.randomUUID().toString()
    private fun evidence(text: String) { java.io.File(app.cacheDir,"prompt04-app-evidence.txt").appendText(text+"\n"); android.util.Log.i("Prompt04Apps",text) }
    private fun command(raw: String)=runBlocking(Dispatchers.Main) { app.orchestrator.run(instrumentation.targetContext,thread,raw) }
    private fun inspectApps() {
        instrumentation.getUiAutomation(android.app.UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES)
        val deadline=android.os.SystemClock.elapsedRealtime()+45000
        while(MateControls.active==null && android.os.SystemClock.elapsedRealtime()<deadline) Thread.sleep(100)
        assertNotNull(MateControls.active)
        java.io.File(app.cacheDir,"prompt04-app-evidence.txt").writeText("")
        for(name in listOf("WhatsApp","Instagram","Chrome","Google")) {
            val launch=command("open $name")
            assertTrue("$name: $launch",launch.startsWith("Opened"))
            Thread.sleep(1800)
            if(name=="WhatsApp" && conversationInputVisible()) { command("back"); Thread.sleep(600) }
            val snapshot=runBlocking(Dispatchers.Main) { MateControls.active!!.explorer.understanding.capture(true) }
            assertTrue("$name exposed no controls",snapshot.elements.any { it.actionable })
            val description=command("what can I click")
            assertTrue(description.startsWith(snapshot.appName))
            assertTrue(command("show buttons").startsWith("Showing"))
            val after=runBlocking(Dispatchers.Main) { MateControls.active!!.explorer.understanding.capture(true) }
            // Accessibility overlays must not become foreground target controls.
            assertEquals(snapshot.packageName,after.packageName)
            assertTrue(after.elements.none { it.packageName=="dev.mate.assistant" })
            evidence("$name: discovered=${after.elements.count { it.actionable }}, numbered overlay requested")
            command("hide buttons")
            // Safe generic navigation only; never choose Send, Buy, Delete, permissions or an account.
            if(name in listOf("Instagram","Google")) {
                val searches=after.elements.filter { it.actionable && it.aliases.any { alias -> FuzzyMatchEngine.normalize(alias)=="search" } }
                if(searches.size==1) {
                    val result=command("click Search")
                    evidence("$name: Search navigation verified=${result.startsWith("Selected") || result.startsWith("Focused")}")
                    assertTrue("$name Search: $result",result.startsWith("Selected") || result.startsWith("Focused"))
                    command("back")
                    command("open Chrome")
                    val compound=command("open $name, then click Search")
                    assertTrue("$name compound navigation failed: $compound",compound.startsWith("Selected") || compound.startsWith("Focused") || compound.contains("already selected") || compound.contains("already focused"))
                    evidence("$name: open-and-select compound verified")
                    command("back")
                    Thread.sleep(600)
                    val current=runBlocking(Dispatchers.Main) { MateControls.active!!.explorer.understanding.capture(true) }
                    val search=current.elements.filter { it.actionable }.withIndex().filter { (_,e) -> e.aliases.any { alias -> FuzzyMatchEngine.normalize(alias)=="search" } }
                    if(search.size==1) {
                        command("show buttons")
                        val numbered=command("tap number ${search.single().index+1}")
                        assertTrue("$name numbered Search failed: $numbered",numbered.startsWith("Selected") || numbered.startsWith("Focused") || numbered.contains("already selected") || numbered.contains("already focused"))
                        evidence("$name: numbered Search navigation verified")
                    } else evidence("$name: numbered Search not unique after Back; mapping not guessed")
                } else evidence("$name: no unique Search label; discovery only")
            }
            if(name=="WhatsApp") inspectSelfConversation(after)
            command("home")
        }
    }
    private fun inspectSelfConversation(screen: ScreenSnapshot) {
        val rows=screen.elements.filter { it.actionable && it.aliases.any { label -> label.contains("(You)",true) } }
        if(rows.size!=1) { evidence("WhatsApp: no unique self-conversation label; personal conversations not opened"); return }
        val label=rows.single().aliases.first { it.contains("(You)",true) }
        val result=command("click $label")
        assertTrue("Self-conversation exact navigation failed",result.startsWith("Selected"))
        assertTrue("The self-chat message field did not appear",conversationInputVisible())
        evidence("WhatsApp: exact self-conversation navigation verified")
        command("back"); Thread.sleep(600)
        val current=runBlocking(Dispatchers.Main) { MateControls.active!!.explorer.understanding.capture(true) }
        val requested=label.dropLast(2)
        val ranked=FuzzyMatchEngine.rank(requested,current.elements.filter { it.actionable }.map { dev.mate.commands.MatchCandidate(it.id,it.aliases) })
        if(ranked.selected?.exact==false) {
            val partial=command("click $requested")
            assertTrue("Self-conversation partial navigation failed",partial.startsWith("Selected"))
            assertTrue("Partial selection did not open the self-chat message field",conversationInputVisible())
            evidence("WhatsApp: partial self-conversation navigation verified")
        } else evidence("WhatsApp: no unique partial self-conversation match; no guessed click")
    }
    private fun conversationInputVisible(): Boolean = runBlocking(Dispatchers.Main) {
        val current=MateControls.active!!.explorer.understanding.capture(true)
        current.packageName=="com.whatsapp" && current.elements.any { it.editable && (it.resourceId.endsWith("/entry") || it.aliases.any { alias -> alias.contains("message",true) }) }
    }
    fun testInstalledAppsDiscoveryAndSafeNavigation() { inspectApps() }
    override fun tearDown() {
        app.store.openHelper.writableDatabase.execSQL("DELETE FROM exchanges WHERE threadId = ?",arrayOf(thread))
        super.tearDown()
    }
}
