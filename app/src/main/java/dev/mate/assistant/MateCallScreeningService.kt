package dev.mate.assistant

import android.Manifest
import android.annotation.SuppressLint
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.UserManager
import android.telecom.Call
import android.telecom.CallScreeningService
import android.telecom.TelecomManager
import android.telephony.TelephonyManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Screens incoming SIM calls in the background without disturbing active apps or games.
 * Requires Android's Call Screening role and call permissions granted by the user.
 */
class MateCallScreeningService : CallScreeningService() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    @SuppressLint("MissingPermission")
    override fun onScreenCall(callDetails: Call.Details) {
        if (Build.VERSION.SDK_INT >= 29 && callDetails.callDirection != Call.Details.DIRECTION_INCOMING) {
            respondToCall(callDetails, CallResponse.Builder().build())
            return
        }
        val app = applicationContext as? MateApp ?: run {
            respondToCall(callDetails, CallResponse.Builder().build())
            return
        }
        val unlocked = getSystemService(UserManager::class.java)?.isUserUnlocked != false
        if (!unlocked) {
            respondToCall(callDetails, CallResponse.Builder().build())
            return
        }
        val number = callDetails.handle?.schemeSpecificPart.orEmpty()
        scope.launch {
            val banned = runCatching { BannedPeopleManager(app).findBannedPhone(number) }.getOrNull()
            if (banned == null) {
                withContext(Dispatchers.Main.immediate) {
                    respondToCall(callDetails, CallResponse.Builder().build())
                }
                return@launch
            }
            BannedCallResponder.suppressVibrationTemporarily(app)
            // Reject and mute before Telecom/InCallUI launches so active apps/games are completely undisturbed
            val response = CallResponse.Builder()
                .setDisallowCall(true)
                .setRejectCall(true)
                .setSkipNotification(true)
                .apply { if (Build.VERSION.SDK_INT >= 29) setSilenceCall(true) }
                .build()
            withContext(Dispatchers.Main.immediate) {
                respondToCall(callDetails, response)
            }
            if (!BannedCallResponder.shouldHandleCallEvent("phone:${banned.id}")) return@launch
            val smsSent = if (banned.autoAnswer) {
                BannedCallResponder.sendSmsNotice(app, number.ifBlank { banned.identifier })
            } else {
                false
            }
            runCatching {
                app.tasksStore.tasks().insertBannedCallRecord(
                    BannedCallRecordEntity(
                        source = "Phone",
                        personLabel = banned.displayName,
                        identifier = banned.identifier,
                        actionTaken = if (smsSent) "Blocked silently in background · Sent SMS ban notice" else "Blocked & muted silently in background"
                    )
                )
            }
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        scope.cancel()
    }
}

/** Fallback for API < 29 or when CallScreeningService role is not active. */
class PhoneCallReceiver : BroadcastReceiver() {
    @SuppressLint("MissingPermission")
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != TelephonyManager.ACTION_PHONE_STATE_CHANGED) return
        val app = context.applicationContext as? MateApp ?: return
        val state = intent.getStringExtra(TelephonyManager.EXTRA_STATE) ?: return
        if (state != TelephonyManager.EXTRA_STATE_RINGING) return
        if (CallPermissionHelper.hasCallScreeningRole(context) && Build.VERSION.SDK_INT >= 29) return
        if (!CallPermissionHelper.hasPhonePermissions(context)) return
        @Suppress("DEPRECATION")
        val number = intent.getStringExtra(TelephonyManager.EXTRA_INCOMING_NUMBER) ?: return
        val pending = goAsync()
        CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate).launch {
            try {
                val banned = BannedPeopleManager(app).findBannedPhone(number) ?: return@launch
                BannedCallResponder.suppressVibrationTemporarily(app)
                if (!BannedCallResponder.shouldHandleCallEvent("phone:${banned.id}")) return@launch
                val ended = if (Build.VERSION.SDK_INT >= 28) {
                    val telecom = context.getSystemService(TelecomManager::class.java)
                    runCatching {
                        @Suppress("DEPRECATION")
                        telecom?.endCall() == true
                    }.getOrDefault(false)
                } else {
                    false
                }
                val smsSent = if (banned.autoAnswer) {
                    BannedCallResponder.sendSmsNotice(app, number.ifBlank { banned.identifier })
                } else {
                    false
                }
                val status = when {
                    ended && smsSent -> "Declined silently in background · Sent SMS ban notice"
                    ended -> "Declined silently in background"
                    else -> "Matched banned incoming call"
                }
                app.tasksStore.tasks().insertBannedCallRecord(
                    BannedCallRecordEntity(
                        source = "Phone",
                        personLabel = banned.displayName,
                        identifier = banned.identifier,
                        actionTaken = status
                    )
                )
            } finally {
                pending.finish()
            }
        }
    }
}
