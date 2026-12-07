package dev.mate.assistant

import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import kotlinx.coroutines.flow.MutableStateFlow

internal data class Transcript(val status: String = "", val heard: String = "", val action: String = "")

/** Session-only speech state. Raw speech is never sent to the diagnostics or history. */
internal class VoiceDiagnostics(private val app: MateApp) {
    val transcript = MutableStateFlow(Transcript())
    val stages = MutableStateFlow<List<String>>(emptyList())
    private var final = ""
    private var failure = ""
    val previousTranscript get() = if (app.preferences.privacyMode) "" else final
    val previousFailure get() = failure
    fun finalTranscript(text: String) { if (!app.preferences.privacyMode) final = text.take(600) }
    fun clearTranscript() { final = ""; transcript.value = Transcript() }
    fun clearPrivateState() { clearTranscript(); failure = ""; stages.value = emptyList() }
    fun fail(message: String) { failure = message.take(180) }
    var enabled
        get() = app.preferences.voiceDiagnostics
        set(value) {
            app.preferences.voiceDiagnostics = value
            if (!value) stages.value = emptyList()
        }
    fun note(stage: String) {
        if (enabled && !app.preferences.privacyMode && (app.applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE) != 0)
            stages.value = (stages.value + stage).takeLast(18)
    }
    fun display(status: String, heard: String? = null, action: String? = null) {
        val previous = transcript.value
        transcript.value = if (app.preferences.privacyMode) Transcript(status) else
            Transcript(status, heard ?: previous.heard, action ?: previous.action)
    }
}

internal class AssistantPanel(private val service: MateControls) {
    private val app get() = service.application as MateApp
    private val windows = service.getSystemService(WindowManager::class.java)
    private var choice: View? = null
    private var quick: View? = null
    private var voice: LinearLayout? = null
    private var voiceHeader: TextView? = null
    private var voiceBody: TextView? = null
    private var voiceScroll: ScrollView? = null
    private var dismissed = false
    private var voiceIsCompact = false
    private var collapsed = false
    private var scrollingByTouch = false
    private val navy = Color.rgb(13, 26, 44)
    private val ink = Color.rgb(236, 246, 255)
    private val muted = Color.rgb(167, 192, 213)
    private val cyan = Color.rgb(116, 226, 240)

    private fun dp(size: Int) = (size * service.resources.displayMetrics.density).toInt()
    private fun surface(color: Int, radius: Int) = GradientDrawable().apply {
        setColor(color)
        cornerRadius = dp(radius).toFloat()
    }
    private fun column() = LinearLayout(service).apply {
        orientation = LinearLayout.VERTICAL
        background = surface(navy, 20)
        elevation = dp(8).toFloat()
        setPadding(dp(16), dp(12), dp(16), dp(12))
    }
    private fun label(value: String, size: Float, color: Int, bold: Boolean = false) = TextView(service).apply {
        text = value
        textSize = size
        setTextColor(color)
        if (bold) setTypeface(typeface, Typeface.BOLD)
    }
    private fun button(value: String, action: () -> Unit) = Button(service).apply {
        text = value
        isAllCaps = false
        textSize = 14f
        setTextColor(ink)
        minHeight = dp(48)
        minimumHeight = dp(48)
        backgroundTintList = ColorStateList.valueOf(Color.rgb(33, 54, 75))
        setOnClickListener { action() }
    }
    private fun attach(view: View, gravity: Int, touchable: Boolean = true) {
        val displayWidth = service.resources.displayMetrics.widthPixels
        val width = (displayWidth - dp(24)).coerceAtMost(dp(520))
        val params = WindowManager.LayoutParams(width, -2, WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                (if (touchable) 0 else WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE),
            PixelFormat.TRANSLUCENT).apply {
            this.gravity = gravity or Gravity.CENTER_HORIZONTAL
            y = dp(10)
        }
        windows.addView(view, params)
    }
    private fun remove(view: View?) { if (view != null) runCatching { windows.removeView(view) } }
    fun closeChoice() { remove(choice); choice = null }
    private fun closeQuick() { remove(quick); quick = null }

    fun choose(title: String, labels: List<String>, selected: (Int) -> Unit) {
        closeChoice()
        closeQuick()
        val sheet = column()
        sheet.addView(label(title, 18f, cyan, true))
        val scroller = ScrollView(service)
        val options = LinearLayout(service).apply { orientation = LinearLayout.VERTICAL }
        labels.forEachIndexed { index, name ->
            options.addView(button("${index + 1}   $name") { closeChoice(); selected(index) })
        }
        scroller.addView(options)
        val maximum = (service.resources.displayMetrics.heightPixels * .36f).toInt()
        sheet.addView(scroller, LinearLayout.LayoutParams(-1, (labels.size * dp(54)).coerceAtMost(maximum)))
        sheet.addView(button("Dismiss") { closeChoice(); app.orchestrator.cancel() })
        attach(sheet, Gravity.BOTTOM)
        choice = sheet
    }

