package dev.mate.assistant

import android.os.Bundle
import android.os.SystemClock
import android.view.accessibility.AccessibilityNodeInfo as Node
import dev.mate.commands.*
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull

internal class ContextualTasks(private val service: MateControls) {
    private val engine = AccessibilityEngine(service)
    private val searchLabel = Regex("\\bsearch\\b", RegexOption.IGNORE_CASE)
    private val app get() = service.application as MateApp
    private data class Fields(val screen: ScreenSnapshot, val targets: List<ScreenElement>,
        val text: String, val replace: Boolean, val expires: Long)
    private var fields: Fields? = null
    private data class Edit(val node: Node, val pkg: String, val window: Int, val before: String, val after: String)
    private var edit: Edit? = null
    fun forgetEdit() { edit = null }

    suspend fun undo(): Reply {
        val last = edit.also { edit = null } ?: return Reply("No recent text edit can be safely undone.", false)
        val root = engine.root(setOf(last.pkg))
        val node = last.node
        if (root.windowId != last.window || !node.refresh() || !node.isVisibleToUser || !node.isEnabled ||
            !node.isEditable || node.isPassword || engine.value(node) != last.after)
            return Reply("The edited field changed. Nothing was undone.", false)
        val data = Bundle().apply { putCharSequence(Node.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, last.before) }
        if (!node.performAction(Node.ACTION_SET_TEXT, data)) return Reply("The field declined Undo.", false)
        val restored = withTimeoutOrNull(1200) {
            while (true) {
                delay(85)
                if (engine.root(setOf(last.pkg)).windowId != last.window) break
                if (node.refresh() && engine.value(node) == last.before) return@withTimeoutOrNull true
            }
            false
        } == true
        return if (restored) Reply("Restored the previous text.") else Reply("Undo was dispatched. Check the field.", false, true)
    }
    val awaitingField get() = fields?.let { SystemClock.elapsedRealtime() < it.expires } == true
    fun clear() { fields = null; service.assistantPanel.closeChoice() }

    suspend fun type(command: AgentCommand.Type, searchPackage: String? = null): Reply {
        val screen = service.explorer.understanding.capture(true)
        if (searchPackage != null && screen.packageName != searchPackage)
            return Reply("The foreground app changed. Search stopped.", false)
        val available = screen.elements.filter {
            it.editable && it.enabled && Node.ACTION_SET_TEXT in it.actions &&
                !Regex("password|passcode|otp|verification.?code|card.?number|cvv", RegexOption.IGNORE_CASE)
                    .containsMatchIn(it.aliases.joinToString(" ") + " " + it.resourceId)
        }
        val fieldLabel = command.field
        val index = fieldLabel?.let(::spokenNumber)
        val pending = fields?.takeIf { awaitingField }
        val chosen = when {
            searchPackage != null -> searchFields(screen).filter { it in available }.let { searchFields ->
                searchFields.singleOrNull { it.focused } ?: searchFields.singleOrNull()
            } ?: return Reply("I couldn't verify a unique search field in this app.", false)
            index != null -> {
                if (pending == null || pending.screen.fingerprint != screen.fingerprint) {
                    clear()
                    return Reply("That field list expired or the screen changed. Ask me to type again.", false)
                }
                pending.targets.getOrNull(index - 1)
                    ?: return Reply("Choose a number from the current field list.", false)
            }
            fieldLabel != null -> {
                val preferences = app.preferences
                val match = FuzzyMatchEngine.rank(fieldLabel, available.map { MatchCandidate(it.id, it.aliases) },
                    preferences.fuzzyEnabled, preferences.matchThreshold.toDouble(), preferences.matchMargin.toDouble())
                if (match.ambiguous && command.text != null)
                    return offer(screen, available.filter { field -> match.ranked.any { it.candidate.id == field.id } }, command)
                available.singleOrNull { it.id == match.selected?.candidate?.id }
                    ?: return Reply("I couldn't identify that input field.", false)
            }
            else -> available.singleOrNull { it.focused } ?: available.singleOrNull()
        }
        if (chosen == null) {
            if (available.isEmpty()) return Reply("No supported editable field is visible.", false)
            return offer(screen, available, command)
        }
        val node = service.explorer.understanding.resolveNode(chosen, screen, requireSameScreen = searchPackage == null)
            ?: return Reply("The input field changed. Ask me to type again.", false)
        val text = command.text ?: pending?.text ?: return Reply("Tell me what to type.", false)
        val replace = command.replace || (index != null && pending?.replace == true)
        clear()
        if (searchPackage == null && !node.isFocused) {
            node.performAction(Node.ACTION_FOCUS)
            val root = engine.root(setOf(screen.packageName))
            if (root.windowId != screen.windowId || !node.refresh() || !node.isEditable ||
                !node.isVisibleToUser || !node.isEnabled || node.isPassword)
                return Reply("The input field changed while focusing it.", false)
        }
        val existing = engine.value(node)
        val output = if (replace || existing.isBlank()) text else "$existing $text"
        val arguments = Bundle().apply { putCharSequence(Node.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, output) }
        if (!node.performAction(Node.ACTION_SET_TEXT, arguments)) return Reply("The app declined text entry.", false)
        val verified = withTimeoutOrNull(1800) {
            while (true) {
                delay(90)
                val root = engine.root(setOf(screen.packageName))
                if (searchPackage == null && root.windowId != screen.windowId) break
                if (node.refresh() && engine.value(node) == output) return@withTimeoutOrNull true
                if (searchPackage != null) {
                    val active = engine.nodes(root).filter { current ->
                        current.isEditable && current.isEnabled && current.isVisibleToUser && !current.isPassword &&
                            (current == node || chosen.resourceId.isNotEmpty() && current.viewIdResourceName == chosen.resourceId)
                    }.singleOrNull()
                    val actual = active?.text?.toString()
                    if (actual == output || (chosen.resourceId == "com.whatsapp:id/search_input" &&
                        actual?.removePrefix("\u200b") == output)) return@withTimeoutOrNull true
                }
            }
            false
        } ?: false
        if (verified && searchPackage == null && !app.preferences.privacyMode)
            edit = Edit(node, screen.packageName, screen.windowId, existing, output)
        return if (verified) Reply("Text entered.") else Reply("Text entry dispatched without a verifiable change.", false, true)
    }

