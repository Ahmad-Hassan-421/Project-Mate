package dev.mate.assistant

import android.graphics.*
import android.view.*
import android.widget.*
import android.app.AlertDialog
import dev.mate.commands.Reply
import kotlinx.coroutines.*

/** One non-touchable badge surface plus an optional small, touchable Explorer entry/panel. */
internal class NumberedActionOverlay(private val service: MateControls, private val explorer: ScreenExplorerController) {
    private val manager = service.getSystemService(WindowManager::class.java)
    private val scope = CoroutineScope(SupervisorJob()+Dispatchers.Main.immediate)
    private var badges: BadgeView? = null
    private var names: BadgeView? = null
    private var entry: Button? = null
    private var panel: LinearLayout? = null
    private var panelBody: LinearLayout? = null
    private var panelFingerprint = ""
    private val app get() = service.application as MateApp
    private fun dp(value: Int) = (value*service.resources.displayMetrics.density).toInt()
    private fun parameters(width: Int, height: Int, touchable: Boolean) = WindowManager.LayoutParams(
        width,height,WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
            if(touchable) 0 else WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE,
        PixelFormat.TRANSLUCENT).apply { gravity=Gravity.TOP or Gravity.START }
    private fun remove(view: View?) { if(view!=null) runCatching { manager.removeView(view) } }
    fun entry(enabled: Boolean) {
        if(!enabled) { remove(entry); entry=null; return }
        if(entry!=null) return
        val button=Button(service).apply {
            text="Explore"; textSize=12f; contentDescription="Mate Screen Explorer"
            setTextColor(Color.WHITE); setBackgroundColor(Color.rgb(16,57,75))
            setOnClickListener { runCatching { openPanel(explorer.understanding.capture(true)) }.onFailure { Toast.makeText(service,it.message,Toast.LENGTH_SHORT).show() } }
            setOnLongClickListener { app.preferences.floatingExplorer = false; entry(false); true }
        }
        val p=parameters(dp(86),dp(46),true).apply {
            gravity=Gravity.BOTTOM or Gravity.END; x=dp(8); y=dp(80)
        }
        runCatching { manager.addView(button,p); entry=button }
    }
    fun showBadges(screen: ScreenSnapshot) {
        val view=badges ?: BadgeView(false).also { candidate ->
            val p=parameters(-1,-1,false).apply { flags=flags or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN }
            manager.addView(candidate,p)
            badges=candidate
        }
        val actionable = screen.elements.filter { it.actionable }
        view.elements = actionable
        view.numberIndices = actionable.mapIndexed { index, element -> element.id to (index + 1) }.toMap()
        view.visibility=View.VISIBLE; view.invalidate()
    }
    fun showNames(screen: ScreenSnapshot) {
        val view = names ?: BadgeView(true).also { candidate ->
            val p = parameters(-1, -1, false).apply { flags = flags or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN }
            manager.addView(candidate, p)
            names = candidate
        }
        val actionable = screen.elements.filter { it.actionable }
        view.numberIndices = actionable.mapIndexed { index, element -> element.id to (index + 1) }.toMap()
        view.elements = actionable.filter { it.displayName != null && !it.editable }
        view.visibility = View.VISIBLE
        view.invalidate()
    }
    fun hideNames() { remove(names); names = null }
    fun suspendBadges() { badges?.visibility=View.INVISIBLE }
    fun hideBadges() { remove(badges); badges=null }
    private fun button(parent: LinearLayout, text: String, block: ()->Unit): Button {
        return Button(service).apply { this.text=text; isAllCaps=false; textSize=13f; setOnClickListener { block() }; parent.addView(this) }
    }
    fun openPanel(screen: ScreenSnapshot) {
        closePanel()
        val layout=LinearLayout(service).apply { orientation=LinearLayout.VERTICAL; setPadding(dp(12),dp(8),dp(12),dp(8)); setBackgroundColor(Color.rgb(9,21,36)) }
        val heading=TextView(service).apply { text="MATE Screen Explorer"; textSize=19f; setTextColor(Color.rgb(113,219,237)) }
        layout.addView(heading)
        val toolbar=LinearLayout(service)
        button(toolbar,"Refresh") { runCatching { updatePanel(explorer.understanding.capture(true),true) } }
        button(toolbar,"Read") { runCatching { app.speak(explorer.describe("read").body) } }
        button(toolbar,"Numbers") { runCatching { explorer.show() } }
        button(toolbar,"Names") { runCatching { explorer.describe("names") } }
        layout.addView(toolbar)
        val scroll=ScrollView(service)
        val body=LinearLayout(service).apply { orientation=LinearLayout.VERTICAL }
        scroll.addView(body); layout.addView(scroll,LinearLayout.LayoutParams(-1,0,1f))
        val fuzzy=CheckBox(service).apply { text="Fuzzy matching"; setTextColor(Color.WHITE); isChecked=app.preferences.fuzzyEnabled; setOnCheckedChangeListener { _,value -> app.preferences.fuzzyEnabled=value } }
        layout.addView(fuzzy)
        val value=TextView(service).apply { setTextColor(Color.WHITE); text="Match threshold · ${(app.preferences.matchThreshold*100).toInt()}%" }
        layout.addView(value)
        layout.addView(SeekBar(service).apply {
            max=25; progress=((app.preferences.matchThreshold-.75f)*100).toInt()
            setOnSeekBarChangeListener(object: SeekBar.OnSeekBarChangeListener {
                override fun onStartTrackingTouch(bar: SeekBar?) {}
                override fun onStopTrackingTouch(bar: SeekBar?) {}
                override fun onProgressChanged(bar: SeekBar?,progress: Int,user: Boolean) { if(user) { app.preferences.matchThreshold=.75f+progress/100f; value.text="Match threshold · ${75+progress}%" } }
            })
        })
        val footer=LinearLayout(service)
        button(footer,"Hide numbers") { explorer.hide() }
        button(footer,"Close") { closePanel() }
        layout.addView(footer)
        val p=parameters((service.resources.displayMetrics.widthPixels*.94).toInt(),(service.resources.displayMetrics.heightPixels*.70).toInt(),true).apply { x=dp(8); y=dp(70) }
        manager.addView(layout,p)
        panel=layout; panelBody=body; panelFingerprint=""; updatePanel(screen,true)
    }
    fun updatePanel(screen: ScreenSnapshot,force: Boolean=false) {
        val body=panelBody ?: return
        if(!force && panelFingerprint==screen.fingerprint) return
        panelFingerprint=screen.fingerprint; body.removeAllViews()
        body.addView(TextView(service).apply { text="${screen.appName} · ${screen.status}\n"+explorer.understanding.suggestions(screen).joinToString(" · "); setTextColor(Color.WHITE) })
        screen.elements.filter { it.actionable }.forEachIndexed { i,e ->
            val accepted=if(e.displayName==null) "Say show buttons, then tap ${i+1}" else "Say select ${e.name}"
            val item=button(body,"${i+1}. ${e.name} · ${e.role}\n$accepted\n${e.aliases.joinToString(" / ")}") {
                closePanel()
                scope.launch {
                    val fresh=runCatching { explorer.understanding.capture(true) }.getOrNull()
                    if(fresh?.fingerprint!=screen.fingerprint) app.speak("The screen changed. Refresh Screen Explorer.")
                    else if(explorer.bind(screen)) {
                        // A panel item is bound to this exact snapshot, including unlabeled controls.
                        val result=app.orchestrator.run(service,"screen-explorer", "tap number ${i+1}")
                        app.speak(result)
                    }
                }
            }
            item.setOnLongClickListener { aliasDialog(e); true }
        }
        if(explorer.recent.value.isNotEmpty()) body.addView(TextView(service).apply { text="Recent actions\n"+explorer.recent.value.joinToString("\n"); setTextColor(Color.LTGRAY) })
    }
    fun closePanel() { remove(panel); panel=null; panelBody=null; panelFingerprint="" }
    private fun aliasDialog(element: ScreenElement) {
        val editor=EditText(service).apply { hint="Your spoken name for this control"; setSingleLine(true) }
        val dialog=AlertDialog.Builder(service).setTitle("Alias for ${element.name}").setView(editor)
            .setNeutralButton("Remove aliases") { _,_ -> ScreenElementAliasResolver(service).remove(element); explorer.understanding.invalidate() }
            .setNegativeButton("Cancel",null).setPositiveButton("Save") { _,_ ->
                val saved=ScreenElementAliasResolver(service).save(element,editor.text.toString())
                Toast.makeText(service,if(saved) "Alias saved for this app version and exact control." else "This control has no stable identity for an alias.",Toast.LENGTH_LONG).show()
                explorer.understanding.invalidate()
            }.create()
        dialog.window?.setType(WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY)
        dialog.show()
    }
    fun configurationChanged() { hideBadges(); hideNames(); closePanel(); val enabled=entry!=null; entry(false); entry(enabled) }
    fun destroy() { hideBadges(); hideNames(); closePanel(); entry(false); scope.cancel() }
    private inner class BadgeView(private val labels: Boolean): View(service) {
        var elements=emptyList<ScreenElement>()
        var numberIndices=emptyMap<String, Int>()
        private val background=Paint(Paint.ANTI_ALIAS_FLAG).apply { color=Color.rgb(12,33,52) }
        private val textPaint=Paint(Paint.ANTI_ALIAS_FLAG).apply { color=Color.WHITE; textSize=dp(14).toFloat(); typeface=Typeface.DEFAULT_BOLD; textAlign=Paint.Align.CENTER }
        private val ellipsizePaint=android.text.TextPaint(textPaint)
        private val outline=Paint(Paint.ANTI_ALIAS_FLAG).apply { color=Color.rgb(113,219,237); style=Paint.Style.STROKE; strokeWidth=dp(1).toFloat() }
        private val location = IntArray(2)
        private val safe = RectF()
        private val bounds = RectF()
        init { importantForAccessibility=IMPORTANT_FOR_ACCESSIBILITY_NO; setWillNotDraw(false) }
        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            getLocationOnScreen(location)
            safe.set(0f, 0f, width.toFloat(), height.toFloat())
            if (android.os.Build.VERSION.SDK_INT >= 30) rootWindowInsets?.let { inset ->
                val edges = inset.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout() or WindowInsets.Type.ime())
                safe.set(edges.left.toFloat(), edges.top.toFloat(), (width - edges.right).toFloat(), (height - edges.bottom).toFloat())
            }
            val resolver = OverlayAnchorResolver(safe, dp(3).toFloat())
            val duplicates = if (labels) elements.groupingBy { it.name }.eachCount() else emptyMap()
            var omitted = 0
            elements.forEachIndexed { i,e ->
                val num = numberIndices[e.id] ?: (i + 1)
                val raw = if (!labels) num.toString() else if (duplicates.getValue(e.name) > 1) "${e.name} · $num" else e.name
                val text = android.text.TextUtils.ellipsize(raw, ellipsizePaint, dp(126).toFloat(),
                    android.text.TextUtils.TruncateAt.END).toString()
                val w = (textPaint.measureText(text) + dp(12)).coerceAtLeast(dp(22).toFloat())
                val h = dp(if (labels) 24 else 21).toFloat()
                bounds.set(e.bounds)
                bounds.offset(-location[0].toFloat(), -location[1].toFloat())
                val box = resolver.place(bounds, w, h)
                if (box == null) omitted++ else drawBadge(canvas, box, text)
            }
            if (labels && omitted > 0) {
                val text = "$omitted more · Screen Explorer"
                val width = textPaint.measureText(text) + dp(12)
                bounds.set(safe.left, safe.bottom - dp(40), safe.left + width, safe.bottom - dp(18))
                resolver.place(bounds, width, dp(22).toFloat())?.let { drawBadge(canvas, it, text) }
            }
        }

        private fun drawBadge(canvas: Canvas, box: RectF, text: String) {
            val radius = dp(if (labels) 12 else 6).toFloat()
            canvas.drawRoundRect(box, radius, radius, background)
            canvas.drawRoundRect(box, radius, radius, outline)
            canvas.drawText(text, box.centerX(), box.centerY() - (textPaint.ascent() + textPaint.descent()) / 2, textPaint)
        }
    }
}
