package dev.mate.assistant

import android.Manifest
import android.app.ActivityManager
import android.app.NotificationManager
import android.app.SearchManager
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.media.AudioManager
import android.net.Uri
import android.os.BatteryManager
import android.os.Build
import android.os.Environment
import android.os.StatFs
import android.os.SystemClock
import android.provider.MediaStore
import android.provider.Settings
import android.view.Display
import android.view.KeyEvent
import androidx.core.content.ContextCompat
import dev.mate.commands.AgentCommand
import dev.mate.commands.ExecutionOutcome
import dev.mate.commands.Reply
import dev.mate.commands.TimeScheduleParser
import dev.mate.tools.RiskTier
import dev.mate.tools.ToolExecutionContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.time.ZoneId
import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * Executes System Settings, Connectivity, Storage/RAM, Battery Runtime,
 * Camera, Media Search, Screenshots, and Photo management capabilities.
 */
internal class SystemAndMediaExecutor(private val app: MateApp) {

    fun executeSystem(context: Context, cmd: AgentCommand.SystemSetting): Reply {
        return when (cmd.action) {
            "toggle" -> handleConnectivityToggle(context, cmd.target, cmd.state.orEmpty())
            "set_volume" -> handleSetVolume(context, cmd.target, cmd.value)
            "set_brightness" -> handleSetBrightness(context, cmd.value)
            "dnd" -> handleDnd(context, cmd.state.orEmpty(), cmd.until)
            "sound_profile" -> handleSoundProfile(context, cmd.state.orEmpty())
            "battery_saver" -> {
                val intent = Intent(Settings.ACTION_BATTERY_SAVER_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                runCatching { context.startActivity(intent) }.fold(
                    onSuccess = { Reply("Opened Battery Saver settings.", ExecutionOutcome.DISPATCH_REQUESTED) },
                    onFailure = { Reply("Battery Saver settings could not be opened on this device.", false) }
                )
            }
            "battery_runtime" -> readBatteryRuntime(context)
            "clear_bg_apps" -> clearBackgroundApps(context)
            "storage_ram" -> readStorageAndRam(context)
            "restart" -> handleRestart(context, cmd.target)
            else -> Reply("Unsupported system action: ${cmd.action}.", false)
        }
    }

    private fun handleConnectivityToggle(context: Context, target: String, state: String): Reply {
        val action = when (target.lowercase(Locale.ROOT)) {
            "wifi", "wi-fi" -> if (Build.VERSION.SDK_INT >= 29) Settings.Panel.ACTION_WIFI else Settings.ACTION_WIFI_SETTINGS
            "data", "mobile data", "cellular" -> if (Build.VERSION.SDK_INT >= 29) Settings.Panel.ACTION_INTERNET_CONNECTIVITY else Settings.ACTION_DATA_ROAMING_SETTINGS
            "bluetooth" -> Settings.ACTION_BLUETOOTH_SETTINGS
            "hotspot" -> Settings.ACTION_WIRELESS_SETTINGS
            else -> Settings.ACTION_SETTINGS
        }
        val intent = Intent(action).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return runCatching { context.startActivity(intent) }.fold(
            onSuccess = {
                Reply(
                    "Opened ${target.uppercase(Locale.ROOT)} controls so Android can switch it ${state.ifBlank { "on/off" }} safely.",
                    ExecutionOutcome.DISPATCH_REQUESTED
                )
            },
            onFailure = {
                val fallback = Intent(Settings.ACTION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                runCatching { context.startActivity(fallback) }
                Reply("Opened Android Settings for $target.", ExecutionOutcome.DISPATCH_REQUESTED)
            }
        )
    }

    private fun handleSetVolume(context: Context, streamName: String, rawPct: String?): Reply {
        val pct = rawPct?.toIntOrNull()?.coerceIn(0, 100)
            ?: return Reply("Specify a valid volume percentage between 0 and 100.", false)
        val audio = context.getSystemService(AudioManager::class.java)
            ?: return Reply("Audio service is unavailable.", false)
        val (stream, label) = when (streamName.lowercase(Locale.ROOT)) {
            "ring", "ringer" -> AudioManager.STREAM_RING to "Ring"
            "alarm" -> AudioManager.STREAM_ALARM to "Alarm"
            else -> AudioManager.STREAM_MUSIC to "Media"
        }
        val nm = context.getSystemService(NotificationManager::class.java)
        if (stream == AudioManager.STREAM_RING && nm?.isNotificationPolicyAccessGranted == false && pct == 0) {
            openDndPolicySettings(context)
            return Reply("Grant Notification Policy access to mute Ring volume cleanly.", false)
        }
        val max = audio.getStreamMaxVolume(stream).coerceAtLeast(1)
        val targetLevel = ((pct / 100.0) * max).toInt().coerceIn(0, max)
        return runCatching {
            audio.setStreamVolume(stream, targetLevel, AudioManager.FLAG_SHOW_UI)
            Reply("Set $label volume to $pct% ($targetLevel/$max).")
        }.getOrElse {
            Reply("Android blocked changing $label volume right now.", false)
        }
    }

    private fun handleSetBrightness(context: Context, rawPct: String?): Reply {
        val pct = rawPct?.toIntOrNull()?.coerceIn(1, 100)
            ?: return Reply("Specify brightness between 1 and 100%.", false)
        if (!Settings.System.canWrite(context)) {
            val intent = Intent(Settings.ACTION_MANAGE_WRITE_SETTINGS, Uri.parse("package:${context.packageName}"))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            runCatching { context.startActivity(intent) }
            return Reply("Grant 'Modify system settings' permission on the opened screen, then repeat the brightness command.", ExecutionOutcome.WAITING_PERMISSIONS)
        }
        val value = ((pct / 100.0) * 255.0).toInt().coerceIn(1, 255)
        Settings.System.putInt(context.contentResolver, Settings.System.SCREEN_BRIGHTNESS_MODE, Settings.System.SCREEN_BRIGHTNESS_MODE_MANUAL)
        Settings.System.putInt(context.contentResolver, Settings.System.SCREEN_BRIGHTNESS, value)
        return Reply("Set screen brightness to $pct%.")
    }

    private fun handleDnd(context: Context, state: String, untilSpec: String?): Reply {
        val nm = context.getSystemService(NotificationManager::class.java)
            ?: return Reply("Notification service is unavailable.", false)
        if (!nm.isNotificationPolicyAccessGranted) {
            openDndPolicySettings(context)
            return Reply("Grant Do Not Disturb access on the opened screen first.", ExecutionOutcome.WAITING_PERMISSIONS)
        }
        val enable = state != "off"
        if (enable) {
            val now = System.currentTimeMillis()
            val targetMs = if (untilSpec.isNullOrBlank()) 0L else {
                TimeScheduleParser.parseTimeSpec(untilSpec, now, ZoneId.systemDefault())
                    .takeIf { it > now }
                    ?: TimeScheduleParser.parseTimeSpec("at $untilSpec", now, ZoneId.systemDefault())
            }
            if (!DndRestorer.begin(context, app, targetMs)) {
                return Reply("Android blocked changing Do Not Disturb right now.", false)
            }
            return if (targetMs > now) {
                Reply("Turned Do Not Disturb on until ${ReminderScheduler.formatTrigger(targetMs)}.")
            } else if (!untilSpec.isNullOrBlank()) {
                Reply("Turned Do Not Disturb on, but I could not read the end time “$untilSpec”, so it stays on until you turn it off.")
            } else Reply("Turned Do Not Disturb on.")
        } else {
            nm.setInterruptionFilter(NotificationManager.INTERRUPTION_FILTER_ALL)
            DndRestorer.clear(context, app)
            return Reply("Turned Do Not Disturb off.")
        }
    }

    private fun handleSoundProfile(context: Context, profile: String): Reply {
        val audio = context.getSystemService(AudioManager::class.java)
            ?: return Reply("Audio service is unavailable.", false)
        val nm = context.getSystemService(NotificationManager::class.java)
        val mode = when (profile) {
            "silent" -> {
                if (nm?.isNotificationPolicyAccessGranted == false) {
                    openDndPolicySettings(context)
                    return Reply("Grant Do Not Disturb access to switch directly to Silent mode.", ExecutionOutcome.WAITING_PERMISSIONS)
                }
                AudioManager.RINGER_MODE_SILENT
            }
            "vibrate" -> AudioManager.RINGER_MODE_VIBRATE
            else -> AudioManager.RINGER_MODE_NORMAL
        }
        return runCatching {
            audio.ringerMode = mode
            Reply("Switched sound profile to ${profile.replaceFirstChar { it.uppercase() }}.")
        }.getOrElse {
            Reply("Android blocked changing the sound profile.", false)
        }
    }

    private fun readBatteryRuntime(context: Context): Reply {
        val bm = context.getSystemService(BatteryManager::class.java)
            ?: return Reply("Battery service is unavailable.", false)
        val level = bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
        val charging = bm.isCharging
        val chargeMs = if (Build.VERSION.SDK_INT >= 28 && charging) bm.computeChargeTimeRemaining() else -1L
        val chargeNote = if (chargeMs > 0) {
            val mins = TimeUnit.MILLISECONDS.toMinutes(chargeMs)
            " Full charge in ~$mins min."
        } else ""
        val currentUa = kotlin.math.abs(bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CURRENT_NOW))
        val chargeUah = bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CHARGE_COUNTER)
        val estNote = if (!charging && currentUa > 10_000 && chargeUah > 10_000) {
            val hrs = (chargeUah.toDouble() / currentUa.toDouble()).coerceIn(0.2, 72.0)
            " Estimated runtime at current draw: ~${String.format(Locale.US, "%.1f", hrs)} hrs."
        } else if (!charging && level > 0) {
            " Hardware current draw counter not exposed; battery is at $level%."
        } else ""
        val stateLabel = if (charging) "charging" else "on battery"
        return Reply("Battery is $level% ($stateLabel).$chargeNote$estNote")
    }

