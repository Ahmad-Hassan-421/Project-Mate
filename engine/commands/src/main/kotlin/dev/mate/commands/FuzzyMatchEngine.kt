package dev.mate.commands

import java.text.Normalizer
import java.util.Locale
import kotlin.math.*

data class MatchCandidate(val id: String, val labels: List<String>, val enabled: Boolean = true,
    val actionable: Boolean = true, val context: Double = 1.0)
data class RankedMatch(val candidate: MatchCandidate, val score: Double, val exact: Boolean)
data class MatchDecision(val ranked: List<RankedMatch>, val selected: RankedMatch?, val ambiguous: Boolean)

/** Pure, bounded matcher shared by screen selection and unit tests. No contact-name exceptions. */
object FuzzyMatchEngine {
    private val vocabulary = mapOf("notifications" to "notification", "alerts" to "notification", "alert" to "notification",
        "preferences" to "settings", "preference" to "settings", "find" to "search", "magnifying glass" to "search",
        "search box" to "search", "search query" to "search", "reels" to "reel", "messages" to "message",
        "inbox" to "message", "dm" to "message", "dms" to "message", "options" to "menu", "more options" to "menu",
        "return" to "back")
    fun normalize(raw: String): String {
        val tokens = Normalizer.normalize(raw, Normalizer.Form.NFKC).lowercase(Locale.ROOT)
            .replace(Regex("[^\\p{L}\\p{N}]+"), " ").trim().split(Regex("\\s+"))
            .filter { it.isNotBlank() && it !in setOf("the", "a", "an", "please") }
        val trimmed = tokens.filter { it !in setOf("button", "icon") }
        val key = (if (trimmed.isNotEmpty()) trimmed else tokens).joinToString(" ")
        val identity = key.replace(" ", "")
        if (identity == "myself" || identity == "myselfyou") return "myself"
        return vocabulary[key] ?: key
    }
    fun rank(query: String, candidates: List<MatchCandidate>, fuzzy: Boolean = true,
        threshold: Double = .75, margin: Double = .10): MatchDecision {
        val key = normalize(query.take(120))
        if (key.isEmpty()) return MatchDecision(emptyList(), null, false)
        val ranked = candidates.filter { it.enabled && it.actionable }.mapNotNull { candidate ->
            val labels = candidate.labels.map { normalize(it.take(120)) }.filter(String::isNotBlank)
            val exact = labels.any { it == key }
            val score = if (exact) 1.0 else if (fuzzy && key.length >= 3)
                labels.maxOfOrNull { similarity(key, it, candidate.context) } ?: 0.0 else 0.0
            if (score > 0.0) RankedMatch(candidate, score, exact) else null
        }.sortedWith(compareByDescending<RankedMatch> { it.exact }.thenByDescending { it.score })
        val best = ranked.firstOrNull() ?: return MatchDecision(ranked, null, false)
        if(best.score + 1e-9 < threshold.coerceIn(.5,1.0)) return MatchDecision(ranked,null,false)
        val second = ranked.getOrNull(1)
        val ambiguous = second != null && !(best.exact && !second.exact) && best.score - second.score < margin.coerceIn(.01, .5)
        return MatchDecision(ranked, best.takeUnless { ambiguous }, ambiguous)
    }
    fun similarity(a: String, b: String, context: Double = 1.0): Double {
        if (a == b) return 1.0
        if (a.isEmpty() || b.isEmpty() || min(a.length, b.length) < 3) return 0.0
        val character = jaroWinkler(a, b)
        val edit = 1.0 - distance(a, b).toDouble() / max(a.length, b.length)
        val aa = a.split(' '); val bb = b.split(' ')
        // Symmetric best-token coverage prevents a long row from matching on one common word.
        val token = (aa.map { x -> bb.maxOf { jaroWinkler(x, it) } }.average() +
            bb.map { x -> aa.maxOf { jaroWinkler(x, it) } }.average()) / 2
        val prefixLength = a.zip(b).takeWhile { it.first == it.second }.size
        val prefix = if ((a.startsWith(b) || b.startsWith(a)) && min(a.length, b.length) >= 4) .95
            else prefixLength.toDouble() / max(a.length, b.length)
        val phonetic = if (soundex(a) == soundex(b)) 1.0 else 0.0
        // 25% Jaro-Winkler, 20% tokens, 15% edit, 15% prefix, 10% phonetic, 15% role/context.
        val score = .25*character + .20*token + .15*edit + .15*prefix + .10*phonetic + .15*context.coerceIn(0.0, 1.0)
        // Context alone must never rescue unrelated text or very short prefixes.
        return if (character < .65 || (min(a.length, b.length) == 3 && edit < .6)) 0.0 else score.coerceIn(0.0, 1.0)
    }
    private fun distance(a: String, b: String): Int {
        var previous = IntArray(b.length + 1) { it }
        for (i in a.indices) {
            val current = IntArray(b.length + 1); current[0] = i+1
            for (j in b.indices) current[j+1] = minOf(current[j]+1, previous[j+1]+1, previous[j] + if (a[i] == b[j]) 0 else 1)
            previous = current
        }
        return previous.last()
    }
    private fun soundex(text: String): String {
        val letters = text.filter { it in 'a'..'z' }
        if (letters.isEmpty()) return text
        fun code(c: Char) = when(c) { in "bfpv" -> '1'; in "cgjkqsxz" -> '2'; in "dt" -> '3'; 'l' -> '4'; in "mn" -> '5'; 'r' -> '6'; else -> '0' }
        var previous = code(letters.first())
        val result = StringBuilder().append(letters.first())
        for (c in letters.drop(1)) { val next = code(c); if (next != '0' && next != previous) result.append(next); previous = next }
        return result.toString().take(4).padEnd(4, '0')
    }
    private fun jaroWinkler(a: String, b: String): Double {
        if (a == b) return 1.0
        if (a.isEmpty() || b.isEmpty()) return 0.0
        val range = (max(a.length,b.length)/2-1).coerceAtLeast(0)
        val left = BooleanArray(a.length); val right = BooleanArray(b.length)
        var matches = 0
        for (i in a.indices) for (j in max(0,i-range)..min(b.lastIndex,i+range)) {
            if (!right[j] && a[i] == b[j]) { left[i]=true; right[j]=true; matches++; break }
        }
        if (matches == 0) return 0.0
        val ma = a.filterIndexed { i,_ -> left[i] }; val mb = b.filterIndexed { i,_ -> right[i] }
        val transpositions = ma.zip(mb).count { it.first != it.second } / 2.0
        val score = (matches.toDouble()/a.length + matches.toDouble()/b.length + (matches-transpositions)/matches)/3
        val prefix = a.zip(b).take(4).takeWhile { it.first == it.second }.size
        return if (score > .7) score + prefix*.1*(1-score) else score
    }
}

/** Command-start time is independent of utterance length and provider silence detection. */
class CommandListeningWindow(private val timeoutMs: Long = VoiceTurnPolicy.DEFAULT_COMMAND_START_MS) {
    private var readyAt: Long? = null
    var speechStarted: Boolean = false; private set
    fun ready(now: Long) { if (readyAt == null) readyAt = now }
    fun speech() { speechStarted = true }
    fun remaining(now: Long): Long = if (speechStarted || readyAt == null) Long.MAX_VALUE
        else (timeoutMs - (now - readyAt!!)).coerceAtLeast(0)
    fun expired(now: Long) = remaining(now) == 0L
}
