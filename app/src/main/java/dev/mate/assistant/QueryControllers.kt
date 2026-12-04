package dev.mate.assistant

import android.app.SearchManager
import android.content.*
import android.net.*
import android.view.accessibility.AccessibilityNodeInfo
import dev.mate.commands.Reply
import kotlinx.coroutines.*

internal abstract class QueryController(protected val app: MateApp, protected val engine: AccessibilityEngine) {
    abstract val name: String
    abstract val packages: Set<String>
    protected open val replaceQuery = false
    protected open val preferSubmitButton = false
    protected var baseline = emptySet<String>()
    protected var question = ""
    private var submitted = false
    abstract suspend fun prepare(context: Context)
    protected open fun validateField(node: AccessibilityNodeInfo) {}
    protected suspend fun awaitInput() {
        app.orchestrator.phase(ExecutionState.FOCUSING_INPUT, "Focusing query input…")
        withTimeout(14000) {
            var tapped = false
            while (true) {
                val root = runCatching { engine.root(packages) }.getOrNull()
                if (root == null) { delay(200); continue }
                if (runCatching { validateField(engine.field(packages)); engine.focus(packages) }.isSuccess) return@withTimeout
                if (!tapped) {
                    val nodes = engine.nodes(root)
                    val targets = listOf("Search", "Ask Gemini", "Search query").flatMap {
                        ScreenElementResolver.resolve(nodes, it)
                    }.distinct()
                    if (targets.size == 1) { targets.single().performAction(AccessibilityNodeInfo.ACTION_CLICK); tapped = true }
                }
                delay(200)
            }
        }
    }
    suspend fun enter(text: String) {
        app.orchestrator.phase(ExecutionState.ENTERING_TEXT, "Entering question…")
        check(!submitted) { "This query was already submitted." }
        check(text.isNotBlank()) { "Say a non-empty question." }
        awaitInput()
        question = text
        baseline = engine.readable(packages).toSet()
        val field = engine.field(packages)
        validateField(field)
        val existing = engine.value(field)
        // Clearing an existing composer requires explicit user replacement.
        check(replaceQuery || existing.isBlank() || existing == text) { "$name already contains text. Clear it or explicitly replace it first." }
        val entered = engine.type(text, replaceQuery || existing == text, packages)
        check(entered.completed) { entered.body }
    }
    protected fun requireNetwork() {
        val network = app.getSystemService(ConnectivityManager::class.java)
        check(network.getNetworkCapabilities(network.activeNetwork)?.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) == true) {
            "$name needs an internet connection. The question has not been submitted."
        }
    }
    suspend fun submit(): Reply {
        check(!submitted) { "This query was already submitted. I will not send it again." }
        requireNetwork()
        check(question.isNotBlank()) { "No question is ready to submit." }
        withTimeout(4000) {
            while (engine.service.applicationRoot() == null) delay(120)
        }
        app.orchestrator.phase(ExecutionState.SUBMITTING, "Submitting question…")
        submitted = true // Dispatch is attempted once, including uncertain outcomes.
        val result = engine.submit(packages, true, preferSubmitButton)
        check(result.completed || result.dispatched) { result.body }
        app.orchestrator.phase(ExecutionState.WAITING_FOR_RESPONSE, "Waiting for $name…")
        return readAnswer()
    }
    protected abstract suspend fun readAnswer(): Reply
    protected open fun lines(): List<String> = engine.readable(packages).filter { it !in baseline && usefulLine(it) }
    protected fun usefulLine(line: String): Boolean =
        line != question && line.length >= 30 &&
            !Regex("signed in|google account|manage your|@[a-z0-9.-]+\\.[a-z]{2,}", RegexOption.IGNORE_CASE).containsMatchIn(line) &&
            !Regex("^(search|home|discover|images|videos|news|shopping|maps|sign in|all|share|copy|listen|google|gemini)$",
                RegexOption.IGNORE_CASE).matches(line) &&
            !line.contains("Gemini can make mistakes", true) && !line.contains("Check important info", true)
    protected fun result(lines: List<String>): Reply {
        check(lines.isNotEmpty()) { "No new readable $name answer was exposed." }
        app.orchestrator.rememberReading(name, engine.pkg(), lines)
        val preview = "$name. " + lines.take(app.preferences.lines).joinToString("\n")
        app.reader.prepare(engine.service, lines, preview, ::lines)
        return Reply(preview)
    }
}

