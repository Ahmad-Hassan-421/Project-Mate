package dev.mate.assistant

import android.app.AlarmManager
import android.app.role.RoleManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings

internal enum class HealthFixAction {
    BATTERY_OPTIMIZATION,
    ACCESSIBILITY,
    NOTIFICATION_LISTENER,
    CALL_SCREENING_ROLE,
    EXACT_ALARMS
}

internal data class GuardHealthItem(
    val id: HealthFixAction,
    val label: String,
    val healthy: Boolean,
    val detail: String
)

internal data class GuardHealthSnapshot(
    val batteryUnrestricted: Boolean,
    val accessibilityConnected: Boolean,
    val notificationListenerConnected: Boolean,
    val callScreeningRoleHeld: Boolean,
    val exactAlarmsAllowed: Boolean
) {
    val items: List<GuardHealthItem>
        get() = listOf(
            GuardHealthItem(
                id = HealthFixAction.BATTERY_OPTIMIZATION,
                label = "Battery unrestricted",
                healthy = batteryUnrestricted,
                detail = if (batteryUnrestricted) "Unrestricted background run" else "Doze may pause background schedules"
            ),
            GuardHealthItem(
                id = HealthFixAction.ACCESSIBILITY,
                label = "Screen controls",
                healthy = accessibilityConnected,
                detail = if (accessibilityConnected) "Accessibility active" else "Needed for WhatsApp/app steps"
            ),
            GuardHealthItem(
                id = HealthFixAction.NOTIFICATION_LISTENER,
                label = "Notification reader",
                healthy = notificationListenerConnected,
                detail = if (notificationListenerConnected) "Listening for alerts & replies" else "Enable for passive reminders"
            ),
            GuardHealthItem(
                id = HealthFixAction.CALL_SCREENING_ROLE,
                label = "Call screening",
                healthy = callScreeningRoleHeld,
                detail = if (callScreeningRoleHeld) "Default caller guard active" else "Needed for silent call block"
            ),
            GuardHealthItem(
                id = HealthFixAction.EXACT_ALARMS,
                label = "Exact alarms",
                healthy = exactAlarmsAllowed,
                detail = if (exactAlarmsAllowed) "On-time triggers enabled" else "Android may delay alarms"
            )
        )

    val issueCount: Int get() = items.count { !it.healthy }
    val needsAttention: Boolean get() = issueCount > 0
}

internal object SystemGuardHealth {
    fun evaluate(context: Context): GuardHealthSnapshot {
        val pm = context.getSystemService(PowerManager::class.java)
        val batteryOk = pm?.isIgnoringBatteryOptimizations(context.packageName) == true
        val accessibilityOk = MateControls.active != null || hasAccessibilityEnabledInSettings(context)
        val notifOk = CallPermissionHelper.hasNotificationAccess(context)
        val callRoleOk = CallPermissionHelper.hasCallScreeningRole(context)
        val exactOk = ReminderScheduler.exactAlarmsAllowed(context)
        return GuardHealthSnapshot(
            batteryUnrestricted = batteryOk,
            accessibilityConnected = accessibilityOk,
            notificationListenerConnected = notifOk,
            callScreeningRoleHeld = callRoleOk,
            exactAlarmsAllowed = exactOk
        )
    }

    private fun hasAccessibilityEnabledInSettings(context: Context): Boolean {
        val enabled = Settings.Secure.getString(
            context.contentResolver,
            Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
        ).orEmpty()
        return enabled.split(':').any { it.startsWith("${context.packageName}/") }
    }

    fun fixIntent(context: Context, action: HealthFixAction): Intent {
        return when (action) {
            HealthFixAction.BATTERY_OPTIMIZATION -> Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            HealthFixAction.ACCESSIBILITY -> Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            HealthFixAction.NOTIFICATION_LISTENER -> Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            HealthFixAction.CALL_SCREENING_ROLE -> {
                if (Build.VERSION.SDK_INT >= 29) {
                    val rm = context.getSystemService(RoleManager::class.java)
                    if (rm != null && rm.isRoleAvailable(RoleManager.ROLE_CALL_SCREENING)) {
                        rm.createRequestRoleIntent(RoleManager.ROLE_CALL_SCREENING)
                    } else {
                        Intent(Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    }
                } else {
                    Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${context.packageName}"))
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
            }
            HealthFixAction.EXACT_ALARMS -> {
                if (Build.VERSION.SDK_INT >= 31) {
                    Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM, Uri.parse("package:${context.packageName}"))
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                } else {
                    Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${context.packageName}"))
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
            }
        }
    }
}
