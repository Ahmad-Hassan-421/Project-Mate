package dev.mate.assistant

import android.graphics.Rect
import android.os.SystemClock
import android.view.accessibility.AccessibilityNodeInfo as Node
import dev.mate.commands.FuzzyMatchEngine
import kotlinx.coroutines.flow.MutableStateFlow
import java.security.MessageDigest

private val TAB_POSITION = Regex("(.+), Tab [0-9]+ of [0-9]+", RegexOption.IGNORE_CASE)

internal data class ScreenElement(
    val id: String, val path: List<Int>, val displayName: String?, val aliases: List<String>,
    val role: String, val bounds: Rect, val clickable: Boolean, val enabled: Boolean,
    val focusable: Boolean, val editable: Boolean, val scrollable: Boolean, val selected: Boolean,
    val checkable: Boolean, val checked: Boolean, val actions: Set<Int>, val parentId: String?,
    val packageName: String, val windowId: Int, val resourceId: String, val className: String,
    val visible: Boolean = true, val text: String = "", val description: String = "", val focused: Boolean = false,
    val region: String = "content", val groupContext: String = ""
) {
    val name get() = displayName ?: "Unlabeled $role"
    val actionable get() = enabled && visible && (clickable || editable || scrollable || actions.any { it in setOf(Node.ACTION_EXPAND, Node.ACTION_COLLAPSE, Node.ACTION_SELECT) })
    fun identity() = listOf(path.joinToString("."), resourceId, className, name, aliases.joinToString("|"), bounds.toShortString(), actions.sorted(), checked, selected).joinToString(":")
}
internal data class ScreenSnapshot(val packageName: String, val appName: String, val windowId: Int,
    val fingerprint: String, val generation: Long, val capturedAt: Long, val bounds: Rect,
    val elements: List<ScreenElement>, val readableText: List<String>, val status: String,
    val truncated: Boolean = false)