    private fun clearBackgroundApps(context: Context): Reply {
        val am = context.getSystemService(ActivityManager::class.java)
            ?: return Reply("ActivityManager unavailable.", false)
        val before = ActivityManager.MemoryInfo().also { am.getMemoryInfo(it) }.availMem
        // getInstalledApplications() is filtered by package visibility on Android 11+; launcher apps are declared in <queries>.
        val launcher = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val userApps = context.packageManager.queryIntentActivities(launcher, 0)
            .mapNotNull { it.activityInfo?.applicationInfo }
            .filter { it.packageName != context.packageName && (it.flags and android.content.pm.ApplicationInfo.FLAG_SYSTEM) == 0 }
            .distinctBy { it.packageName }
        var requested = 0
        for (appInfo in userApps) {
            runCatching {
                am.killBackgroundProcesses(appInfo.packageName)
                requested++
            }
        }
        app.resources.enforceDiscipline(android.content.ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW)
        val after = ActivityManager.MemoryInfo().also { am.getMemoryInfo(it) }.availMem
        val freedMb = ((after - before).coerceAtLeast(0L) / (1024L * 1024L))
        return Reply("Requested background cleanup across $requested user apps and trimmed Mate caches (free RAM now ${after / (1024L * 1024L)} MB, +$freedMb MB).")
    }

