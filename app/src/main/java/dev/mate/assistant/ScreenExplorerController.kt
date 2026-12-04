package dev.mate.assistant

import android.os.SystemClock
import android.view.accessibility.AccessibilityNodeInfo as Node
import dev.mate.commands.*
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow

internal data class MatchFeedback(val heard: String, val matched: String, val confidence: Double, val status: String)
internal class ScreenExplorerController(private val service: MateControls) {
    val understanding = ScreenUnderstandingEngine(service)
    val overlay = NumberedActionOverlay(service, this)
    val feedback = MutableStateFlow<MatchFeedback?>(null)
    val recent = MutableStateFlow<List<String>>(emptyList())
    private val preferences get() = (service.application as MateApp).preferences
    private var numbered: ScreenSnapshot? = null
    private var named: ScreenSnapshot? = null
    private var choices: Pair<ScreenSnapshot,List<ScreenElement>>? = null
    private var choiceUntil = 0L
    private var discovery: ScreenSnapshot? = null
    private var discoveryUntil = 0L
    private var offset=0
    val awaitingChoice get() = choices != null && SystemClock.elapsedRealtime()<choiceUntil
    val hasContext get() = awaitingChoice || (discovery != null && SystemClock.elapsedRealtime()<discoveryUntil)
    val visibleNumbers get() = numbered != null
    fun canMatch(raw: String): Boolean {
        val screen = discovery?.takeIf { SystemClock.elapsedRealtime() < discoveryUntil }
            ?: understanding.snapshot.value ?: return false
        val candidates = screen.elements.filter { it.actionable }.map { MatchCandidate(it.id, it.aliases, it.enabled, it.actionable) }
        val decision = FuzzyMatchEngine.rank(raw.take(120), candidates, preferences.fuzzyEnabled, preferences.matchThreshold.toDouble(), preferences.matchMargin.toDouble())
        return decision.selected != null || decision.ambiguous
    }
    fun cancel() { choices=null; discovery=null; named=null; overlay.hideNames(); overlay.closePanel() }
    fun destroy() { cancel(); numbered=null; overlay.destroy(); understanding.clear(); feedback.value=null; recent.value=emptyList() }
    fun changed() {
        understanding.invalidate()
        // Action dispatch always revalidates the snapshot. Keep stable badges visible during a refresh.
    }
    fun refreshed(snapshot: ScreenSnapshot?) {
        if(snapshot==null) { numbered=null; named=null; choices=null; discovery=null; overlay.hideBadges(); overlay.hideNames(); return }
        named?.let { previous ->
            if (previous.packageName != snapshot.packageName || previous.windowId != snapshot.windowId || preferences.privacyMode) {
                named = null
                overlay.hideNames()
            } else if (previous.fingerprint != snapshot.fingerprint) {
                named = snapshot
                runCatching { overlay.showNames(snapshot) }.onFailure { named = null; overlay.hideNames() }
            }
        }
        if(numbered?.fingerprint != snapshot.fingerprint) { numbered=null; overlay.hideBadges() }
        else numbered?.let { runCatching { overlay.showBadges(it) }.onFailure { numbered=null; overlay.hideBadges() } }
        if(choices?.first?.fingerprint != snapshot.fingerprint) choices=null
        if(discovery?.fingerprint != snapshot.fingerprint) discovery=null
        overlay.updatePanel(snapshot)
    }
    fun show(): String {
        val screen=understanding.capture(true)
        numbered=screen; overlay.showBadges(screen)
        context(screen)
        return "Showing ${screen.elements.count { it.actionable }} numbered controls. Say tap and a number. Numbers clear when the screen changes."
    }
    fun bind(screen: ScreenSnapshot): Boolean {
        if(understanding.capture(true).fingerprint!=screen.fingerprint) return false
        numbered=screen
        return true
    }
    fun hide(): String { numbered=null; overlay.hideBadges(); return "Numbered buttons hidden." }
    suspend fun awaitReady(expected: String): Boolean {
        var signature=""; var samples=0
        repeat(20) {
            delay(200)
            val current = understanding.refreshQuietly()
            if (current?.packageName == expected && current.elements.any { it.actionable }) {
                if(current.fingerprint==signature) samples++ else { signature=current.fingerprint; samples=1 }
                if(samples>=3) return true
            } else samples = 0
        }
        return false
    }
    private fun context(screen: ScreenSnapshot) { discovery=screen; discoveryUntil=SystemClock.elapsedRealtime()+30000 }
    fun where(): Reply {
        val screen = understanding.capture(true)
        val selected = screen.elements.filter { it.selected && it.actionable && it.displayName != null }.map { it.name }.distinct().singleOrNull()
        val section = if (selected == null || preferences.privacyMode) "" else " The selected section is $selected."
        return Reply("You’re in ${screen.appName}.$section ${screen.status}.")
    }