internal class GoogleSearchController(app: MateApp, engine: AccessibilityEngine) : QueryController(app, engine) {
    override val name = "Google results"
    override val replaceQuery = true
    override fun lines(): List<String> {
        val root = engine.root(packages)
        check(engine.nodes(root).none { it.viewIdResourceName?.contains("robin") == true }) { "Google search switched to Gemini. Task stopped." }
        return engine.readable(packages).filter { it !in baseline && usefulLine(it) }
    }
    override fun validateField(node: AccessibilityNodeInfo) {
        check(node.viewIdResourceName?.contains("robin", true) != true && node.hintText?.toString()?.contains("Gemini", true) != true) {
            "Google search switched to a different interface. Task stopped."
        }
    }
    override var packages: Set<String> = setOf("com.google.android.googlequicksearchbox")
        private set
    override suspend fun prepare(context: Context) {
        if (app.preferences.autoSubmit) requireNetwork()
        val google = "com.google.android.googlequicksearchbox"
        val launcher = app.packageManager.getLaunchIntentForPackage(google)
        val controls = engine.service
        if (launcher != null) {
            val intent = Intent(SearchManager.INTENT_ACTION_GLOBAL_SEARCH).setPackage(google).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            if (intent.resolveActivity(app.packageManager) != null) controls.startActivity(intent)
            else controls.startActivity(launcher.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        } else {
            check(app.preferences.browserFallback) { "Google app is unavailable. Enable browser fallback in Agent settings." }
            val browser = Intent(Intent.ACTION_VIEW, Uri.parse("https://www.google.com/"))
            val defaultTarget = browser.resolveActivity(app.packageManager)
            val chosenPackage = if (defaultTarget != null && defaultTarget.packageName != "android") {
                defaultTarget.packageName
            } else {
                app.packageManager.queryIntentActivities(browser, android.content.pm.PackageManager.MATCH_DEFAULT_ONLY)
                    .mapNotNull { it.activityInfo?.packageName }
                    .firstOrNull { it != "android" && !AppAccessPolicy.blocksPackage(it) }
                    ?: error("No browser is installed.")
            }
            packages = setOf(chosenPackage)
            browser.setPackage(chosenPackage).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            controls.startActivity(browser)
        }
        withTimeout(12000) { while (controls.currentPackage() !in packages) delay(120) }
        awaitInput()
    }
    override suspend fun readAnswer(): Reply {
        var previous = emptyList<String>()
        var stableAt = android.os.SystemClock.elapsedRealtime()
        return withTimeout(25000) {
            while (true) {
                val current = lines()
                if (current != previous) { previous = current; stableAt = android.os.SystemClock.elapsedRealtime() }
                if (current.isNotEmpty() && android.os.SystemClock.elapsedRealtime() - stableAt >= 2000)
                    return@withTimeout result(current)
                delay(250)
            }
            @Suppress("UNREACHABLE_CODE") error("No readable Google result.")
        }
    }
}

internal class GeminiAppController(app: MateApp, engine: AccessibilityEngine) : QueryController(app, engine) {
    override val name = "Gemini answer"
    override val preferSubmitButton = true
    override fun validateField(node: AccessibilityNodeInfo) {
        check(node.packageName.toString() == "com.google.android.apps.bard" ||
            node.viewIdResourceName?.contains("robin", true) == true || node.hintText?.toString()?.contains("Gemini", true) == true) {
            "Gemini's composer is unavailable. Task stopped."
        }
    }
    override val packages = setOf("com.google.android.apps.bard", "com.google.android.googlequicksearchbox")
    override suspend fun prepare(context: Context) {
        if (app.preferences.autoSubmit) requireNetwork()
        val launcher = app.packageManager.getLaunchIntentForPackage("com.google.android.apps.bard")
            ?: error("The Gemini app is not installed or launchable.")
        engine.service.startActivity(launcher.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        withTimeout(15000) { while (engine.service.currentPackage() !in packages) delay(120) }
        withTimeout(15000) {
            while (true) {
                val root = runCatching { engine.root(packages) }.getOrNull()
                if (root != null && (root.packageName.toString() == "com.google.android.apps.bard" ||
                    engine.nodes(root).any { "${it.text} ${it.contentDescription}".contains("gemini", true) })) break
                delay(200)
            }
        }
        awaitInput()
    }
    override suspend fun readAnswer(): Reply {
        var previous = emptyList<String>()
        var stableAt = android.os.SystemClock.elapsedRealtime()
        return withTimeout(60000) {
            while (true) {
                val root = engine.root(packages)
                val nodes = engine.nodes(root).filter { it.isVisibleToUser }
                check(root.packageName.toString() == "com.google.android.apps.bard" || nodes.any { it.viewIdResourceName?.contains("robin") == true }) { "Gemini screen changed. Task stopped." }
                val generating = nodes.any { Regex("stop (?:response|generating|generation)", RegexOption.IGNORE_CASE)
                    .containsMatchIn("${it.text} ${it.contentDescription}") }
                val completedControl = nodes.any { Regex("\\b(copy|good response|bad response|regenerate|retry)\\b", RegexOption.IGNORE_CASE)
                    .containsMatchIn("${it.text} ${it.contentDescription}") }
                val readyComposer = nodes.any { node ->
                    node.viewIdResourceName?.contains("assistant_robin_chat_input_mic_btn") == true &&
                        engine.nodes(node).any { it.isEnabled && it.isClickable }
                } && runCatching { engine.value(engine.field(packages)).isBlank() }.getOrDefault(false)
                val current = lines()
                if (current != previous) { previous = current; stableAt = android.os.SystemClock.elapsedRealtime() }
                if (!generating && (completedControl || readyComposer) && current.isNotEmpty() &&
                    android.os.SystemClock.elapsedRealtime() - stableAt >= (if (completedControl) 2500 else 6000)) return@withTimeout result(current)
                delay(300)
            }
            @Suppress("UNREACHABLE_CODE") error("Gemini completion could not be verified.")
        }
    }
}
