package dev.mate.assistant

import android.provider.Settings
import androidx.compose.animation.core.*
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.mate.proactive.MissionSuggestion
import dev.mate.tools.AutonExecutionState

internal val MateCyan = Color(0xFF38BDF8)
internal val MateMint = Color(0xFF34D399)
internal val MateAmber = Color(0xFFFBBF24)
internal val MateCoral = Color(0xFFF87171)
internal val MateSlate = Color(0xFF0F172A)
internal val MateSurfaceHigh = Color(0xFF1E293B)

/**
 * Lightweight animated presence orb reflecting Mate's live Auton 2.0, listening,
 * approval, and proactive state without stressing low-end mobile GPUs.
 */
@Composable
internal fun MatePresenceOrb(
    executionState: AutonExecutionState,
    listening: Boolean,
    pendingApprovals: Int,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val reducedMotion = remember(context) {
        Settings.Global.getFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f
    }

    val targetColor = when {
        pendingApprovals > 0 -> MateAmber
        listening -> MateMint
        executionState is AutonExecutionState.Thinking || executionState is AutonExecutionState.ExecutingTool -> MateCyan
        executionState is AutonExecutionState.WaitingUnlock -> MateAmber
        executionState is AutonExecutionState.Failed -> MateCoral
        else -> MateCyan.copy(alpha = 0.82f)
    }

    val pulse = if (reducedMotion) {
        1f
    } else {
        val transition = rememberInfiniteTransition(label = "mate_orb")
        val duration = when {
            listening || executionState is AutonExecutionState.Thinking -> 900
            pendingApprovals > 0 -> 1300
            else -> 2400
        }
        val anim by transition.animateFloat(
            initialValue = 0.78f,
            targetValue = 1.0f,
            animationSpec = infiniteRepeatable(
                animation = tween(duration, easing = FastOutSlowInEasing),
                repeatMode = RepeatMode.Reverse
            ),
            label = "orb_pulse"
        )
        anim
    }

    val statusText = when {
        pendingApprovals > 0 -> "Awaiting approval ($pendingApprovals)"
        listening -> "Listening"
        executionState !is AutonExecutionState.Idle -> executionState.shortLabel()
        else -> "Ready"
    }

    Row(
        modifier = modifier
            .testTag("mate_presence_orb")
            .semantics { contentDescription = "Mate presence: $statusText" },
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Canvas(modifier = Modifier.size(28.dp)) {
            val radius = (size.minDimension / 2f) * pulse
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(targetColor, targetColor.copy(alpha = 0.22f), Color.Transparent)
                ),
                radius = radius
            )
            drawCircle(color = targetColor, radius = radius * 0.48f)
        }
        Column(modifier = Modifier.weight(1f, fill = false)) {
            Text(
                "MATE · Auton 2.0",
                style = MaterialTheme.typography.labelSmall,
                color = targetColor,
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                statusText,
                style = MaterialTheme.typography.titleSmall,
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

/**
 * Centered ambient orb for the empty Pulse state, keeping GPU work minimal while
 * giving the home screen a clear focal anchor.
 */
@Composable
internal fun PulseHeroOrb(
    executionState: AutonExecutionState,
    listening: Boolean,
    pendingApprovals: Int,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val reducedMotion = remember(context) {
        Settings.Global.getFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f
    }
    val glowColor = when {
        pendingApprovals > 0 -> MateAmber
        listening -> MateMint
        executionState is AutonExecutionState.Failed -> MateCoral
        else -> MateCyan
    }
    val pulse = if (reducedMotion) {
        0.92f
    } else {
        val transition = rememberInfiniteTransition(label = "pulse_hero_orb")
        val anim by transition.animateFloat(
            initialValue = 0.84f,
            targetValue = 1.0f,
            animationSpec = infiniteRepeatable(
                animation = tween(2600, easing = FastOutSlowInEasing),
                repeatMode = RepeatMode.Reverse
            ),
            label = "hero_pulse"
        )
        anim
    }
    Canvas(modifier = modifier.size(56.dp)) {
        val outer = (size.minDimension / 2f) * pulse
        drawCircle(
            brush = Brush.radialGradient(
                colors = listOf(glowColor.copy(alpha = 0.42f), glowColor.copy(alpha = 0.10f), Color.Transparent)
            ),
            radius = outer
        )
        drawCircle(color = glowColor, radius = outer * 0.34f)
    }
}

@Composable
internal fun BriefingPulseCard(
    briefing: PulseBriefingEntity,
    onDismiss: () -> Unit
) {
    Card(
        modifier = Modifier.fillMaxWidth().testTag("briefing_card_${briefing.id}"),
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = MateSurfaceHigh)
    ) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(briefing.title, Modifier.weight(1f), style = MaterialTheme.typography.titleSmall, color = MateCyan)
                TextButton(onClick = onDismiss, contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp)) {
                    Text("Dismiss")
                }
            }
            Text(briefing.body, style = MaterialTheme.typography.bodySmall)
        }
    }
}

