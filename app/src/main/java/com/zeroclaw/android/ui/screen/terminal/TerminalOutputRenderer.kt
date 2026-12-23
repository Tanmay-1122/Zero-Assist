/*
 * Copyright 2026 Zero-Assist Community
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 */

@file:Suppress("TooManyFunctions")

package com.zeroclaw.android.ui.screen.terminal

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material.icons.outlined.Terminal
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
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
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.SubcomposeAsyncImage
import com.zeroclaw.android.ui.component.MarkdownText
import com.zeroclaw.android.ui.theme.TerminalTypography
import com.zeroclaw.android.util.LocalPowerSaveMode
import kotlinx.coroutines.delay
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Horizontal padding inside each terminal block. */
private const val BLOCK_HORIZONTAL_PADDING_DP = 12

/** Vertical padding inside each terminal block. */
private const val BLOCK_VERTICAL_PADDING_DP = 8

/** Size of the decorative assistant avatar shown beside agent blocks. */
private const val ASSISTANT_AVATAR_DP = 24

/** Indentation spaces for pretty-printed JSON. */
private const val JSON_INDENT_SPACES = 2

/** JSON key for daemon running status detection. */
private const val KEY_DAEMON_RUNNING = "daemon_running"

/** JSON key for session cost detection. */
private const val KEY_SESSION_COST = "session_cost_usd"

/**
 * Renders a single [TerminalBlock] in the terminal scrollback.
 *
 * Each block variant has its own visual style: input lines show a
 * gradient user bubble, responses render markdown inside an assistant card
 * with an avatar badge, structured output renders formatted JSON, errors are
 * highlighted inside an error card, and system messages appear as subtle
 * pills. All blocks support long-press to copy via [onCopy] and expose merged
 * accessibility semantics.
 *
 * @param block The terminal block to render.
 * @param onCopy Callback invoked with the copyable text on long-press.
 * @param dismissedErrorIds Set of error block IDs already dismissed — survives recomposition.
 * @param modifier Modifier applied to the block container.
 */
@Composable
fun TerminalBlockItem(
    block: TerminalBlock,
    onCopy: (String) -> Unit,
    dismissedErrorIds: MutableSet<Long> = mutableSetOf(),
    modifier: Modifier = Modifier,
) {
    when (block) {
        is TerminalBlock.Input -> InputBlock(block, onCopy, modifier)
        is TerminalBlock.Response -> ResponseBlock(block, onCopy, modifier)
        is TerminalBlock.Structured -> StructuredBlock(block, onCopy, modifier)
        is TerminalBlock.Error -> ErrorBlock(block, onCopy, dismissedErrorIds, modifier)
        is TerminalBlock.System -> SystemBlock(block, onCopy, modifier)
    }
}

/**
 * Formats a block timestamp as a short 24-hour clock label.
 *
 * @param timestamp Epoch milliseconds.
 * @return `HH:mm`, or null when the timestamp is missing/invalid.
 */
private val blockTimeFormat =
    ThreadLocal.withInitial { SimpleDateFormat("HH:mm", Locale.getDefault()) }

private fun formatBlockTimestamp(timestamp: Long): String? {
    if (timestamp <= 0L) return null
    return runCatching {
        blockTimeFormat.get()?.format(Date(timestamp))
    }.getOrNull()
}

