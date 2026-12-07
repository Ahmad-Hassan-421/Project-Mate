package dev.mate.assistant

import android.content.Context
import android.content.Intent
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.media.AudioManager
import android.os.SystemClock
import android.provider.AlarmClock
import android.view.KeyEvent
import dev.mate.commands.AgentCommand
import dev.mate.commands.ExecutionOutcome
import dev.mate.commands.Reply
import java.util.Locale

/** Executes local hardware, media, volume, alarm, and timer controls without network access. */
internal class DeviceControlExecutor(private val app: MateApp) {
    @Volatile private var torchActive = false
    private var torchRegistered = false

    private fun cameraWithFlash(manager: CameraManager): String? {
        if (!torchRegistered) {
            runCatching {
                manager.registerTorchCallback(object : CameraManager.TorchCallback() {
                    override fun onTorchModeChanged(cameraId: String, enabled: Boolean) {
                        torchActive = enabled
                    }
                }, android.os.Handler(app.mainLooper))
                torchRegistered = true
            }
        }
        return runCatching {
            manager.cameraIdList.firstOrNull { id ->
                manager.getCameraCharacteristics(id).get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
            }
        }.getOrNull()
    }

    fun execute(context: Context, cmd: AgentCommand.DeviceControl, showVolumeUi: Boolean = true): Reply {
        return when (cmd.kind) {
            "flashlight_on", "flashlight_off", "flashlight_toggle" -> {
                val manager = app.getSystemService(CameraManager::class.java)
                    ?: return Reply("Flashlight service is unavailable.", false)
                val id = cameraWithFlash(manager)
                    ?: return Reply("No camera flashlight is available on this device.", false)
                val target = when (cmd.kind) {
                    "flashlight_on" -> true
                    "flashlight_off" -> false
                    else -> !torchActive
                }
                return try {
                    manager.setTorchMode(id, target)
                    torchActive = target
                    Reply(if (target) "Flashlight turned on." else "Flashlight turned off.")
                } catch (_: Exception) {
                    Reply("Android could not change the flashlight right now.", false)
                }
            }
            "media_play", "media_pause", "media_next", "media_prev" -> {
                val audio = app.getSystemService(AudioManager::class.java)
                    ?: return Reply("Audio service is unavailable.", false)
                val keyCode = when (cmd.kind) {
                    "media_play" -> KeyEvent.KEYCODE_MEDIA_PLAY
                    "media_pause" -> KeyEvent.KEYCODE_MEDIA_PAUSE
                    "media_next" -> KeyEvent.KEYCODE_MEDIA_NEXT
                    else -> KeyEvent.KEYCODE_MEDIA_PREVIOUS
                }
                val now = SystemClock.uptimeMillis()
                audio.dispatchMediaKeyEvent(KeyEvent(now, now, KeyEvent.ACTION_DOWN, keyCode, 0))
                audio.dispatchMediaKeyEvent(KeyEvent(now, now, KeyEvent.ACTION_UP, keyCode, 0))
                val action = when (cmd.kind) {
                    "media_play" -> "play"
                    "media_pause" -> "pause"
                    "media_next" -> "next track"
                    else -> "previous track"
                }
                Reply("Requested media $action. Check the player for its current state.", ExecutionOutcome.DISPATCH_REQUESTED)
            }
            "volume_up", "volume_down", "volume_mute" -> {
                val audio = app.getSystemService(AudioManager::class.java)
                    ?: return Reply("Audio service is unavailable.", false)
                val dir = when (cmd.kind) {
                    "volume_up" -> AudioManager.ADJUST_RAISE
                    "volume_down" -> AudioManager.ADJUST_LOWER
                    else -> AudioManager.ADJUST_TOGGLE_MUTE
                }
                audio.adjustStreamVolume(AudioManager.STREAM_MUSIC, dir, if (showVolumeUi) AudioManager.FLAG_SHOW_UI else 0)
                Reply(when (cmd.kind) {
                    "volume_up" -> "Increased media volume."
                    "volume_down" -> "Decreased media volume."
                    else -> "Toggled media mute."
                })
            }
            "set_timer" -> {
                val seconds = parseDurationSeconds(cmd.argument)
                    ?: return Reply("Say a timer duration like 5 minutes or 30 seconds.", false)
                val intent = Intent(AlarmClock.ACTION_SET_TIMER)
                    .putExtra(AlarmClock.EXTRA_LENGTH, seconds)
                    .putExtra(AlarmClock.EXTRA_SKIP_UI, false)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                if (intent.resolveActivity(app.packageManager) == null)
                    return Reply("No clock app is available to set a timer.", false)
                runCatching { context.startActivity(intent) }
                    .getOrElse { return Reply("Could not open the clock app for the timer.", false) }
                Reply("Requested a $seconds-second timer. Check your clock app for confirmation.", ExecutionOutcome.DISPATCH_REQUESTED)
            }
            "set_alarm" -> {
                val (hour, minute) = parseClockTime(cmd.argument)
                    ?: return Reply("Say an alarm time like 7:30 am or 18:00.", false)
                val intent = Intent(AlarmClock.ACTION_SET_ALARM)
                    .putExtra(AlarmClock.EXTRA_HOUR, hour)
                    .putExtra(AlarmClock.EXTRA_MINUTES, minute)
                    .putExtra(AlarmClock.EXTRA_SKIP_UI, false)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                if (intent.resolveActivity(app.packageManager) == null)
                    return Reply("No clock app is available to set an alarm.", false)
                runCatching { context.startActivity(intent) }
                    .getOrElse { return Reply("Could not open the clock app for the alarm.", false) }
                Reply("Requested an alarm for %02d:%02d. Check your clock app for confirmation.".format(Locale.ROOT, hour, minute),
                    ExecutionOutcome.DISPATCH_REQUESTED)
            }
            else -> Reply("Unsupported device control.", ExecutionOutcome.UNSUPPORTED)
        }
    }

    companion object {
        fun parseDurationMillis(raw: String?): Long? {
            if (raw.isNullOrBlank()) return null
            val match = Regex("^(\\d+)\\s*(sec|secs|second|seconds|min|mins|minute|minutes|hr|hrs|hour|hours|day|days)$", RegexOption.IGNORE_CASE)
                .matchEntire(raw.trim()) ?: return null
            val n = match.groupValues[1].toLongOrNull() ?: return null
            val mult = when {
                match.groupValues[2].startsWith("sec", true) -> 1_000L
                match.groupValues[2].startsWith("min", true) -> 60_000L
                match.groupValues[2].startsWith("hr", true) || match.groupValues[2].startsWith("h", true) -> 3_600_000L
                else -> 86_400_000L
            }
            return (n * mult).takeIf { it > 0L }
        }
    }

    private fun parseDurationSeconds(raw: String?): Int? =
        parseDurationMillis(raw)?.div(1000L)?.toInt()?.takeIf { it in 1..86400 }

    private fun parseClockTime(raw: String?): Pair<Int, Int>? {
        if (raw.isNullOrBlank()) return null
        val match = Regex("^(\\d{1,2})(?::(\\d{2}))?\\s*(am|pm)?$", RegexOption.IGNORE_CASE)
            .matchEntire(raw.trim()) ?: return null
        var hour = match.groupValues[1].toIntOrNull() ?: return null
        val minute = match.groupValues[2].toIntOrNull() ?: 0
        val ampm = match.groupValues[3].lowercase(Locale.ROOT)
        if (ampm == "pm" && hour in 1..11) hour += 12
        if (ampm == "am" && hour == 12) hour = 0
        return if (hour in 0..23 && minute in 0..59) hour to minute else null
    }
}
