/*
 * Copyright 2026 Zero-Assist Community
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 */

package com.zeroclaw.android.ui.screen.terminal

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.zeroclaw.android.model.BackgroundProcessEntry
import com.zeroclaw.android.model.BackgroundProcessState
import com.zeroclaw.android.model.ProcessStatus
import com.zeroclaw.android.model.ProcessType
import com.zeroclaw.android.model.label
import com.zeroclaw.android.ui.theme.AppSuccess
import com.zeroclaw.android.util.LocalPowerSaveMode

/**
 * Flat status card displaying live background processes.
 *
 * Uses the same quiet card language as the terminal: `surfaceVariant` fill,
 * hairline outline border, neutral icon tiles, and a single semantic status
 * accent. Expand/collapse and row-insertion animations are skipped when
 * [LocalPowerSaveMode] is active.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun BackgroundProcessCard(
    state: BackgroundProcessState,
    onClose: () -> Unit,
    onToggleExpand: () -> Unit,
    modifier: Modifier = Modifier,
) {
    if (!state.isVisible) return

    val isPowerSave = LocalPowerSaveMode.current
    val listState = rememberLazyListState()

    // Auto-scroll on new entry if expanded
    LaunchedEffect(state.processes.size, state.isExpanded) {
        if (state.isExpanded && state.processes.isNotEmpty()) {
            listState.scrollToItem(state.processes.lastIndex)
        }
    }

    // Determine header dynamic state
    val activeCount = state.processes.count { it.status == ProcessStatus.ACTIVE }
    val hasActive = activeCount > 0
    val headerText = if (hasActive) {
        "$activeCount process${if (activeCount > 1) "es" else ""} running"
    } else if (state.processes.isNotEmpty()) {
        "All processes completed"
    } else {
        "Waiting for operations…"
    }
    val shape = RoundedCornerShape(12.dp)
    val expandEnter =
        if (isPowerSave) {
            EnterTransition.None
        } else {
            expandVertically(expandFrom = Alignment.Top) + fadeIn(tween(180))
        }
    val expandExit =
        if (isPowerSave) {
            ExitTransition.None
        } else {
            shrinkVertically(shrinkTowards = Alignment.Top) + fadeOut(tween(140))
        }
    val previewEnter = if (isPowerSave) EnterTransition.None else expandVertically() + fadeIn(tween(180))
    val previewExit = if (isPowerSave) ExitTransition.None else shrinkVertically() + fadeOut(tween(140))

    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = shape,
        color = MaterialTheme.colorScheme.surfaceVariant,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.18f)),
        shadowElevation = 0.dp,
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            // Header
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable(onClick = onToggleExpand)
                    .padding(start = 16.dp, end = 8.dp, top = 8.dp, bottom = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = headerText,
                        fontSize = 13.sp,
                        fontWeight = if (hasActive) FontWeight.SemiBold else FontWeight.Medium,
                        color = if (hasActive) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }

                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconButton(
                        onClick = onToggleExpand,
                        modifier = Modifier.size(28.dp),
                    ) {
                        Icon(
                            imageVector = if (state.isExpanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                            contentDescription = "Toggle Expand",
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(18.dp),
                        )
                    }

                    Spacer(modifier = Modifier.width(4.dp))

                    IconButton(
                        onClick = onClose,
                        modifier = Modifier.size(28.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Default.Close,
                            contentDescription = "Close",
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                }
            }

            HorizontalDivider(thickness = 1.dp, color = MaterialTheme.colorScheme.outline.copy(alpha = 0.12f))

            AnimatedVisibility(
                visible = state.isExpanded,
                enter = expandEnter,
                exit = expandExit,
            ) {
                LazyColumn(
                    state = listState,
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 280.dp),
                    verticalArrangement = Arrangement.spacedBy(0.dp)
                ) {
                    itemsIndexed(
                        items = state.processes,
                        key = { index, process -> backgroundProcessRenderKey(process, index) },
                        contentType = { _, _ -> "process" },
                    ) { _, process ->
                        Box(modifier = if (isPowerSave) Modifier else Modifier.animateItem(tween(220))) {
                            BackgroundProcessRow(process)
                        }
                        HorizontalDivider(thickness = 1.dp, color = MaterialTheme.colorScheme.outline.copy(alpha = 0.08f))
                    }
                }
            }
            
            // Collapsed summary preview
            AnimatedVisibility(
                visible = !state.isExpanded && state.processes.isNotEmpty(),
                enter = previewEnter,
                exit = previewExit,
            ) {
                val latest = state.processes.lastOrNull()
                if (latest != null) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable(onClick = onToggleExpand)
                            .padding(horizontal = 16.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        TypeIcon(type = latest.type)
                        Spacer(modifier = Modifier.width(10.dp))
                        Text(
                            text = latest.description,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f)
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun BackgroundProcessRow(process: BackgroundProcessEntry) {
    val isActive = process.status == ProcessStatus.ACTIVE
    val isFailed = process.status == ProcessStatus.FAILED
    val isPowerSave = LocalPowerSaveMode.current
    val pulse = rememberChatPulse(powerSave = isPowerSave, label = "process-status", durationMs = 1_600)
    val dotAlpha = if (isActive) 0.45f + 0.55f * pulse.value else 1f

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(
                if (isActive) MaterialTheme.colorScheme.primary.copy(alpha = 0.04f) else Color.Transparent,
            )
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.Top
    ) {
        TypeIcon(process.type)

        Spacer(modifier = Modifier.width(12.dp))

        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = process.description,
                fontSize = 13.sp,
                fontWeight = if (isActive) FontWeight.Medium else FontWeight.Normal,
                color = MaterialTheme.colorScheme.onSurface,
                lineHeight = 18.sp
            )
            if (process.details.isNotEmpty()) {
                Spacer(modifier = Modifier.height(2.dp))
                Text(
                    text = process.details,
                    fontSize = 11.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    lineHeight = 16.sp
                )
            }
            if (isFailed) {
                Spacer(modifier = Modifier.height(2.dp))
                Text(
                    text = "Failed",
                    fontSize = 11.sp,
                    color = MaterialTheme.colorScheme.error,
                    fontWeight = FontWeight.SemiBold
                )
            }
        }

        Spacer(modifier = Modifier.width(8.dp))

        // Status Indicator
        Box(
            modifier = Modifier.padding(top = 4.dp),
            contentAlignment = Alignment.Center
        ) {
            val statusColor = when (process.status) {
                ProcessStatus.ACTIVE -> AppSuccess
                ProcessStatus.COMPLETED -> MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f)
                ProcessStatus.FAILED -> MaterialTheme.colorScheme.error
                ProcessStatus.CANCELLED -> MaterialTheme.colorScheme.onSurfaceVariant
            }
            
            Box(
                modifier = Modifier
                    .size(8.dp)
                    .clip(CircleShape)
                    .background(statusColor)
                    .alpha(dotAlpha)
            )
        }
    }
}

@Composable
private fun TypeIcon(type: ProcessType) {
    val emoji = when (type) {
        ProcessType.SEARCH -> "🔍"
        ProcessType.FILE_READ -> "📄"
        ProcessType.FILE_WRITE -> "💾"
        ProcessType.API_CALL -> "📡"
        ProcessType.MEMORY_OP -> "🧠"
        ProcessType.ANALYSIS -> "🔬"
        ProcessType.TOOL_EXEC -> "🔧"
        ProcessType.DECISION -> "✅"
        ProcessType.OTHER -> "⚙️"
    }

    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .size(26.dp)
            .clip(RoundedCornerShape(6.dp))
            .background(MaterialTheme.colorScheme.surface)
            .border(
                1.dp,
                MaterialTheme.colorScheme.outline.copy(alpha = 0.14f),
                RoundedCornerShape(6.dp),
            )
    ) {
        Text(text = emoji, fontSize = 12.sp)
    }
}
