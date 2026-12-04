package dev.mate.assistant

import android.Manifest
import android.content.Intent
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.platform.LocalContext

@Composable
fun VoiceToggle() {
    val context = LocalContext.current
    val on by BroVoiceService.enabled.collectAsState()
    val status by BroVoiceService.status.collectAsState()
    var error by remember { mutableStateOf<String?>(null) }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { permissions ->
        if (permissions[Manifest.permission.RECORD_AUDIO] == true) {
            try {
                context.startForegroundService(Intent(context, BroVoiceService::class.java))
                error = null
            } catch (e: RuntimeException) { error = "Could not start voice activation. Try again while Mate is open." }
        } else error = "Microphone access is needed for voice activation."
    }
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Text("Voice activation " + if (on) "on" else "off", style = MaterialTheme.typography.labelMedium)
        Switch(checked = on, onCheckedChange = { wanted ->
            if (!wanted) context.stopService(Intent(context, BroVoiceService::class.java))
            else {
                (context.applicationContext as MateApp).speaker.stop()
                val requests = if (Build.VERSION.SDK_INT >= 33)
                    arrayOf(Manifest.permission.RECORD_AUDIO, Manifest.permission.POST_NOTIFICATIONS)
                else arrayOf(Manifest.permission.RECORD_AUDIO)
                permission.launch(requests)
            }
        })
        if (error != null) Text(error!!, style = MaterialTheme.typography.labelSmall)
        else if (status.startsWith("Paused")) TextButton(onClick = { BroVoiceService.active?.resume() }) { Text("Resume") }
        else if (status.startsWith("Sleeping") || (!on && status != "Voice activation off")) Text(status, style = MaterialTheme.typography.labelSmall)
        else if (on) Text(
            when (status) {
                "Listening for Bro…" -> "Waiting for Bro"
                "Ready for your next command" -> "Ready for a command"
                else -> status
            }, style = MaterialTheme.typography.labelSmall
        )
    }
}
