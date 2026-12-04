package dev.mate.assistant

import android.app.UiAutomation
import android.content.Intent
import android.os.SystemClock
import android.test.InstrumentationTestCase
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.flow.first

@Suppress("DEPRECATION")
class AcousticVoiceTest : InstrumentationTestCase() {
    fun testAndroidOnDeviceRecognitionSupport() {
        if (android.os.Build.VERSION.SDK_INT < 33) return
        val context = instrumentation.targetContext
        assertTrue(android.speech.SpeechRecognizer.isOnDeviceRecognitionAvailable(context))
        val completed = java.util.concurrent.CountDownLatch(1)
        lateinit var recognizer: android.speech.SpeechRecognizer
        var installed = emptyList<String>()
        var supportError = 0
        instrumentation.runOnMainSync {
            recognizer = android.speech.SpeechRecognizer.createOnDeviceSpeechRecognizer(context)
            val request = Intent(android.speech.RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
                .putExtra(android.speech.RecognizerIntent.EXTRA_LANGUAGE_MODEL, android.speech.RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            recognizer.checkRecognitionSupport(request, context.mainExecutor, object : android.speech.RecognitionSupportCallback {
                override fun onSupportResult(support: android.speech.RecognitionSupport) {
                    installed = support.installedOnDeviceLanguages
                    Log.i("MateLive", "Installed on-device speech languages: $installed")
                    completed.countDown()
                }
                override fun onError(error: Int) {
                    supportError = error
                    completed.countDown()
                }
            })
        }
        try {
            assertTrue("Android speech support check did not finish", completed.await(20, java.util.concurrent.TimeUnit.SECONDS))
            assertEquals("Android speech support check failed", 0, supportError)
            assertTrue("No English on-device model is installed", installed.any { it.startsWith("en", true) })
        } finally {
            instrumentation.runOnMainSync { recognizer.destroy() }
        }
    }

    fun testAndroidOnDeviceCommandMicrophoneReady() {
        if (android.os.Build.VERSION.SDK_INT < 31) return
        val context = instrumentation.targetContext
        instrumentation.startActivitySync(Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        val session = VoiceSession(context)
        val completed = java.util.concurrent.CountDownLatch(1)
        var failed: String? = null
        instrumentation.runOnMainSync {
            session.start({}, { reason, code -> failed = "$code $reason"; completed.countDown() },
                { completed.countDown() }, {}, timeoutMs = 5000)
        }
        try {
            assertTrue("Android on-device microphone did not become ready", completed.await(15, java.util.concurrent.TimeUnit.SECONDS))
            assertNull(failed)
        } finally {
            instrumentation.runOnMainSync { session.stop() }
        }
    }

    fun testThreeSpokenCommandsFromLaptop() {
        val context = instrumentation.targetContext
        instrumentation.startActivitySync(android.content.Intent(context, MainActivity::class.java)
            .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK or android.content.Intent.FLAG_ACTIVITY_CLEAR_TASK))
        try {
            instrumentation.runOnMainSync {
                context.startForegroundService(android.content.Intent(context, BroVoiceService::class.java))
            }
            val limit = android.os.SystemClock.elapsedRealtime() + 90000
            var count = 0
            while (android.os.SystemClock.elapsedRealtime() < limit) {
                val thread = BroVoiceService.active?.thread
                val rows = runBlocking { (context.applicationContext as MateApp).store.exchanges().observe().first() }
                count = rows.count { it.threadId == thread && it.completed && it.task in listOf("Battery status", "Local time") }
                if (count >= 2 && BroVoiceService.status.value == "Ready for your next command") break
                Thread.sleep(200)
            }
            assertEquals("Expected battery and time results from real microphone input", 2, count)
        } finally {
            instrumentation.runOnMainSync { context.stopService(android.content.Intent(context, BroVoiceService::class.java)) }
        }
    }

    fun testSpokenInterruptionDuringPlayback() {
        val context = instrumentation.targetContext
        val app = context.applicationContext as MateApp
        instrumentation.getUiAutomation(UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES)
        instrumentation.startActivitySync(Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        val service = Intent(context, BroVoiceService::class.java)
        fun await(seconds: Int, predicate: () -> Boolean): Boolean {
            val deadline = SystemClock.elapsedRealtime() + seconds * 1000L
            while (SystemClock.elapsedRealtime() < deadline) {
                if (predicate()) return true
                Thread.sleep(100)
            }
            return false
        }
        try {
            instrumentation.runOnMainSync { context.startForegroundService(service) }
            assertTrue("Wake listener or accessibility was unavailable", await(35) {
                BroVoiceService.status.value == "Listening for Bro…" && MateControls.active != null
            })
            instrumentation.context.startActivity(Intent().setClassName("dev.mate.assistant.test",
                "dev.mate.assistant.ControlFixtureActivity").putExtra("phase05", true)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK))
            assertTrue("Reading fixture did not open", await(8) {
                runBlocking(Dispatchers.Main) { MateControls.active?.currentPackage() == "dev.mate.assistant.test" }
            })
            instrumentation.runOnMainSync {
                val passage = List(24) { index ->
                    "Paragraph ${index + 1}. The tide was coming in. The clouds moved slowly across the sky. Along the coast the sea was calm."
                }
                app.reader.prepare(MateControls.active!!, passage, "Reading the passage.")
                app.speak("Reading the passage.")
            }
            assertTrue("Continuous speech did not start", await(30) { app.speaker.speaking.value })
            Log.i("MateLive", "Barge-in fixture armed")
            assertTrue("No acoustic wake interruption was recognized", await(70) {
                BroVoiceService.status.value == "Yes sir"
            })
            assertTrue("Spoken interruption did not open WhatsApp", await(25) {
                runBlocking(Dispatchers.Main) { !app.reader.running && MateControls.active?.currentPackage() == "com.whatsapp" }
            })
        } finally {
            instrumentation.runOnMainSync {
                app.reader.stop()
                app.speaker.stop()
                context.stopService(service)
            }
        }
    }
}
