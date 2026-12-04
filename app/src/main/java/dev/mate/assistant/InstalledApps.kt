package dev.mate.assistant

import android.content.*
import android.content.pm.PackageManager
import dev.mate.commands.Reply
import dev.mate.commands.FuzzyMatchEngine
import dev.mate.commands.MatchCandidate
import java.util.Locale
import kotlinx.coroutines.delay

internal data class LaunchableApp(val label: String, val packageName: String, val intent: Intent)

internal class InstalledApps(private val context: Context) {
    private val nicknames by lazy { AppNicknameStore(context) }
    private fun key(text: String) = text.lowercase(Locale.ROOT).filter { it.isLetterOrDigit() }
    fun all(): List<LaunchableApp> {
        val pm = context.packageManager
        return pm.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0)
            .groupBy { it.activityInfo.packageName }
            .mapNotNull { (pkg, entries) ->
                pm.getLaunchIntentForPackage(pkg)?.let { intent ->
                    LaunchableApp(entries.first().loadLabel(pm).toString(), pkg, intent)
                }
            }
    }
    fun blocked(target: String): Boolean = AppAccessPolicy.blocksName(target)
    private fun blocked(app: LaunchableApp): Boolean =
        blocked(app.label) || AppAccessPolicy.blocksPackage(app.packageName)
    fun matches(target: String): List<LaunchableApp> {
        val rawName = key(target)
        val name = key(target.replace(Regex("^the | app$", RegexOption.IGNORE_CASE), ""))
        val apps = all()
        val names = setOf(rawName, name)
        val exact = apps.filter { key(it.label) in names || key(it.packageName) in names }
        if (exact.isNotEmpty()) return exact
        return apps.filter { app -> launchAliases(app.packageName).any { key(it) in names } }
    }

    private fun launchAliases(packageName: String): List<String> = when (packageName) {
        "com.whatsapp" -> listOf("what's app", "what's up", "what sap")
        "com.spotify.music" -> listOf("music", "spotify music")
        "com.instagram.android" -> listOf("insta")
        "com.google.android.youtube" -> listOf("you tube")
        else -> emptyList()
    } + nicknames.aliases(packageName)

    fun resolve(target: String): List<LaunchableApp> {
        matches(target).takeIf { it.isNotEmpty() }?.let { return it }
        val preferences = (context.applicationContext as MateApp).preferences
        val apps = all().filterNot(::blocked)
        val query = target.replace(Regex("^the | app$| for me$", RegexOption.IGNORE_CASE), "")
        val candidates = apps.map { app ->
            MatchCandidate(app.packageName, listOf(app.label, key(app.label)) + launchAliases(app.packageName).map(::key))
        }
        val result = FuzzyMatchEngine.rank(key(query), candidates, preferences.fuzzyEnabled,
            preferences.matchThreshold.toDouble(), preferences.matchMargin.toDouble())
        val plausible = if (result.ambiguous) result.ranked.takeWhile {
            result.ranked.first().score - it.score < preferences.matchMargin
        } else listOfNotNull(result.selected)
        return plausible.mapNotNull { match -> apps.find { it.packageName == match.candidate.id } }
    }

    suspend fun open(target: String): Reply {
        if (blocked(target)) return Reply(AppAccessPolicy.denial, false)
        val candidates = resolve(target)
        if (candidates.any(::blocked)) return Reply(AppAccessPolicy.denial, false)
        val app = candidates.singleOrNull()
            ?: return Reply(if (candidates.isEmpty()) "No installed app matches “$target”. Say its name as shown on your phone."
                else "More than one app matches. Say the app's package name.", false)
        val controls = MateControls.active
        if (context !is android.app.Activity && controls == null)
            return Reply("Enable Mate screen controls to open apps while Mate is in the background.", false)
        if (context.getSystemService(android.app.KeyguardManager::class.java).isDeviceLocked)
            return Reply("Unlock your phone before opening an app.", false)
        if (controls?.currentPackage() == app.packageName) return Reply("${app.label} is already open.")
        (context.applicationContext as MateApp).diagnostics.note("Launch intent resolved for ${app.packageName}")
        try {
            (controls ?: context).startActivity(Intent(app.intent).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        } catch (e: RuntimeException) { return Reply("Android refused to open ${app.label}.", false) }
        if (controls == null) return Reply("Launch requested for ${app.label}.", false, true)
        var stableSamples = 0
        repeat(50) {
            if (controls.currentPackage() == app.packageName) {
                if (++stableSamples >= 3) {
                    (context.applicationContext as MateApp).diagnostics.note("Foreground verified for ${app.packageName}")
                    return Reply("Opened ${app.label}.")
                }
            } else stableSamples = 0
            delay(100)
        }
        return Reply("Launch requested, but I could not verify that ${app.label} opened.", false, true)
    }
    suspend fun close(target: String): Reply {
        if (blocked(target)) return Reply(AppAccessPolicy.denial, false)
        val controls = MateControls.active ?: return Reply("Enable Mate screen controls to leave an app.", false)
        if (context.getSystemService(android.app.KeyguardManager::class.java).isDeviceLocked)
            return Reply("Unlock your phone first.", false)
        val current = controls.currentPackage() ?: return Reply("No foreground app is available.", false)
        if (target.lowercase(Locale.ROOT) !in listOf("app", "this app", "the app", "current app", "an app")) {
            if (matches(target).none { it.packageName == current })
                return Reply("That app is not the current foreground app.", false)
        }
        val home = context.packageManager.resolveActivity(
            Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME), PackageManager.MATCH_DEFAULT_ONLY)?.activityInfo?.packageName
        if (!controls.performGlobalAction(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_HOME))
            return Reply("Android declined the Home action.", false)
        repeat(50) {
            if (home != null && controls.currentPackage() == home) return Reply("Returned to the home screen.")
            delay(100)
        }
        return Reply("Home requested, but I could not verify the home screen.", false)
    }
}