    private fun offer(screen: ScreenSnapshot, available: List<ScreenElement>, command: AgentCommand.Type): Reply {
        val text = command.text ?: return Reply("Name the input field and say what to type.", false)
        val options = available.take(12)
        fields = Fields(screen, options, text, command.replace, SystemClock.elapsedRealtime() + 30000)
        val names = options.map { it.displayName ?: "Input field" }
        service.assistantPanel.choose("Choose input field", names) { index ->
            service.runPanelCommand("select " + (index + 1))
        }
        return Reply(names.take(4).mapIndexed { index, name -> "For $name say " + (index + 1) + "." }
            .joinToString(" ", prefix = "Choose an input field. "))
    }

    suspend fun search(query: String): Reply {
        val expected = engine.pkg()
        var screen = service.explorer.understanding.capture(true)
        repeat(2) {
            if (screen.packageName != expected) return Reply("The foreground app changed. Search stopped.", false)
            if (searchFields(screen).isNotEmpty())
                return type(AgentCommand.Type(query, replace = true), searchPackage = expected)
            val control = searchControl(screen)
            app.diagnostics.note("App search control resolved: " + if (control.startsWith("Search, Tab", true)) "tab" else if (control == "search") "search label" else "search box")
            val activation = service.explorer.select(control, allowSelfLookup = false, exactOnly = true, expectedPackage = expected)
            if (!activation.completed && !activation.dispatched) return activation
            val next = withTimeoutOrNull(2500) {
                while (true) {
                    delay(120)
                    engine.root(setOf(expected))
                    val fresh = service.explorer.understanding.capture(true)
                    if (searchFields(fresh).isNotEmpty() || searchControl(fresh) != control)
                        return@withTimeoutOrNull fresh
                }
                @Suppress("UNREACHABLE_CODE")
                null
            }
            screen = next ?: return Reply("The search control did not reveal a verified input.", false)
        }
        return type(AgentCommand.Type(query, replace = true), searchPackage = expected)
    }

    private fun searchControl(screen: ScreenSnapshot): String {
        val labels = screen.elements.filter { it.clickable && it.enabled && !it.scrollable && !it.editable }
            .flatMap { it.aliases }
        if (screen.packageName == "com.spotify.music") {
            return labels.firstOrNull { it.equals("Search for something to listen to", true) }
                ?: labels.firstOrNull { it.equals("What do you want to listen to?", true) }
                ?: labels.firstOrNull { it.startsWith("Search, Tab ", true) }
                ?: "search"
        }
        return "search"
    }

    private fun searchFields(screen: ScreenSnapshot): List<ScreenElement> {
        val labelled = screen.elements.filter(::isSearchField)
        if (labelled.isNotEmpty() || screen.packageName != "com.spotify.music") return labelled
        if (screen.readableText.none { it.equals("What do you want to listen to?", true) }) return emptyList()
        return screen.elements.filter { it.editable && it.enabled && it.focused }
    }

    private fun isSearchField(element: ScreenElement) = element.editable && element.enabled &&
        element.aliases.any { label ->
            searchLabel.containsMatchIn(label) ||
                (element.packageName == "com.whatsapp" &&
                    (label.contains("name or number", true) || label.contains("ask meta", true))) ||
                (element.packageName == "com.spotify.music" &&
                    (label.equals("What do you want to listen to?", true) ||
                        label.startsWith("Artists, songs", true)))
        }
}
