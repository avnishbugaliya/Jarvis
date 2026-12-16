package com.jarvis.assistant.ui.orb

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import com.jarvis.assistant.ui.theme.JarvisTheme
import kotlin.math.PI
import kotlin.math.min
import kotlin.math.sin

@Composable
fun JarvisOrb(
    state: OrbState,
    audioLevel: Float,
    pulseEnabled: Boolean = true,
    modifier: Modifier = Modifier
) {
    val dotColor = JarvisTheme.colors.primary
    val points = remember { FibonacciSphere.generate(FibonacciSphere.DEFAULT_POINT_COUNT) }
    val projectedBuffer = remember { ArrayList<ProjectedPoint>(points.size) }

    val currentState by rememberUpdatedState(state)
    val currentAudio by rememberUpdatedState(audioLevel.coerceIn(0f, 1f))
    val currentPulse by rememberUpdatedState(pulseEnabled)

    var rotY by remember { mutableFloatStateOf(0f) }
    var rotX by remember { mutableFloatStateOf(0.28f) }
    var smoothedAudio by remember { mutableFloatStateOf(0f) }
    var smoothedAlpha by remember { mutableFloatStateOf(0.42f) }
    var smoothedDotScale by remember { mutableFloatStateOf(1f) }
    var smoothedRadiusScale by remember { mutableFloatStateOf(1f) }
    var phaseTime by remember { mutableFloatStateOf(0f) }

    LaunchedEffect(Unit) {
        var lastNanos = withFrameNanos { it }
        while (true) {
            val now = withFrameNanos { it }
            val dt = ((now - lastNanos) / 1_000_000_000f).coerceIn(0f, 0.05f)
            lastNanos = now
            phaseTime += dt

            val targetAudio = if (currentPulse) currentAudio else 0f
            val audioLerp = (1f - kotlin.math.exp(-14f * dt))
            smoothedAudio += (targetAudio - smoothedAudio) * audioLerp

            val (targetRotSpeedY, targetAlpha, targetDotScale, targetRadiusScale) = when (currentState) {
                OrbState.STANDBY -> {
                    val breathe = 1f + 0.025f * sin(phaseTime * 1.4f)
                    Quad(0.18f, 0.42f, 1.0f, breathe)
                }
                OrbState.LISTENING -> {
                    val spread = 1f + smoothedAudio * 0.24f
                    Quad(0.45f + smoothedAudio * 0.35f, 0.92f, 1.0f + smoothedAudio * 0.2f, spread)
                }
                OrbState.THINKING -> {
                    Quad(1.65f, 0.85f, 0.72f, 0.96f)
                }
                OrbState.SPEAKING -> {
                    val pulse = 1f + smoothedAudio * 0.34f
                    val dotPulse = 1f + smoothedAudio * 0.55f
                    Quad(0.55f + smoothedAudio * 0.4f, 1.0f, dotPulse, pulse)
                }
            }

            val stateLerp = 1f - kotlin.math.exp(-8f * dt)
            smoothedAlpha += (targetAlpha - smoothedAlpha) * stateLerp
            smoothedDotScale += (targetDotScale - smoothedDotScale) * stateLerp
            smoothedRadiusScale += (targetRadiusScale - smoothedRadiusScale) * stateLerp

            rotY = (rotY + targetRotSpeedY * dt) % (2f * PI.toFloat())
            rotX = 0.26f + 0.14f * sin(phaseTime * 0.42f)
        }
    }

    Canvas(
        modifier = modifier
            .fillMaxSize()
            .semantics { contentDescription = "Jarvis orb in ${state.label} state" }
    ) {
        val minDim = min(size.width, size.height)
        val centerX = size.width * 0.5f
        val centerY = size.height * 0.5f
        val baseRadius = minDim * 0.28f
        val baseDotRadius = (minDim * 0.0046f).coerceAtLeast(1.4f)

        projectedBuffer.clear()
        for (i in points.indices) {
            projectedBuffer.add(
                FibonacciSphere.project(
                    point = points[i],
                    rotY = rotY,
                    rotX = rotX,
                    radialMultiplier = smoothedRadiusScale,
                    centerX = centerX,
                    centerY = centerY,
                    baseRadius = baseRadius
                )
            )
        }

        // Draw back-to-front so nearer dots cleanly occlude rear dots.
        projectedBuffer.sortBy { it.depth }

        for (i in projectedBuffer.indices) {
            val p = projectedBuffer[i]
            val depthNorm = ((p.depth + 1f) * 0.5f).coerceIn(0f, 1f)
            val dotAlpha = (0.18f + 0.82f * depthNorm) * smoothedAlpha
            val dotRadius = baseDotRadius * (0.55f + 0.65f * depthNorm) * p.scale * smoothedDotScale
            drawCircle(
                color = dotColor.copy(alpha = dotAlpha.coerceIn(0f, 1f)),
                radius = dotRadius,
                center = Offset(p.screenX, p.screenY)
            )
        }
    }
}

private data class Quad(
    val rotSpeedY: Float,
    val alpha: Float,
    val dotScale: Float,
    val radiusScale: Float
)
