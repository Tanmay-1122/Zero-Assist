/*
 * Copyright 2026 Zero-Assist Community
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 */

package com.zeroclaw.android.ui.screen.terminal.quickstart

import android.content.res.Configuration
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.slideInVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Bolt
import androidx.compose.material.icons.outlined.Code
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.School
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.zeroclaw.android.model.Agent
import com.zeroclaw.android.model.AgentRole
import com.zeroclaw.android.ui.theme.TerminalTypography
import com.zeroclaw.android.ui.theme.ZeroAssistSpacing
import com.zeroclaw.android.ui.theme.ZeroClawTheme
import com.zeroclaw.android.util.LocalPowerSaveMode

internal val QuickStartActionChipLabels =
    listOf("Write", "Learn", "Code", "Automate")

/** Maximum index that contributes a stagger delay so long rows stay snappy. */
private const val MAX_STAGGER_INDEX = 8

/** Delay between staggered chip appearances in milliseconds. */
private const val STAGGER_STEP_MS = 45

/** Corner radius for quick-start chips. */
private const val CHIP_CORNER_DP = 8

@Composable
internal fun TerminalQuickStartPanel(
    slashCommands: List<String>,
    recentAgents: List<Agent>,
    onActionSelected: (String) -> Unit,
    onCommandSelected: (String) -> Unit,
    onRecentAgentSelected: (Agent) -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(ZeroAssistSpacing.Medium),
    ) {
        QuickStartChipRow(
            title = "Actions",
            items = QuickStartActionChipLabels,
            iconFor = ::quickStartActionIcon,
            onItemSelected = onActionSelected,
        )

        QuickStartChipRow(
            title = "Commands",
            items = slashCommands,
            iconFor = { null },
            monospaceLabels = true,
            onItemSelected = onCommandSelected,
        )

        if (recentAgents.isNotEmpty()) {
            RecentAgentChipRow(
                agents = recentAgents,
                onAgentSelected = onRecentAgentSelected,
            )
        }
    }
}

@Composable
private fun QuickStartSectionLabel(title: String) {
    Text(
        text = title.uppercase(),
        style = MaterialTheme.typography.labelSmall,
        fontWeight = FontWeight.SemiBold,
        letterSpacing = 0.9.sp,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

@Composable
private fun QuickStartChipRow(
    title: String,
    items: List<String>,
    iconFor: (String) -> ImageVector?,
    onItemSelected: (String) -> Unit,
    monospaceLabels: Boolean = false,
) {
    Column(verticalArrangement = Arrangement.spacedBy(ZeroAssistSpacing.Small)) {
        QuickStartSectionLabel(title = title)
        LazyRow(horizontalArrangement = Arrangement.spacedBy(ZeroAssistSpacing.Small)) {
            itemsIndexed(items, key = { _, item -> item }) { index, item ->
                AnimatedQuickStartChip(delayIndex = index) {
                    QuickStartChip(
                        title = title,
                        label = item,
                        icon = iconFor(item),
                        monospaceLabel = monospaceLabels,
                        onClick = { onItemSelected(item) },
                    )
                }
            }
        }
    }
}

@Composable
private fun QuickStartChip(
    title: String,
    label: String,
    icon: ImageVector?,
    monospaceLabel: Boolean,
    onClick: () -> Unit,
) {
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(CHIP_CORNER_DP.dp),
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.15f)),
        modifier =
            Modifier.semantics {
                contentDescription = "$title option $label"
            },
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
        ) {
            if (icon != null) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(15.dp),
                )
            } else {
                Box(
                    modifier =
                        Modifier
                            .size(4.dp)
                            .clip(CircleShape)
                            .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.80f)),
                )
            }
            Text(
                text = label,
                style =
                    if (monospaceLabel) {
                        TerminalTypography.labelMedium
                    } else {
                        MaterialTheme.typography.labelMedium
                    },
                fontWeight = FontWeight.Medium,
                color =
                    if (monospaceLabel) {
                        MaterialTheme.colorScheme.primary
                    } else {
                        MaterialTheme.colorScheme.onSurface
                    },
                maxLines = 1,
            )
        }
    }
}

