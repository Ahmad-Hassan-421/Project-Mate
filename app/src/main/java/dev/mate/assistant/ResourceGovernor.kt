package dev.mate.assistant

import android.app.ActivityManager
import android.content.ComponentCallbacks2
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.os.Build
import android.os.PowerManager

/**
 * Low-RAM & battery governor targeted for resource-constrained smartphones (e.g. C51000000021345).
 * Automatically unloads local SLM weights on idle timeout, memory trim, or thermal/battery pressure,
 * cleanly downshifting Auton 2.0 to Tier-1 Reflex + Heuristic mode without crashes.
 */
internal class ResourceGovernor(private val app: MateApp) {

    data class ResourceSnapshot(
        val availRamMb: Long,
        val lowMemory: Boolean,
        val batteryPercent: Int,
        val isCharging: Boolean,
        val powerSaveMode: Boolean,
        val thermalSevere: Boolean
    )

    private fun memoryInfo(): ActivityManager.MemoryInfo {
        val am = app.getSystemService(ActivityManager::class.java)
        val memInfo = ActivityManager.MemoryInfo()
        am?.getMemoryInfo(memInfo)
        return memInfo
    }

    fun hasMemoryHeadroom(requiredMb: Long): Boolean {
        val memory = memoryInfo()
        return !memory.lowMemory && memory.availMem / (1024L * 1024L) >= requiredMb
    }

    fun snapshot(): ResourceSnapshot {
        val memInfo = memoryInfo()
        val batteryIntent = app.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val level = batteryIntent?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
        val scale = batteryIntent?.getIntExtra(BatteryManager.EXTRA_SCALE, -1) ?: -1
        val pct = if (level >= 0 && scale > 0) level * 100 / scale else 100
        val status = batteryIntent?.getIntExtra(BatteryManager.EXTRA_STATUS, -1) ?: -1
        val charging = status == BatteryManager.BATTERY_STATUS_CHARGING || status == BatteryManager.BATTERY_STATUS_FULL

        val pm = app.getSystemService(PowerManager::class.java)
        val powerSave = pm?.isPowerSaveMode == true
        val thermalSevere = if (Build.VERSION.SDK_INT >= 29 && pm != null) {
            pm.currentThermalStatus >= PowerManager.THERMAL_STATUS_SEVERE
        } else false

        return ResourceSnapshot(
            availRamMb = memInfo.availMem / (1024L * 1024L),
            lowMemory = memInfo.lowMemory,
            batteryPercent = pct,
            isCharging = charging,
            powerSaveMode = powerSave,
            thermalSevere = thermalSevere
        )
    }

    fun enforceDiscipline(trimLevel: Int? = null): Boolean {
        val trimTriggered = trimLevel != null && trimLevel >= ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW
        if (trimTriggered || snapshot().let {
                it.lowMemory || it.availRamMb < 400L || it.thermalSevere || (it.powerSaveMode && !it.isCharging)
            }
        ) {
            app.auton.llmEngine.evictOnMemoryPressure()
            app.auton.slmProvider.release()
            return true
        }
        app.auton.llmEngine.unloadIfIdle()
        return false
    }

    fun healthSummary(): String {
        val s = snapshot()
        val chargeTag = if (s.isCharging) "charging" else "${s.batteryPercent}%"
        val modeTag = if (s.lowMemory || s.powerSaveMode || s.thermalSevere) "Eco/Low-RAM" else "Normal"
        return "${s.availRamMb} MB RAM free · Battery $chargeTag · $modeTag"
    }
}
