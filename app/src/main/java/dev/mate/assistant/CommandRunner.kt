package dev.mate.assistant

import android.app.*
import android.content.*
import android.os.BatteryManager
import dev.mate.commands.*
import java.time.Clock
import java.util.Locale
import java.util.UUID

class CommandRunner(private val app: MateApp) {
    private val dao get() = app.store.exchanges()
    suspend fun run(context: Context, thread: String, input: String, fromVoice: Boolean = false): String {
        return app.orchestrator.run(context, thread, input, fromVoice = fromVoice)
    }
    internal fun readBattery(): Battery? {
        val intent = app.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED)) ?: return null
        val level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
        val scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, -1)
        if (scale <= 0 || level !in 0..scale) return null
        val charging = when (intent.getIntExtra(BatteryManager.EXTRA_STATUS, -1)) {
            BatteryManager.BATTERY_STATUS_CHARGING, BatteryManager.BATTERY_STATUS_FULL -> true
            BatteryManager.BATTERY_STATUS_DISCHARGING, BatteryManager.BATTERY_STATUS_NOT_CHARGING -> false
            else -> null
        }
        return Battery(level * 100 / scale, charging)
    }
}
