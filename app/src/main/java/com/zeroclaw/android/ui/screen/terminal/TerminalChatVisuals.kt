/*
 * Copyright 2026 Zero-Assist Community
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 */

package com.zeroclaw.android.ui.screen.terminal

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.zeroclaw.android.ui.theme.TerminalTypography

/*
 * Shared animated visual primitives for the terminal chat assistant surface.
 *
 * All helpers honour [com.zeroclaw.android.util.LocalPowerSaveMode] by returning
 * static phase/pulse values instead of starting infinite transitions.
 */

/**
 * Returns an infinite 0f..1f breathing pulse, or a static midpoint when power save is active.
 *
 * @param powerSave When true, returns 0.5f without starting an animation.
 * @param label Semantics/debug label for the transition.
 * @param durationMs Duration of one half-cycle (in or out) in milliseconds.
 */
@Composable
internal fun rememberChatPulse(
    powerSave: Boolean,
    label: String,
    durationMs: Int = 2_400,
): State<Float> {
    if (powerSave) return remember { mutableStateOf(0.5f) }
    val transition = rememberInfiniteTransition(label = label)
    return transition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec =
            infiniteRepeatable(
                animation =
                    tween(
                        durationMillis = durationMs,
                        easing = FastOutSlowInEasing,
                    ),
                repeatMode = RepeatMode.Reverse,
            ),
        label = "$label-pulse",
    )
}

/**
 * Compact neutral assistant avatar: a quiet monogram disc that matches the
 * dashboard's hairline-bordered, single-accent card language.
 *
 * Kept static so long scrollback lists don't run per-message animations.
 * Decorative only (no semantics).
 */
@Composable
internal fun AssistantAvatarBadge(modifier: Modifier = Modifier) {
    val primary = MaterialTheme.colorScheme.primary
    Box(
        modifier =
            modifier
                .clip(CircleShape)
                .background(primary.copy(alpha = 0.10f))
                .border(1.dp, primary.copy(alpha = 0.24f), CircleShape),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = "Z",
            style =
                TerminalTypography.labelSmall.copy(
                    fontWeight = FontWeight.Bold,
                    fontSize = 11.sp,
                    lineHeight = 11.sp,
                ),
            color = primary,
        )
    }
}
