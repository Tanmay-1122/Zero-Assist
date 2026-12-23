/*
 * Copyright 2026 @Natfii
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 */

package com.zeroclaw.android.ui.screen.terminal

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.zeroclaw.android.ui.screen.terminal.orb.OrbSize
import com.zeroclaw.android.ui.screen.terminal.orb.OrbState
import com.zeroclaw.android.ui.screen.terminal.orb.OrbTheme
import com.zeroclaw.android.ui.screen.terminal.orb.ThinkingOrb
import com.zeroclaw.android.ui.theme.TerminalTypography
import com.zeroclaw.android.util.LocalPowerSaveMode

/** Maximum height for the thinking/details section in dp. */
private const val MAX_CARD_HEIGHT_DP = 200

/** Padding inside the thinking card in dp. */
private const val CARD_PADDING_DP = 12

/** Corner radius of the thinking card in dp. */
private const val CARD_CORNER_DP = 10

/** Spacing between header row and body text in dp. */
private const val BODY_SPACING_DP = 10

/** Minimum touch height for the card header. */
private const val HEADER_MIN_HEIGHT_DP = 48

/** Spacing between header actions. */
private const val HEADER_ACTION_SPACING_DP = 6

/**
 * Card displaying live thinking/reasoning tokens from the model.
 *
 * The header is always visible and shows a phase-derived animated orb and
 * label, a rotating chevron collapse/expand indicator, and a Cancel button.
 * The card surface uses a state-reactive gradient border and ambient glow.
 *
 * Tapping the card toggles an expanded section that shows the LLM's
 * thinking tokens (if any) in a code-style inset and the tool activity footer.
 *
 * When [LocalPowerSaveMode] is active, entry/exit animations and ambient
 * pulses are disabled to conserve battery.
 *
 * @param thinkingText  Accumulated thinking tokens to display.
 * @param visible       Whether the card is currently visible.
 * @param onCancel      Callback when the user taps the cancel button.
 * @param activeTools   Tools currently executing during the turn.
 * @param toolResults   Completed tool execution results for the current turn.
 * @param phase         Current streaming phase driving the header label and accent.
 * @param providerRound 1-based LLM call round (round 2+ shown in header).
 * @param toolCallCount Number of tool calls from the last LLM response.
 * @param llmDurationSecs Wall-clock seconds the LLM took before tool dispatch.
 * @param modifier      Modifier applied to the outer container.
 */