/**
 * Renders a user input block as a flat, right-aligned neutral bubble.
 *
 * @param block The input block to render.
 * @param onCopy Callback invoked with the input text on long-press.
 * @param modifier Modifier applied to the block container.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun InputBlock(
    block: TerminalBlock.Input,
    onCopy: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val isCommand = block.text.startsWith("/")
    val description = if (isCommand) "Command: ${block.text}" else "Message: ${block.text}"
    val contentColor = MaterialTheme.colorScheme.onSurface
    val mutedColor = MaterialTheme.colorScheme.onSurfaceVariant
    val shape = RoundedCornerShape(topStart = 12.dp, topEnd = 12.dp, bottomStart = 12.dp, bottomEnd = 4.dp)
    val timestamp = remember(block.timestamp) { formatBlockTimestamp(block.timestamp) }

    Row(
        modifier = modifier.fillMaxWidth().padding(vertical = 5.dp),
        horizontalArrangement = Arrangement.End,
    ) {
        Surface(
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
            contentColor = contentColor,
            shape = shape,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.20f)),
            modifier =
                Modifier
                    .fillMaxWidth(0.84f)
                    .combinedClickable(
                        onClick = {},
                        onLongClick = { onCopy(block.text) },
                    ).semantics(mergeDescendants = true) {
                        contentDescription = description
                    },
        ) {
            Column(
                modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text(
                    text = block.text,
                    style = MaterialTheme.typography.bodyLarge,
                    color = contentColor,
                )
                if (block.imageUris.isNotEmpty()) {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        block.imageUris.forEachIndexed { index, uri ->
                            val label =
                                block.imageNames.getOrNull(index)
                                    ?: uri.substringAfterLast('/').ifBlank { "Image" }
                            SubcomposeAsyncImage(
                                model = uri,
                                contentDescription = label,
                                contentScale = ContentScale.Fit,
                                modifier =
                                    Modifier
                                        .fillMaxWidth()
                                        .heightIn(min = 120.dp, max = 240.dp)
                                        .clip(RoundedCornerShape(8.dp)),
                                loading = {
                                    Box(
                                        modifier =
                                            Modifier
                                                .fillMaxWidth()
                                                .height(120.dp),
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        CircularProgressIndicator(
                                            modifier = Modifier.size(20.dp),
                                            color = mutedColor,
                                            strokeWidth = 2.dp,
                                        )
                                    }
                                },
                                error = {
                                    Box(
                                        modifier = Modifier.fillMaxWidth(),
                                        contentAlignment = Alignment.CenterStart,
                                    ) {
                                        InputImageNameChip(
                                            imageName = label,
                                            contentColor = mutedColor,
                                        )
                                    }
                                },
                            )
                        }
                    }
                } else if (block.imageNames.isNotEmpty()) {
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        for (imageName in block.imageNames) {
                            InputImageNameChip(
                                imageName = imageName,
                                contentColor = mutedColor,
                            )
                        }
                    }
                }
                if (timestamp != null) {
                    Text(
                        text = timestamp,
                        style = MaterialTheme.typography.labelSmall,
                        color = mutedColor.copy(alpha = 0.80f),
                        modifier = Modifier.align(Alignment.End),
                    )
                }
            }
        }
    }
}

/**
 * Compact filename chip used when an attached image preview cannot be loaded.
 */
