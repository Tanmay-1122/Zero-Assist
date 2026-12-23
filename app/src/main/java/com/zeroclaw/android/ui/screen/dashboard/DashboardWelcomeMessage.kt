/*
 * Copyright 2026 Zero-Assist Community
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 */

package com.zeroclaw.android.ui.screen.dashboard

import android.content.res.Configuration
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.slideInVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.WavingHand
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import com.zeroclaw.android.ui.component.DashboardCard
import com.zeroclaw.android.ui.theme.ZeroClawTheme
import com.zeroclaw.android.util.LocalPowerSaveMode
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * Dashboard welcome message shown on every app launch.
 *
 * Displays a greeting (e.g. "Good morning, Tanmay!") and today's date inside
 * the same flat, hairline-bordered card language as the rest of the dashboard.
 * Colors come from the active [MaterialTheme] color scheme so text contrast
 * stays correct in both light and dark mode.
 */
@Composable
internal fun DashboardWelcomeMessage(
    visible: Boolean,
    greetingText: String,
    modifier: Modifier = Modifier,
) {
    val isPowerSave = LocalPowerSaveMode.current
    AnimatedVisibility(
        visible = visible,
        enter =
            if (isPowerSave) {
                EnterTransition.None
            } else {
                fadeIn(tween(600)) + slideInVertically(tween(600)) { it / 3 }
            },
        exit = ExitTransition.None,
        modifier = modifier.fillMaxWidth(),
    ) {
        DashboardCard(modifier = Modifier.fillMaxWidth()) {
            Row(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                val iconShape = RoundedCornerShape(8.dp)
                Box(
                    modifier =
                        Modifier
                            .size(40.dp)
                            .clip(iconShape)
                            .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.10f))
                            .border(
                                width = 1.dp,
                                color = MaterialTheme.colorScheme.primary.copy(alpha = 0.20f),
                                shape = iconShape,
                            ),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = Icons.Rounded.WavingHand,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(20.dp),
                    )
                }
                Spacer(Modifier.width(14.dp))
                Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    Text(
                        text = greetingText,
                        style = MaterialTheme.typography.titleLarge,
                        color = MaterialTheme.colorScheme.onSurface,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Text(
                        text = buildDateSubtitle(),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}

private fun buildDateSubtitle(): String {
    val today = LocalDate.now()
    val formatter = DateTimeFormatter.ofPattern("EEEE, MMMM d", Locale.getDefault())
    return today.format(formatter)
}

@Preview(
    name = "Dashboard Welcome - Dark",
    showBackground = true,
    uiMode = Configuration.UI_MODE_NIGHT_YES,
)
@Composable
private fun DashboardWelcomeMessagePreview() {
    ZeroClawTheme {
        DashboardWelcomeMessage(
            visible = true,
            greetingText = "Good evening, Tanmay!",
            modifier = Modifier.padding(16.dp),
        )
    }
}

@Preview(
    name = "Dashboard Welcome - Light",
    showBackground = true,
    uiMode = Configuration.UI_MODE_NIGHT_NO,
)
@Composable
private fun DashboardWelcomeMessageLightPreview() {
    ZeroClawTheme(darkTheme = false) {
        DashboardWelcomeMessage(
            visible = true,
            greetingText = "Good morning, Tanmay!",
            modifier = Modifier.padding(16.dp),
        )
    }
}