@Composable
fun ThinkingCard(
    thinkingText: String,
    visible: Boolean,
    onCancel: () -> Unit,
    activeTools: List<ToolProgress> = emptyList(),
    toolResults: List<ToolResultEntry> = emptyList(),
    phase: StreamingPhase = StreamingPhase.THINKING,
    providerRound: Int = 0,
    toolCallCount: Int = 0,
    llmDurationSecs: Long = 0,
    modifier: Modifier = Modifier,
) {
    val isPowerSave = LocalPowerSaveMode.current
    val enterTransition =
        if (isPowerSave) {
            EnterTransition.None
        } else {
            expandVertically() + fadeIn(tween(220))
        }
    val exitTransition =
        if (isPowerSave) {
            ExitTransition.None
        } else {
            shrinkVertically() + fadeOut(tween(160))
        }
    val detailEnter =
        if (isPowerSave) {
            EnterTransition.None
        } else {
            expandVertically() + fadeIn(tween(200))
        }
    val detailExit =
        if (isPowerSave) {
            ExitTransition.None
        } else {
            shrinkVertically() + fadeOut(tween(140))
        }

    var expanded by remember { mutableStateOf(false) }

    val hasDetails =
        thinkingText.isNotEmpty() ||
            activeTools.isNotEmpty() ||
            toolResults.isNotEmpty() ||
            toolCallCount > 0
    val collapsedPreview =
        buildCollapsedPreview(
            thinkingText = thinkingText,
            activeTools = activeTools,
            toolResults = toolResults,
            toolCallCount = toolCallCount,
        )

    val headerLabel =
        when (phase) {
            StreamingPhase.SEARCHING_MEMORY -> "Searching memory…"
            StreamingPhase.CALLING_PROVIDER ->
                if (providerRound > 1) "Thinking (round $providerRound)…" else "Thinking…"
            StreamingPhase.THINKING         -> "Processing…"
            StreamingPhase.TOOL_EXECUTING   -> "Running tools…"
            StreamingPhase.RESPONDING       -> "Responding…"
            StreamingPhase.COMPACTING       -> "Compacting memory…"
            else                            -> "Thinking…"
        }

    // Every active StreamingPhase triggers a distinct orb animation.
    val orbState =
        when (phase) {
            StreamingPhase.SEARCHING_MEMORY -> OrbState.SEARCHING  // globe scan
            StreamingPhase.CALLING_PROVIDER -> OrbState.SOLVING    // rubik twist
            StreamingPhase.THINKING         -> OrbState.SHAPING    // morph — thoughts taking shape
            StreamingPhase.TOOL_EXECUTING   -> OrbState.COMPOSING  // ribbon strands
            StreamingPhase.RESPONDING       -> OrbState.LISTENING  // rolling wave
            StreamingPhase.COMPACTING       -> OrbState.WORKING    // orbiting particles (fallback)
            else                            -> OrbState.WORKING
        }

    val targetAccent = thinkingAccentColor(phase)
    val accent by
        animateColorAsState(
            targetValue = targetAccent,
            animationSpec = if (isPowerSave) tween(0) else tween(360),
            label = "thinking-accent",
        )
    val surfaceColor = MaterialTheme.colorScheme.surface
    val outlineColor = MaterialTheme.colorScheme.outline
    val shape = RoundedCornerShape(CARD_CORNER_DP.dp)

    AnimatedVisibility(
        visible = visible,
        enter = enterTransition,
        exit = exitTransition,
        modifier = modifier,
    ) {
        Surface(
            color = MaterialTheme.colorScheme.surfaceVariant,
            contentColor = MaterialTheme.colorScheme.onSurface,
            shape = shape,
            border = BorderStroke(1.dp, outlineColor.copy(alpha = 0.15f)),
            modifier =
                Modifier
                    .fillMaxWidth()
                    .clip(shape)
                    .then(
                        if (hasDetails) {
                            Modifier.clickable { expanded = !expanded }
                        } else {
                            Modifier
                        },
                    ).semantics(mergeDescendants = true) {
                        contentDescription = "Model is thinking"
                    },
        ) {
            Column(
                modifier = Modifier.padding(CARD_PADDING_DP.dp),
            ) {
                // ── Header row ──────────────────────────────────────────────
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .heightIn(min = HEADER_MIN_HEIGHT_DP.dp)
                            .semantics {
                                liveRegion = LiveRegionMode.Polite
                            },
                ) {
                    if (isPowerSave) {
                        // Keep the lightweight text spinner in battery-saver mode.
                        BrailleSpinner(label = headerLabel)
                    } else {
                        // Animated dotted orb + phase label side-by-side.
                        ThinkingOrb(
                            state = orbState,
                            orbSize = OrbSize.SMALL,
                            theme = OrbTheme.AUTO,
                            contentDescription = headerLabel,
                            modifier = Modifier.size(34.dp),
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        AnimatedContent(
                            targetState = headerLabel,
                            transitionSpec = {
                                if (isPowerSave) {
                                    EnterTransition.None togetherWith ExitTransition.None
                                } else {
                                    (fadeIn(tween(200)) +
                                        slideInVertically(
                                            animationSpec = tween(220),
                                            initialOffsetY = { it / 4 },
                                        )) togetherWith
                                        (fadeOut(tween(120)) +
                                            slideOutVertically(
                                                animationSpec = tween(140),
                                                targetOffsetY = { -it / 4 },
                                            ))
                                }
                            },
                            label = "thinking-phase-label",
                        ) { label ->
                            Text(
                                text = label,
                                style = TerminalTypography.bodyMedium,
                                fontWeight = FontWeight.Medium,
                                color = MaterialTheme.colorScheme.onSurface,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }

                    Spacer(modifier = Modifier.weight(1f))

                    // Chevron – only when there is expandable content
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(HEADER_ACTION_SPACING_DP.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        if (hasDetails) {
                            val chevronRotation by
                                animateFloatAsState(
                                    targetValue = if (expanded) 180f else 0f,
                                    animationSpec =
                                        if (isPowerSave) {
                                            tween(0)
                                        } else {
                                            spring(
                                                dampingRatio = 0.72f,
                                                stiffness = Spring.StiffnessMediumLow,
                                            )
                                        },
                                    label = "thinking-chevron",
                                )
                            Box(
                                modifier =
                                    Modifier
                                        .size(28.dp)
                                        .clip(CircleShape)
                                        .background(surfaceColor.copy(alpha = 0.55f)),
                                contentAlignment = Alignment.Center,
                            ) {
                                Icon(
                                    imageVector = Icons.Default.KeyboardArrowDown,
                                    contentDescription = if (expanded) "Collapse" else "Expand",
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.size(18.dp).rotate(chevronRotation),
                                )
                            }
                        }

                        TextButton(
                            onClick = onCancel,
                            colors =
                                ButtonDefaults.textButtonColors(
                                    contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                                ),
                            shape = RoundedCornerShape(8.dp),
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                            modifier =
                                Modifier.semantics {
                                    contentDescription = "Cancel request"
                                },
                        ) {
                            Text(
                                text = "Cancel",
                                style = TerminalTypography.labelMedium,
                                fontWeight = FontWeight.Medium,
                            )
                        }
                    }
                }

                // ── Collapsed preview ───────────────────────────────────────
                if (!expanded && !collapsedPreview.isNullOrBlank()) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        modifier = Modifier.padding(top = 4.dp, start = 2.dp, end = 2.dp),
                    ) {
                        Box(
                            modifier =
                                Modifier
                                    .size(5.dp)
                                    .clip(CircleShape)
                                    .background(accent.copy(alpha = 0.85f)),
                        )
                        Text(
                            text = collapsedPreview,
                            style = TerminalTypography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                    }
                }

                // ── Expandable details ──────────────────────────────────────
                AnimatedVisibility(
                    visible = expanded && hasDetails,
                    enter = detailEnter,
                    exit = detailExit,
                ) {
                    Column {
                        if (thinkingText.isNotEmpty()) {
                            val scrollState = rememberScrollState()
                            LaunchedEffect(thinkingText) {
                                scrollState.scrollTo(scrollState.maxValue)
                            }

                            HorizontalDivider(
                                modifier = Modifier.padding(vertical = BODY_SPACING_DP.dp),
                                color = outlineColor.copy(alpha = 0.15f),
                            )

                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                modifier = Modifier.padding(bottom = 6.dp),
                            ) {
                                Box(
                                    modifier =
                                        Modifier
                                            .size(5.dp)
                                            .clip(CircleShape)
                                            .background(accent),
                                )
                                Text(
                                    text = "LIVE DETAILS",
                                    style = MaterialTheme.typography.labelSmall,
                                    fontWeight = FontWeight.SemiBold,
                                    letterSpacing = 0.8.sp,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }

                            Box(
                                modifier =
                                    Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(8.dp))
                                        .background(surfaceColor.copy(alpha = 0.55f))
                                        .border(
                                            width = 1.dp,
                                            color = outlineColor.copy(alpha = 0.15f),
                                            shape = RoundedCornerShape(8.dp),
                                        ).padding(10.dp),
                            ) {
                                Text(
                                    text = thinkingText,
                                    style = TerminalTypography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.90f),
                                    modifier =
                                        Modifier
                                            .fillMaxWidth()
                                            .heightIn(max = MAX_CARD_HEIGHT_DP.dp)
                                            .verticalScroll(scrollState),
                                )
                            }
                        }

                        ToolActivityFooter(
                            activeTools = activeTools,
                            toolResults = toolResults,
                            toolCallCount = toolCallCount,
                            llmDurationSecs = llmDurationSecs,
                            accent = accent,
                        )
                    }
                }
            }
        }
    }
}

