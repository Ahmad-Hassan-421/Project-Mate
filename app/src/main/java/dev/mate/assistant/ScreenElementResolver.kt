package dev.mate.assistant

import android.view.accessibility.AccessibilityNodeInfo
import java.util.Locale

internal object ScreenElementResolver {
    fun normalize(text: String): String = text.lowercase(Locale.ROOT)
        .replace(Regex("[^\\p{L}\\p{N}]+"), " ").trim()
    private fun words(text: String): Set<String> = normalize(text).split(' ').filter { it.isNotBlank() && it !in setOf("the", "a", "an", "button", "icon", "view", "text", "image") }
        .map { if (it.length > 4) it.removeSuffix("s") else it }.toSet()
    fun actionable(node: AccessibilityNodeInfo): AccessibilityNodeInfo? =
        generateSequence(node) { it.parent }.take(12).firstOrNull { it.isClickable && it.isEnabled && it.isVisibleToUser }
    fun resolve(nodes: List<AccessibilityNodeInfo>, target: String): List<AccessibilityNodeInfo> {
        val key = normalize(target)
        if (key == "first result") {
            if (android.os.Build.VERSION.SDK_INT < 28) return emptyList()
            val headings = nodes.filter { node ->
                node.isVisibleToUser && node.isHeading && !node.text.isNullOrBlank() &&
                    generateSequence(node) { it.parent }.take(5).any { it.viewIdResourceName?.contains("result", true) == true }
            }.mapNotNull(::actionable).distinct().sortedBy { node ->
                android.graphics.Rect().also(node::getBoundsInScreen).top
            }
            return headings.take(1)
        }
        val synonyms = mapOf("notification" to "notifications", "menu" to "more options", "search" to "search query")
        val requested = words(target)
        val ranked = nodes.filter { it.isVisibleToUser && !it.isPassword }.mapNotNull { node ->
            val click = actionable(node) ?: return@mapNotNull null
            val text = normalize(node.text?.toString().orEmpty())
            val description = normalize(node.contentDescription?.toString().orEmpty())
            val id = normalize(node.viewIdResourceName?.substringAfterLast('/')?.replace('_', ' ').orEmpty())
            val score = when {
                description == key -> 100
                text == key -> 98
                requested.isNotEmpty() && words(description) == requested -> 90
                requested.isNotEmpty() && words(text) == requested -> 88
                synonyms[key] == description || synonyms[key] == text -> 86
                requested.isNotEmpty() && words(id) == requested -> 82
                else -> 0
            }
            if (score == 0) null else click to score
        }.groupBy { it.first }.map { (node, matches) -> node to matches.maxOf { it.second } }
        val best = ranked.maxOfOrNull { it.second } ?: return emptyList()
        return ranked.filter { it.second == best }.map { it.first }
    }
}
