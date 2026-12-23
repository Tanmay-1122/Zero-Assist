/*
 * Copyright 2026 Zero-Assist Community
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 */

package com.zeroclaw.android.ui.screen.terminal

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.zeroclaw.android.ui.theme.AppSuccess
import com.zeroclaw.android.util.LocalPowerSaveMode

/**
 * A floating pill badge shown over the terminal when the background process card is hidden,
 * but processes are actively running or have run recently.
 * Allows the user to re-open the background process card.
 */
@Composable
fun ActivityPill(
    processCount: Int,
    activeCount: Int,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val hasActive = activeCount > 0
    val text = if (hasActive) {
        "⚡ $activeCount active task${if (activeCount > 1) "s" else ""}"
    } else {
        "✓ $processCount task${if (processCount > 1) "s" else ""} done"
    }

    val isPowerSave = LocalPowerSaveMode.current
    val shape = RoundedCornerShape(24.dp)
    val pulse = rememberChatPulse(powerSave = isPowerSave, label = "activity-pill", durationMs = 1_800)
    val borderAlpha = if (hasActive) 0.28f + 0.34f * pulse.value else 0.20f
    val dotAlpha = if (hasActive) 0.45f + 0.55f * pulse.value else 1f

    AnimatedVisibility(
        visible = processCount > 0,
        enter =
            if (isPowerSave) {
                EnterTransition.None
            } else {
                fadeIn() + slideInVertically(initialOffsetY = { it / 2 })
            },
        exit =
            if (isPowerSave) {
                ExitTransition.None
            } else {
                fadeOut() + slideOutVertically(targetOffsetY = { it / 2 })
            },
        modifier = modifier
    ) {
        Surface(
            modifier = Modifier
                .padding(bottom = 16.dp, end = 16.dp)
                .clickable(onClick = onClick),
            shape = shape,
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
            border = BorderStroke(
                width = 1.dp,
                color = if (hasActive) {
                    MaterialTheme.colorScheme.primary.copy(alpha = borderAlpha)
                } else {
                    MaterialTheme.colorScheme.outline.copy(alpha = 0.20f)
                },
            ),
            shadowElevation = 0.dp,
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                if (hasActive) {
                    Box(
                        modifier = Modifier
                            .size(6.dp)
                            .alpha(dotAlpha)
                            .background(AppSuccess, shape = CircleShape)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                }
                
                Text(
                    text = text,
                    style = MaterialTheme.typography.labelMedium.copy(
                        fontWeight = if (hasActive) FontWeight.SemiBold else FontWeight.Medium
                    ),
                    color = if (hasActive) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}
