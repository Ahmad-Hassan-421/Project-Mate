package dev.mate.assistant

import android.content.Context
import java.util.Locale

/** Stores user-taught spoken nicknames for installed apps. */
internal class AppNicknameStore(context: Context) {
    private val store = context.getSharedPreferences("appNicknames", Context.MODE_PRIVATE)

    fun save(packageName: String, nickname: String): Boolean {
        val clean = nickname.trim().lowercase(Locale.ROOT).take(40)
        if (packageName.isBlank() || clean.isBlank()) return false
        val current = store.getStringSet(packageName, emptySet()).orEmpty()
        store.edit().putStringSet(packageName, (current + clean).toList().takeLast(6).toSet()).apply()
        return true
    }

    fun aliases(packageName: String): List<String> =
        store.getStringSet(packageName, emptySet())?.toList().orEmpty()

    fun exportAll(): Map<String, List<String>> = store.all.mapNotNull { (pkg, raw) ->
        @Suppress("UNCHECKED_CAST")
        val list = (raw as? Set<String>)?.sorted().orEmpty()
        if (pkg.isBlank() || list.isEmpty()) null else pkg to list
    }.toMap()

    fun replaceAll(entries: Map<String, List<String>>, durable: Boolean = false): Boolean {
        val ed = store.edit().clear()
        entries.forEach { (pkg, aliases) ->
            val clean = aliases.map { it.trim().lowercase(Locale.ROOT).take(40) }
                .filter { it.isNotBlank() }.takeLast(6).toSet()
            if (pkg.isNotBlank() && clean.isNotEmpty()) ed.putStringSet(pkg, clean)
        }
        if (durable) return ed.commit()
        ed.apply()
        return true
    }

    fun clear() { store.edit().clear().apply() }

    fun remove(packageName: String, alias: String) {
        val remaining = store.getStringSet(packageName, emptySet()).orEmpty() - alias
        val editor = store.edit()
        if (remaining.isEmpty()) editor.remove(packageName) else editor.putStringSet(packageName, remaining)
        editor.apply()
    }
}
