/*
 * Copyright 2026 Zero-Assist Community
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 */

package com.zeroclaw.android.ui.screen.terminal

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.lerp
import com.zeroclaw.android.util.LocalPowerSaveMode
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin

private const val WAVEFORM_BAR_COUNT = 23
private const val WAVEFORM_CYCLE_MS = 2_200

/**
 * Reactive audio waveform shown inside the prompt field while dictating.
 *
 * Bars respond to microphone loudness with a low-stiffness spring for a fluid,
 * non-jittery feel and flow continuously with an eased wave phase. In power-save
 * mode the flow cycle slows down to reduce animation work.
 */
@Composable
internal fun VoiceWaveform(
    level: Float,
    listening: Boolean,
    accent: Color,
    secondary: Color,
    modifier: Modifier = Modifier,
) {
    val isPowerSave = LocalPowerSaveMode.current
    val smoothedLevel by animateFloatAsState(
        targetValue = if (listening) level.coerceIn(0f, 1f) else 0f,
        animationSpec =
            if (isPowerSave) {
                tween(0)
            } else {
                spring(
                    dampingRatio = 0.64f,
                    stiffness = Spring.StiffnessMediumLow,
                )
            },
        label = "voice-waveform-level",
    )
    val phase: Float =
        if (isPowerSave) {
            0.35f
        } else {
            val transition = rememberInfiniteTransition(label = "voice-waveform")
            val animatedPhase by transition.animateFloat(
                initialValue = 0f,
                targetValue = 1f,
                animationSpec =
                    infiniteRepeatable(
                        animation =
                            tween(
                                durationMillis = WAVEFORM_CYCLE_MS,
                                easing = LinearEasing,
                            ),
                    ),
                label = "voice-waveform-phase",
            )
            animatedPhase
        }
    Canvas(modifier = modifier) {
        drawVoiceWaveform(
            level = smoothedLevel,
            phase = phase,
            accent = accent,
            secondary = secondary,
        )
    }
}

internal fun DrawScope.drawVoiceWaveform(
    level: Float,
    phase: Float,
    accent: Color,
    secondary: Color,
) {
    val barCount = WAVEFORM_BAR_COUNT
    val centerIndex = (barCount - 1) / 2f
    val gap = size.width * 0.012f
    val barWidth = ((size.width - gap * (barCount - 1)) / barCount).coerceAtLeast(1.5f)
    val center = Offset(size.width / 2f, size.height / 2f)
    val energy = level.coerceIn(0f, 1f)

    val twoPi = (2.0 * PI).toFloat()
    val minHeight = size.height * 0.08f
    for (index in 0 until barCount) {
        val distance = abs(index - centerIndex) / centerIndex
        val envelope = 0.40f + 0.60f * (1f - distance)
        val wavePrimary = 0.5f + 0.5f * sin((phase * twoPi) - (distance * 3.6f))
        val waveSecondary = 0.5f + 0.5f * sin((phase * twoPi * 0.62f) + (index * 0.46f))
        val idleMotion = 0.55f * wavePrimary + 0.45f * waveSecondary
        val reactive = energy * (0.30f + 0.70f * wavePrimary)
        val amplitude = (0.14f + 0.14f * idleMotion + 0.72f * reactive).coerceIn(0.10f, 1f)
        val barHeight = (size.height * envelope * amplitude).coerceAtLeast(minHeight)
        val barColor = lerp(accent, secondary, (distance * 0.65f).coerceIn(0f, 1f))
        val barAlpha = (0.42f + 0.24f * idleMotion + 0.34f * reactive).coerceIn(0.34f, 0.98f)
        drawRoundRect(
            color = barColor.copy(alpha = barAlpha),
            topLeft = Offset(index * (barWidth + gap), center.y - barHeight / 2f),
            size = Size(barWidth, barHeight),
            cornerRadius = CornerRadius(barWidth / 2f, barWidth / 2f),
        )
    }
}
