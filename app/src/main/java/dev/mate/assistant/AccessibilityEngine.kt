package dev.mate.assistant

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.app.KeyguardManager
import android.graphics.Path
import android.graphics.Rect
import android.os.Bundle
import android.view.accessibility.AccessibilityNodeInfo
import dev.mate.commands.Reply
import dev.mate.commands.GestureAxis
import dev.mate.commands.GestureDirection
import kotlinx.coroutines.*
import kotlin.coroutines.resume

internal class AccessibilityEngine(val service: MateControls) {
    fun root(expected: Set<String>? = null): AccessibilityNodeInfo {
        check(MateControls.active === service) { "Screen controls disconnected. Task stopped." }
        check(!service.getSystemService(KeyguardManager::class.java).isDeviceLocked) { "Unlock your phone first." }
        check(service.windows.none { it.type == android.view.accessibility.AccessibilityWindowInfo.TYPE_SYSTEM && (it.isActive || it.isFocused) }) { "Dismiss the system panel before controlling an app." }
        val root = service.applicationRoot() ?: error("No accessible foreground window.")
        val pkg = root.packageName?.toString() ?: error("Foreground app is unknown.")
        check(expected == null || pkg in expected) { "The foreground app changed. Task stopped." }
        check(service.allowed(root)) { "This screen is protected or unavailable to Mate." }
        return root
    }
    fun nodes(root: AccessibilityNodeInfo): List<AccessibilityNodeInfo> = service.nodes(root)
    fun pkg(): String = root().packageName.toString()
    fun signature(root: AccessibilityNodeInfo = root()): String = nodes(root).filter { it.isVisibleToUser }
        .take(500).joinToString("|") { "${it.viewIdResourceName}:${it.text}:${it.contentDescription}:${it.isSelected}:${Rect().also(it::getBoundsInScreen)}" }
    suspend fun change(before: String, expected: Set<String>? = null, timeout: Long = 2500): Boolean {
        return withTimeoutOrNull(timeout) {
            while (true) {
                delay(120)
                if (service.applicationRoot() == null) continue
                val current = root(expected)
                if (signature(current) != before) return@withTimeoutOrNull true
            }
            @Suppress("UNREACHABLE_CODE") false
        } ?: false
    }
    suspend fun select(label: String): Reply = service.explorer.select(label)
    suspend fun move(direction: String, scroll: Boolean, small: Boolean = false): Reply {
        val root = root()
        val expected = setOf(root.packageName.toString())
        val before = signature(root)
        val motion = GestureDirection.parse(direction) ?: return Reply("Unknown gesture direction.", false)
        val horizontal = motion.axis == GestureAxis.Horizontal
        val scrollRevision = service.screenRevision
        suspend fun verified(): Boolean {
            if (!change(before, expected)) return false
            if (horizontal) return true
            val event = service.lastAxisScroll
            return event == null || event.pkg !in expected || event.window != root.windowId ||
                event.revision <= scrollRevision || kotlin.math.abs(event.y) >= kotlin.math.abs(event.x)
        }
        val forward = motion.forward
        val action = when (direction) {
            "right" -> AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_RIGHT.id
            "left" -> AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_LEFT.id
            "up" -> AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_DOWN.id
            else -> AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_UP.id
        }
        val generic = if (forward) AccessibilityNodeInfo.ACTION_SCROLL_FORWARD else AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD
        val visible = nodes(root).filter { it.isVisibleToUser && it.isEnabled }
        if (horizontal) {
            val tabs = visible.filter { node ->
                node.isSelected && node.parent?.let { parent ->
                    parent.collectionInfo?.rowCount == 1 || parent.className?.contains("Tab", true) == true ||
                        parent.viewIdResourceName?.contains("tab", true) == true
                } == true
            }
            tabs.singleOrNull()?.let { tab ->
                val group = tab.parent ?: return@let
                val siblings = (0 until group.childCount).mapNotNull(group::getChild)
                    .filter { it.isVisibleToUser && it.isEnabled && it.isClickable }
                    .sortedBy { Rect().also(it::getBoundsInScreen).centerX() }
                val index = siblings.indexOf(tab)
                val next = if (index >= 0) siblings.getOrNull(index + if (forward) 1 else -1) else null
                if (next?.performAction(AccessibilityNodeInfo.ACTION_CLICK) == true) {
                    return if (verified()) Reply("Moved $direction.")
                    else Reply("Tab activation dispatched without a verifiable change.", false, true)
                }
            }
        }
        val candidates = visible.filter { node ->
            if (!node.isScrollable) return@filter false
            val actions = node.actionList.map { it.id }
            if (action in actions) return@filter true
            val horizontalAction = AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_LEFT.id in actions ||
                AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_RIGHT.id in actions
            val cls = node.className?.toString().orEmpty()
            val columns = node.collectionInfo
            val vertical = !horizontalAction && !cls.contains("Horizontal", true) &&
                (cls.endsWith("ScrollView") || cls.endsWith("ListView") ||
                    columns?.let { it.rowCount > 1 && it.columnCount == 1 } == true)
            !horizontal && vertical && generic in actions
        }
        val target = candidates.maxByOrNull { node ->
            val bounds = Rect().also(node::getBoundsInScreen)
            val area = bounds.width().toLong() * bounds.height()
            area + if (node.isFocused || node.isAccessibilityFocused) Long.MAX_VALUE / 2 else 0
        }
        if (target != null && !small) {
            val supported = if (target.actionList.any { it.id == action }) action else generic
            if (target.performAction(supported)) {
                return if (verified()) Reply(if (scroll) "Scrolled $direction." else "Moved $direction.")
                else Reply("Scroll dispatched without a verifiable change.", false, true)
            }
        }
        val bounds = Rect().also((target ?: root)::getBoundsInScreen)
        val window = service.getSystemService(android.view.WindowManager::class.java)
        if (android.os.Build.VERSION.SDK_INT >= 30) {
            val metrics = window.currentWindowMetrics
            val safe = Rect(metrics.bounds)
            val insets = metrics.windowInsets.getInsets(android.view.WindowInsets.Type.systemGestures() or
                android.view.WindowInsets.Type.systemBars() or android.view.WindowInsets.Type.displayCutout())
            safe.left += insets.left
            safe.right -= insets.right
            safe.top += insets.top
            safe.bottom -= insets.bottom
            check(bounds.intersect(safe)) { "No safe gesture area is visible." }
        }
        check(!bounds.isEmpty) { "Screen bounds unavailable." }
        val points = motion.path(bounds.left, bounds.top, bounds.right, bounds.bottom, small)
        val path = Path().apply {
            moveTo(points.startX, points.startY)
            lineTo(points.endX, points.endY)
        }
        val delivered = suspendCancellableCoroutine<Boolean> { cont ->
            val gesture = GestureDescription.Builder().addStroke(GestureDescription.StrokeDescription(path, 0, 320)).build()
            val accepted = service.dispatchGesture(gesture, object : AccessibilityService.GestureResultCallback() {
                override fun onCompleted(gestureDescription: GestureDescription) { if (cont.isActive) cont.resume(true) }
                override fun onCancelled(gestureDescription: GestureDescription) { if (cont.isActive) cont.resume(false) }
            }, null)
            if (!accepted && cont.isActive) cont.resume(false)
        }
        if (!delivered) return Reply("Android cancelled the gesture.", false)
        return if (verified()) Reply(if (scroll) "Scrolled $direction." else "Swiped $direction.")
        else Reply("Gesture delivered. No accessible change could be verified.", false, true)
    }