@Composable
internal fun InlineApprovalCard(
    request: ApprovalRequestEntity,
    onApproveOnce: () -> Unit,
    onAlwaysAllow: () -> Unit,
    onReject: () -> Unit,
    privacy: Boolean = false
) {
    Card(
        modifier = Modifier.fillMaxWidth().testTag("approval_card_${request.id}"),
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = MateAmber.copy(alpha = 0.14f))
    ) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Surface(color = MateAmber.copy(alpha = 0.28f), shape = RoundedCornerShape(50)) {
                    Text(
                        "Tier ${request.riskTier}",
                        Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                        style = MaterialTheme.typography.labelSmall,
                        color = MateAmber
                    )
                }
                Text(if (privacy) "Action awaiting approval" else request.title, Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
            }
            Text(if (privacy) "Approval details are hidden in Privacy Mode." else request.summary, style = MaterialTheme.typography.bodySmall)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(
                    onClick = onApproveOnce,
                    enabled = !privacy,
                    modifier = Modifier.testTag("approval_once_${request.id}"),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)
                ) { Text("Approve Once") }
                if (request.riskTier != "T3" && !privacy) {
                    OutlinedButton(
                        onClick = onAlwaysAllow,
                        modifier = Modifier.testTag("approval_rule_${request.id}"),
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp)
                    ) { Text("Always Allow") }
                }
                TextButton(
                    onClick = onReject,
                    modifier = Modifier.testTag("approval_reject_${request.id}"),
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp)
                ) { Text("Reject", color = MateCoral) }
            }
        }
    }
}

@Composable
internal fun ProactiveSuggestionCard(
    suggestion: MissionSuggestion,
    onAccept: () -> Unit
) {
    Card(
        modifier = Modifier.fillMaxWidth().testTag("suggestion_card_${suggestion.id}"),
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = MateMint.copy(alpha = 0.12f))
    ) {
        Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text("Turn this into a standing mission?", style = MaterialTheme.typography.labelMedium, color = MateMint)
                Text("${suggestion.title} (${suggestion.occurrences}×)", style = MaterialTheme.typography.bodySmall)
            }
            FilledTonalButton(onClick = onAccept) { Text("Activate") }
        }
    }
}

@Composable
internal fun DagProgressBanner(graphs: List<TaskGraphEntity>) {
    val active = graphs.firstOrNull { it.status in setOf("RUNNING", "PAUSED_UNLOCK", "AWAITING_APPROVAL") } ?: return
    Surface(
        color = MateCyan.copy(alpha = 0.14f),
        shape = RoundedCornerShape(12.dp),
        modifier = Modifier.fillMaxWidth().testTag("dag_progress_banner")
    ) {
        Row(Modifier.padding(horizontal = 12.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("Workflow: ${active.title}", Modifier.weight(1f), style = MaterialTheme.typography.labelMedium, color = MateCyan)
            Text(active.status.replace('_', ' '), style = MaterialTheme.typography.labelSmall)
        }
    }
}

@Composable
internal fun DotSegmentedBar(
    labels: List<String>,
    selectedIndex: Int,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier,
    tagPrefix: String? = null
) {
    Surface(
        color = MateSlate,
        shape = RoundedCornerShape(16.dp),
        border = BorderStroke(1.dp, MateCyan.copy(alpha = 0.16f)),
        modifier = modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(4.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            labels.forEachIndexed { idx, label ->
                val selected = idx == selectedIndex
                Surface(
                    onClick = { onSelect(idx) },
                    shape = RoundedCornerShape(12.dp),
                    color = if (selected) MateSurfaceHigh else Color.Transparent,
                    border = if (selected) BorderStroke(1.dp, MateCyan.copy(alpha = 0.36f)) else null,
                    modifier = Modifier.weight(1f).let {
                        if (tagPrefix != null) it.testTag("${tagPrefix}_$idx") else it
                    }
                ) {
                    Box(
                        modifier = Modifier.padding(horizontal = 4.dp, vertical = 9.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = label,
                            style = MaterialTheme.typography.labelMedium,
                            color = if (selected) MateCyan else MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            softWrap = false,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }
        }
    }
}

@Composable
internal fun DotSurfaceCard(
    modifier: Modifier = Modifier,
    borderColor: Color = MateSurfaceHigh,
    containerColor: Color = MateSlate,
    content: @Composable ColumnScope.() -> Unit
) {
    Card(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = containerColor),
        border = BorderStroke(1.dp, borderColor)
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
            content = content
        )
    }
}

internal class DataChange(
    val title: String,
    val description: String,
    val actionLabel: String,
    val perform: suspend () -> Unit
)