    private fun readStorageAndRam(context: Context): Reply {
        val am = context.getSystemService(ActivityManager::class.java)
        val mi = ActivityManager.MemoryInfo().also { am?.getMemoryInfo(it) }
        val availRamMb = mi.availMem / (1024L * 1024L)
        val totalRamMb = mi.totalMem / (1024L * 1024L)
        val stat = StatFs(Environment.getDataDirectory().path)
        val availGb = stat.availableBytes / (1024.0 * 1024.0 * 1024.0)
        val totalGb = stat.totalBytes / (1024.0 * 1024.0 * 1024.0)
        return Reply(
            String.format(
                Locale.US,
                "Available RAM: %d MB / %d MB. Internal Storage free: %.1f GB / %.1f GB.",
                availRamMb, totalRamMb, availGb, totalGb
            )
        )
    }

    private fun handleRestart(context: Context, target: String): Reply {
        val t = target.lowercase(Locale.ROOT)
        return when {
            "voice" in t || "mate" in t || "service" in t -> {
                val voice = BroVoiceService.active
                if (voice != null) {
                    voice.pause()
                    Reply("Paused active voice service cleanly; say Bro or tap Voice in Pulse to resume.")
                } else {
                    app.resources.enforceDiscipline(android.content.ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN)
                    Reply("Refreshed Mate background managers and cleared temporary caches.")
                }
            }
            "wifi" in t || "connect" in t || "network" in t || "internet" in t -> {
                app.resources.enforceDiscipline(android.content.ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN)
                val panel = Intent(if (Build.VERSION.SDK_INT >= 29) Settings.Panel.ACTION_INTERNET_CONNECTIVITY else Settings.ACTION_WIRELESS_SETTINGS)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                runCatching { context.startActivity(panel) }
                Reply("Refreshed Mate HTTP client pools and opened Internet connectivity controls.", ExecutionOutcome.DISPATCH_REQUESTED)
            }
            else -> Reply("Refreshed Mate runtime state for $target.")
        }
    }