/** Returns the state-reactive accent color for a streaming [phase]. */
@Composable
private fun thinkingAccentColor(phase: StreamingPhase): Color =
    when (phase) {
        StreamingPhase.SEARCHING_MEMORY,
        StreamingPhase.COMPACTING,
        -> MaterialTheme.colorScheme.tertiary
        StreamingPhase.TOOL_EXECUTING,
        StreamingPhase.RESPONDING,
        -> MaterialTheme.colorScheme.secondary
        else -> MaterialTheme.colorScheme.primary
    }

private fun buildCollapsedPreview(
    thinkingText: String,
    activeTools: List<ToolProgress>,
    toolResults: List<ToolResultEntry>,
    toolCallCount: Int,
): String? {
    val runningHint =
        when {
            activeTools.size > 1 -> "Running ${activeTools.size} tools"
            activeTools.size == 1 -> ToolDisplayFormatter.format(activeTools.first().name, activeTools.first().hint)
            else -> null
        }
    if (!runningHint.isNullOrBlank()) return runningHint

    val latestResult = toolResults.lastOrNull()
    if (latestResult != null) {
        val status = if (latestResult.success) "Completed" else "Failed"
        return "$status: ${ToolDisplayFormatter.format(latestResult.name, latestResult.hint)}"
    }

    if (toolCallCount > 0) {
        return "$toolCallCount tool call${if (toolCallCount == 1) "" else "s"} prepared"
    }

    return thinkingText
        .lineSequence()
        .map { it.trim() }
        .filter { !it.startsWith("Thinking", ignoreCase = true) }
        .lastOrNull { it.isNotBlank() }
}