    fun showQuick() {
        if (quick != null) { closeQuick(); return }
        closeChoice()
        val sheet = column()
        sheet.addView(label("MATE  /  QUICK CONTROLS", 17f, cyan, true))
        val list = LinearLayout(service).apply { orientation = LinearLayout.VERTICAL }
        fun item(name: String, action: () -> Unit) { list.addView(button(name) { closeQuick(); action() }) }
        fun open(settings: Boolean = false) {
            service.startActivity(Intent(service, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                .putExtra("mate_settings", settings))
        }
        val voiceService = BroVoiceService.active
        if (voiceService != null) {
            item("Start listening") { voiceService.listenNow() }
            item("Rest microphone") { voiceService.restMicrophone() }
        } else item("Voice setup in Mate") { open() }
        item("Show names") { service.runPanelCommand("show names") }
        item("Show buttons") { service.runPanelCommand("show buttons") }
        item("Read screen") { service.runPanelCommand("read it") }
        item("Screen Explorer") { service.runPanelCommand("screen explorer") }
        if (app.speaker.speaking.value || app.orchestrator.reading) item("Stop current task") { app.orchestrator.cancel() }
        if (voiceService != null) item("Go to sleep") { voiceService.sleepAfterReply() }
        item("Open Mate") { open() }
        item("Mate preferences") { open(true) }
        item("Close") {}
        val scroll = ScrollView(service).apply { addView(list) }
        val maximum = (service.resources.displayMetrics.heightPixels * .60f).toInt()
        sheet.addView(scroll, LinearLayout.LayoutParams(-1, (list.childCount * dp(48)).coerceAtMost(maximum)))
        attach(sheet, Gravity.BOTTOM)
        quick = sheet
    }

    fun showTranscript(state: Transcript) {
        val compact = !app.preferences.showFloatingTranscript || app.preferences.privacyMode
        if (state.status.isBlank() || (compact && state.status != "Listening")) { clearTranscript(); return }
        if (voice != null && voiceIsCompact != compact) clearTranscript()
        if (compact) {
            if (voice == null) {
                val sheet = column()
                val title = label("●  MATE  ·  Listening", 13f, cyan, true)
                sheet.addView(title)
                attach(sheet, Gravity.TOP, touchable = false)
                voice = sheet
                voiceIsCompact = true
            }
            return
        }
        voiceIsCompact = false
        if (state.status == "Listening" && state.heard.isBlank()) dismissed = false
        if (dismissed) return
        if (voice == null) {
            val sheet = column()
            val row = LinearLayout(service).apply { gravity = Gravity.CENTER_VERTICAL }
            val title = label("", 14f, cyan, true)
            row.addView(title, LinearLayout.LayoutParams(0, -2, 1f))
            lateinit var collapseButton: Button
            collapseButton = button("Collapse") {
                collapsed = !collapsed
                voiceScroll?.visibility = if (collapsed) View.GONE else View.VISIBLE
                collapseButton.text = if (collapsed) "Expand" else "Collapse"
            }
            row.addView(collapseButton)
            row.addView(button("Hide") { dismissed = true; clearTranscript() })
            sheet.addView(row)
            val body = label("", 16f, ink)
            val maxHeight = (service.resources.displayMetrics.heightPixels * .24f).toInt()
            val scroll = object : ScrollView(service) {
                override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
                    super.onMeasure(widthMeasureSpec, MeasureSpec.makeMeasureSpec(maxHeight, MeasureSpec.AT_MOST))
                }

                override fun dispatchTouchEvent(event: android.view.MotionEvent): Boolean {
                    val action = event.actionMasked
                    scrollingByTouch = action != android.view.MotionEvent.ACTION_UP &&
                        action != android.view.MotionEvent.ACTION_CANCEL
                    return super.dispatchTouchEvent(event)
                }
            }.apply {
                addView(body)
                isFillViewport = false
            }
            sheet.addView(scroll, LinearLayout.LayoutParams(-1, -2))
            attach(sheet, Gravity.TOP)
            voice = sheet
            voiceHeader = title
            voiceBody = body
            voiceScroll = scroll
        }
        voiceHeader?.text = "●  MATE  ·  ${state.status}"
        val follow = !scrollingByTouch && voiceScroll?.canScrollVertically(1) != true
        voiceBody?.text = listOf(state.heard, state.action).filter(String::isNotBlank).joinToString("\n\n")
        if (follow) voiceScroll?.post { voiceScroll?.fullScroll(View.FOCUS_DOWN) }
    }

    fun clearTranscript() {
        remove(voice)
        voice = null
        voiceHeader = null
        voiceBody = null
        voiceScroll = null
        collapsed = false
        scrollingByTouch = false
    }
    fun dismissTemporary() { closeChoice(); closeQuick(); clearTranscript() }
    fun destroy() = dismissTemporary()
}
