package dev.mate.assistant

import android.os.SystemClock
import android.provider.Settings
import androidx.compose.animation.core.*
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.*
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

internal val MateObsidian = Color(0xFF0A0F1C)
private const val SplashDuration = 3500L

@Composable
fun MateAnimatedSplashScreen(onSplashFinished: () -> Unit) {
    val context = LocalContext.current
    val reducedMotion = remember(context) {
        Settings.Global.getFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f
    }
    val finish by rememberUpdatedState(onSplashFinished)
    val start = rememberSaveable { SystemClock.elapsedRealtime() }
    LaunchedEffect(start) {
        delay((SplashDuration - (SystemClock.elapsedRealtime() - start)).coerceAtLeast(0))
        finish()
    }
    val phase = if (reducedMotion) null else rememberInfiniteTransition(label = "Mate orbit").animateFloat(
        0f, 1f, infiniteRepeatable(tween(3400, easing = LinearEasing)), label = "Orbit phase")
    val art = remember { OrbitArtwork() }
    Column(Modifier.fillMaxSize().background(MateObsidian).padding(20.dp), horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center) {
        Canvas(Modifier.sizeIn(maxWidth = 300.dp, maxHeight = 300.dp).fillMaxWidth(.86f).fillMaxHeight(.55f)
            .semantics { contentDescription = "Mate metallic orbital logo" }) {
            val cycle = phase?.value ?: .19f
            val float = if (reducedMotion) 0f else (sin(cycle * 2 * PI) * 6).toFloat()
            val side = size.minDimension
            translate((size.width - side) / 2, (size.height - side) / 2) {
                scale(side / 300, side / 300, pivot = Offset.Zero) {
                    translate(0f, float) { art.draw(this, cycle) }
                }
            }
        }
        Text("MATE", color = Color(0xFFE7F2FF), letterSpacing = 9.sp, fontWeight = FontWeight.Medium,
            style = MaterialTheme.typography.headlineLarge)
    }
}

private class OrbitArtwork {
    private val frame = Brush.linearGradient(listOf(Color(0xFF385477), Color(0xFF101D34), Color(0xFF061020)),
        Offset(35f, 32f), Offset(265f, 274f))
    private val rim = Brush.linearGradient(listOf(Color(0xFF9FBFE3), Color(0xFF18304D), Color(0xFF587792)),
        Offset(45f, 30f), Offset(245f, 266f))
    private val halo = Brush.radialGradient(listOf(Color(0x882150A6), Color.Transparent), Offset(150f, 154f), 117f)
    private val chrome = Brush.linearGradient(listOf(Color(0xFF071329), Color(0xFF608CD9), Color(0xFFF3FAFF),
        Color(0xFF608CB8), Color(0xFF171C65), Color(0xFF4CA7D8)), Offset(48f, 199f), Offset(248f, 100f))
    private val glass = Brush.linearGradient(listOf(Color(0xFF6769E8), Color(0xFF19266D), Color(0xFF6DE5FA),
        Color(0xFF1667A6), Color(0xFF7474E8)), Offset(63f, 99f), Offset(211f, 238f))
    private val m = Path().apply {
        moveTo(79f, 204f)
        cubicTo(55f, 179f, 58f, 88f, 89f, 83f)
        cubicTo(116f, 77f, 126f, 123f, 147f, 153f)
        cubicTo(155f, 166f, 170f, 153f, 179f, 131f)
        cubicTo(196f, 91f, 221f, 74f, 236f, 100f)
        cubicTo(258f, 133f, 242f, 205f, 208f, 220f)
    }
    private val orbit = Path().apply {
        moveTo(66f, 208f)
        cubicTo(38f, 174f, 126f, 100f, 188f, 76f)
        cubicTo(238f, 56f, 265f, 91f, 228f, 141f)
        cubicTo(199f, 184f, 113f, 237f, 74f, 225f)
        cubicTo(60f, 220f, 58f, 214f, 66f, 208f)
        close()
    }
    private val front = Path().apply {
        moveTo(222f, 148f)
        cubicTo(186f, 195f, 103f, 242f, 72f, 224f)
        cubicTo(58f, 215f, 56f, 196f, 72f, 176f)
    }
    private val gloss = Path().apply {
        moveTo(74f, 139f)
        cubicTo(75f, 98f, 91f, 83f, 103f, 97f)
        cubicTo(119f, 113f, 132f, 151f, 148f, 158f)
        cubicTo(170f, 168f, 182f, 107f, 211f, 94f)
    }
    private val highlight = Brush.linearGradient(listOf(Color.Transparent, Color(0xFFD3F8FF), Color.Transparent),
        Offset(54f, 154f), Offset(232f, 109f))
    private val depth = Color(0xFF071125)
    private val rounded = CornerRadius(48f)
    private val rimStroke = Stroke(2.2f)
    private val darkStroke = Stroke(21f, cap = StrokeCap.Round, join = StrokeJoin.Round)
    private val band = Stroke(15.8f, cap = StrokeCap.Round, join = StrokeJoin.Round)
    private val thin = Stroke(2.3f, cap = StrokeCap.Round)
    private val particleOffsets = FloatArray(30) { it * (2f * PI.toFloat() / 30) }

    fun draw(scope: DrawScope, phase: Float) = with(scope) {
        drawRoundRect(frame, Offset(30f, 30f), Size(240f, 240f), rounded)
        drawRoundRect(rim, Offset(30f, 30f), Size(240f, 240f), rounded, style = rimStroke)
        drawRoundRect(Color(0x3656BFE9), Offset(35f, 35f), Size(230f, 230f), CornerRadius(43f), style = Stroke(.8f))
        drawCircle(halo, 117f, Offset(150f, 154f))
        rotate(-28f, Offset(150f, 152f)) {
            drawOval(Color(0x4860B9FC), Offset(38f, 102f), Size(224f, 102f), style = Stroke(.85f))
        }
        translate(3f, 6f) { drawPath(orbit, depth, style = darkStroke); drawPath(m, depth, style = darkStroke) }
        drawPath(orbit, chrome, style = band)
        drawPath(m, glass, style = band)
        drawPath(front, chrome, style = band)
        val light = (.32f + .23f * cos(phase * PI.toFloat() * 2)).coerceIn(0f, 1f)
        drawPath(gloss, highlight, alpha = light + .20f, style = thin)
        drawPath(front, highlight, alpha = light, style = Stroke(1.35f, cap = StrokeCap.Round))
        val tilt = -28f * PI.toFloat() / 180f
        for ((index, offset) in particleOffsets.withIndex()) {
            val angle = offset + phase * 2 * PI.toFloat()
            val x = cos(angle) * (99 + (index % 3) * 6)
            val y = sin(angle) * (47 + (index % 4) * 3)
            val at = Offset(150 + x * cos(tilt) - y * sin(tilt), 153 + x * sin(tilt) + y * cos(tilt))
            val alpha = .24f + .43f * ((sin(angle + index) + 1f) / 2f)
            val radius = 1f + (index % 4) * .24f
            drawCircle(Color(0xFF55BDFA), radius * 2.1f, at, alpha * .25f)
            drawCircle(Color(0xFFBBF4FF), radius, at, alpha)
        }
    }
}