/**
 * Tool activity footer displaying in-flight and completed tool executions.
 *
 * Renders a divider followed by optional progress text derived from tool
 * metrics, active tool rows (pulsing indicator), and completed tool rows
 * (icon badge with duration).
 *
 * @param activeTools     Tools currently executing during the turn.
 * @param toolResults     Completed tool execution results for the current turn.
 * @param toolCallCount   Number of tool calls from the last LLM response.
 * @param llmDurationSecs Wall-clock seconds the LLM took before tool dispatch.
 * @param accent          Current phase accent color for the active-tool pulse.
 */
@Composable
private fun ToolActivityFooter(
    activeTools: List<ToolProgress>,
    toolResults: List<ToolResultEntry>,
    toolCallCount: Int,
    llmDurationSecs: Long,
    accent: Color,
) {
    if (activeTools.isEmpty() && toolResults.isEmpty() && toolCallCount == 0) return

    HorizontalDivider(
        modifier = Modifier.padding(vertical = BODY_SPACING_DP.dp),
        color = MaterialTheme.colorScheme.outline.copy(alpha = 0.15f),
    )

    if (toolCallCount > 0) {
        val progressText =
            buildString {
                append("$toolCallCount tool call")
                if (toolCallCount != 1) append("s")
                if (llmDurationSecs > 0) append(" · LLM responded in ${llmDurationSecs}s")
            }
        Text(
            text = progressText,
            style = TerminalTypography.labelSmall,
            fontWeight = FontWeight.Medium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(bottom = 6.dp),
        )
    }

    for (tool in activeTools) {
        ToolActivityRow(
            name = ToolDisplayFormatter.format(tool.name, tool.hint),
            detail = "",
            tint = MaterialTheme.colorScheme.tertiary,
            leading = { ActiveToolIndicator(tint = accent) },
        )
    }

    for (result in toolResults) {
        if (result.canvasFrame != null) {
            CanvasInlineBlock(
                canvasFrame = result.canvasFrame,
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .padding(vertical = 4.dp),
            )
        } else {
            val detail = if (result.durationSecs > 0) "(${result.durationSecs}s)" else ""
            val tint =
                if (result.success) {
                    MaterialTheme.colorScheme.primary
                } else {
                    MaterialTheme.colorScheme.error
                }
            ToolActivityRow(
                name = ToolDisplayFormatter.format(result.name, result.hint),
                detail = detail,
                tint = tint,
                leading = {
                    Box(
                        modifier =
                            Modifier
                                .size(22.dp)
                                .clip(CircleShape)
                                .background(tint.copy(alpha = 0.14f)),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector =
                                if (result.success) {
                                    Icons.Outlined.CheckCircle
                                } else {
                                    Icons.Outlined.ErrorOutline
                                },
                            contentDescription = null,
                            tint = tint,
                            modifier = Modifier.size(15.dp),
                        )
                    }
                },
            )
        }
    }
}

/** Pulsing circular indicator for a currently executing tool. */
@Composable
private fun ActiveToolIndicator(tint: Color) {
    val isPowerSave = LocalPowerSaveMode.current
    val pulse = rememberChatPulse(powerSave = isPowerSave, label = "tool-active", durationMs = 1_400)
    Box(modifier = Modifier.size(22.dp), contentAlignment = Alignment.Center) {
        Box(
            modifier =
                Modifier
                    .size(16.dp)
                    .drawBehind {
                        drawCircle(
                            color = tint.copy(alpha = 0.22f + 0.24f * pulse.value),
                            radius = size.minDimension / 2f,
                        )
                    },
        )
        Box(
            modifier =
                Modifier
                    .size(6.dp)
                    .clip(CircleShape)
                    .background(tint),
        )
    }
}

/**
 * Single row in the tool activity footer showing a tool name with leading
 * status indicator, optional detail text, and merged accessibility semantics.
 *
 * @param name    Tool label already formatted for display.
 * @param detail  Additional detail text (e.g. duration).
 * @param tint    Color for the tool name text.
 * @param leading Composable rendering the leading status indicator.
 */
@Composable
private fun ToolActivityRow(
    name: String,
    detail: String,
    tint: Color,
    leading: @Composable () -> Unit,
) {
    Row(
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
        modifier =
            Modifier
                .fillMaxWidth()
                .padding(vertical = 3.dp)
                .semantics(mergeDescendants = true) {
                    contentDescription = "$name tool $detail"
                },
    ) {
        leading()
        Text(
            text = name,
            style = TerminalTypography.bodySmall,
            color = tint,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        if (detail.isNotEmpty()) {
            Text(
                text = detail,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}
