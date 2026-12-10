package dev.mate.assistant

import android.accessibilityservice.*
import android.accessibilityservice.AccessibilityService.*
import android.app.AlertDialog
import android.app.KeyguardManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Bitmap
import android.graphics.Path
import android.graphics.Rect
import android.os.Build
import android.os.SystemClock
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.Toast
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import dev.mate.commands.PhoneAction
import dev.mate.commands.ExecutionOutcome
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.collect
import java.lang.ref.WeakReference
import java.util.ArrayDeque
import kotlin.coroutines.resume

class MateControls : AccessibilityService() {
    companion object {
        @Volatile private var activeService: WeakReference<MateControls>? = null
        val active: MateControls? get() = activeService?.get()
    }
    private data class Request(
        val id: String, val action: PhoneAction, val expires: Long,
        val workflowId: String?, val workflowNodeId: String?
    )
    private var pending: Request? = null
    private var dialog: AlertDialog? = null
    private var revision = 0L
    internal val screenRevision get() = revision
    internal data class AxisScroll(val pkg: String, val window: Int, val revision: Long, val x: Int, val y: Int)
    internal var lastAxisScroll: AxisScroll? = null
        private set
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    internal val explorer by lazy { ScreenExplorerController(this) }
    private var scanJob: Job? = null
    private var bannedCheckAt = 0L
    private var lastRuleCheckPkg = ""
    private var lastRuleCheckAt = 0L
    private var executionView: android.view.View? = null
    private var unlockReceiver: BroadcastReceiver? = null
    private var confirmation: kotlinx.coroutines.CancellableContinuation<Boolean>? = null
    private var confirmDialog: AlertDialog? = null
    private val lazyReader = lazy { TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS) }
    private val reader by lazyReader
    internal val assistantPanel by lazy { AssistantPanel(this) }
    internal val contextualTasks by lazy { ContextualTasks(this) }
    private val panelThread = java.util.UUID.randomUUID().toString()
    internal fun runPanelCommand(command: String) {
        val app = application as MateApp
        scope.launch {
            val reply = app.orchestrator.run(this@MateControls, panelThread, command)
            app.speak(reply, conversationThread = panelThread)
        }
    }
    private val button = object : AccessibilityButtonController.AccessibilityButtonCallback() {
        override fun onClicked(controller: AccessibilityButtonController) { review() }
    }
    override fun onServiceConnected() {
        activeService = WeakReference(this)
        scope.launch {
            (application as MateApp).diagnostics.transcript.collect { transcript ->
                runCatching { assistantPanel.showTranscript(transcript) }
            }
        }
        accessibilityButtonController.registerAccessibilityButtonCallback(button)
        explorer.overlay.entry((application as MateApp).preferences.floatingExplorer)
        registerUnlockReceiver()
        scope.launch {
            val app = application as MateApp
            if (getSystemService(KeyguardManager::class.java)?.isDeviceLocked == false) {
                ReminderScheduler.resumeDueChains(app)
                app.orchestrator.resumePendingDagGraphs(app)
            }
        }
    }

    private fun registerUnlockReceiver() {
        if (unlockReceiver != null) return
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context?, intent: Intent?) {
                if (intent?.action == Intent.ACTION_USER_PRESENT) {
                    (application as MateApp).triggerBus.onUnlockOrScreenOn()
                }
            }
        }
        androidx.core.content.ContextCompat.registerReceiver(
            this,
            receiver,
            IntentFilter(Intent.ACTION_USER_PRESENT),
            androidx.core.content.ContextCompat.RECEIVER_NOT_EXPORTED
        )
        unlockReceiver = receiver
    }
    override fun onAccessibilityEvent(event: AccessibilityEvent) {
        val pkg = event.packageName?.toString().orEmpty()
        val now = SystemClock.elapsedRealtime()
        val isCallOverlayPkg = pkg in setOf("com.whatsapp", "com.whatsapp.w4b", "com.android.dialer", "com.google.android.dialer", "com.android.incallui", "com.android.server.telecom")
        if (pkg.isNotBlank() && pkg != packageName && pkg != "com.android.systemui" && !isCallOverlayPkg && event.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) {
            if (ReminderScheduler.hasWaitingChains && getSystemService(KeyguardManager::class.java)?.isDeviceLocked == false) {
                scope.launch { ReminderScheduler.resumeDueChains(application as MateApp) }
            }
            if (pkg != lastRuleCheckPkg || now - lastRuleCheckAt >= 2000L) {
                lastRuleCheckPkg = pkg
                lastRuleCheckAt = now
                scope.launch { enforceForegroundAppRules(pkg) }
            }
        }
        if (pkg in setOf("com.whatsapp", "com.whatsapp.w4b", "com.android.systemui")) {
            if (now - bannedCheckAt >= 250L) {
                bannedCheckAt = now
                scope.launch { checkBannedWhatsAppCallOverlay(pkg) }
            }
        }
        if (pkg == packageName) {
            scanJob?.cancel()
            explorer.overlay.hideBadges()
            explorer.overlay.hideNames()
            return
        }
        revision++
        if (android.os.Build.VERSION.SDK_INT >= 28 && event.eventType == AccessibilityEvent.TYPE_VIEW_SCROLLED) {
            val x = event.scrollDeltaX
            val y = event.scrollDeltaY
            if (x != 0 || y != 0)
                lastAxisScroll = AxisScroll(event.packageName?.toString().orEmpty(), event.windowId, revision, x, y)
        }
        explorer.changed()
        scanJob?.cancel()
        scanJob=scope.launch { delay(250); explorer.refreshed(explorer.understanding.refreshQuietly()) }
    }
    private suspend fun enforceForegroundAppRules(pkg: String) {
        val app = application as? MateApp ?: return
        val now = System.currentTimeMillis()
        val rules = app.tasksStore.tasks().activeAutomationRules()
        for (rule in rules) {
            if (rule.ruleKind == "APP_BLOCK" && rule.appPackage.equals(pkg, true)) {
                if (rule.untilMs in 1L..now) {
                    app.tasksStore.tasks().deleteAutomationRule(rule.id)
                } else {
                    performGlobalAction(GLOBAL_ACTION_HOME)
                    showExecution("${rule.target} is blocked until ${ReminderScheduler.formatTrigger(rule.untilMs)}.")
                    return
                }
            } else if (rule.ruleKind == "APP_LOCK" && rule.appPackage.equals(pkg, true)) {
                performGlobalAction(GLOBAL_ACTION_HOME)
                showExecution("${rule.target} is locked in Mate Wellbeing.")
                return
            }
        }
    }

    internal fun runScheduledChainInBackground(chainId: Long) {
        val app = application as MateApp
        scope.launch {
            ReminderScheduler.runChain(app, this@MateControls, chainId)
        }
    }

    internal suspend fun checkBannedWhatsAppCallOverlay(eventPkg: String) {
        if (eventPkg !in setOf("com.whatsapp", "com.whatsapp.w4b")) return
        val app = application as MateApp
        if (!app.preferences.quietGuardEnabled(QuietGuardControl.WHATSAPP)) return
        val listener = MateNotificationListener.active ?: return
        val root = rootInActiveWindow ?: return
        if (root.packageName?.toString() != eventPkg || !allowed(root)) return
        val visible = nodes(root).filter { it.isVisibleToUser }
        fun labels(node: AccessibilityNodeInfo) = listOfNotNull(node.text?.toString(), node.contentDescription?.toString())
        val texts = visible.flatMap(::labels).distinct()
        if (texts.none { it.trim().lowercase(java.util.Locale.ROOT) in MateNotificationListener.incomingCallLabels }) return
        val review = listener.whatsappCallForScreen(eventPkg, texts) ?: return
        val decline = visible.mapNotNull { node ->
            if (labels(node).any { it.trim().lowercase(java.util.Locale.ROOT) in setOf("decline", "reject") })
                ScreenElementResolver.actionable(node) else null
        }.distinct().singleOrNull() ?: return
        val latestRoot = rootInActiveWindow ?: return
        if (latestRoot.windowId != root.windowId || latestRoot.packageName?.toString() != eventPkg ||
            !allowed(latestRoot) || listener.whatsappCallForScreen(
                eventPkg, nodes(latestRoot).filter { it.isVisibleToUser }.flatMap(::labels).distinct()
            ) != review || !listener.claimWhatsAppScreenCall(review)) return
        val requested = decline.refresh() && decline.performAction(AccessibilityNodeInfo.ACTION_CLICK)
        val audio = if (requested) BannedCallResponder.suppressVibrationTemporarily(app) else null
        val notice = requested && BannedCallResponder.tryReplyViaWhatsAppNotification(listener, review.person)
        val outcome = if (requested) "Incoming caller matched. Decline requested through screen controls. Outcome unverified."
            else "Incoming caller matched. Screen decline unavailable."
        BannedCallResponder.record(app, "WhatsApp", review.person,
            listOfNotNull(outcome, audio, "WhatsApp notice requested.".takeIf { notice }).joinToString(" "))
    }

    internal fun captureForegroundAppBeforeSchedule(): String? {
        val current = currentPackage().orEmpty()
        return current.takeIf { it.isNotBlank() && it != packageName && scheduledForegroundAvailable() }
    }

    internal fun scheduledForegroundAvailable(): Boolean {
        if (getSystemService(android.os.PowerManager::class.java)?.isInteractive != true) return false
        val audio = getSystemService(android.media.AudioManager::class.java)
        if (audio?.mode in setOf(android.media.AudioManager.MODE_IN_CALL, android.media.AudioManager.MODE_IN_COMMUNICATION)) return false
        val root = rootInActiveWindow ?: return false
        return root.packageName?.toString() == packageName || allowed(root)
    }

    internal suspend fun returnToPreviousApp(targetPkg: String, openedByMission: Set<String>): String? {
        val current = currentPackage() ?: return null
        if (current == targetPkg || current !in openedByMission || !scheduledForegroundAvailable()) return null
        val launch = packageManager.getLaunchIntentForPackage(targetPkg) ?: return null
        val requested = runCatching {
            startActivity(launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT))
        }.isSuccess
        if (!requested) return null
        repeat(5) {
            delay(100)
            if (currentPackage() == targetPkg) return "The previous app is visible again."
        }
        return "Mate requested restoration of the previous app. Its visibility could not be verified."
    }

    override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {
        super.onConfigurationChanged(newConfig)
        assistantPanel.dismissTemporary()
        contextualTasks.clear()
        explorer.hide(); explorer.cancel(); explorer.understanding.invalidate(); explorer.overlay.configurationChanged()
    }
    override fun onInterrupt() { pending?.let { finish(it, "Screen command interrupted.") } }
    override fun onDestroy() {
        pending?.let { request ->
            pending = null
            completeReview(request, "Screen controls disconnected.", ExecutionOutcome.CANCELLED)
        }
        confirmation?.cancel()
        confirmDialog?.dismiss()
        confirmDialog = null
        showExecution(null)
        assistantPanel.destroy()
        explorer.destroy()
        if (active === this) activeService = null
        (application as MateApp).orchestrator.cancel()
        dialog?.dismiss()
        accessibilityButtonController.unregisterAccessibilityButtonCallback(button)
        unlockReceiver?.let { rec -> runCatching { unregisterReceiver(rec) } }
        unlockReceiver = null
        if (lazyReader.isInitialized()) reader.close()
        scope.cancel()
        super.onDestroy()
    }
    internal fun clearPendingReview() {
        pending?.let { finish(it, "Screen review cancelled.", ExecutionOutcome.CANCELLED) }
        confirmation?.cancel()
    }

    fun stage(id: String, action: PhoneAction, workflowId: String? = null, workflowNodeId: String? = null) {
        pending?.let { finish(it, "Replaced by another screen command.", ExecutionOutcome.CANCELLED) }
        val request = Request(id, action, SystemClock.elapsedRealtime() + 90000, workflowId, workflowNodeId)
        pending = request
        scope.launch { delay(90000); if (pending == request) finish(request, "Screen command expired.", ExecutionOutcome.EXPIRED) }
    }
    private fun finish(r: Request, message: String, outcome: ExecutionOutcome = ExecutionOutcome.FAILED) {
        if (pending != r) return
        pending = null
        dialog?.dismiss()
        dialog = null
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
        completeReview(r, message, outcome)
    }

    private fun completeReview(request: Request, message: String, outcome: ExecutionOutcome) {
        (application as MateApp).saveFinalResult(request.id, message, outcome, request.workflowId, request.workflowNodeId)
    }
    internal fun allowed(root: AccessibilityNodeInfo): Boolean {
        val pkg = root.packageName?.toString() ?: return false
        return !getSystemService(KeyguardManager::class.java).isDeviceLocked &&
            pkg != packageName && pkg != "android" && pkg != "com.android.vending" &&
            !pkg.contains("permissioncontroller") && !pkg.contains("packageinstaller") &&
            !pkg.contains("systemui") && !pkg.contains("settings") && !AppAccessPolicy.blocksPackage(pkg) &&
            !nodes(root).any { it.isPassword }
    }
    internal fun nodes(root: AccessibilityNodeInfo): List<AccessibilityNodeInfo> {
        val queue = ArrayDeque<AccessibilityNodeInfo>()
        val found = ArrayList<AccessibilityNodeInfo>()
        queue.add(root)
        while (queue.isNotEmpty() && found.size < 1500) {
            val node = queue.removeFirst()
            found.add(node)
            for (i in 0 until node.childCount) node.getChild(i)?.let(queue::add)
        }
        return found
    }
    internal fun showExecution(text: String?) {
        if (text != null && executionView is android.widget.Button) {
            (executionView as android.widget.Button).text = "$text · Stop"
            return
        }
        val windows = getSystemService(android.view.WindowManager::class.java)
        executionView?.let { runCatching { windows.removeView(it) } }
        executionView = null
        if (text == null) return
        val bar = android.widget.Button(this).apply {
            this.text = "$text · Stop"
            textSize = 12f
            setOnClickListener {
                (application as MateApp).orchestrator.cancel()
                (application as MateApp).speaker.stop()
                BroVoiceService.active?.respond("Stopped.", false)
            }
        }
        val parameters = android.view.WindowManager.LayoutParams(
            (resources.displayMetrics.widthPixels * .8f).toInt(), android.view.WindowManager.LayoutParams.WRAP_CONTENT,
            android.view.WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            android.view.WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or android.view.WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON,
            android.graphics.PixelFormat.TRANSLUCENT).apply {
            gravity = android.view.Gravity.TOP or android.view.Gravity.CENTER_HORIZONTAL
            y = (resources.displayMetrics.density * 28).toInt()
        }
        runCatching { windows.addView(bar, parameters); executionView = bar }
    }
    internal val awaitingConfirmation get() = confirmation?.isActive == true
    internal fun resolveConfirmation(approved: Boolean): Boolean {
        val cont = confirmation ?: return false
        if (!cont.isActive) return false
        val expected = confirmExpectedPackage
        val ok = approved && (expected.isBlank() || currentPackage() == expected)
        confirmDialog?.dismiss()
        confirmDialog = null
        cont.resume(ok)
        return true
    }
    private var confirmExpectedPackage = ""

    internal suspend fun chooseWhatsAppRecipient(requested: String, labels: List<String>): String? =
        kotlinx.coroutines.withTimeoutOrNull(25_000) {
            kotlinx.coroutines.suspendCancellableCoroutine { continuation ->
                val foreground = currentPackage()
                val themed = android.view.ContextThemeWrapper(this@MateControls, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                val dialog = AlertDialog.Builder(themed).setTitle("Choose the WhatsApp contact for “$requested”")
                    .setItems(labels.toTypedArray()) { _, index ->
                        if (continuation.isActive) continuation.resume(labels[index].takeIf { currentPackage() == foreground })
                    }.setNegativeButton("Cancel") { _, _ ->
                        if (continuation.isActive) continuation.resume(null)
                    }.setOnCancelListener { if (continuation.isActive) continuation.resume(null) }.create()
                dialog.window?.setType(WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY)
                dialog.show()
                continuation.invokeOnCancellation { android.os.Handler(mainLooper).post { dialog.dismiss() } }
            }
        }

    internal suspend fun confirm(message: String, expectedPackage: String): Boolean =
        kotlinx.coroutines.suspendCancellableCoroutine { continuation ->
            confirmation?.cancel()
            confirmDialog?.dismiss()
            confirmation = continuation
            confirmExpectedPackage = expectedPackage
            val themed = android.view.ContextThemeWrapper(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
            val confirm = AlertDialog.Builder(themed).setTitle("Confirm action")
                .setMessage(message)
                .setNegativeButton("Cancel") { _, _ ->
                    if (continuation.isActive) continuation.resume(false)
                }.setPositiveButton("Run") { _, _ ->
                    scope.launch {
                        delay(300)
                        if (continuation.isActive) continuation.resume(expectedPackage.isBlank() || currentPackage() == expectedPackage)
                    }
                }.setOnCancelListener { if (continuation.isActive) continuation.resume(false) }.create()
            confirm.window?.setType(WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY)
            confirmDialog = confirm
            confirm.show()
            continuation.invokeOnCancellation {
                val close = {
                    if (confirmDialog === confirm) confirmDialog = null
                    runCatching { confirm.dismiss() }
                    Unit
                }
                if (android.os.Looper.myLooper() == mainLooper) close()
                else android.os.Handler(mainLooper).post { close() }
            }
        }
    internal fun applicationRoot(): AccessibilityNodeInfo? {
        val applications = windows.orEmpty().filter { it.type == android.view.accessibility.AccessibilityWindowInfo.TYPE_APPLICATION }
        val chosen = applications.filter { it.isActive || it.isFocused }.maxByOrNull { it.layer } ?: applications.maxByOrNull { it.layer }
        return chosen?.root ?: rootInActiveWindow
    }
    internal fun currentPackage(): String? = applicationRoot()?.packageName?.toString()
    internal fun review() {
        val r = pending ?: run {
            runCatching { assistantPanel.showQuick() }
                .onFailure { Toast.makeText(this,it.message,Toast.LENGTH_SHORT).show() }
            return
        }
        if ((application as MateApp).preferences.privacyMode) {
            finish(r, "Screen review is disabled in Privacy Mode.")
            return
        }
        if (dialog?.isShowing == true) return
        val root = rootInActiveWindow ?: return finish(r, "No active app window.")
        if (!allowed(root)) return finish(r, "Choose an unlocked, supported app screen.")
        val window = root.windowId
        val pkg = root.packageName.toString()
        val confirm = AlertDialog.Builder(this)
            .setTitle(r.action.label.replaceFirstChar { it.uppercase() })
            .setMessage("Run this action once in $pkg? Mate can inspect this screen locally to find the target.")
            .setNegativeButton("Cancel") { _, _ -> finish(r, "Cancelled.", ExecutionOutcome.CANCELLED) }
            .setPositiveButton("Run") { _, _ ->
                scope.launch {
                    delay(350)
                    val fresh = rootInActiveWindow
                    if (pending != r) return@launch
                    if (fresh == null || fresh.windowId != window || fresh.packageName?.toString() != pkg ||
                        !allowed(fresh) || SystemClock.elapsedRealtime() >= r.expires)
                        finish(r, "The target screen changed. Ask again.")
                    else execute(r, fresh)
                }
            }.setOnCancelListener { finish(r, "Cancelled.", ExecutionOutcome.CANCELLED) }.create()
        confirm.window?.setType(WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY)
        dialog = confirm
        confirm.show()
    }
    private fun execute(r: Request, root: AccessibilityNodeInfo) {
        val items = nodes(root).filter { it.isVisibleToUser }
        val action = r.action
        if (action.verb == "click") {
            val matches = items.filter {
                it.text?.toString()?.equals(action.target, true) == true ||
                    it.contentDescription?.toString()?.equals(action.target, true) == true
            }
            if (matches.size > 1) return finish(r, "More than one item matches that label.")
            if (matches.size == 1) {
                val node = generateSequence(matches.single()) { it.parent }.firstOrNull { it.isClickable && it.isEnabled }
                if (node != null) {
                    val accepted = node.performAction(AccessibilityNodeInfo.ACTION_CLICK)
                    return if (accepted) finish(r, "Click dispatched.", ExecutionOutcome.DISPATCH_UNVERIFIED)
                    else finish(r, "App declined the click.")
                }
            }
            if (Build.VERSION.SDK_INT >= 34) visualClick(r, root)
            else finish(r, "Label unavailable. Image-based label lookup requires Android 14 or later.")
            return
        }
        if (action.verb == "scroll" && action.target in listOf("up","down")) {
            val direction = if (action.target == "down") AccessibilityNodeInfo.ACTION_SCROLL_FORWARD else AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD
            val candidate = items.firstOrNull { it.isScrollable && it.actionList.any { a -> a.id == direction } }
            if (candidate?.performAction(direction) == true) return finish(r, "Scroll dispatched.", ExecutionOutcome.DISPATCH_UNVERIFIED)
        }
        val area = Rect().also(root::getBoundsInScreen)
        if (area.isEmpty) return finish(r, "Target bounds unavailable.")
        val x = area.exactCenterX()
        val y = area.exactCenterY()
        val movement = if (action.verb == "scroll") mapOf("down" to "up","up" to "down","left" to "right","right" to "left").getValue(action.target) else action.target
        val dx = when (movement) { "left" -> -area.width() * .24f; "right" -> area.width() * .24f; else -> 0f }
        val dy = when (movement) { "up" -> -area.height() * .24f; "down" -> area.height() * .24f; else -> 0f }
        gesture(r, Path().apply { moveTo(x-dx, y-dy); lineTo(x+dx, y+dy) }, 320)
    }
    @android.annotation.TargetApi(34)
    internal suspend fun recognizeVisibleLabels(root: AccessibilityNodeInfo): List<Pair<Rect, String>> {
        if (Build.VERSION.SDK_INT < 34 || (application as MateApp).preferences.privacyMode) return emptyList()
        if (!allowed(root)) return emptyList()
        val window = root.windowId
        val pkg = root.packageName?.toString()
        val bounds = Rect().also(root::getBoundsInScreen)
        return suspendCancellableCoroutine { cont ->
            takeScreenshotOfWindow(window, mainExecutor, object : TakeScreenshotCallback {
                override fun onFailure(code: Int) { if (cont.isActive) cont.resume(emptyList()) }
                override fun onSuccess(result: ScreenshotResult) {
                    val bitmap = result.hardwareBuffer.use { buffer ->
                        Bitmap.wrapHardwareBuffer(buffer, result.colorSpace)?.let { hardware ->
                            try { hardware.copy(Bitmap.Config.ARGB_8888, false) } finally { hardware.recycle() }
                        }
                    }
                    if (bitmap == null) {
                        if (cont.isActive) cont.resume(emptyList())
                        return
                    }
                    val live = rootInActiveWindow
                    if (live == null || live.windowId != window || live.packageName?.toString() != pkg ||
                        bounds.width() != bitmap.width || bounds.height() != bitmap.height) {
                        bitmap.recycle()
                        if (cont.isActive) cont.resume(emptyList())
                        return
                    }
                    reader.process(InputImage.fromBitmap(bitmap, 0)).addOnSuccessListener { text ->
                        val items = text.textBlocks.flatMap { it.lines }.mapNotNull { line ->
                            val box = line.boundingBox ?: return@mapNotNull null
                            val value = line.text.trim()
                            if (value.isBlank()) null else Rect(bounds.left + box.left, bounds.top + box.top, bounds.left + box.right, bounds.top + box.bottom) to value
                        }
                        if (cont.isActive) cont.resume(items)
                    }.addOnFailureListener {
                        if (cont.isActive) cont.resume(emptyList())
                    }.addOnCompleteListener { bitmap.recycle() }
                }
            })
        }
    }

    @android.annotation.TargetApi(34)
    private fun visualClick(r: Request, root: AccessibilityNodeInfo) {
        val window = root.windowId
        val pkg = root.packageName?.toString()
        val start = revision
        val bounds = Rect().also(root::getBoundsInScreen)
        fun valid(): Boolean {
            val live = rootInActiveWindow ?: return false
            return pending == r && revision == start && live.windowId == window &&
                live.packageName?.toString() == pkg && allowed(live) && SystemClock.elapsedRealtime() < r.expires
        }
        takeScreenshotOfWindow(window, mainExecutor, object : TakeScreenshotCallback {
            override fun onFailure(code: Int) { finish(r, "Android could not capture this window ($code).") }
            override fun onSuccess(result: ScreenshotResult) {
                val bitmap = result.hardwareBuffer.use { buffer ->
                    Bitmap.wrapHardwareBuffer(buffer, result.colorSpace)?.let { hardware ->
                        try { hardware.copy(Bitmap.Config.ARGB_8888, false) } finally { hardware.recycle() }
                    }
                } ?: return finish(r, "Screen image unavailable.")
                if (!valid() || bounds.width() != bitmap.width || bounds.height() != bitmap.height) {
                    bitmap.recycle()
                    return finish(r, "Screen changed or its bounds could not be verified.")
                }
                reader.process(InputImage.fromBitmap(bitmap, 0)).addOnSuccessListener { text ->
                    val lines = text.textBlocks.flatMap { it.lines }
                    val exact = lines.filter { it.text.equals(r.action.target, true) }.mapNotNull { it.boundingBox }
                    val candidates = exact.ifEmpty { lines.flatMap { it.elements }.filter { it.text.equals(r.action.target, true) }.mapNotNull { it.boundingBox } }
                    val box = candidates.singleOrNull()
                    if (box == null || !valid()) finish(r, "No unique label on an unchanged screen.")
                    else gesture(r, Path().apply { moveTo(bounds.left + box.exactCenterX(), bounds.top + box.exactCenterY()) }, 80)
                }.addOnFailureListener { finish(r, "Could not read this screen.") }
                    .addOnCompleteListener { bitmap.recycle() }
            }
        })
    }
    private fun gesture(r: Request, path: Path, duration: Long) {
        val description = GestureDescription.Builder().addStroke(GestureDescription.StrokeDescription(path, 0, duration)).build()
        if (!dispatchGesture(description, object : GestureResultCallback() {
                override fun onCompleted(g: GestureDescription) { finish(r, "Android dispatched the gesture.", ExecutionOutcome.DISPATCH_UNVERIFIED) }
                override fun onCancelled(g: GestureDescription) { finish(r, "Android cancelled the gesture.", ExecutionOutcome.CANCELLED) }
            }, null)) finish(r, "Android declined the gesture.")
    }
}