    fun field(expected: Set<String>? = null): AccessibilityNodeInfo {
        val fields = nodes(root(expected)).filter { it.isVisibleToUser && it.isEditable && it.isEnabled && !it.isPassword }
        val field = fields.singleOrNull { it.isFocused } ?: fields.singleOrNull()
            ?: error("Select one editable field first. The input is missing or ambiguous.")
        val label = "${field.hintText} ${field.contentDescription} ${field.viewIdResourceName}"
        check(!Regex("password|passcode|otp|verification.?code|card.?number|cvv", RegexOption.IGNORE_CASE).containsMatchIn(label)) {
            "Sensitive fields are unavailable for dictation."
        }
        return field
    }
    suspend fun focus(expected: Set<String>? = null) {
        val focused = withTimeoutOrNull(2500) {
            var clicked = false
            while (true) {
                if (service.applicationRoot() == null) { delay(120); continue }
                root(expected)
                val node = runCatching { field(expected) }.getOrNull()
                if (node == null) { delay(120); continue }
                if (node.isFocused) return@withTimeoutOrNull true
                if (!node.performAction(AccessibilityNodeInfo.ACTION_FOCUS) && !clicked) {
                    node.performAction(AccessibilityNodeInfo.ACTION_CLICK)
                    clicked = true
                }
                delay(120)
            }
            @Suppress("UNREACHABLE_CODE") false
        } ?: false
        check(focused) { "Could not focus the input." }
    }
    fun value(node: AccessibilityNodeInfo): String = if (node.isShowingHintText) "" else node.text?.toString().orEmpty()
    suspend fun type(text: String, replace: Boolean, expected: Set<String>? = null): Reply {
        focus(expected)
        val node = field(expected)
        val existing = value(node)
        val output = if (replace || existing.isBlank()) text else existing + " " + text
        check(node.actionList.any { it.id == AccessibilityNodeInfo.ACTION_SET_TEXT }) { "This input does not support accessible text entry." }
        val arguments = Bundle().apply { putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, output) }
        if (!node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, arguments)) return Reply("App declined text entry.", false)
        val confirmed = withTimeoutOrNull(1800) {
            while (true) {
                delay(100)
                if (value(field(expected)) == output) return@withTimeoutOrNull true
            }
            @Suppress("UNREACHABLE_CODE") false
        } ?: false
        return if (confirmed) Reply("Text entered.") else Reply("Text entry requested but could not be verified.", false, true)
    }
    suspend fun submit(expected: Set<String>?, trustedQuery: Boolean, preferButton: Boolean = false): Reply {
        val pkg = root(expected).packageName.toString()
        if (!trustedQuery && !service.confirm("Submit the active field? This may send or save its contents.", pkg))
            return Reply("Cancelled.", false)
        val fresh = root(setOf(pkg))
        val before = signature(fresh)
        val input = runCatching { field(setOf(pkg)) }.getOrNull()
        val ime = if (android.os.Build.VERSION.SDK_INT >= 30)
            AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id else null
        val accepted = if (!preferButton && ime != null && input?.actionList?.any { it.id == ime } == true)
            input.performAction(ime) else {
            val names = if (trustedQuery) listOf("Send", "Send message", "Send prompt", "Submit", "Submit question", "Search") else listOf("Submit", "Send", "Done", "Save")
            val labelled = names.flatMap { ScreenElementResolver.resolve(nodes(fresh), it) }.distinct()
            val targets = labelled.ifEmpty {
                if (trustedQuery) nodes(fresh).filter { node ->
                    node.isVisibleToUser && Regex("(?:^|_)(send|submit)(?:_|$)").containsMatchIn(node.viewIdResourceName?.substringAfterLast('/').orEmpty())
                }.flatMap { container ->
                    nodes(container).filter { it.isVisibleToUser && it.isEnabled && it.isClickable }
                }.distinct() else emptyList()
            }
            val focused = if (!trustedQuery && input == null) fresh.findFocus(AccessibilityNodeInfo.FOCUS_ACCESSIBILITY)?.let(ScreenElementResolver::actionable) else null
            val target = targets.singleOrNull() ?: focused ?: return Reply("No unique supported submit action is available.", false)
            target.performAction(AccessibilityNodeInfo.ACTION_CLICK)
        }
        if (!accepted) return Reply("App declined submission.", false)
        return if (change(before, setOf(pkg), 5000)) Reply("Submitted.")
        else Reply("Submission dispatched; a result could not be verified. I will not retry it.", false, true)
    }
    suspend fun navigate(home: Boolean): Reply {
        check(!service.getSystemService(KeyguardManager::class.java).isDeviceLocked) { "Unlock your phone first." }
        val before = service.currentPackage()
        val version = service.screenRevision
        val action = if (home) AccessibilityService.GLOBAL_ACTION_HOME else AccessibilityService.GLOBAL_ACTION_BACK
        if (!service.performGlobalAction(action)) return Reply("Android declined navigation.", false)
        delay(350)
        return if (service.screenRevision != version || service.currentPackage() != before) Reply(if (home) "Returned Home." else "Went back.")
        else Reply("Navigation dispatched; the screen exposed no change.", false, true)
    }
    fun readable(expected: Set<String>? = null): List<String> = nodes(root(expected)).filter {
        it.isVisibleToUser && !it.isEditable && !it.isPassword && (it.text != null || it.contentDescription != null)
    }.flatMap { (it.text ?: it.contentDescription).toString().lines() }.map(String::trim).filter { it.isNotBlank() }.distinct()
}
