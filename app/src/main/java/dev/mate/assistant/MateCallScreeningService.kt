package dev.mate.assistant

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.UserManager
import android.telecom.Call
import android.telecom.CallScreeningService
import android.telephony.TelephonyManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** Screens identified incoming SIM calls through Android's Call Screening role. */
class MateCallScreeningService : CallScreeningService() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    override fun onScreenCall(callDetails: Call.Details) {
        if (Build.VERSION.SDK_INT >= 29 && callDetails.callDirection != Call.Details.DIRECTION_INCOMING) return
        val app = applicationContext as MateApp
        val handle = callDetails.handle?.takeIf { it.scheme == "tel" }
        val number = handle?.schemeSpecificPart
        if (getSystemService(UserManager::class.java)?.isUserUnlocked == false ||
            !app.preferences.quietGuardEnabled(QuietGuardControl.SIM) || number.isNullOrBlank()) {
            respondToCall(callDetails, CallResponse.Builder().build())
            return
        }
        scope.launch {
            val banned = withTimeoutOrNull(3000) {
                runCatching { BannedPeopleManager(app).findBannedPhone(number) }.getOrNull()
            }
            if (banned == null) {
                respondToCall(callDetails, CallResponse.Builder().build())
                return@launch
            }
            val response = CallResponse.Builder().setDisallowCall(true).setRejectCall(true)
                .setSkipNotification(app.preferences.quietGuardEnabled(QuietGuardControl.NOTIFICATIONS))
                .build()
            val requested = runCatching { respondToCall(callDetails, response) }.isSuccess
            if (!BannedCallResponder.shouldHandleCallEvent("sim:${banned.id}")) return@launch
            val audio = if (requested) BannedCallResponder.suppressVibrationTemporarily(app) else null
            val notice = requested && app.preferences.quietGuardEnabled(QuietGuardControl.SMS_NOTICE) &&
                BannedCallResponder.sendSmsNotice(app, number)
            val details = buildString {
                append("Incoming caller matched. ")
                if (requested) append("Rejection requested. Outcome unverified.")
                else append("Android could not accept the rejection request.")
                if (audio != null) append(" $audio")
                if (notice) append(" SMS notice requested.")
            }
            BannedCallResponder.record(app, "Phone", banned, details)
        }
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }
}

/** Detects an exact caller when the role is unavailable. The phone-state broadcast cannot target a call for rejection. */
class PhoneCallReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != TelephonyManager.ACTION_PHONE_STATE_CHANGED) return
        if (intent.getStringExtra(TelephonyManager.EXTRA_STATE) != TelephonyManager.EXTRA_STATE_RINGING) return
        val app = context.applicationContext as MateApp
        if (CallPermissionHelper.hasCallScreeningRole(context) ||
            !app.preferences.quietGuardEnabled(QuietGuardControl.SIM) ||
            !CallPermissionHelper.hasPhonePermissions(context) ||
            context.getSystemService(UserManager::class.java)?.isUserUnlocked == false) return
        @Suppress("DEPRECATION")
        val number = intent.getStringExtra(TelephonyManager.EXTRA_INCOMING_NUMBER) ?: return
        val pending = goAsync()
        CoroutineScope(Dispatchers.Main.immediate).launch {
            try {
                val banned = withTimeoutOrNull(3000) { BannedPeopleManager(app).findBannedPhone(number) } ?: return@launch
                if (BannedCallResponder.shouldHandleCallEvent("sim:${banned.id}")) {
                    val audio = BannedCallResponder.suppressVibrationTemporarily(app)
                    val status = "Incoming caller matched. Call screening unavailable."
                    BannedCallResponder.record(app, "Phone", banned, listOfNotNull(status, audio).joinToString(" "))
                }
            } finally {
                pending.finish()
            }
        }
    }
}
