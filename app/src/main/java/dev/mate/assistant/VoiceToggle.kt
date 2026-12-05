package dev.mate.assistant

import android.Manifest
import android.content.Intent
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

@Composable
fun VoiceToggle(compact: Boolean = false) {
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
    val toggleAction: (Boolean) -> Unit = { wanted ->
        if (!wanted) context.stopService(Intent(context, BroVoiceService::class.java))
        else {
            (context.applicationContext as MateApp).speaker.stop()
            val requests = if (Build.VERSION.SDK_INT >= 33)
                arrayOf(Manifest.permission.RECORD_AUDIO, Manifest.permission.POST_NOTIFICATIONS)
            else arrayOf(Manifest.permission.RECORD_AUDIO)
            permission.launch(requests)
        }
    }
    val subStatus = when {
        error != null -> error!!
        status.startsWith("Paused") -> status
        status.startsWith("Sleeping") || (!on && status != "Voice activation off") -> status
        on -> when (status) {
            "Listening for Bro…" -> "Listening for \"Bro\""
            "Ready for your next command" -> "Ready for a command"
            else -> status
        }
        else -> "Say \"Bro\" hands-free when enabled"
    }

    if (compact) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(8.dp)
                    .background(if (on) MateMint else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.45f), CircleShape)
            )
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    if (on) "Wake word active" else "Wake word off",
                    style = MaterialTheme.typography.labelLarge,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    subStatus,
                    style = MaterialTheme.typography.labelSmall,
                    color = if (error != null) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            if (status.startsWith("Paused")) {
                TextButton(
                    onClick = { BroVoiceService.active?.resume() },
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp)
                ) { Text("Resume") }
            }
            Switch(checked = on, onCheckedChange = toggleAction)
        }
    } else {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text("Voice activation " + if (on) "on" else "off", style = MaterialTheme.typography.labelMedium)
            Switch(checked = on, onCheckedChange = toggleAction)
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
}