    fun describe(mode: String): Reply {
        if (mode == "hide names") { named = null; overlay.hideNames(); return Reply("Name labels hidden.") }
        if (mode == "names") {
            if (preferences.privacyMode) return Reply("Name labels are disabled in Privacy Mode.", false)
            val screen = understanding.capture(true)
            val count = screen.elements.count { it.actionable && it.displayName != null && !it.editable }
            if (count == 0) return Reply("This screen exposes no recognizable actionable names.", false)
            named = screen
            overlay.showNames(screen)
            return Reply("Showing names for $count controls. Say Screen Explorer to see the complete list.")
        }
        if(mode=="hide") return Reply(hide())
        if(mode=="show" || mode=="refresh") return Reply(show())
        val screen=understanding.capture(mode!="more")
        if(mode=="panel") { overlay.openPanel(screen); context(screen); return Reply("Screen Explorer opened for ${screen.appName}.") }
        val available=screen.elements.filter { it.actionable }
        if(available.isEmpty()) return Reply("This screen exposes no accessible controls I can activate.",false)
        if(mode=="more" && discovery?.fingerprint!=screen.fingerprint) offset=0
        val result=when(mode) {
            "suggest" -> understanding.suggestions(screen).joinToString(". ")
            "bottom" -> available.takeLast(5).joinToString(". ") { "${it.name}, ${it.role}" }
            "all" -> available.joinToString(". ") { it.name }
            "numbered" -> {
                if(numbered?.fingerprint!=screen.fingerprint) return Reply("Show buttons first to create current numbered controls.",false)
                available.take(8).mapIndexed { i,e -> "${i+1}: ${e.name}" }.joinToString(". ")
            }
            else -> {
                if(mode!="more") offset=0
                val next=available.drop(offset).take(6)
                offset+=next.size
                if(next.isEmpty()) "No more captured options." else next.joinToString(". ") { "${it.name}, ${it.role}" }
            }
        }
        context(screen)
        return Reply("${screen.appName}. $result" + if(mode in listOf("read","more") && offset<available.size) ". Say read more options for the next controls." else "")
    }
    suspend fun select(raw: String, verb: String="click", allowSelfLookup: Boolean = true, exactOnly: Boolean = false,
        expectedPackage: String? = null): Reply {
        if(AppAccessPolicy.blocksName(raw)) return Reply(AppAccessPolicy.denial,false)
        var screen=understanding.capture(true)
        if (expectedPackage != null && expectedPackage != screen.packageName)
            return Reply("The foreground app changed. Action stopped.", false)
        if(FuzzyMatchEngine.normalize(raw)=="first result") {
            val root=AccessibilityEngine(service).root(setOf(screen.packageName))
            val resolved=ScreenElementResolver.resolve(service.nodes(root),raw).singleOrNull()
                ?: return Reply("No uniquely identified accessible first result is available.",false)
            val position=screen.elements.filter { it.actionable }.indexOfFirst { element ->
                var node: Node?=root
                for(child in element.path) node=node?.getChild(child)
                node==resolved
            }
            if(position<0 || !bind(screen)) return Reply("The result mapping changed. Inspect the screen again.",false)
            return select("number ${position+1}",verb)
        }
        val activeChoices=choices?.takeIf { awaitingChoice }
        var score=1.0
        var exact=true
        val target: ScreenElement
        val index=spokenNumber(raw)
        if(activeChoices!=null) {
            if(activeChoices.first.fingerprint!=screen.fingerprint) { choices=null; return Reply("The screen changed. Please name the target again.",false) }
            val selected = if(index!=null) activeChoices.second.getOrNull(index-1) else activeChoices.second.singleOrNull { e -> e.aliases.any { FuzzyMatchEngine.normalize(it)==FuzzyMatchEngine.normalize(raw) } }
            if(selected==null) return Reply("Choose one of the offered names or numbers.",false)
            target=selected; choices=null; service.assistantPanel.closeChoice()
        } else if(index!=null) {
            val mapping=numbered ?: return Reply("The number mapping is unavailable or expired. Say show buttons again.",false)
            if(mapping.fingerprint!=screen.fingerprint) { hide(); return Reply("The screen changed. Say show buttons again before choosing a number.",false) }
            target=mapping.elements.filter { it.actionable }.getOrNull(index-1) ?: return Reply("That number is not on the current screen.",false)
        } else {
            val inputRole=Regex("\\b(box|field|input)\\b",RegexOption.IGNORE_CASE).containsMatchIn(raw)
            val candidates=screen.elements.filter { e -> e.actionable && (!exactOnly || !e.scrollable) && when(verb) {
                "enable","disable","check","uncheck" -> e.checkable
                "expand" -> Node.ACTION_EXPAND in e.actions
                "collapse" -> Node.ACTION_COLLAPSE in e.actions
                else -> (e.clickable || e.editable || Node.ACTION_SELECT in e.actions) && (!inputRole || e.editable)
            } }.map { e -> MatchCandidate(e.id, e.aliases, e.enabled, e.actionable,
                if(raw.contains("box",true) || raw.contains("field",true)) if(e.editable) 1.0 else .2 else 1.0) }
            val decision=FuzzyMatchEngine.rank(raw.take(120),candidates,preferences.fuzzyEnabled && !exactOnly,preferences.matchThreshold.toDouble(),preferences.matchMargin.toDouble())
            if(decision.ambiguous) {
                if(!preferences.clarifyAmbiguous) return Reply("Several controls match. Use an exact name or show buttons and select its number.",false)
                val top=decision.ranked.first().score
                val options=decision.ranked.filter { top-it.score < preferences.matchMargin+.001 }.take(4).mapNotNull { match -> screen.elements.find { it.id==match.candidate.id } }
                choices=screen to options
                choiceUntil=SystemClock.elapsedRealtime()+30000
                service.assistantPanel.choose("Choose a control", options.map { it.name }) { index ->
                    service.runPanelCommand("select ${index + 1}")
                }
                return Reply("I found " + options.mapIndexed { i,e -> "${i+1}: ${e.name}" }.joinToString("; ") + ". Which one?",false)
            }
            val best=decision.selected
            if (best == null) {
                if (allowSelfLookup && screen.packageName == "com.whatsapp" && verb == "click" &&
                    FuzzyMatchEngine.normalize(raw) == "myself") {
                    val contacts = select("new chat", allowSelfLookup = false, exactOnly = true, expectedPackage = screen.packageName)
                    if (contacts.completed || contacts.dispatched) {
                        repeat(12) {
                            delay(150)
                            AccessibilityEngine(service).root(setOf(screen.packageName))
                            val result = select(raw, verb, allowSelfLookup = false, exactOnly = true, expectedPackage = screen.packageName)
                            if (!result.body.startsWith("No accessible element")) return result
                        }
                        return Reply("WhatsApp did not show a matching self-chat in its contact picker.", false)
                    }
                    return contacts
                }
                return Reply(if(screen.readableText.any { FuzzyMatchEngine.normalize(it)==FuzzyMatchEngine.normalize(raw) }) "I can see the label, but I can't activate it." else "No accessible element matches that name on this screen.",false)
            }
            target=screen.elements.single { it.id==best.candidate.id }; score=best.score; exact=best.exact
        }
        val dangerous=Regex("\\b(send|call|dial|pay|buy|purchase|delete|remove|transfer|allow|grant|install|confirm|sign out|security|subscribe)\\b",RegexOption.IGNORE_CASE)
        val sensitive= dangerous.containsMatchIn(target.aliases.joinToString(" ")+" "+target.resourceId) || screen.readableText.any {
            Regex("payment|purchase|bank transfer|delete account|security settings|grant permission",RegexOption.IGNORE_CASE).containsMatchIn(it)
        } || target.displayName==null
        if(target.aliases.any { AppAccessPolicy.blocksName(it) || FuzzyMatchEngine.normalize(it) == "settings" })
            return Reply(AppAccessPolicy.denial,false)
        if(sensitive && !exact) return Reply("That may be a consequential action. Use the exact control name or its current number, then confirm.",false)
        if(verb=="click" && target.selected && !sensitive) return Reply("${target.name} is already selected.")
        if(verb=="click" && target.editable && !sensitive) {
            val node=understanding.resolveNode(target,screen)
            if(node?.isFocused==true) return Reply("${target.name} is already focused.")
        }
        val desired=when(verb) { "enable","check" -> true; "disable","uncheck" -> false; else -> null }
        if(desired!=null && target.checked==desired) return Reply("${target.name} is already ${if(desired) "on" else "off"}.")
        if(sensitive && !service.confirm("${verb.replaceFirstChar { it.uppercase() }} ${target.name}?",screen.packageName)) return Reply("Cancelled.",false)
        val node=understanding.resolveNode(target,screen, requireSameScreen = !exactOnly || sensitive || index != null)
            ?: return Reply("The screen changed. Please check the controls again.",false)
        feedback.value=MatchFeedback(raw,target.name,score,"Running")
        service.showExecution("Matched ${target.name} · ${(score*100).toInt()}%")
        val action=when {
            verb=="expand" -> Node.ACTION_EXPAND
            verb=="collapse" -> Node.ACTION_COLLAPSE
            target.editable -> Node.ACTION_FOCUS
            target.clickable -> Node.ACTION_CLICK
            Node.ACTION_SELECT in target.actions -> Node.ACTION_SELECT
            target.scrollable -> return Reply("That is a scrollable list. Say scroll up or scroll down.",false)
            else -> return Reply("I can identify the control, but it has no supported activation action.",false)
        }
        val accepted=node.performAction(action)
        if(!accepted) { feedback.value=MatchFeedback(raw,target.name,score,"Declined"); return Reply("App declined the action.",false) }
        var verified=false
        var stableSignature=""
        var stableSamples=0
        for(attempt in 0 until 20) {
            delay(120)
            if(MateControls.active!==service) break
            val fresh=understanding.refreshQuietly()
            if(fresh!=null && (fresh.fingerprint!=screen.fingerprint || (target.editable && runCatching { node.refresh() && node.isFocused }.getOrDefault(false)))) {
                if(fresh.fingerprint==stableSignature) stableSamples++ else { stableSignature=fresh.fingerprint; stableSamples=1 }
                verified=stableSamples>=3 && (if(desired!=null) fresh.elements.any { it.id==target.id && it.checked==desired } else true)
                if(verified) break
            }
        }
        feedback.value=MatchFeedback(raw,target.name,score,if(verified) "Completed" else "Unverified")
        recent.value=(listOf("${verb.replaceFirstChar { it.uppercase() }} ${target.name} · ${if(verified) "Completed" else "Unverified"}")+recent.value).take(5)
        if(verified) {
            discovery=null; choices=null
            val actionText=if(target.editable) "Focused ${target.name}." else if(desired!=null) "${target.name} is ${if(desired) "on" else "off"}." else "Selected ${target.name}."
            return Reply(if(preferences.announceMatch) actionText else "Done.")
        }
        return Reply("Action dispatched. This app exposed no verifiable change; I will not repeat it.",false,true)
    }
}
