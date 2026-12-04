package dev.mate.assistant

import java.util.Locale

internal object AppAccessPolicy {
    const val denial = "I dont have access to open this app"
    private const val nayaPay = "com.nayapay.app"
    private val wrappers = Regex("^(?:(?:my|the|a|an|please)\\s+)+|(?:\\s+(?:app|icon|button|for me|please))+$", RegexOption.IGNORE_CASE)
    private val blockedNames = setOf(
        "setting", "settings", "settin", "androidsettings", "systemsettings", "comandroidsettings",
        "nayapay", "comnayapayapp"
    )

    fun blocksName(name: String): Boolean = name.trim().replace(wrappers, "")
        .lowercase(Locale.ROOT).filter { it.isLetterOrDigit() } in blockedNames

    fun blocksPackage(packageName: String): Boolean = packageName == nayaPay ||
        packageName == "com.android.settings" || packageName.endsWith(".settings") ||
        packageName.contains(".settings.")
}
