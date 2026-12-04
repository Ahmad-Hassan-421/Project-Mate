package dev.mate.assistant

import android.content.Context
import dev.mate.commands.FuzzyMatchEngine
import java.security.MessageDigest

/** User-created aliases require an app version, resource identity and an exact current label. */
internal class ScreenElementAliasResolver(private val context: Context) {
    private val store=context.getSharedPreferences("screenAliases",Context.MODE_PRIVATE)
    private fun key(element: ScreenElement): String? {
        if(element.resourceId.isBlank() || element.displayName.isNullOrBlank()) return null
        val version=runCatching { context.packageManager.getPackageInfo(element.packageName,0).let { if(android.os.Build.VERSION.SDK_INT>=28) it.longVersionCode else @Suppress("DEPRECATION") it.versionCode.toLong() } }.getOrNull() ?: return null
        val source="${element.packageName}:$version:${element.resourceId}:${element.role}:${FuzzyMatchEngine.normalize(element.name)}"
        return MessageDigest.getInstance("SHA-256").digest(source.toByteArray()).joinToString("") { "%02x".format(it) }
    }
    fun aliases(element: ScreenElement): List<String> = key(element)?.let { store.getStringSet(it,emptySet())?.toList() }.orEmpty()
    fun save(element: ScreenElement, alias: String): Boolean {
        val key=key(element) ?: return false
        val value=alias.trim().take(60)
        if(value.isBlank()) return false
        store.edit().putStringSet(key,(store.getStringSet(key,emptySet()).orEmpty()+value).toList().takeLast(6).toSet()).apply()
        return true
    }
    fun clear() { store.edit().clear().apply() }
    fun remove(element: ScreenElement) { key(element)?.let { store.edit().remove(it).apply() } }
}
