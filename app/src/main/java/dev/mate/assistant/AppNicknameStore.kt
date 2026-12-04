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

    fun clear() { store.edit().clear().apply() }
}
