// Copyright 2026 Zero-Assist Community, MIT License

package com.zeroclaw.android.ui.modifier

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.unit.IntSize

/**
 * A modifier that applies a premium shimmer effect to indicate a loading state.
 *
 * @param showShimmer Whether the shimmer effect should be displayed.
 * @param targetColor The base color for the shimmer gradient.
 */
fun Modifier.shimmer(
    showShimmer: Boolean = true,
    targetColor: Color = Color.White.copy(alpha = 0.2f)
): Modifier = composed {
    if (!showShimmer) return@composed this
    val isPowerSave = com.zeroclaw.android.util.LocalPowerSaveMode.current

    var size by remember { mutableStateOf(IntSize.Zero) }
    val startOffsetX =
        if (isPowerSave) {
            0f
        } else {
            val transition = rememberInfiniteTransition(label = "shimmer")
            val animated by transition.animateFloat(
                initialValue = -2 * size.width.toFloat(),
                targetValue = 2 * size.width.toFloat(),
                animationSpec = infiniteRepeatable(
                    animation = tween(TWEEN_DURATION_MS, easing = LinearEasing),
                    repeatMode = RepeatMode.Restart
                ),
                label = "shimmer_offset"
            )
            animated
        }

    background(
        brush = Brush.linearGradient(
            colors = listOf(
                Color.Transparent,
                targetColor,
                Color.Transparent,
            ),
            start = Offset(startOffsetX, 0f),
            end = Offset(startOffsetX + size.width.toFloat(), size.height.toFloat())
        )
    ).onGloballyPositioned {
        size = it.size
    }
}

private const val TWEEN_DURATION_MS = 1200
