package dev.mate.assistant

import android.content.Context
import java.util.UUID

/** Provides a stable local device identifier for sync-ready entities (uuid, updatedAt, originDeviceId). */
internal object DeviceIdentity {
    private const val PREF = "mate_device_meta"
    private const val KEY_ID = "origin_device_id"

    @Volatile
    private var cached: String? = null

    fun id(context: Context): String {
        cached?.let { return it }
        val prefs = context.getSharedPreferences(PREF, Context.MODE_PRIVATE)
        val existing = prefs.getString(KEY_ID, null)
        if (!existing.isNullOrBlank()) {
            cached = existing
            return existing
        }
        val created = "android-" + UUID.randomUUID().toString()
        prefs.edit().putString(KEY_ID, created).apply()
        cached = created
        return created
    }
}
