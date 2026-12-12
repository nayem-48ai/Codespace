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
 * Truly transparent launch overlay (Color.Transparent backdrop, zero shadow-layer artifacts)
 * showing a crisp rounded-square container whose logo parts assemble sequentially and fade out cleanly.
 * Centered when on main workspace screens to never clash with the TopAppBar, and placed in the
 * upper hero region on Login so it never overlaps the Sign in with GitHub heading.
 */
@Composable
fun LaunchSplashOverlay(
    alignCenter: Boolean = true,
    onFinished: () -> Unit,
    modifier: Modifier = Modifier
) {
    val density = LocalDensity.current
    val latestOnFinished by rememberUpdatedState(onFinished)
    val boxScale = remember { Animatable(0.88f) }
    val outerHexProgress = remember { Animatable(0f) }
    val innerHexProgress = remember { Animatable(0f) }
    val chevronTopProgress = remember { Animatable(0f) }
    val chevronBottomProgress = remember { Animatable(0f) }
    val cursorProgress = remember { Animatable(0f) }
    val overlayAlpha = remember { Animatable(1f) }

    // Pre-allocated Path objects to avoid per-frame allocations during animation
    val leftOuterPath = remember { Path() }
    val rightOuterPath = remember { Path() }
    val innerHexPath = remember { Path() }
    val boxShape = remember { RoundedCornerShape(22.dp) }

    var containerHeightPx by remember { mutableIntStateOf(0) }

    LaunchedEffect(Unit) {
        try {
            withTimeoutOrNull(900L) {
                coroutineScope {
                    launch {
                        boxScale.animateTo(
                            targetValue = 1f,
                            animationSpec = spring(
                                dampingRatio = Spring.DampingRatioMediumBouncy,
                                stiffness = Spring.StiffnessMedium
                            )
                        )
                    }
                    // Part 1: Outer cyan hexagon halves assembling into alignment
                    launch {
                        outerHexProgress.animateTo(
                            targetValue = 1f,
                            animationSpec = tween(durationMillis = 220, easing = FastOutSlowInEasing)
                        )
                    }
                    // Part 2: Inner emerald hexagon locking cleanly inside
                    launch {
                        delay(100L)
                        innerHexProgress.animateTo(
                            targetValue = 1f,
                            animationSpec = tween(durationMillis = 200, easing = FastOutSlowInEasing)
                        )
                    }
                    // Part 3a: Top diagonal arm of '>' chevron
                    launch {
                        delay(200L)
                        chevronTopProgress.animateTo(
                            targetValue = 1f,
                            animationSpec = tween(durationMillis = 140, easing = FastOutSlowInEasing)
                        )
                    }
                    // Part 3b: Bottom diagonal arm of '>' chevron
                    launch {
                        delay(260L)
                        chevronBottomProgress.animateTo(
                            targetValue = 1f,
                            animationSpec = tween(durationMillis = 140, easing = FastOutSlowInEasing)
                        )
                    }
                    // Part 4: Terminal '_' cursor bar snapping into place
                    launch {
                        delay(330L)
                        cursorProgress.animateTo(
                            targetValue = 1f,
                            animationSpec = spring(
                                dampingRatio = Spring.DampingRatioMediumBouncy,
                                stiffness = Spring.StiffnessMedium
                            )
                        )
                    }
                }
                delay(110L)
                coroutineScope {
                    launch {
                        boxScale.animateTo(
                            targetValue = 0.94f,
                            animationSpec = tween(durationMillis = 170, easing = LinearOutSlowInEasing)
                        )
                    }
                    launch {
                        overlayAlpha.animateTo(
                            targetValue = 0f,
                            animationSpec = tween(durationMillis = 170, easing = LinearOutSlowInEasing)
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
    val boxSize = if (compactHeight) 80.dp else 92.dp
    val loginTopPadding = if (containerHeightPx > 0) {
        (containerHeightDp * 0.16f).coerceIn(72.dp, 148.dp)
    } else {
        96.dp
    }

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
                .then(
                    if (alignCenter) Modifier else Modifier.padding(top = loginTopPadding)
                )
                .size(boxSize)
                .graphicsLayer {
                    val s = boxScale.value
                    scaleX = s
                    scaleY = s
                }
                .clip(boxShape)
                .background(ObsidianSurface.copy(alpha = 0.74f), boxShape)
                .border(1.2.dp, ElectricCyan.copy(alpha = 0.45f), boxShape)
                .testTag("splash_square_box")
        ) {
            Canvas(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(14.dp)
            ) {
                val w = size.width
                val h = size.height
                val strokePx = w * 0.068f

                // Subtle inner ambient glow matching the app icon palette
                drawCircle(
                    brush = Brush.radialGradient(
                        colors = listOf(
                            ElectricCyan.copy(alpha = 0.22f * outerHexProgress.value),
                            EmeraldMint.copy(alpha = 0.10f * innerHexProgress.value),
                            Color.Transparent
                        ),
                        center = center,
                        radius = w * 0.52f
                    ),
                    radius = w * 0.52f,
                    center = center
                )

                fun hexPoint(radius: Float, vertexIndex: Int): Offset {
                    val angleRad = (-90.0 + vertexIndex * 60.0) * (PI / 180.0)
                    return Offset(
                        x = center.x + (radius * cos(angleRad)).toFloat(),
                        y = center.y + (radius * sin(angleRad)).toFloat()
                    )
                }

                // 1. Outer Cyan Hexagon rebuilt half-by-half
                val outerT = outerHexProgress.value
                if (outerT > 0.01f) {
                    val outerR = w * 0.44f
                    val spread = (1f - outerT) * (w * 0.16f)
                    val p0 = hexPoint(outerR, 0)
                    val p1 = hexPoint(outerR, 1)
                    val p2 = hexPoint(outerR, 2)
                    val p3 = hexPoint(outerR, 3)
                    val p4 = hexPoint(outerR, 4)
                    val p5 = hexPoint(outerR, 5)

                    leftOuterPath.reset()
                    leftOuterPath.moveTo(p0.x - spread, p0.y - spread * 0.5f)
                    leftOuterPath.lineTo(p5.x - spread, p5.y - spread * 0.5f)
                    leftOuterPath.lineTo(p4.x - spread, p4.y - spread * 0.5f)
                    leftOuterPath.lineTo(p3.x - spread, p3.y - spread * 0.5f)

                    rightOuterPath.reset()
                    rightOuterPath.moveTo(p0.x + spread, p0.y + spread * 0.5f)
                    rightOuterPath.lineTo(p1.x + spread, p1.y + spread * 0.5f)
                    rightOuterPath.lineTo(p2.x + spread, p2.y + spread * 0.5f)
                    rightOuterPath.lineTo(p3.x + spread, p3.y + spread * 0.5f)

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

                // 2. Inner Emerald Hexagon scaling cleanly into place
                val innerT = innerHexProgress.value
                if (innerT > 0.01f) {
                    val innerR = w * 0.34f * (0.76f + 0.24f * innerT)
                    innerHexPath.reset()
                    val start = hexPoint(innerR, 0)
                    innerHexPath.moveTo(start.x, start.y)
                    for (i in 1..5) {
                        val pt = hexPoint(innerR, i)
                        innerHexPath.lineTo(pt.x, pt.y)
                    }
                    innerHexPath.close()

                    drawPath(
                        path = innerHexPath,
                        color = EmeraldMint,
                        alpha = innerT,
                        style = Stroke(width = strokePx * 0.85f, cap = StrokeCap.Round, join = StrokeJoin.Round)
                    )
                }

                // 3a. Top diagonal arm of '>' chevron
                val topArmT = chevronTopProgress.value
                if (topArmT > 0.01f) {
                    val shift = (1f - topArmT) * (-w * 0.14f)
                    val start = Offset(w * 0.34f + shift, h * 0.38f + shift * 0.4f)
                    val end = Offset(
                        start.x + (w * 0.13f) * topArmT,
                        start.y + (h * 0.12f) * topArmT
                    )
                    drawLine(
                        color = ElectricCyan.copy(alpha = topArmT),
                        start = start,
                        end = end,
                        strokeWidth = strokePx * 1.05f,
                        cap = StrokeCap.Round
                    )
                }

                // 3b. Bottom diagonal arm of '>' chevron
                val bottomArmT = chevronBottomProgress.value
                if (bottomArmT > 0.01f) {
                    val shift = (1f - bottomArmT) * (-w * 0.14f)
                    val apex = Offset(w * 0.47f + shift, h * 0.50f)
                    val end = Offset(
                        apex.x - (w * 0.13f) * bottomArmT,
                        apex.y + (h * 0.12f) * bottomArmT
                    )
                    drawLine(
                        color = ElectricCyan.copy(alpha = bottomArmT),
                        start = apex,
                        end = end,
                        strokeWidth = strokePx * 1.05f,
                        cap = StrokeCap.Round
                    )
                }

                // 4. Terminal underscore '_' snapping into place
                val cursorT = cursorProgress.value.coerceIn(0f, 1.15f)
                if (cursorT > 0.01f) {
                    val yDrop = (1f - cursorT.coerceAtMost(1f)) * (h * 0.12f)
                    val startX = w * 0.51f
                    val endX = startX + (w * 0.16f) * cursorT.coerceAtMost(1f)
                    drawLine(
                        color = ElectricCyan.copy(alpha = cursorT.coerceIn(0f, 1f)),
                        start = Offset(startX, h * 0.62f + yDrop),
                        end = Offset(endX, h * 0.62f + yDrop),
                        strokeWidth = strokePx * 1.05f,
                        cap = StrokeCap.Round
                    )
                }
            }
        }
    }
}
