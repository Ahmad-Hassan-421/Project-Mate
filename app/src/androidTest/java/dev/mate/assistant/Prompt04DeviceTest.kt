package dev.mate.assistant

import android.content.Intent
import android.os.SystemClock
import android.test.InstrumentationTestCase
import kotlinx.coroutines.*
import java.util.UUID

@Suppress("DEPRECATION")
class Prompt04DeviceTest: InstrumentationTestCase() {
    private val app get()=instrumentation.targetContext.applicationContext as MateApp
    private val thread=UUID.randomUUID().toString()
    private val automation get()=instrumentation.getUiAutomation(android.app.UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES)
    private var savedMatching: Triple<Boolean, Float, Float>? = null
    private fun useDefaultMatching() {
        val preferences = app.preferences
        savedMatching = Triple(preferences.fuzzyEnabled, preferences.matchThreshold, preferences.matchMargin)
        preferences.fuzzyEnabled = true
        preferences.matchThreshold = .75f
        preferences.matchMargin = .10f
    }
    private fun ready() {
        automation
        val limit=SystemClock.elapsedRealtime()+45000
        while(MateControls.active==null && SystemClock.elapsedRealtime()<limit) Thread.sleep(100)
        assertNotNull("Enable Mate screen controls",MateControls.active)
    }
    private fun fixture(ambiguous: Boolean=false,stateOnly: Boolean=false) {
        ready()
        instrumentation.context.startActivity(Intent().setClassName("dev.mate.assistant.test","dev.mate.assistant.ExplorerFixtureActivity")
            .putExtra("ambiguous",ambiguous).putExtra("stateOnly",stateOnly).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK))
        Thread.sleep(1200)
    }
    private fun command(text: String,id: String=UUID.randomUUID().toString())=runBlocking(Dispatchers.Main) {
        app.orchestrator.run(instrumentation.targetContext,thread,text,id)
    }
    private fun snapshot()=runBlocking(Dispatchers.Main) { MateControls.active!!.explorer.understanding.capture(true) }
    private fun contains(text: String): Boolean {
        repeat(20) {
            if(runBlocking(Dispatchers.Main) { MateControls.active?.applicationRoot()?.let { root -> MateControls.active!!.nodes(root).any { it.text?.toString()?.contains(text)==true } } }==true) return true
            Thread.sleep(100)
        }
        return false
    }
    private fun closePanel() { instrumentation.runOnMainSync { MateControls.active!!.explorer.overlay.closePanel() }; Thread.sleep(300) }
    private fun shell(command: String) { android.os.ParcelFileDescriptor.AutoCloseInputStream(automation.executeShellCommand(command)).use { it.readBytes() } }
    private fun confirmOnDevice(text: String) {
        val deadline=SystemClock.elapsedRealtime()+5000
        while(SystemClock.elapsedRealtime()<deadline) {
            val root=automation.rootInActiveWindow
            val target=root?.let { MateControls.active!!.nodes(it) }?.firstOrNull { it.text?.toString()?.contains(text,true)==true }
            val clickable=target?.let { generateSequence(it) { node -> node.parent }.take(8).firstOrNull { node -> node.isClickable && node.isEnabled } }
            if(clickable!=null && clickable.performAction(android.view.accessibility.AccessibilityNodeInfo.ACTION_CLICK)) return
            Thread.sleep(100)
        }
        error("Confirmation button missing: $text")
    }
    private fun explorerInterfaceAndAlias() {
        fixture()
        val screen=snapshot()
        val profile=screen.elements.single { it.name=="Profile" }
        val resolver=ScreenElementAliasResolver(instrumentation.targetContext)
        try {
            assertTrue(resolver.save(profile,"personal menu"))
            assertTrue(snapshot().elements.single { it.name=="Profile" }.aliases.contains("personal menu"))
            assertTrue(resolver.aliases(profile.copy(displayName="Different control")).isEmpty())
            assertTrue(command("click personal menu").startsWith("Selected Profile"))
        } finally { resolver.remove(profile) }
        command("screen explorer")
        Thread.sleep(400)
        val hasPanel=runBlocking(Dispatchers.Main) { MateControls.active!!.windows.filter { it.type==android.view.accessibility.AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY }
            .any { window -> window.root?.let { root -> MateControls.active!!.nodes(root).any { it.text?.toString()=="MATE Screen Explorer" } }==true } }
        assertTrue("Floating panel was not attached to a real accessibility window",hasPanel)
        shell("screencap -p /data/local/tmp/mate-prompt04-floating-panel.png")
        closePanel()
        instrumentation.runOnMainSync { MateControls.active!!.startActivity(Intent(instrumentation.targetContext,MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)) }
        val appReady=SystemClock.elapsedRealtime()+5000
        while(automation.rootInActiveWindow?.packageName?.toString()!="dev.mate.assistant" && SystemClock.elapsedRealtime()<appReady) Thread.sleep(100)
        confirmOnDevice("Chats")
        confirmOnDevice("Screen Explorer")
        Thread.sleep(500)
        val root=automation.rootInActiveWindow
        val nodes=MateControls.active!!.nodes(root)
        assertTrue(nodes.any { it.text?.toString()?.contains("Floating Explorer")==true })
        assertTrue(nodes.any { it.text?.toString()?.contains("Last external screen")==true })
        shell("screencap -p /data/local/tmp/mate-prompt04-inapp-panel.png")
    }
    private fun rotationAndConfirmation() {
        fixture()
        assertTrue(command("show buttons").startsWith("Showing"))
        Thread.sleep(600)
        shell("screencap -p /data/local/tmp/mate-prompt04-overlay.png")
        val old=instrumentation.targetContext.getSystemService(android.view.WindowManager::class.java).defaultDisplay.rotation
        val resolver=instrumentation.targetContext.contentResolver
        val rotationMode=android.provider.Settings.System.getInt(resolver,"accelerometer_rotation",0)
        val userRotation=android.provider.Settings.System.getInt(resolver,"user_rotation",0)
        try {
            assertTrue(automation.setRotation(android.app.UiAutomation.ROTATION_FREEZE_90))
            Thread.sleep(1000)
            val landscape=snapshot()
            assertTrue(landscape.bounds.width()>landscape.bounds.height())
            assertFalse(command("tap 1").startsWith("Selected"))
        } finally {
            automation.setRotation(old); automation.setRotation(android.app.UiAutomation.ROTATION_UNFREEZE)
            shell("settings put system user_rotation $userRotation")
            shell("settings put system accelerometer_rotation $rotationMode")
            Thread.sleep(1000)
        }
        fixture()
        val screen=snapshot()
        val number=screen.elements.filter { it.actionable }.indexOfFirst { it.displayName==null && it.clickable }+1
        assertTrue(number>0)
        assertTrue(command("show buttons").startsWith("Showing"))
        val job=CoroutineScope(Dispatchers.Main).async { app.orchestrator.run(instrumentation.targetContext,thread,"tap $number") }
        confirmOnDevice("Run")
        val result=runBlocking { job.await() }
        assertTrue(result,result.startsWith("Selected Unlabeled"))
        assertTrue(contains("Unlabeled selected"))
    }
    override fun tearDown() {
        instrumentation.runOnMainSync { app.orchestrator.cancel(); MateControls.active?.explorer?.hide(); MateControls.active?.explorer?.overlay?.closePanel() }
        savedMatching?.let { (enabled, threshold, margin) ->
            app.preferences.fuzzyEnabled = enabled
            app.preferences.matchThreshold = threshold
            app.preferences.matchMargin = margin
        }
        app.store.openHelper.writableDatabase.execSQL("DELETE FROM exchanges WHERE threadId = ?",arrayOf(thread))
        super.tearDown()
    }
    fun testASnapshotFuzzyAndStateActions() {
        useDefaultMatching()
        fixture()
        val initial=snapshot()
        assertEquals("dev.mate.assistant.test",initial.packageName)
        assertTrue(initial.elements.any { it.name=="Search" })
        assertTrue(initial.elements.any { "Muneeb" in it.aliases && it.clickable })
        assertTrue(initial.elements.any { it.displayName==null && it.clickable })
        assertTrue(initial.elements.any { it.name=="Disabled option" && !it.enabled })
        val match=command("click Mune")
        assertTrue(match,match.startsWith("Selected Muneeb"))
        assertTrue(contains("Muneeb selected"))
        assertTrue(command("press profil").contains("Profile"))
        assertTrue(contains("Profile selected"))
        assertTrue(command("press the magnifying glass").contains("Search"))
        assertTrue(command("enable notifications").contains("on"))
        assertTrue(command("enable notifications").contains("already on"))
        assertTrue(command("disable notifications").contains("off"))
        assertFalse(command("click Disabled option").startsWith("Selected"))
        assertEquals("I dont have access to open this app",command("open Settings and select Notifications"))
    }
    fun testBAmbiguityAndPrivacy() {
        useDefaultMatching()
        fixture(true)
        val reply=command("click Mune")
        assertTrue(reply,reply.startsWith("I found"))
        assertTrue(app.orchestrator.awaitingInput)
        val second=command("number two")
        assertTrue(second,second.startsWith("Selected Muneer"))
        assertTrue(contains("Muneer selected"))
        app.store.openHelper.readableDatabase.query("SELECT question,answer FROM exchanges WHERE threadId = ?",arrayOf(thread)).use { rows ->
            while(rows.moveToNext()) { assertFalse(rows.getString(0).contains("Mune")); assertFalse(rows.getString(1).contains("Mune")) }
        }
    }
    fun testCNumbersInvalidationAndDiscovery() {
        fixture()
        assertTrue(command("what can I click").contains("Profile"))
        assertTrue(command("show buttons").startsWith("Showing"))
        val screen=snapshot(); val index=screen.elements.filter { it.actionable }.indexOfFirst { it.name=="Profile" }+1
        assertTrue(index>0)
        assertTrue(command("tap $index").contains("Profile"))
        assertTrue(contains("Profile selected"))
        assertFalse(command("tap $index").contains("Selected"))
        assertTrue(command("refresh buttons").startsWith("Showing"))
        assertEquals("Numbered buttons hidden.",command("hide buttons"))
        assertTrue(command("read all buttons").contains("Search"))
        assertTrue(command("what should I say").contains("Click"))
        val before=snapshot().fingerprint
        command("scroll up")
        assertFalse(before==snapshot().fingerprint)
        assertFalse(command("tap 1").contains("Selected"))
    }
    fun testDDialogPanelAndAppSwitch() {
        fixture()
        assertTrue(command("screen explorer").startsWith("Screen Explorer opened"))
        closePanel()
        assertTrue(command("click Show dialog").contains("Selected"))
        val dialog=snapshot()
        assertTrue(dialog.elements.map { it.name }.toString(),dialog.elements.any { it.name.equals("Dismiss",true) })
        assertFalse(dialog.elements.any { it.name=="Profile" })
        command("click Dismiss")
        assertTrue(command("show buttons").startsWith("Showing"))
        command("open Calculator")
        assertFalse(command("tap 1").contains("Selected"))
        val current=snapshot()
        assertFalse(current.packageName=="dev.mate.assistant.test")
    }
    fun testESensitiveFuzzyAndDuplicate() {
        fixture()
        val fuzzy=command("click delet sample")
        assertTrue(fuzzy,fuzzy.contains("consequential"))
        assertFalse(contains("Local sample deleted"))
        val id=UUID.randomUUID().toString()
        assertTrue(command("click Profile",id).contains("Profile"))
        command("click Profile",id)
        val count=app.store.openHelper.readableDatabase.query("SELECT count(*) FROM execution_steps WHERE requestId = ?",arrayOf(id)).use { it.moveToFirst(); it.getInt(0) }
        assertEquals(1,count)
    }
    fun testFOverlayRotationAndUnlabeledConfirmation() { rotationAndConfirmation() }
    fun testGCustomAliasAndExplorerInterface() { explorerInterfaceAndAlias() }
    fun testHCheckableAndExpandableActions() {
        fixture(stateOnly=true)
        assertTrue(command("check this option").contains("on"))
        assertTrue(command("check this option").contains("already on"))
        assertTrue(command("uncheck this option").contains("off"))
        assertTrue(command("check the sample radio").contains("on"))
        assertTrue(command("expand Details").startsWith("Selected"))
        assertTrue(contains("Details expanded"))
        assertTrue(command("collapse Details").startsWith("Selected"))
        assertTrue(contains("Details collapsed"))
    }
}