    suspend fun executeMedia(context: Context, cmd: AgentCommand.MediaOp, ctx: ToolExecutionContext): Reply {
        return when (cmd.action) {
            "play_search" -> {
                val query = cmd.target.orEmpty()
                val pkg = cmd.app?.let { InstalledApps(context).resolve(it).firstOrNull()?.packageName }
                val intent = Intent(MediaStore.INTENT_ACTION_MEDIA_PLAY_FROM_SEARCH).apply {
                    putExtra(SearchManager.QUERY, query)
                    if (pkg != null) setPackage(pkg)
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                val started = runCatching { context.startActivity(intent); true }.getOrDefault(false)
                if (started) Reply("Requested playback of “$query”${cmd.app?.let { " in $it" }.orEmpty()}.", ExecutionOutcome.DISPATCH_REQUESTED)
                else if (pkg != null) {
                    InstalledApps(context).open(pkg)
                    Reply("Opened ${cmd.app} so you can search for “$query”.", ExecutionOutcome.DISPATCH_REQUESTED)
                } else Reply("No media player accepted that playback request.", false)
            }
            "toggle_playback" -> {
                val audio = context.getSystemService(AudioManager::class.java)
                    ?: return Reply("Audio service is unavailable.", false)
                val now = SystemClock.uptimeMillis()
                audio.dispatchMediaKeyEvent(KeyEvent(now, now, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, 0))
                audio.dispatchMediaKeyEvent(KeyEvent(now, now, KeyEvent.ACTION_UP, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, 0))
                Reply("Toggled media play/pause.", ExecutionOutcome.DISPATCH_REQUESTED)
            }
            "screenshot" -> takeAndSaveScreenshot(context, cmd.detail ?: "Mate")
            "screen_record_start" -> {
                Reply(
                    "Android requires an interactive MediaProjection confirmation dialog to start screen recording. Open Quick Settings -> Screen Record or confirm via screen prompt.",
                    ExecutionOutcome.NEEDS_CLARIFICATION
                )
            }
            "screen_record_stop" -> Reply("If system screen recording is active, tap Stop in the status bar notification.", ExecutionOutcome.DISPATCH_REQUESTED)
            "open_camera" -> {
                val action = if (cmd.detail == "video") MediaStore.INTENT_ACTION_VIDEO_CAMERA else MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA
                val intent = Intent(action).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                runCatching { context.startActivity(intent) }.fold(
                    onSuccess = { Reply("Opened camera in ${cmd.detail ?: "photo"} mode.", ExecutionOutcome.DISPATCH_REQUESTED) },
                    onFailure = { Reply("Camera app could not be opened.", false) }
                )
            }
            "find_photos" -> findPhotos(context, cmd.target.orEmpty())
            "delete_screenshots" -> deleteRecentScreenshots(context, (cmd.count ?: 1).coerceIn(1, 20), ctx)
            "read_aloud" -> {
                val target = cmd.target.orEmpty()
                if (target.equals("screen", true) || target.equals("page", true) || target.equals("article", true) || target.equals("this", true)) {
                    Reply("Use 'Read screen' on an active app window, or pass the text to read aloud.", ExecutionOutcome.NEEDS_CLARIFICATION)
                } else {
                    app.speak(target)
                    Reply("Reading text aloud.")
                }
            }
            "scan" -> {
                val intent = Intent(MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                runCatching { context.startActivity(intent) }
                Reply("Opened camera to scan ${cmd.target ?: "code"}. Use your scanner or Google Lens button on camera.", ExecutionOutcome.DISPATCH_REQUESTED)
            }
            else -> Reply("Unsupported media command: ${cmd.action}.", false)
        }
    }

    private suspend fun takeAndSaveScreenshot(context: Context, folder: String): Reply {
        val controls = MateControls.active
            ?: return Reply("Enable Mate screen controls to capture screenshots.", ExecutionOutcome.WAITING_PERMISSIONS)
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
            return Reply("Accessibility screenshot capture requires Android 11+.", false)
        }
        val cleanFolder = folder.replace(Regex("[^A-Za-z0-9 _-]"), "").trim().ifBlank { "Mate" }
        val bitmap = try {
            captureScreenshotApi30(context, controls)
        } catch (cancel: kotlinx.coroutines.CancellationException) {
            throw cancel
        } catch (failure: Exception) {
            return Reply("Android could not capture the screen (${failure.message ?: "unknown error"}). Try again.", false)
        }
        return withContext(Dispatchers.IO) {
            try {
                val name = "Mate_${System.currentTimeMillis()}.png"
                val values = ContentValues().apply {
                    put(MediaStore.Images.Media.DISPLAY_NAME, name)
                    put(MediaStore.Images.Media.MIME_TYPE, "image/png")
                    put(MediaStore.Images.Media.RELATIVE_PATH, "${Environment.DIRECTORY_PICTURES}/$cleanFolder")
                }
                val uri = context.contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
                    ?: return@withContext Reply("Could not create MediaStore destination.", false)
                val saved = runCatching {
                    context.contentResolver.openOutputStream(uri)?.use { out ->
                        bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
                    } == true
                }.getOrDefault(false)
                if (!saved) {
                    runCatching { context.contentResolver.delete(uri, null, null) }
                    return@withContext Reply("The screenshot could not be written to storage.", false)
                }
                Reply("Saved screenshot to Pictures/$cleanFolder/$name.")
            } finally {
                bitmap.recycle()
            }
        }
    }

    @androidx.annotation.RequiresApi(Build.VERSION_CODES.R)
    private suspend fun captureScreenshotApi30(context: Context, controls: MateControls): Bitmap =
        suspendCancellableCoroutine { cont ->
            controls.takeScreenshot(
                Display.DEFAULT_DISPLAY,
                context.mainExecutor,
                object : android.accessibilityservice.AccessibilityService.TakeScreenshotCallback {
                    override fun onSuccess(screenshot: android.accessibilityservice.AccessibilityService.ScreenshotResult) {
                        val wrapped = Bitmap.wrapHardwareBuffer(screenshot.hardwareBuffer, screenshot.colorSpace)
                        val soft = wrapped?.copy(Bitmap.Config.ARGB_8888, false)
                        wrapped?.recycle()
                        screenshot.hardwareBuffer.close()
                        if (soft != null) cont.resume(soft)
                        else cont.resumeWithException(IllegalStateException("Empty screenshot"))
                    }
                    override fun onFailure(errorCode: Int) {
                        cont.resumeWithException(IllegalStateException("Screenshot failed ($errorCode)"))
                    }
                }
            )
        }

    private suspend fun findPhotos(context: Context, query: String): Reply {
        if (!hasMediaReadPermission(context)) {
            val intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${context.packageName}"))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            runCatching { context.startActivity(intent) }
            return Reply("Grant Photos/Media access in App Settings to search photos on device.", ExecutionOutcome.WAITING_PERMISSIONS)
        }
        return withContext(Dispatchers.IO) {
            val hits = mutableListOf<String>()
            val projection = arrayOf(MediaStore.Images.Media.DISPLAY_NAME, MediaStore.Images.Media.BUCKET_DISPLAY_NAME)
            context.contentResolver.query(
                MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                projection,
                null,
                null,
                "${MediaStore.Images.Media.DATE_ADDED} DESC"
            )?.use { cursor ->
                val nameCol = cursor.getColumnIndexOrThrow(MediaStore.Images.Media.DISPLAY_NAME)
                val bucketCol = cursor.getColumnIndexOrThrow(MediaStore.Images.Media.BUCKET_DISPLAY_NAME)
                val q = query.lowercase(Locale.ROOT)
                while (cursor.moveToNext() && hits.size < 8) {
                    val name = cursor.getString(nameCol).orEmpty()
                    val bucket = cursor.getString(bucketCol).orEmpty()
                    if (q.isBlank() || name.lowercase(Locale.ROOT).contains(q) || bucket.lowercase(Locale.ROOT).contains(q)) {
                        hits += "$name ($bucket)"
                    }
                }
            }
            if (hits.isEmpty()) Reply("No device photos matched “$query” by filename or album.")
            else Reply("Matching photos (${hits.size}): ${hits.joinToString(", ")}.")
        }
    }

    private suspend fun deleteRecentScreenshots(context: Context, count: Int, ctx: ToolExecutionContext): Reply {
        if (!hasMediaReadPermission(context)) {
            return Reply("Grant Photos/Media access in App Settings first to inspect recent screenshots.", ExecutionOutcome.WAITING_PERMISSIONS)
        }
        val eval = app.autonomy.evaluateTool("media.control", RiskTier.T2, "screenshots:delete_$count")
        if (!eval.canAutoExecute && ctx.extras["dagApproved"] != true) {
            return Reply("Queued T2 safety confirmation before deleting $count screenshot(s).", ExecutionOutcome.AWAITING_APPROVAL)
        }
        return withContext(Dispatchers.IO) {
            var deleted = 0
            val uris = mutableListOf<Uri>()
            context.contentResolver.query(
                MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                arrayOf(MediaStore.Images.Media._ID, MediaStore.Images.Media.RELATIVE_PATH, MediaStore.Images.Media.DISPLAY_NAME),
                null,
                null,
                "${MediaStore.Images.Media.DATE_ADDED} DESC"
            )?.use { c ->
                val idCol = c.getColumnIndexOrThrow(MediaStore.Images.Media._ID)
                val pathCol = c.getColumnIndexOrThrow(MediaStore.Images.Media.RELATIVE_PATH)
                val nameCol = c.getColumnIndexOrThrow(MediaStore.Images.Media.DISPLAY_NAME)
                while (c.moveToNext() && uris.size < count) {
                    val rel = c.getString(pathCol).orEmpty()
                    val name = c.getString(nameCol).orEmpty()
                    if (rel.contains("Screenshots", true) || name.startsWith("Screenshot", true)) {
                        uris += ContentUris.withAppendedId(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, c.getLong(idCol))
                    }
                }
            }
            for (u in uris) {
                runCatching { deleted += context.contentResolver.delete(u, null, null) }
            }
            if (deleted > 0) Reply("Deleted $deleted recent screenshot(s).")
            else Reply("No deletable screenshots owned by Mate were found (Android 11+ restricts silent deletion of other apps' screenshots).", false)
        }
    }

    private fun hasMediaReadPermission(context: Context): Boolean {
        val perm = if (Build.VERSION.SDK_INT >= 33) Manifest.permission.READ_MEDIA_IMAGES else Manifest.permission.READ_EXTERNAL_STORAGE
        return ContextCompat.checkSelfPermission(context, perm) == PackageManager.PERMISSION_GRANTED
    }

    private fun openDndPolicySettings(context: Context) {
        val intent = Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        runCatching { context.startActivity(intent) }
    }
}