/** Snapshots contain metadata only, are memory-only, and are bounded to avoid scanning loops. */
internal class ScreenUnderstandingEngine(private val service: MateControls) {
    private val aliasResolver=ScreenElementAliasResolver(service)
    val snapshot = MutableStateFlow<ScreenSnapshot?>(null)
    val status = MutableStateFlow("Open a supported app to inspect its screen.")
    private var dirty = true
    private var generation = 0L
    private var lastScan = 0L
    fun invalidate() { dirty = true }
    fun clear() { snapshot.value = null; dirty = true; status.value = "Screen controls disconnected." }
    fun capture(force: Boolean = false): ScreenSnapshot {
        val root = AccessibilityEngine(service).root()
        val pkg = root.packageName.toString()
        val cached = snapshot.value
        val now = SystemClock.elapsedRealtime()
        if (!force && !dirty && cached?.packageName == pkg && now-lastScan < 1200) return cached
        val screenBounds = Rect().also(root::getBoundsInScreen)
        data class Entry(val node: Node, val path: List<Int>, val parent: String?)
        val entries = mutableListOf<Entry>()
        val queue = java.util.ArrayDeque<Entry>(); queue.add(Entry(root, emptyList(), null))
        while (queue.isNotEmpty() && entries.size < 1000) {
            val entry = queue.removeFirst(); entries.add(entry)
            if (entry.path.size < 30) for (i in 0 until entry.node.childCount.coerceAtMost(200)) {
                entry.node.getChild(i)?.let { queue.add(Entry(it, entry.path+i, entry.path.joinToString("."))) }
            }
        }
        fun bounds(node: Node) = Rect().also(node::getBoundsInScreen)
        val readable = entries.map { it.node }.filter { it.isVisibleToUser && !it.isPassword && !it.isEditable }
            .flatMap { listOfNotNull(it.text?.toString(), it.contentDescription?.toString()) }
            .filter(String::isNotBlank).map { it.take(240) }.distinct().take(100)
        val elements = entries.filter { e ->
            val n=e.node
            n.isVisibleToUser && !n.isPassword && n.packageName?.toString() == pkg &&
                (n.isClickable || n.isEditable || n.isScrollable || n.isCheckable || n.actionList.any { it.id in setOf(Node.ACTION_EXPAND, Node.ACTION_COLLAPSE) })
        }.mapNotNull { entry ->
            val n=entry.node; val box=bounds(n)
            if (box.isEmpty || !Rect.intersects(box, screenBounds)) return@mapNotNull null
            val own = listOfNotNull(n.contentDescription?.toString(), n.text?.toString().takeUnless { n.isEditable && !n.isShowingHintText }, n.hintText?.toString(), if (n.isEditable) n.labeledBy?.text?.toString() else null)
                .filter(String::isNotBlank).map { it.take(120) }
            // Descendant labels are used only inside this actionable item, never from another row.
            val descendants = if (!n.isScrollable && !n.isEditable) entries.filter { child ->
                child.path.size > entry.path.size && child.path.size <= entry.path.size+3 && child.path.take(entry.path.size) == entry.path &&
                    child.node.isVisibleToUser && !child.node.isPassword && !child.node.isEditable
            }.flatMap { listOfNotNull(it.node.text?.toString(), it.node.contentDescription?.toString()) }.filter(String::isNotBlank).take(6).map { it.take(120) } else emptyList()
            val labels=(own+descendants).distinct()
            val tabLabels = labels.mapNotNull { label -> TAB_POSITION.matchEntire(label)?.groupValues?.get(1) }
            val resource=n.viewIdResourceName.orEmpty()
            // Resource aliases are vocabulary-based only; technical IDs never become invented names.
            val tokens=resource.substringAfterLast('/').split('_')
            val generic=tokens.filter { it in setOf("search", "profile", "notifications", "menu", "back", "reels", "messages") }
            val spotifySearch = pkg == "com.spotify.music" && n.isEditable && entries.any { parent ->
                parent.node.viewIdResourceName == "com.spotify.music:id/search_root" &&
                    entry.path.size > parent.path.size && entry.path.take(parent.path.size) == parent.path
            }
            val inputAliases = if (spotifySearch) listOf("search") else emptyList()
            val role=when { n.isEditable -> "input"; n.isScrollable -> "list"; n.isCheckable -> if(n.className?.contains("Switch")==true) "switch" else if(n.className?.contains("Radio")==true) "radio" else "checkbox"; n.className?.contains("Button")==true -> "button"; n.actionList.any { it.id==Node.ACTION_EXPAND } -> "expandable control"; else -> "control" }
            val inScrollContainer = entries.any { ancestor ->
                ancestor.node.isScrollable && entry.path.size > ancestor.path.size && entry.path.take(ancestor.path.size) == ancestor.path
            }
            val region = when {
                box.top < screenBounds.top + screenBounds.height() * 0.14f -> "top_bar"
                box.bottom > screenBounds.bottom - screenBounds.height() * 0.14f -> "bottom_nav"
                inScrollContainer -> "list_item"
                else -> "content"
            }
            val groupContext = entries.firstOrNull { ancestor ->
                ancestor.path.size < entry.path.size && ancestor.path.size >= (entry.path.size - 2).coerceAtLeast(1) &&
                    entry.path.take(ancestor.path.size) == ancestor.path &&
                    (ancestor.node.isClickable || ancestor.node.className?.toString()?.contains("Card", true) == true)
            }?.let { container ->
                entries.filter { child ->
                    child.path.size > container.path.size && child.path.size <= container.path.size + 3 &&
                        child.path.take(container.path.size) == container.path &&
                        child.node.isVisibleToUser && !child.node.isPassword && !child.node.text.isNullOrBlank()
                }.mapNotNull { it.node.text?.toString()?.trim() }.filter { it.isNotBlank() && it != labels.firstOrNull() }
                    .distinct().take(3).joinToString(" · ").take(120)
            }.orEmpty()
            ScreenElement("${root.windowId}:${entry.path.joinToString(".")}",entry.path,labels.firstOrNull(),(labels+tabLabels+generic+inputAliases).distinct(),role,box,
                n.isClickable,n.isEnabled,n.isFocusable,n.isEditable,n.isScrollable,n.isSelected,n.isCheckable,n.isChecked,
                n.actionList.map { it.id }.toSet(),entry.parent,pkg,root.windowId,resource,n.className?.toString().orEmpty(),
                text=if(n.isEditable) "" else n.text?.toString().orEmpty().take(120),description=n.contentDescription?.toString().orEmpty().take(120), focused=n.isFocused,
                region = region, groupContext = groupContext)
        }.map { element -> element.copy(aliases=(element.aliases+aliasResolver.aliases(element)).distinct()) }
            .filter { it.bounds.width().toLong()*it.bounds.height() < screenBounds.width().toLong()*screenBounds.height()*.70 || it.scrollable || it.editable }
            .sortedWith(compareBy<ScreenElement> { it.bounds.top }.thenBy { it.bounds.left }).take(120)
        val signature = "$pkg:${root.windowId}:$screenBounds:" + elements.joinToString("|") { it.identity() } + readable.joinToString("|")
        val fingerprint=MessageDigest.getInstance("SHA-256").digest(signature.toByteArray()).joinToString("") { "%02x".format(it) }
        if(cached?.fingerprint != fingerprint) generation++
        val name=runCatching { service.packageManager.getApplicationLabel(service.packageManager.getApplicationInfo(pkg,0)).toString() }.getOrDefault(pkg)
        val count = elements.count { it.actionable }
        val statusText = when {
            elements.isEmpty() -> "No accessible actionable controls found."
            queue.isNotEmpty() -> "$count available controls (screen truncated)"
            else -> "$count available controls"
        }
        val result=ScreenSnapshot(pkg,name,root.windowId,fingerprint,generation,now,screenBounds,elements,readable,
            statusText, queue.isNotEmpty())
        lastScan=now; dirty=false; status.value=result.status; snapshot.value=result
        return result
    }
    fun refreshQuietly(): ScreenSnapshot? = try { capture() } catch(e: Exception) {
        // Never expose the prior app as live after a protected/unavailable window opens.
        status.value=e.message ?: "Screen unavailable."
        null
    }
    fun resolveNode(element: ScreenElement, snapshot: ScreenSnapshot, requireSameScreen: Boolean = true): Node? {
        val fresh=capture(true)
        if ((requireSameScreen && fresh.fingerprint != snapshot.fingerprint) ||
            fresh.packageName != element.packageName || fresh.windowId != element.windowId) return null
        val current=fresh.elements.singleOrNull { it.id==element.id && it.identity()==element.identity() } ?: return null
        var node=AccessibilityEngine(service).root(setOf(current.packageName))
        for(index in current.path) node=node.getChild(index) ?: return null
        return node.takeIf { it.refresh() && it.isEnabled && it.isVisibleToUser && !it.isPassword }
    }
    /** Enriches unlabeled actionable controls using local on-device OCR (Android 14+, non-Privacy Mode). */
    suspend fun enrichWithOcrIfNeeded(screen: ScreenSnapshot): ScreenSnapshot {
        val prefs = (service.application as MateApp).preferences
        if (prefs.privacyMode || !prefs.screenshotFallback) return screen
        val unlabeled = screen.elements.filter { it.actionable && it.displayName == null }
        if (unlabeled.isEmpty()) return screen
        val root = runCatching { AccessibilityEngine(service).root(setOf(screen.packageName)) }.getOrNull() ?: return screen
        val ocrLines = service.recognizeVisibleLabels(root)
        if (ocrLines.isEmpty()) return screen
        val updated = screen.elements.map { el ->
            if (el.displayName != null) el else {
                val matching = ocrLines.filter { (box, _) -> Rect.intersects(box, el.bounds) }
                    .map { it.second }.distinct().take(3)
                if (matching.isEmpty()) el
                else el.copy(displayName = matching.first(), aliases = (matching + el.aliases).distinct())
            }
        }
        return screen.copy(elements = updated)
    }

    fun suggestions(screen: ScreenSnapshot): List<String> = screen.elements.filter { it.actionable }.take(5).mapIndexed { _, e ->
        if(e.displayName==null) "Show buttons, then tap its number" else if(e.editable) "Select ${e.name}" else if(e.scrollable) "Scroll down" else "Click ${e.name}"
    }.distinct()
}
