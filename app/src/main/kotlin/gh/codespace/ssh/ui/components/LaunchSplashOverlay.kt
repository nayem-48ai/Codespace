package gh.codespace.ssh.ui.components

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathMeasure
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import gh.codespace.ssh.ui.theme.ElectricCyan
import gh.codespace.ssh.ui.theme.EmeraldMint
import gh.codespace.ssh.ui.theme.ObsidianSurface
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Transparent launch splash overlay (`Color.Transparent` full-screen backdrop, zero black
 * background or opaque scrim) inspired by App Cloner's splash rebuild:
 * renders a centered rounded-square box where the Codespace logo's geometric parts assemble
 * step-by-step (outer cyan hexagon halves -> inner emerald hexagon stroke -> '>' chevron arms
 * -> '_' cursor bar), holds briefly with a subtle glow settle, and fades smoothly into the app.
 */
@Composable
fun LaunchSplashOverlay(
    alignCenter: Boolean = true,
    onFinished: () -> Unit,
    modifier: Modifier = Modifier
) {
    val density = LocalDensity.current
    val latestOnFinished by rememberUpdatedState(onFinished)

    val boxScale = remember { Animatable(0.82f) }
    val borderAlpha = remember { Animatable(0f) }
    val outerHexProgress = remember { Animatable(0f) }
    val innerHexProgress = remember { Animatable(0f) }
    val chevronTopProgress = remember { Animatable(0f) }
    val chevronBottomProgress = remember { Animatable(0f) }
    val cursorProgress = remember { Animatable(0f) }
    val glowPulse = remember { Animatable(0f) }
    val overlayAlpha = remember { Animatable(1f) }

    // Pre-allocated Path and PathMeasure objects for allocation-free per-frame drawing
    val leftOuterPath = remember { Path() }
    val rightOuterPath = remember { Path() }
    val innerHexFullPath = remember { Path() }
    val innerHexDrawPath = remember { Path() }
    val innerHexMeasure = remember { PathMeasure() }
    val boxShape = remember { RoundedCornerShape(24.dp) }

    var containerHeightPx by remember { mutableIntStateOf(0) }

    LaunchedEffect(Unit) {
        try {
            withTimeoutOrNull(1450L) {
                coroutineScope {
                    // Container pops cleanly into place
                    launch {
                        boxScale.animateTo(
                            targetValue = 1f,
                            animationSpec = spring(
                                dampingRatio = Spring.DampingRatioMediumBouncy,
                                stiffness = Spring.StiffnessMediumLow
                            )
                        )
                    }
                    launch {
                        borderAlpha.animateTo(
                            targetValue = 1f,
                            animationSpec = tween(durationMillis = 220, easing = FastOutSlowInEasing)
                        )
                    }
                    // Step 1: Outer cyan hexagon halves converge into alignment
                    launch {
                        delay(40L)
                        outerHexProgress.animateTo(
                            targetValue = 1f,
                            animationSpec = tween(durationMillis = 300, easing = FastOutSlowInEasing)
                        )
                    }
                    // Step 2: Inner emerald hexagon traces progressively around all 6 sides
                    launch {
                        delay(200L)
                        innerHexProgress.animateTo(
                            targetValue = 1f,
                            animationSpec = tween(durationMillis = 280, easing = FastOutSlowInEasing)
                        )
                    }
                    // Step 3a: Top diagonal arm of '>' chevron draws in
                    launch {
                        delay(380L)
                        chevronTopProgress.animateTo(
                            targetValue = 1f,
                            animationSpec = tween(durationMillis = 160, easing = FastOutSlowInEasing)
                        )
                    }
                    // Step 3b: Bottom diagonal arm of '>' chevron completes the glyph
                    launch {
                        delay(480L)
                        chevronBottomProgress.animateTo(
                            targetValue = 1f,
                            animationSpec = tween(durationMillis = 160, easing = FastOutSlowInEasing)
                        )
                    }
                    // Step 4: Underscore '_' cursor snaps into place
                    launch {
                        delay(600L)
                        cursorProgress.animateTo(
                            targetValue = 1f,
                            animationSpec = spring(
                                dampingRatio = Spring.DampingRatioMediumBouncy,
                                stiffness = Spring.StiffnessMedium
                            )
                        )
                    }
                    // Step 5: Subtle neon completion pulse
                    launch {
                        delay(680L)
                        glowPulse.animateTo(
                            targetValue = 1f,
                            animationSpec = tween(durationMillis = 160, easing = FastOutSlowInEasing)
                        )
                    }
                }
                // Brief settle so completed logo is clearly legible before fade-out
                delay(160L)
                coroutineScope {
                    launch {
                        boxScale.animateTo(
                            targetValue = 0.94f,
                            animationSpec = tween(durationMillis = 220, easing = LinearOutSlowInEasing)
                        )
                    }
                    launch {
                        overlayAlpha.animateTo(
                            targetValue = 0f,
                            animationSpec = tween(durationMillis = 220, easing = LinearOutSlowInEasing)
                        )
                    }
                }
            }
        } finally {
            latestOnFinished()
        }
    }

    val containerHeightDp = with(density) { containerHeightPx.toDp() }
    val compactHeight = containerHeightPx > 0 && containerHeightDp < 640.dp
    val boxSize = if (compactHeight) 86.dp else 98.dp

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(Color.Transparent)
            .windowInsetsPadding(WindowInsets.safeDrawing)
            .onSizeChanged { containerHeightPx = it.height }
            .graphicsLayer { alpha = overlayAlpha.value }
            .testTag("transparent_launch_splash"),
        contentAlignment = if (alignCenter) Alignment.Center else Alignment.TopCenter
    ) {
        Box(
            modifier = Modifier
                .size(boxSize)
                .graphicsLayer {
                    val s = boxScale.value
                    scaleX = s
                    scaleY = s
                }
                .clip(boxShape)
                .background(ObsidianSurface.copy(alpha = 0.88f), boxShape)
                .border(
                    width = 1.25.dp,
                    color = ElectricCyan.copy(alpha = 0.50f * borderAlpha.value),
                    shape = boxShape
                )
                .testTag("splash_square_box")
        ) {
            Canvas(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(9.dp)
            ) {
                val w = size.width
                val h = size.height
                val strokePx = w * 0.068f
                val highlightCyan = Color(0xFF67E8F9)

                // Ambient neon core glow matching the app icon palette
                val glowAlpha = 0.18f * outerHexProgress.value + 0.14f * glowPulse.value
                drawCircle(
                    brush = Brush.radialGradient(
                        colors = listOf(
                            ElectricCyan.copy(alpha = glowAlpha),
                            EmeraldMint.copy(alpha = 0.12f * innerHexProgress.value),
                            Color.Transparent
                        ),
                        center = center,
                        radius = w * 0.50f
                    ),
                    radius = w * 0.50f,
                    center = center
                )

                fun hexPoint(radius: Float, vertexIndex: Int): Offset {
                    val angleRad = (-90.0 + vertexIndex * 60.0) * (PI / 180.0)
                    return Offset(
                        x = center.x + (radius * cos(angleRad)).toFloat(),
                        y = center.y + (radius * sin(angleRad)).toFloat()
                    )
                }

                // 1. Outer Cyan Hexagon rebuilt half-by-half with subtle neon halo
                val outerT = outerHexProgress.value
                if (outerT > 0.01f) {
                    val outerR = w * 0.42f
                    val spread = (1f - outerT) * (w * 0.18f)
                    val p0 = hexPoint(outerR, 0)
                    val p1 = hexPoint(outerR, 1)
                    val p2 = hexPoint(outerR, 2)
                    val p3 = hexPoint(outerR, 3)
                    val p4 = hexPoint(outerR, 4)
                    val p5 = hexPoint(outerR, 5)

                    leftOuterPath.reset()
                    leftOuterPath.moveTo(p0.x - spread, p0.y - spread * 0.45f)
                    leftOuterPath.lineTo(p5.x - spread, p5.y - spread * 0.45f)
                    leftOuterPath.lineTo(p4.x - spread, p4.y - spread * 0.45f)
                    leftOuterPath.lineTo(p3.x - spread, p3.y - spread * 0.45f)

                    rightOuterPath.reset()
                    rightOuterPath.moveTo(p0.x + spread, p0.y + spread * 0.45f)
                    rightOuterPath.lineTo(p1.x + spread, p1.y + spread * 0.45f)
                    rightOuterPath.lineTo(p2.x + spread, p2.y + spread * 0.45f)
                    rightOuterPath.lineTo(p3.x + spread, p3.y + spread * 0.45f)

                    drawPath(
                        path = leftOuterPath,
                        color = ElectricCyan,
                        alpha = 0.24f * outerT,
                        style = Stroke(width = strokePx * 2.1f, cap = StrokeCap.Round, join = StrokeJoin.Round)
                    )
                    drawPath(
                        path = rightOuterPath,
                        color = ElectricCyan,
                        alpha = 0.24f * outerT,
                        style = Stroke(width = strokePx * 2.1f, cap = StrokeCap.Round, join = StrokeJoin.Round)
                    )
                    drawPath(
                        path = leftOuterPath,
                        color = ElectricCyan,
                        alpha = outerT,
                        style = Stroke(width = strokePx, cap = StrokeCap.Round, join = StrokeJoin.Round)
                    )
                    drawPath(
                        path = rightOuterPath,
                        color = ElectricCyan,
                        alpha = outerT,
                        style = Stroke(width = strokePx, cap = StrokeCap.Round, join = StrokeJoin.Round)
                    )
                }

                // 2. Inner Emerald Hexagon traced progressively along its perimeter
                val innerT = innerHexProgress.value
                if (innerT > 0.01f) {
                    val innerR = w * 0.325f * (0.88f + 0.12f * innerT)
                    innerHexFullPath.reset()
                    val start = hexPoint(innerR, 0)
                    innerHexFullPath.moveTo(start.x, start.y)
                    for (i in 1..5) {
                        val pt = hexPoint(innerR, i)
                        innerHexFullPath.lineTo(pt.x, pt.y)
                    }
                    innerHexFullPath.close()

                    innerHexMeasure.setPath(innerHexFullPath, false)
                    innerHexDrawPath.reset()
                    innerHexMeasure.getSegment(0f, innerHexMeasure.length * innerT, innerHexDrawPath, true)

                    drawPath(
                        path = innerHexDrawPath,
                        color = EmeraldMint,
                        alpha = 0.22f * innerT,
                        style = Stroke(width = strokePx * 1.8f, cap = StrokeCap.Round, join = StrokeJoin.Round)
                    )
                    drawPath(
                        path = innerHexDrawPath,
                        color = EmeraldMint,
                        alpha = innerT,
                        style = Stroke(width = strokePx * 0.84f, cap = StrokeCap.Round, join = StrokeJoin.Round)
                    )
                }

                // 3a. Top diagonal arm of '>' chevron drawing inward to apex
                val topArmT = chevronTopProgress.value
                if (topArmT > 0.01f) {
                    val shift = (1f - topArmT) * (-w * 0.12f)
                    val start = Offset(w * 0.34f + shift, h * 0.37f + shift * 0.35f)
                    val end = Offset(
                        start.x + (w * 0.135f) * topArmT,
                        start.y + (h * 0.125f) * topArmT
                    )
                    drawLine(
                        color = ElectricCyan.copy(alpha = 0.26f * topArmT),
                        start = start,
                        end = end,
                        strokeWidth = strokePx * 2.0f,
                        cap = StrokeCap.Round
                    )
                    drawLine(
                        color = highlightCyan.copy(alpha = topArmT),
                        start = start,
                        end = end,
                        strokeWidth = strokePx * 1.08f,
                        cap = StrokeCap.Round
                    )
                }

                // 3b. Bottom diagonal arm of '>' chevron drawing outward from apex
                val bottomArmT = chevronBottomProgress.value
                if (bottomArmT > 0.01f) {
                    val shift = (1f - bottomArmT) * (-w * 0.10f)
                    val apex = Offset(w * 0.475f + shift, h * 0.495f)
                    val end = Offset(
                        apex.x - (w * 0.135f) * bottomArmT,
                        apex.y + (h * 0.125f) * bottomArmT
                    )
                    drawLine(
                        color = ElectricCyan.copy(alpha = 0.26f * bottomArmT),
                        start = apex,
                        end = end,
                        strokeWidth = strokePx * 2.0f,
                        cap = StrokeCap.Round
                    )
                    drawLine(
                        color = highlightCyan.copy(alpha = bottomArmT),
                        start = apex,
                        end = end,
                        strokeWidth = strokePx * 1.08f,
                        cap = StrokeCap.Round
                    )
                }

                // 4. Terminal underscore '_' sliding & snapping cleanly into place
                val cursorT = cursorProgress.value.coerceIn(0f, 1.15f)
                if (cursorT > 0.01f) {
                    val clamped = cursorT.coerceAtMost(1f)
                    val xSlide = (1f - clamped) * (w * 0.10f)
                    val startX = w * 0.515f + xSlide
                    val endX = startX + (w * 0.155f) * clamped
                    val cursorY = h * 0.62f
                    drawLine(
                        color = ElectricCyan.copy(alpha = 0.28f * clamped),
                        start = Offset(startX, cursorY),
                        end = Offset(endX, cursorY),
                        strokeWidth = strokePx * 2.0f,
                        cap = StrokeCap.Round
                    )
                    drawLine(
                        color = highlightCyan.copy(alpha = clamped),
                        start = Offset(startX, cursorY),
                        end = Offset(endX, cursorY),
                        strokeWidth = strokePx * 1.08f,
                        cap = StrokeCap.Round
                    )
                }
            }
        }
    }
}