private fun quickStartActionIcon(label: String): ImageVector? =
    when (label) {
        "Write" -> Icons.Outlined.Edit
        "Learn" -> Icons.Outlined.School
        "Code" -> Icons.Outlined.Code
        "Automate" -> Icons.Outlined.Bolt
        else -> null
    }

@Composable
private fun RecentAgentChipRow(
    agents: List<Agent>,
    onAgentSelected: (Agent) -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(ZeroAssistSpacing.Small)) {
        QuickStartSectionLabel(title = "Agents")
        LazyRow(horizontalArrangement = Arrangement.spacedBy(ZeroAssistSpacing.Small)) {
            itemsIndexed(agents, key = { _, agent -> agent.id }) { index, agent ->
                AnimatedQuickStartChip(delayIndex = index) {
                    Surface(
                        onClick = { onAgentSelected(agent) },
                        shape = RoundedCornerShape(CHIP_CORNER_DP.dp),
                        color = MaterialTheme.colorScheme.surface,
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.15f)),
                        modifier =
                            Modifier.semantics {
                                contentDescription = "Agent ${agent.name}"
                            },
                    ) {
                        Row(
                            modifier =
                                Modifier.padding(
                                    horizontal = 10.dp,
                                    vertical = 6.dp,
                                ),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Box(
                                modifier =
                                    Modifier
                                        .size(24.dp)
                                        .clip(CircleShape)
                                        .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.10f))
                                        .border(
                                            width = 1.dp,
                                            color = MaterialTheme.colorScheme.primary.copy(alpha = 0.20f),
                                            shape = CircleShape,
                                        ),
                                contentAlignment = Alignment.Center,
                            ) {
                                Text(
                                    text = agent.avatar.ifBlank { agent.role.icon },
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.primary,
                                )
                            }
                            Text(
                                text = agent.name,
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurface,
                                fontWeight = FontWeight.Medium,
                                maxLines = 1,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun AnimatedQuickStartChip(
    delayIndex: Int,
    content: @Composable () -> Unit,
) {
    val isPowerSave = LocalPowerSaveMode.current
    if (isPowerSave) {
        content()
        return
    }

    var visible by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        visible = true
    }
    val delayMs = delayIndex.coerceAtMost(MAX_STAGGER_INDEX) * STAGGER_STEP_MS

    AnimatedVisibility(
        visible = visible,
        enter =
            fadeIn(animationSpec = tween(durationMillis = 220, delayMillis = delayMs)) +
                slideInVertically(
                    initialOffsetY = { it / 4 },
                    animationSpec = tween(durationMillis = 220, delayMillis = delayMs),
                ),
    ) {
        content()
    }
}

@Preview(
    showBackground = true,
    uiMode = Configuration.UI_MODE_NIGHT_YES,
)
@Composable
private fun TerminalQuickStartPanelPreview() {
    val sampleAgents =
        listOf(
            Agent(
                id = "master",
                name = "Master",
                provider = "openai",
                modelName = "gpt-4o",
                role = AgentRole.MASTER,
                avatar = "\uD83D\uDC51",
                isMaster = true,
                accentColor = 0xFF00C8B4,
            ),
            Agent(
                id = "coder",
                name = "Coder",
                provider = "openai",
                modelName = "gpt-4o",
                role = AgentRole.CODER,
                avatar = "\uD83D\uDCBB",
                accentColor = 0xFF00C8B4,
            ),
            Agent(
                id = "researcher",
                name = "Researcher",
                provider = "openai",
                modelName = "gpt-4o",
                role = AgentRole.RESEARCHER,
                avatar = "\uD83D\uDD0D",
                accentColor = 0xFF00C8B4,
            ),
        )

    ZeroClawTheme {
        TerminalQuickStartPanel(
            slashCommands = listOf("/status", "/health", "/cost", "/doctor"),
            recentAgents = sampleAgents,
            onActionSelected = {},
            onCommandSelected = {},
            onRecentAgentSelected = {},
            modifier = Modifier.padding(16.dp),
        )
    }
}
