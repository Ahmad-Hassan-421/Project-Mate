package dev.mate.assistant

import android.test.InstrumentationTestCase
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.collect

@Suppress("DEPRECATION")
class VoiceDeviceTest : InstrumentationTestCase() {
    private val trace=java.util.concurrent.ConcurrentLinkedQueue<String>()
    private val createdThreads=java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
    private val traceScope=CoroutineScope(SupervisorJob()+Dispatchers.Main)
    override fun setUp() {
        super.setUp()
        traceScope.launch { BroVoiceService.status.collect { BroVoiceService.active?.thread?.let(createdThreads::add); trace.add("${android.os.SystemClock.elapsedRealtime()} enabled=${BroVoiceService.enabled.value} $it") } }
    }
    override fun tearDown() {
        traceScope.cancel()
        File(instrumentation.targetContext.cacheDir,"prompt04-voice-status.txt").writeText(trace.joinToString("\n"))
        val app=instrumentation.targetContext.applicationContext as MateApp
        createdThreads.forEach { app.store.openHelper.writableDatabase.execSQL("DELETE FROM exchanges WHERE threadId = ?",arrayOf(it)) }
        super.tearDown()
    }
    fun testCommandWindowSixNineAndTimeout() { timedVoiceTrials() }
    private fun timedVoiceTrials() {
        val context=instrumentation.targetContext
        val app=context.applicationContext as MateApp
        val original=app.preferences.commandStartMs
        app.preferences.commandStartMs=10000
        instrumentation.startActivitySync(android.content.Intent(context,MainActivity::class.java).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK or android.content.Intent.FLAG_ACTIVITY_CLEAR_TASK))
        fun waitStatus(value: String) {
            val until=android.os.SystemClock.elapsedRealtime()+60000
            while(BroVoiceService.status.value!=value && android.os.SystemClock.elapsedRealtime()<until) Thread.sleep(50)
            assertEquals(value,BroVoiceService.status.value)
        }
        try {
            instrumentation.runOnMainSync { context.startForegroundService(android.content.Intent(context,BroVoiceService::class.java)) }
            waitStatus("Listening for Bro…")
            for(delayMs in listOf(0L,6000L,9000L)) {
                instrumentation.runOnMainSync { BroVoiceService.active!!.acceptTranscript("Hey Mate") }
                waitStatus("Ready for your next command")
                Thread.sleep(delayMs)
                assertEquals("Command window closed after $delayMs ms", "Ready for your next command",BroVoiceService.status.value)
                instrumentation.runOnMainSync { BroVoiceService.active!!.acceptTranscript("check battery") }
                waitStatus("Ready for your next command")
            }
            val started=android.os.SystemClock.elapsedRealtime()
            waitStatus("Listening for Bro…")
            assertTrue("Command window ended prematurely",android.os.SystemClock.elapsedRealtime()-started>=9000)
            assertTrue(BroVoiceService.enabled.value)
            val thread=BroVoiceService.active!!.thread
            app.store.openHelper.readableDatabase.query("SELECT count(*) FROM exchanges WHERE threadId = ? AND task = 'Battery status' AND completed = 1",arrayOf(thread)).use { it.moveToFirst(); assertEquals(3,it.getInt(0)) }
            app.store.openHelper.writableDatabase.execSQL("DELETE FROM exchanges WHERE threadId = ?",arrayOf(thread))
            instrumentation.runOnMainSync { BroVoiceService.active!!.acceptTranscript("Hey Mate") }
            waitStatus("Ready for your next command")
            instrumentation.runOnMainSync { BroVoiceService.active!!.acceptTranscript("go to sleep") }
            waitStatus("Sleeping · Voice activation off")
            assertFalse(BroVoiceService.enabled.value)
            assertFalse(app.preferences.lastActivationState)
        } finally { instrumentation.runOnMainSync { context.stopService(android.content.Intent(context,BroVoiceService::class.java)) }; app.preferences.commandStartMs=original }
    }
    fun testListenerOutsideAppAndOff() = verifyBackgroundStandby(5_000)

    fun testStandbyDoesNotOpenCommandWindowWithoutWake() = verifyBackgroundStandby(65_000)

    private fun verifyBackgroundStandby(durationMs: Long) {
        val context = instrumentation.targetContext
        val intent = android.content.Intent(context, MainActivity::class.java)
            .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK or android.content.Intent.FLAG_ACTIVITY_CLEAR_TASK)
        val activity = instrumentation.startActivitySync(intent)
        try {
            instrumentation.runOnMainSync {
                context.startForegroundService(android.content.Intent(context, BroVoiceService::class.java))
            }
            val limit = android.os.SystemClock.elapsedRealtime() + 90000
            while (android.os.SystemClock.elapsedRealtime() < limit && BroVoiceService.status.value != "Listening for Bro…")
                Thread.sleep(250)
            assertTrue("Voice activation failed: " + BroVoiceService.status.value, BroVoiceService.enabled.value)
            assertEquals("Listening for Bro…", BroVoiceService.status.value)
            instrumentation.runOnMainSync { activity.moveTaskToBack(true) }
            val deadline = android.os.SystemClock.elapsedRealtime() + durationMs
            while (android.os.SystemClock.elapsedRealtime() < deadline) {
                Thread.sleep(200)
                assertEquals("Voice left standby without a test wake", "Listening for Bro…", BroVoiceService.status.value)
            }
            assertFalse(trace.any { "Ready for your next command" in it })
            assertTrue("Listener stopped outside app: " + BroVoiceService.status.value, BroVoiceService.enabled.value)
        } finally {
            instrumentation.runOnMainSync {
                context.stopService(android.content.Intent(context, BroVoiceService::class.java))
            }
            val limit = android.os.SystemClock.elapsedRealtime() + 10000
            while (BroVoiceService.enabled.value && android.os.SystemClock.elapsedRealtime() < limit) Thread.sleep(100)
            assertFalse("Microphone service did not stop", BroVoiceService.enabled.value)
        }
    }
    fun testWakeThenTwoCommandsAndWakeAgain() {
        val context = instrumentation.targetContext
        instrumentation.startActivitySync(android.content.Intent(context, MainActivity::class.java)
            .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK or android.content.Intent.FLAG_ACTIVITY_CLEAR_TASK))
        fun waitFor(expected: String) {
            val limit = android.os.SystemClock.elapsedRealtime() + 60000
            while (android.os.SystemClock.elapsedRealtime() < limit && BroVoiceService.status.value != expected)
                Thread.sleep(100)
            assertEquals(expected, BroVoiceService.status.value)
        }
        fun transcript(words: String) {
            instrumentation.runOnMainSync { BroVoiceService.active!!.acceptTranscript(words) }
        }
        try {
            instrumentation.runOnMainSync {
                context.startForegroundService(android.content.Intent(context, BroVoiceService::class.java))
            }
            waitFor("Listening for Bro…")
            transcript("Bro")
            waitFor("Ready for your next command")
            transcript("check battery")
            waitFor("Ready for your next command")
            transcript("what time it is")
            waitFor("Ready for your next command")
            transcript("Bro, today's date")
            waitFor("Ready for your next command")
            // Five seconds of silence returns to quiet wake without switching activation off.
            waitFor("Listening for Bro…")
            assertTrue(BroVoiceService.enabled.value)
            transcript("what time is it")
            waitFor("Listening for Bro…")
            // Test the actual Room results produced through the service command path.
            val app = context.applicationContext as MateApp
            val thread = BroVoiceService.active!!.thread
            val db = app.store.openHelper.readableDatabase
            db.query("SELECT task, completed FROM exchanges WHERE threadId = ?", arrayOf(thread)).use { rows ->
                val tasks = mutableListOf<String>()
                while (rows.moveToNext()) {
                    assertEquals(1, rows.getInt(1))
                    tasks.add(rows.getString(0))
                }
                assertEquals(listOf("Battery status", "Local time", "Today's date"), tasks)
            }
            app.store.openHelper.writableDatabase.execSQL("DELETE FROM exchanges WHERE threadId = ?", arrayOf(thread))
            transcript("Bro")
            waitFor("Ready for your next command")
            val former = BroVoiceService.active!!
            transcript("go to sleep")
            waitFor("Sleeping · Voice activation off")
            assertFalse(BroVoiceService.enabled.value)
            assertFalse(app.preferences.lastActivationState)
            instrumentation.runOnMainSync { former.acceptTranscript("Hey Mate") }
            Thread.sleep(2000)
            assertNull(BroVoiceService.active)
            assertEquals("Sleeping · Voice activation off", BroVoiceService.status.value)
            instrumentation.runOnMainSync { context.startForegroundService(android.content.Intent(context,BroVoiceService::class.java)) }
            waitFor("Listening for Bro…")
            assertTrue(app.preferences.lastActivationState)
        } finally {
            instrumentation.runOnMainSync {
                context.stopService(android.content.Intent(context, BroVoiceService::class.java))
            }
        }
    }
    fun testEmbeddedMaleVoicePlaybackAndCancellation() {
        val app = instrumentation.targetContext.applicationContext as MateApp
        val prefs = app.preferences
        val savedEngine = prefs.ttsEngine
        val savedPitch = prefs.pitch
        val savedSpeed = prefs.speed
        fun main(block: () -> Unit) = instrumentation.runOnMainSync(block)
        try {
            main {
                prefs.ttsEngine = "sherpa"
                app.speaker.changeEngine()
            }
            val end = android.os.SystemClock.elapsedRealtime() + 60000
            while (app.speaker.voices.value != listOf(EmbeddedMateVoice.name) &&
                android.os.SystemClock.elapsedRealtime() < end) Thread.sleep(100)
            assertEquals(listOf(EmbeddedMateVoice.name), app.speaker.voices.value)
            for ((speed, pitch) in listOf(1f to 1f, .90f to 1.10f)) {
                val finished = CountDownLatch(1)
                main {
                    prefs.speed = speed
                    prefs.pitch = pitch
                    app.speaker.say("On your command sir. Battery is ninety four percent.") { finished.countDown() }
                    assertTrue(app.speaker.speaking.value)
                }
                assertTrue("Embedded voice playback did not finish", finished.await(30, TimeUnit.SECONDS))
                main {
                    assertTrue("Unexpected Android voice fallback", app.speaker.embeddedActive)
                    assertFalse(app.speaker.speaking.value)
                }
            }
            val cancelled = AtomicInteger(0)
            main {
                app.speaker.say("This speech will be cancelled. ".repeat(25)) { cancelled.incrementAndGet() }
            }
            Thread.sleep(500)
            main {
                assertTrue(app.speaker.speaking.value)
                app.speaker.stop()
                assertFalse(app.speaker.speaking.value)
            }
            val followUp = CountDownLatch(1)
            main { app.speaker.say("The time is now.") { followUp.countDown() } }
            assertTrue("A replacement utterance did not finish", followUp.await(25, TimeUnit.SECONDS))
            main { assertTrue(app.speaker.embeddedActive) }
            assertEquals("Cancelled speech delivered a completion", 0, cancelled.get())
        } finally {
            main {
                app.speaker.stop()
                prefs.speed = savedSpeed
                prefs.pitch = savedPitch
                prefs.ttsEngine = savedEngine
                app.speaker.changeEngine()
            }
        }
    }
}
