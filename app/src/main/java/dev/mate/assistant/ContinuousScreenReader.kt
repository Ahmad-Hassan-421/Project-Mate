package dev.mate.assistant

import android.graphics.Rect
import android.os.SystemClock
import dev.mate.commands.FuzzyMatchEngine
import dev.mate.commands.Reply
import kotlinx.coroutines.*
import kotlin.coroutines.resume

internal class ContinuousScreenReader(private val app: MateApp) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private data class Cursor(val service: MateControls, val pkg: String, val window: Int,
        val first: List<String>, val reply: String, val prior: List<String> = emptyList(),
        val continuation: (() -> List<String>)? = null)
    private data class Hit(val line: Int, val offset: Int, val length: Int)
    private data class Choices(val cursor: Cursor, val fingerprint: String, val hits: List<Hit>, val expires: Long)
    private var prepared: Cursor? = null
    private var choices: Choices? = null
    private var job: Job? = null
    private data class Position(val pkg: String, val window: Int, val digest: String)
    private var lastPosition: Position? = null
    private var bookmark: Position? = null
    private fun digest(line: String): String = java.security.MessageDigest.getInstance("SHA-256")
        .digest(line.trim().toByteArray()).joinToString("") { "%02x".format(it) }

    fun savePosition(): Reply {
        val position = lastPosition ?: return Reply("There is no current reading position.", false)
        val service = MateControls.active ?: return Reply("Enable Mate screen controls first.", false)
        val root = AccessibilityEngine(service).root(setOf(position.pkg))
        if (root.windowId != position.window) return Reply("Return to the original reading window first.", false)
        bookmark = position
        return Reply("Saved the reading position for this session.")
    }

    fun resumePosition(): Reply {
        val position = bookmark ?: return Reply("There is no saved reading position.", false)
        val service = MateControls.active ?: return Reply("Enable Mate screen controls first.", false)
        val engine = AccessibilityEngine(service)
        val root = engine.root(setOf(position.pkg))
        if (root.windowId != position.window) return Reply("The original reading window is unavailable.", false)
        val content = lines(engine)
        val matches = content.indices.filter { digest(content[it]) == position.digest }
        val index = matches.singleOrNull() ?: return Reply("The saved passage is not uniquely visible. Return to it first.", false)
        val response = "Resuming from the saved position."
        prepared = Cursor(service, position.pkg, position.window, content.drop(index), response, content.take(index))
        return Reply(response)
    }
    val running get() = job?.isActive == true
    val awaitingChoice get() = choices?.let { SystemClock.elapsedRealtime() < it.expires } == true

    fun clearChoices() {
        choices = null
        MateControls.active?.assistantPanel?.closeChoice()
    }

    fun clearPrivateState() { lastPosition = null; bookmark = null }

    fun stop(resumeVoice: Boolean = false) {
        val wasRunning = running
        job?.cancel()
        job = null
        prepared = null
        if (wasRunning) {
            app.speaker.stop()
            if (resumeVoice) BroVoiceService.active?.finishReading()
            else BroVoiceService.active?.stopReadingOnly()
        }
        clearChoices()
    }

    fun prepare(service: MateControls, first: List<String>, reply: String, continuation: (() -> List<String>)? = null) {
        val engine = AccessibilityEngine(service)
        val root = engine.root()
        prepared = Cursor(service, root.packageName.toString(), root.windowId, first, reply, continuation = continuation)
    }

    private fun lines(engine: AccessibilityEngine): List<String> {
        val chrome = setOf("home", "back", "search", "more options", "menu", "share", "copy",
            "notifications", "sign in", "settings", "send", "close", "learn more")
        val sensitive = Regex("\\b(otp|verification code|password|passcode|card number|cvv|signed in as)\\b|\\b\\d{13,19}\\b|\\S+@\\S+",
            RegexOption.IGNORE_CASE)
        return engine.nodes(engine.root()).filter { node ->
            node.isVisibleToUser && !node.isEditable && !node.isPassword && !node.text.isNullOrBlank() &&
                node.className?.toString()?.endsWith("Button") != true
        }.sortedWith(compareBy({ Rect().also(it::getBoundsInScreen).top }, { Rect().also(it::getBoundsInScreen).left }))
            .flatMap { it.text.toString().lines() }.map(String::trim)
            .filter { it.isNotBlank() && it.lowercase() !in chrome && !sensitive.containsMatchIn(it) }
            .take(250)
    }

    fun read(service: MateControls, target: String? = null): Reply {
        val engine = AccessibilityEngine(service)
        val root = engine.root()
        val content = lines(engine)
        if (content.isEmpty()) return Reply("This screen exposes no readable text.", false)
        val cursor = Cursor(service, root.packageName.toString(), root.windowId, content, "Reading the screen.")
        if (target == null) {
            app.orchestrator.rememberReading("Screen", cursor.pkg, content)
            prepared = cursor
            return Reply(cursor.reply)
        }
        val exact = Regex("(?<![\\p{L}\\p{N}])" + Regex.escape(target) + "(?![\\p{L}\\p{N}])",
            RegexOption.IGNORE_CASE)
        val hits = content.flatMapIndexed { index, line ->
            exact.findAll(line).map { Hit(index, it.range.first, it.value.length) }.toList()
        }
        val preferences = app.preferences
        val approximate = if (hits.isEmpty() && preferences.fuzzyEnabled) {
            val wordCount = target.trim().split(Regex("\\s+")).size.coerceIn(1, 8)
            val scored = content.flatMapIndexed { index, line ->
                val words = Regex("[\\p{L}\\p{N}]+").findAll(line).toList()
                words.windowed(wordCount).map { span ->
                    val start = span.first().range.first
                    val end = span.last().range.last + 1
                    val score = FuzzyMatchEngine.similarity(FuzzyMatchEngine.normalize(target),
                        FuzzyMatchEngine.normalize(line.substring(start, end)))
                    Hit(index, start, end - start) to score
                }
            }.filter { it.second >= preferences.matchThreshold }.sortedByDescending { it.second }
            scored.takeWhile { scored.first().second - it.second < preferences.matchMargin }.map { it.first }
        } else hits
        if (approximate.isEmpty()) return Reply("I couldn't find that phrase in the visible text.", false)
        if (approximate.size == 1) return prepareAt(cursor, approximate.single())
        val options = approximate.take(12)
        choices = Choices(cursor, service.explorer.understanding.capture(true).fingerprint,
            options, SystemClock.elapsedRealtime() + 30000)
        service.assistantPanel.choose("Choose where to start", options.map {
            val line = content[it.line]
            val start = (it.offset - 30).coerceAtLeast(0)
            val end = (it.offset + it.length + 34).coerceAtMost(line.length)
            val excerpt = line.substring(start, it.offset) + "‹" +
                line.substring(it.offset, it.offset + it.length) + "›" + line.substring(it.offset + it.length, end)
            if (start > 0) "…$excerpt" else excerpt
        }) { service.runPanelCommand("from " + (it + 1)) }
        return Reply("I found several matches. Say from and the number.")
    }

    fun choose(number: Int): Reply {
        val pending = choices?.takeIf { awaitingChoice }
            ?: return Reply("The reading choice expired. Ask me to find the phrase again.", false)
        val current = pending.cursor.service.explorer.understanding.capture(true)
        if (current.fingerprint != pending.fingerprint) {
            clearChoices()
            return Reply("The screen changed. Ask me to find the phrase again.", false)
        }
        val hit = pending.hits.getOrNull(number - 1) ?: return Reply("Choose a number from the current list.", false)
        clearChoices()
        return prepareAt(pending.cursor, hit)
    }

    private fun prepareAt(cursor: Cursor, hit: Hit): Reply {
        val first = cursor.first[hit.line].substring(hit.offset)
        val prior = cursor.first.take(hit.line + if (hit.offset > 0) 1 else 0)
        val remaining = listOf(first) + cursor.first.drop(hit.line + 1)
        app.orchestrator.rememberReading("Screen", cursor.pkg, remaining)
        prepared = cursor.copy(first = remaining, prior = prior)
        return Reply(cursor.reply)
    }

    fun play(reply: String): Boolean {
        val cursor = prepared?.takeIf { it.reply == reply } ?: return false
        prepared = null
        job?.cancel()
        job = scope.launch(start = CoroutineStart.LAZY) {
            val engine = AccessibilityEngine(cursor.service)
            val spoken = cursor.prior.mapTo(LinkedHashSet()) { it.trim().replace(Regex("\\s+"), " ") }
            val original = cursor.first
            var next = original
            var stagnant = 0
            val voice = BroVoiceService.active
            try {
                voice?.beginReading()
                cursor.service.showExecution("Reading screen")
                while (true) {
                    ensureActive()
                    val current = engine.root(setOf(cursor.pkg))
                    if (current.windowId != cursor.window) break
                    val fresh = next.filter { spoken.add(it.trim().replace(Regex("\\s+"), " ")) }
                    if (fresh.isEmpty()) stagnant++ else stagnant = 0
                    if (stagnant >= 2) break
                    for (line in fresh) {
                        ensureActive()
                        val now = engine.root(setOf(cursor.pkg))
                        if (now.windowId != cursor.window) return@launch
                        lastPosition = Position(cursor.pkg, cursor.window, digest(line))
                        speakLine(line)
                    }
                    if (spoken.size >= 4000) break
                    if (!engine.move("up", scroll = true).completed) break
                    delay(320)
                    next = cursor.continuation?.invoke() ?: lines(engine)
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: IllegalStateException) {
                // An inaccessible or changed app is a terminal boundary for this reading session.
            } finally {
                cursor.service.showExecution(null)
                if (isActive) voice?.finishReading()
            }
        }.also { it.start() }
        return true
    }

    private suspend fun speakLine(line: String) = suspendCancellableCoroutine<Unit> { continuation ->
        app.speaker.say(line) { if (continuation.isActive) continuation.resume(Unit) }
        continuation.invokeOnCancellation { app.speaker.stop() }
    }
}