@Composable
private fun InputImageNameChip(
    imageName: String,
    contentColor: Color,
    modifier: Modifier = Modifier,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp),
        modifier =
            modifier
                .clip(RoundedCornerShape(6.dp))
                .background(MaterialTheme.colorScheme.surface.copy(alpha = 0.55f))
                .padding(horizontal = 8.dp, vertical = 3.dp),
    ) {
        Icon(
            imageVector = Icons.Outlined.Image,
            contentDescription = null,
            tint = contentColor,
            modifier = Modifier.size(13.dp),
        )
        Text(
            text = imageName,
            style = MaterialTheme.typography.labelSmall,
            color = contentColor,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/**
 * Renders an agent response block inside a flat assistant card with markdown formatting.
 *
 * @param block The response block to render.
 * @param onCopy Callback invoked with the response content on long-press.
 * @param modifier Modifier applied to the block container.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ResponseBlock(
    block: TerminalBlock.Response,
    onCopy: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val shape = RoundedCornerShape(topStart = 4.dp, topEnd = 12.dp, bottomStart = 12.dp, bottomEnd = 12.dp)
    val timestamp = remember(block.timestamp) { formatBlockTimestamp(block.timestamp) }

    Row(
        modifier = modifier.fillMaxWidth().padding(vertical = 6.dp),
        horizontalArrangement = Arrangement.Start,
        verticalAlignment = Alignment.Top,
    ) {
        AssistantAvatarBadge(
            modifier = Modifier.padding(top = 2.dp).size(ASSISTANT_AVATAR_DP.dp),
        )
        Spacer(modifier = Modifier.width(8.dp))
        Surface(
            color = MaterialTheme.colorScheme.surfaceVariant,
            contentColor = MaterialTheme.colorScheme.onSurface,
            shape = shape,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.15f)),
            modifier =
                Modifier
                    .weight(1f)
                    .semantics(mergeDescendants = true) {
                        contentDescription = block.content
                    },
        ) {
            Column(
                modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                MarkdownText(
                    markdown = block.content,
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onSurface,
                    onLongClick = { onCopy(block.content) },
                    modifier = Modifier.fillMaxWidth(),
                )
                if (timestamp != null) {
                    Text(
                        text = timestamp,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.80f),
                        modifier = Modifier.align(Alignment.End),
                    )
                }
            }
        }
    }
}

/**
 * Renders a structured JSON output block with pattern-detected formatting.
 *
 * Detects common response patterns (status, cost summary, arrays) and
 * renders them in a human-readable format. Falls back to pretty-printed
 * JSON for unrecognised structures.
 *
 * @param block The structured block to render.
 * @param onCopy Callback invoked with the raw JSON on long-press.
 * @param modifier Modifier applied to the block container.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun StructuredBlock(
    block: TerminalBlock.Structured,
    onCopy: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val primary = MaterialTheme.colorScheme.primary
    val formattedContent = remember(block.json) { formatStructuredJson(block.json) }
    val shape = RoundedCornerShape(10.dp)

    Row(
        modifier = modifier.fillMaxWidth().padding(vertical = 6.dp),
        horizontalArrangement = Arrangement.Start,
        verticalAlignment = Alignment.Top,
    ) {
        AssistantAvatarBadge(
            modifier = Modifier.padding(top = 2.dp).size(ASSISTANT_AVATAR_DP.dp),
        )
        Spacer(modifier = Modifier.width(8.dp))
        Surface(
            color = MaterialTheme.colorScheme.surfaceVariant,
            contentColor = MaterialTheme.colorScheme.onSurface,
            shape = shape,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.15f)),
            modifier =
                Modifier
                    .weight(1f)
                    .combinedClickable(
                        onClick = {},
                        onLongClick = { onCopy(block.json) },
                    ).semantics(mergeDescendants = true) {
                        contentDescription = formattedContent
                    },
        ) {
            Column(modifier = Modifier.clip(shape)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .background(MaterialTheme.colorScheme.surface.copy(alpha = 0.45f))
                            .padding(horizontal = BLOCK_HORIZONTAL_PADDING_DP.dp, vertical = 8.dp),
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Terminal,
                        contentDescription = null,
                        tint = primary,
                        modifier = Modifier.size(14.dp),
                    )
                    Text(
                        text = "Output",
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.SemiBold,
                        letterSpacing = 0.8.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                HorizontalDivider(
                    thickness = 1.dp,
                    color = MaterialTheme.colorScheme.outline.copy(alpha = 0.15f),
                )
                Text(
                    text = formattedContent,
                    style = TerminalTypography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier =
                        Modifier.padding(
                            horizontal = BLOCK_HORIZONTAL_PADDING_DP.dp,
                            vertical = BLOCK_VERTICAL_PADDING_DP.dp + 4.dp,
                        ),
                )
            }
        }
    }
}

/** Milliseconds before an error block begins fading out. */
private const val ERROR_AUTO_DISMISS_MS = 7_000L

/** Duration of the fade-out animation in milliseconds. */
private const val ERROR_FADE_DURATION_MS = 1_000

/**
 * Renders an error block inside an error-toned card with an icon and optional action.
 *
 * Automatically fades out and collapses after [ERROR_AUTO_DISMISS_MS]
 * so transient API errors don't clutter the terminal permanently.
 *
 * @param block The error block to render.
 * @param onCopy Callback invoked with the error message on long-press.
 * @param dismissedErrorIds Set of error block IDs already dismissed — survives recomposition.
 * @param modifier Modifier applied to the block container.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ErrorBlock(
    block: TerminalBlock.Error,
    onCopy: (String) -> Unit,
    dismissedErrorIds: MutableSet<Long>,
    modifier: Modifier = Modifier,
) {
    if (block.id in dismissedErrorIds) return

    val hasAction = block.actionLabel != null
    var fading by remember { mutableStateOf(false) }

    LaunchedEffect(block.id) {
        if (!hasAction) {
            delay(ERROR_AUTO_DISMISS_MS)
            fading = true
            delay(ERROR_FADE_DURATION_MS.toLong())
            dismissedErrorIds += block.id
        }
    }

    val isPowerSave = LocalPowerSaveMode.current
    val alpha by animateFloatAsState(
        targetValue = if (fading) 0f else 1f,
        animationSpec =
            if (isPowerSave) {
                tween(0)
            } else {
                tween(durationMillis = ERROR_FADE_DURATION_MS)
            },
        label = "errorFade",
    )

    val context = LocalContext.current
    val error = MaterialTheme.colorScheme.error
    val contentColor = MaterialTheme.colorScheme.onErrorContainer
    val shape = RoundedCornerShape(10.dp)

    Column(
        modifier =
            modifier
                .fillMaxWidth()
                .alpha(alpha)
                .combinedClickable(
                    onClick = {},
                    onLongClick = { onCopy(block.message) },
                ).semantics(mergeDescendants = true) {
                    contentDescription = "Error: ${block.message}"
                }.padding(vertical = 6.dp),
    ) {
        Surface(
            color = MaterialTheme.colorScheme.errorContainer,
            contentColor = contentColor,
            shape = shape,
            border = BorderStroke(1.dp, error.copy(alpha = 0.35f)),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Row(
                    verticalAlignment = Alignment.Top,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Box(
                        modifier =
                            Modifier
                                .size(24.dp)
                                .clip(CircleShape)
                                .background(error.copy(alpha = 0.14f)),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.ErrorOutline,
                            contentDescription = null,
                            tint = error,
                            modifier = Modifier.size(15.dp),
                        )
                    }
                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        Text(
                            text =
                                buildAnnotatedString {
                                    withStyle(
                                        SpanStyle(
                                            color = error,
                                            fontWeight = FontWeight.SemiBold,
                                        ),
                                    ) {
                                        append("Error: ")
                                    }
                                    append(block.message)
                                },
                            style = MaterialTheme.typography.bodyMedium,
                            color = contentColor,
                        )
                    }
                }
                if (hasAction) {
                    Button(
                        onClick = {
                            context.startActivity(
                                android.content.Intent(android.provider.Settings.ACTION_ACCESSIBILITY_SETTINGS),
                            )
                        },
                        colors =
                            ButtonDefaults.buttonColors(
                                containerColor = error,
                                contentColor = MaterialTheme.colorScheme.onError,
                            ),
                        shape = RoundedCornerShape(8.dp),
                        modifier = Modifier.align(Alignment.End),
                    ) {
                        Text(block.actionLabel!!)
                    }
                }
            }
        }
    }
}

/**
 * Renders a system message block as a subtle centered pill.
 *
 * @param block The system block to render.
 * @param onCopy Callback invoked with the system message text on long-press.
 * @param modifier Modifier applied to the block container.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun SystemBlock(
    block: TerminalBlock.System,
    onCopy: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val pillShape = RoundedCornerShape(50)
    Row(
        modifier = modifier.fillMaxWidth().padding(vertical = 4.dp),
        horizontalArrangement = Arrangement.Center,
    ) {
        Surface(
            color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f),
            shape = pillShape,
            border =
                BorderStroke(
                    width = 1.dp,
                    color = MaterialTheme.colorScheme.outline.copy(alpha = 0.15f),
                ),
            modifier =
                Modifier
                    .combinedClickable(
                        onClick = {},
                        onLongClick = { onCopy(block.text) },
                    ).semantics(mergeDescendants = true) {
                        contentDescription = block.text
                    },
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
            ) {
                Box(
                    modifier =
                        Modifier
                            .size(4.dp)
                            .clip(CircleShape)
                            .background(MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.60f)),
                )
                Text(
                    text = block.text,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

/**
 * Formats a JSON string into a human-readable representation.
 *
 * Detects common response patterns:
 * - Objects with `daemon_running` field: status table with indicators.
 * - Objects with `session_cost_usd` field: cost summary.
 * - JSON arrays of objects: numbered list of entries.
 * - Fallback: pretty-printed JSON.
 *
 * @param json The raw JSON string to format.
 * @return A human-readable text representation.
 */
private fun formatStructuredJson(json: String): String {
    val trimmed = json.trim()
    if (trimmed.startsWith("{")) {
        return formatJsonObject(trimmed)
    }
    if (trimmed.startsWith("[")) {
        return formatJsonArray(trimmed)
    }
    return trimmed
}

/**
 * Formats a JSON object string based on detected field patterns.
 *
 * @param json A JSON object string.
 * @return Formatted text representation.
 */
private fun formatJsonObject(json: String): String {
    val obj =
        runCatching { JSONObject(json) }.getOrNull()
            ?: return json

    if (obj.has(KEY_DAEMON_RUNNING)) {
        return formatStatusObject(obj)
    }
    if (obj.has(KEY_SESSION_COST)) {
        return formatCostObject(obj)
    }
    return formatGenericObject(obj)
}

/**
 * Formats a daemon status JSON object with running indicators.
 *
 * @param obj The parsed JSON object containing status fields.
 * @return A multi-line status summary.
 */
private fun formatStatusObject(obj: JSONObject): String =
    buildString {
        val keys = obj.keys().asSequence().toList()
        for (key in keys) {
            val value = obj.get(key)
            val label = key.replace("_", " ")
            val indicator = if (value == true) "\u25CF" else "\u25CB"
            if (value is Boolean) {
                appendLine("$indicator $label")
            } else {
                appendLine("  $label: $value")
            }
        }
    }.trimEnd()

/**
 * Formats a cost summary JSON object.
 *
 * @param obj The parsed JSON object containing cost fields.
 * @return A multi-line cost summary.
 */
private fun formatCostObject(obj: JSONObject): String =
    buildString {
        val keys = obj.keys().asSequence().toList()
        for (key in keys) {
            val value = obj.get(key)
            val label = key.replace("_", " ")
            appendLine("$label: $value")
        }
    }.trimEnd()

/**
 * Formats a JSON array, rendering each element as a numbered entry.
 *
 * @param json A JSON array string.
 * @return A numbered list of entries, or pretty-printed JSON on parse failure.
 */
private fun formatJsonArray(json: String): String {
    val arr =
        runCatching { JSONArray(json) }.getOrNull()
            ?: return json

    if (arr.length() == 0) {
        return "(empty)"
    }

    return buildString {
        for (i in 0 until arr.length()) {
            val element = arr.get(i)
            if (element is JSONObject) {
                appendLine("${i + 1}. ${summarizeObject(element)}")
            } else {
                appendLine("${i + 1}. $element")
            }
        }
    }.trimEnd()
}

/**
 * Summarises a JSON object as a single line of key-value pairs.
 *
 * @param obj The JSON object to summarise.
 * @return A compact "key=value, key=value" representation.
 */
private fun summarizeObject(obj: JSONObject): String {
    val keys = obj.keys().asSequence().toList()
    return keys.joinToString(", ") { key -> "$key=${obj.get(key)}" }
}

/**
 * Formats a generic JSON object as pretty-printed key-value lines.
 *
 * @param obj The parsed JSON object.
 * @return Multi-line "key: value" text.
 */
private fun formatGenericObject(obj: JSONObject): String = runCatching { obj.toString(JSON_INDENT_SPACES) }.getOrDefault(obj.toString())
