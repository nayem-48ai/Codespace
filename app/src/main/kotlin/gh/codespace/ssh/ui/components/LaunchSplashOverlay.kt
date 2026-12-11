package gh.codespace.ssh.ui.components

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import gh.codespace.ssh.ui.theme.ElectricCyan
import gh.codespace.ssh.ui.theme.EmeraldMint
import gh.codespace.ssh.ui.theme.MonoFontFamily
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Transparent launch emblem animation that smoothly assembles the Codespace brand mark
 * over the live UI without an opaque backdrop, then fades out cleanly.
 */
@Composable
fun LaunchSplashOverlay(
    onFinished: () -> Unit,
    modifier: Modifier = Modifier
) {
    val frameAssemble = remember { Animatable(0f) }
    val promptAssemble = remember { Animatable(0f) }
    val nodeAccent = remember { Animatable(0f) }
    val markScale = remember { Animatable(0.86f) }
    val wordmarkProgress = remember { Animatable(0f) }
    val overlayAlpha = remember { Animatable(1f) }

    LaunchedEffect(Unit) {
        coroutineScope {
            launch {
                frameAssemble.animateTo(
                    targetValue = 1f,
                    animationSpec = tween(durationMillis = 480, easing = FastOutSlowInEasing)
                )
            }
            launch {
                delay(110L)
                promptAssemble.animateTo(
                    targetValue = 1f,
                    animationSpec = tween(durationMillis = 440, easing = FastOutSlowInEasing)
                )
            }
            launch {
                delay(240L)
                nodeAccent.animateTo(
                    targetValue = 1f,
                    animationSpec = spring(
                        dampingRatio = Spring.DampingRatioMediumBouncy,
                        stiffness = Spring.StiffnessMediumLow
                    )
                )
            }
            launch {
                delay(80L)
                markScale.animateTo(
                    targetValue = 1f,
                    animationSpec = spring(
                        dampingRatio = Spring.DampingRatioLowBouncy,
                        stiffness = Spring.StiffnessLow
                    )
                )
            }
            launch {
                delay(280L)
                wordmarkProgress.animateTo(
                    targetValue = 1f,
                    animationSpec = tween(durationMillis = 360, easing = LinearOutSlowInEasing)
                )
            }
        }
        delay(260L)
        overlayAlpha.animateTo(
            targetValue = 0f,
            animationSpec = tween(durationMillis = 320, easing = LinearOutSlowInEasing)
        )
        onFinished()
    }

    val primaryGlow = MaterialTheme.colorScheme.primary
    val secondaryGlow = MaterialTheme.colorScheme.secondary
    val titleColor = MaterialTheme.colorScheme.onBackground

    Box(
        modifier = modifier
            .fillMaxSize()
            .graphicsLayer { alpha = overlayAlpha.value }
            .testTag("transparent_launch_splash"),
        contentAlignment = Alignment.Center
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center
        ) {
            Canvas(
                modifier = Modifier
                    .size(104.dp)
                    .graphicsLayer {
                        val s = markScale.value
                        scaleX = s
                        scaleY = s
                    }
            ) {
                val w = size.width
                val h = size.height
                val frameT = frameAssemble.value
                val promptT = promptAssemble.value
                val accentT = nodeAccent.value.coerceIn(0f, 1.15f)

                // Soft local ambient halo strictly behind the floating logo (no screen overlay)
                drawCircle(
                    brush = Brush.radialGradient(
                        colors = listOf(
                            primaryGlow.copy(alpha = 0.24f * frameT),
                            secondaryGlow.copy(alpha = 0.10f * frameT),
                            Color.Transparent
                        ),
                        center = center,
                        radius = w * 0.56f
                    ),
                    radius = w * 0.56f,
                    center = center
                )

                val strokePx = w * 0.068f
                val corner = w * 0.20f
                val inset = w * 0.16f
                val boxSize = Size(w - inset * 2f, h - inset * 2f)

                // Subtle translucent glass badge behind logo mark so parts read clearly on launch
                drawRoundRect(
                    color = Color(0xFF0A0E14).copy(alpha = 0.55f * frameT),
                    topLeft = Offset(inset, inset),
                    size = boxSize,
                    cornerRadius = CornerRadius(corner, corner)
                )

                // Top-left & bottom-right frame segments converging cleanly into place
                val tlShift = (1f - frameT) * (w * 0.18f)
                val topLeftBracket = Path().apply {
                    moveTo(inset - tlShift, h * 0.54f - tlShift)
                    lineTo(inset - tlShift, inset + corner - tlShift)
                    quadraticTo(inset - tlShift, inset - tlShift, inset + corner - tlShift, inset - tlShift)
                    lineTo(w * 0.62f - tlShift, inset - tlShift)
                }
                drawPath(
                    path = topLeftBracket,
                    brush = Brush.linearGradient(listOf(ElectricCyan, EmeraldMint)),
                    alpha = frameT,
                    style = Stroke(width = strokePx, cap = StrokeCap.Round, join = StrokeJoin.Round)
                )

                val brShift = (1f - frameT) * (w * 0.18f)
                val bottomRightBracket = Path().apply {
                    moveTo(w - inset + brShift, h * 0.46f + brShift)
                    lineTo(w - inset + brShift, h - inset - corner + brShift)
                    quadraticTo(
                        w - inset + brShift,
                        h - inset + brShift,
                        w - inset - corner + brShift,
                        h - inset + brShift
                    )
                    lineTo(w * 0.38f + brShift, h - inset + brShift)
                }
                drawPath(
                    path = bottomRightBracket,
                    brush = Brush.linearGradient(listOf(EmeraldMint, ElectricCyan)),
                    alpha = frameT,
                    style = Stroke(width = strokePx, cap = StrokeCap.Round, join = StrokeJoin.Round)
                )

                // Terminal chevron '>' assembling from left
                val chevronOffset = (1f - promptT) * (-w * 0.14f)
                val chevronPath = Path().apply {
                    moveTo(w * 0.34f + chevronOffset, h * 0.37f)
                    lineTo(w * 0.49f + chevronOffset, h * 0.50f)
                    lineTo(w * 0.34f + chevronOffset, h * 0.63f)
                }
                drawPath(
                    path = chevronPath,
                    color = ElectricCyan,
                    alpha = promptT,
                    style = Stroke(width = strokePx * 0.96f, cap = StrokeCap.Round, join = StrokeJoin.Round)
                )

                // Terminal cursor '_' rising cleanly into position
                val cursorOffsetY = (1f - promptT) * (h * 0.14f)
                drawLine(
                    color = EmeraldMint.copy(alpha = promptT),
                    start = Offset(w * 0.53f, h * 0.63f + cursorOffsetY),
                    end = Offset(w * 0.69f, h * 0.63f + cursorOffsetY),
                    strokeWidth = strokePx * 0.96f,
                    cap = StrokeCap.Round
                )

                // Corner tunnel connection nodes locking into frame vertices
                val nodeRadius = (w * 0.042f) * accentT.coerceAtLeast(0f)
                if (nodeRadius > 0.2f) {
                    drawCircle(
                        color = ElectricCyan.copy(alpha = accentT.coerceIn(0f, 1f)),
                        radius = nodeRadius,
                        center = Offset(w * 0.78f, h * 0.22f)
                    )
                    drawCircle(
                        color = EmeraldMint.copy(alpha = accentT.coerceIn(0f, 1f)),
                        radius = nodeRadius,
                        center = Offset(w * 0.22f, h * 0.78f)
                    )
                }
            }

            Spacer(Modifier.height(10.dp))

            val wordAlpha = wordmarkProgress.value.coerceIn(0f, 1f)
            val wordSlideY = (1f - wordAlpha) * 10f
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                modifier = Modifier.graphicsLayer {
                    alpha = wordAlpha
                    translationY = wordSlideY
                }
            ) {
                Text(
                    text = "CODESPACE",
                    fontFamily = MonoFontFamily,
                    fontSize = 16.sp,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = 3.sp,
                    color = titleColor,
                    style = MaterialTheme.typography.titleMedium.copy(
                        shadow = Shadow(
                            color = Color.Black.copy(alpha = 0.65f),
                            offset = Offset(0f, 2f),
                            blurRadius = 8f
                        )
                    )
                )
                Text(
                    text = "CLOUD SHELL • SFTP",
                    fontFamily = MonoFontFamily,
                    fontSize = 10.sp,
                    fontWeight = FontWeight.Medium,
                    letterSpacing = 1.6.sp,
                    color = primaryGlow,
                    style = MaterialTheme.typography.labelSmall.copy(
                        shadow = Shadow(
                            color = Color.Black.copy(alpha = 0.65f),
                            offset = Offset(0f, 1f),
                            blurRadius = 6f
                        )
                    )
                )
            }
        }
    }
}
