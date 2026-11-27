package com.akai.app.ui.components

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.InfiniteRepeatableSpec
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.akai.app.data.AssistantState
import com.akai.app.ui.theme.AkaiBlue
import com.akai.app.ui.theme.AkaiPurple
import com.akai.app.ui.theme.AkaiPurpleDeep
import kotlin.math.sin

/**
 * The glowing AI orb from the design reference: a blue/purple radial
 * gradient sphere with animated pulsing rings. The pulse speed and
 * colour shift with the assistant state so the user can see at a
 * glance whether AK AI is listening, thinking, or speaking.
 */
@Composable
fun AiOrb(
    state: AssistantState,
    modifier: Modifier = Modifier,
    orbSize: Dp = 260.dp
) {
    val pulseDuration = when (state) {
        AssistantState.LISTENING -> 900
        AssistantState.SPEAKING -> 1200
        AssistantState.PROCESSING -> 700
        AssistantState.IDLE -> 2600
    }
    val ringColor = when (state) {
        AssistantState.LISTENING -> Color(0xFF34D399)
        AssistantState.SPEAKING -> AkaiBlue
        AssistantState.PROCESSING -> Color(0xFFFBBF24)
        AssistantState.IDLE -> AkaiPurple
    }
    val transition = rememberInfiniteTransition(label = "orb")
    val pulse by transition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = InfiniteRepeatableSpec(
            animation = tween(pulseDuration, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "orbPulse"
    )
    val pulse2 by transition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = InfiniteRepeatableSpec(
            animation = tween(pulseDuration, delayMillis = pulseDuration / 2, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "orbPulse2"
    )

    Box(modifier = modifier.size(orbSize), contentAlignment = Alignment.Center) {
        Canvas(modifier = Modifier.size(orbSize)) {
            val center = Offset(size.width / 2f, size.height / 2f)
            val baseRadius = size.minDimension / 2f * 0.62f
            // Outer glow
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(
                        AkaiPurple.copy(alpha = 0.45f),
                        AkaiBlue.copy(alpha = 0.18f),
                        Color.Transparent
                    ),
                    center = center,
                    radius = size.minDimension / 2f
                ),
                center = center,
                radius = size.minDimension / 2f
            )
            // Pulsing rings
            drawCircle(
                color = ringColor.copy(alpha = (1f - pulse) * 0.55f),
                center = center,
                radius = baseRadius + pulse * baseRadius * 0.45f,
                style = androidx.compose.ui.graphics.drawscope.Stroke(width = 3f)
            )
            drawCircle(
                color = ringColor.copy(alpha = (1f - pulse2) * 0.4f),
                center = center,
                radius = baseRadius + pulse2 * baseRadius * 0.55f,
                style = androidx.compose.ui.graphics.drawscope.Stroke(width = 2f)
            )
            // The orb itself
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(AkaiPurple, AkaiPurpleDeep, AkaiBlue),
                    center = Offset(center.x - baseRadius * 0.25f, center.y - baseRadius * 0.25f),
                    radius = baseRadius * 1.4f
                ),
                center = center,
                radius = baseRadius
            )
            // Small highlight
            drawCircle(
                color = Color.White.copy(alpha = 0.25f),
                center = Offset(center.x - baseRadius * 0.3f, center.y - baseRadius * 0.35f),
                radius = baseRadius * 0.28f
            )
        }
        Icon(
            imageVector = Icons.Filled.Mic,
            contentDescription = "Microphone",
            tint = Color.White,
            modifier = Modifier.size(orbSize * 0.28f)
        )
    }
}

/**
 * Live voice waveform: bars that dance while listening or speaking,
 * and sit flat while idle. Amplitude follows the microphone level
 * ([rmsDb], roughly -2..10 from the recognizer).
 */
@Composable
fun VoiceWaveform(
    active: Boolean,
    rmsDb: Float,
    modifier: Modifier = Modifier,
    barCount: Int = 28
) {
    val transition = rememberInfiniteTransition(label = "waveform")
    val time by transition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = InfiniteRepeatableSpec(
            animation = tween(900, easing = LinearEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "waveTime"
    )
    val amplitude = if (active) {
        ((rmsDb + 2f) / 10f).coerceIn(0.25f, 1f)
    } else {
        0.12f
    }
    Canvas(modifier = modifier) {
        val barWidth = size.width / (barCount * 2f)
        val gap = barWidth
        for (i in 0 until barCount) {
            val wave = if (active) {
                (sin((time * 6.28f) + i * 0.9f) * 0.5f + 0.5f) *
                    (sin((time * 12.56f) + i * 0.45f) * 0.5f + 0.5f)
            } else {
                0.15f
            }
            val height = (size.height * 0.15f + size.height * 0.85f * wave * amplitude)
                .coerceIn(4f, size.height)
            val x = i * (barWidth + gap)
            val color = if (i % 3 == 0) AkaiPurple else AkaiBlue
            drawRoundRect(
                color = color,
                topLeft = Offset(x, (size.height - height) / 2f),
                size = androidx.compose.ui.geometry.Size(barWidth, height),
                cornerRadius = androidx.compose.ui.geometry.CornerRadius(barWidth / 2f, barWidth / 2f)
            )
        }
    }
}
