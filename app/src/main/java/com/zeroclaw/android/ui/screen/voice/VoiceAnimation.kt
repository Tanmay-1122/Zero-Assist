/* Copyright 2026 Zero-Assist Community. MIT License. */
package com.zeroclaw.android.ui.screen.voice

import android.animation.ValueAnimator
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Box
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.compose.currentStateAsState
import com.zeroclaw.android.util.LocalPowerSaveMode
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin
import kotlinx.coroutines.flow.StateFlow

private const val CIRCLE = (2 * PI).toFloat()
private const val POINTS = 96

/** A short ribbon of microphone energy, rendered only during capture. */
@Composable
internal fun ListeningWave(micLevel: Float, commandLevel: StateFlow<Float>?, modifier: Modifier) {
    val lifecycle by LocalLifecycleOwner.current.lifecycle.currentStateAsState()
    val motion = lifecycle == Lifecycle.State.RESUMED && !LocalPowerSaveMode.current && ValueAnimator.areAnimatorsEnabled()
    val level = if (!motion) 0f else commandLevel?.collectAsStateWithLifecycle()?.value ?: micLevel
    val energy = animateFloatAsState(level.coerceIn(0f, 1f), tween(80), label = "Voice amplitude")
    val phase = if (motion) {
        rememberInfiniteTransition(label = "Listening").animateFloat(
            0f, CIRCLE, infiniteRepeatable(tween(1_400, easing = LinearEasing)), label = "Wave",
        )
    } else null
    val colors = MaterialTheme.colorScheme
    Box(
        modifier.drawWithCache {
            val ink = Brush.horizontalGradient(
                listOf(colors.primary.copy(.2f), colors.primary, colors.secondary, colors.primary, colors.primary.copy(.2f)),
            )
            val bars = (size.width / (size.height * .17f).coerceAtLeast(1f)).toInt().coerceIn(15, 96)
            val dx = size.width / bars
            onDrawBehind {
                val t = phase?.value ?: 0f
                for (i in 0 until bars) {
                    val x = (i + .5f) * dx
                    val a = (i + .5f) / bars * CIRCLE
                    val ripple = abs(sin(a * 2 + t) * .6f + cos(a * 4 - t * 2) * .4f)
                    val h = size.height * (.026f + sin(a * .5f) * (.09f + .32f * energy.value) * ripple)
                    drawLine(ink, Offset(x, center.y - h), Offset(x, center.y + h), dx * .5f, StrokeCap.Round)
                }
            }
        },
    )
}

/** One visual for the entire turn. Only the listening phase uses live microphone energy. */
@Composable
internal fun VoiceAnimation(
    stage: VoiceStage,
    micLevel: Float,
    commandLevel: StateFlow<Float>?,
    modifier: Modifier = Modifier,
) {
    val lifecycle by LocalLifecycleOwner.current.lifecycle.currentStateAsState()
    val animate = !LocalPowerSaveMode.current && ValueAnimator.areAnimatorsEnabled() &&
        lifecycle == Lifecycle.State.RESUMED && stage != VoiceStage.Review
    val listening = stage == VoiceStage.Listening
    val level = when {
        !animate || !listening -> 0f
        commandLevel != null -> commandLevel.collectAsStateWithLifecycle().value
        else -> micLevel
    }
    val energy = animateFloatAsState(level.coerceIn(0f, 1f), tween(100), label = "Microphone level")
    val phase = if (animate) {
        val cycle = when (stage) {
            VoiceStage.Ready -> 7_200
            VoiceStage.Speaking -> 1_600
            VoiceStage.Listening -> 3_600
            else -> 2_000
        }
        rememberInfiniteTransition(label = "Voice motion").animateFloat(
            initialValue = 0f,
            targetValue = CIRCLE,
            animationSpec = infiniteRepeatable(tween(cycle, easing = LinearEasing)),
            label = "Voice phase",
        )
    } else null
    val primary = MaterialTheme.colorScheme.primary
    val secondary = MaterialTheme.colorScheme.secondary
    val thinking = stage == VoiceStage.Thinking || stage == VoiceStage.Transcribing

    Box(
        modifier.drawWithCache {
            val radius = size.minDimension / 2
            val path = Path()
            val dx = FloatArray(POINTS) { cos(CIRCLE * it / POINTS) }
            val dy = FloatArray(POINTS) { sin(CIRCLE * it / POINTS) }
            val ink = Brush.radialGradient(
                colors = listOf(
                    lerp(secondary, Color.White, .22f),
                    lerp(primary, secondary, .35f),
                    lerp(primary, Color.Black, .22f),
                ),
                center = Offset(size.width * .32f, size.height * .2f),
                radius = radius * 1.55f,
            )
            val glyph = if (primary.luminance() > .4f) Color(0xFF201936) else Color.White
            // Read the animation clock in the draw pass so the rest of the screen stays still.
            onDrawBehind {
                val time = phase?.value ?: 0f
                val strength = when (stage) {
                    VoiceStage.Listening -> energy.value
                    VoiceStage.Speaking -> .42f + .16f * sin(time * 3) + .14f * sin(time * 5)
                    else -> 0f
                }
                val pulse = .016f * sin(time) + .094f * strength
                // Offset contours ripple outwards. Reuse the same path and unit circle each frame.
                for (layer in 5 downTo 0) {
                    val angle = time - layer * .54f
                    val wave = .026f + layer * .004f + strength * .026f
                    path.rewind()
                    for (i in 0 until POINTS) {
                        val a = CIRCLE * i / POINTS
                        val offset = wave * (sin(3 * a + angle) + .55f * cos(2 * a - angle) + .24f * sin(5 * a + angle * 2))
                        val r = radius * (.585f + layer * .043f + pulse + offset)
                        val x = center.x + r * dx[i]
                        val y = center.y + r * dy[i]
                        if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
                    }
                    path.close()
                    if (layer == 0) {
                        drawPath(path, ink)
                    } else {
                        drawPath(path, primary, alpha = .035f + (5 - layer) * .022f)
                        drawPath(path, primary, alpha = .14f, style = Stroke(width = radius * .006f))
                    }
                }
                if (thinking) {
                    for (i in -1..1) {
                        val lift = sin(time - i * 1.3f)
                        drawCircle(
                            color = glyph,
                            radius = radius * (.041f + .006f * lift),
                            center = Offset(center.x + i * radius * .15f, center.y - lift * radius * .05f),
                        )
                    }
                } else {
                    for (i in -4..4) {
                        val x = center.x + i * radius * .079f
                        val envelope = 1f - abs(i) * .18f
                        val ripple = .5f + .5f * sin(time * 3 + i * 1.6f)
                        val baseline = if (i % 2 == 0) .17f else .105f
                        val half = radius * envelope * (baseline + strength * (.06f + .21f * ripple))
                        drawLine(
                            color = glyph,
                            start = Offset(x, center.y - half),
                            end = Offset(x, center.y + half),
                            strokeWidth = radius * .042f,
                            cap = StrokeCap.Round,
                        )
                    }
                }
            }
        },
    )
}
