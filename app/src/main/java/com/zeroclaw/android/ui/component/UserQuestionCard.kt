/*
 * Copyright 2026 Zero-Assist Community
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 */

package com.zeroclaw.android.ui.component

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.zeroclaw.android.service.askuser.PendingUserQuestion
import com.zeroclaw.android.service.askuser.UserQuestionOption
import com.zeroclaw.android.ui.theme.ZeroAssistDimens
import com.zeroclaw.android.ui.theme.ZeroAssistShapes
import com.zeroclaw.android.ui.theme.ZeroAssistSpacing
import com.zeroclaw.android.util.LocalPowerSaveMode
import kotlinx.coroutines.delay

private const val COLLAPSED_QUESTION_LINES = 6
private const val ANSWER_BANNER_MAX_CHARS = 40
private const val COUNTDOWN_TICK_MILLIS = 1_000L
private const val MILLIS_PER_SECOND = 1_000L
private const val SECONDS_PER_MINUTE = 60
private const val SECONDS_LABEL_WIDTH = 2
private const val NO_MILLIS_REMAINING = 0L
private val MAX_QUESTION_HEIGHT = 220.dp
private val MAX_OPTIONS_HEIGHT = 248.dp
private val WHITESPACE_REGEX = Regex("\\s+")

// Up-arrow glyph geometry on a 24x24 design viewport.
private const val ARROW_VIEWPORT = 24f
private const val ARROW_CENTER = 12f
private const val ARROW_STEM_BOTTOM = 19f
private const val ARROW_TIP_Y = 5f
private const val ARROW_WING_LEFT = 5f
private const val ARROW_WING_RIGHT = 19f

/**
 * How the free-text "write your own answer" affordance behaves.
 *
 * - [Inline]: the card shows its own text field + send button and handles
 *   submission itself (this is the original/legacy behavior — safe default,
 *   does not require any change at call sites).
 * - [Delegated]: the card shows a tappable pill that looks the same, but
 *   tapping it does NOT open a keyboard inside the card. Instead it calls
 *   [UserQuestionCard]'s `onRequestCustomAnswerMode`, handing control to a
 *   screen-level chat composer (see [CustomAnswerModeController] below).
 *   Use this when you want the app's normal bottom message bar to become
 *   the answer input, instead of having two text fields on screen.
 */
enum class CustomAnswerMode {
    /** The card shows its own text field and submits the answer itself. */
    Inline,

    /** The card hands free-text answering to the host screen's main composer. */
    Delegated,
}

/**
 * Interactive question card shown while the agent waits for the user's
 * answer to `ask_user`.
 *
 * Presents the model's question with optional tappable answer chips plus a
 * free-text answer affordance, a live countdown, and a quiet Skip action in
 * the header. Long questions collapse with a Show more toggle so the card
 * stays compact above the chat input. Colors come from the Material theme
 * (primary accent, surface, hairline outline) so the card works in both the
 * light and the dark terminal theme.
 *
 * @param question The pending question to display.
 * @param onSelectOption Invoked with the chosen option index.
 * @param onSubmitCustom Invoked with trimmed free-text answer. Only called
 *   directly by this composable when [customAnswerMode] is [CustomAnswerMode.Inline].
 * @param onSkip Invoked when the user skips the question.
 * @param modifier Modifier applied to the outer card.
 * @param customAnswerMode Whether the free-text answer is typed inline in
 *   this card ([CustomAnswerMode.Inline], default — unchanged legacy
 *   behavior) or delegated to a screen-level composer
 *   ([CustomAnswerMode.Delegated]).
 * @param onRequestCustomAnswerMode Required when [customAnswerMode] is
 *   [CustomAnswerMode.Delegated]. Invoked with [question] when the user taps
 *   the "write your own answer" pill; the host screen should respond by
 *   switching its main chat composer into answer mode (see
 *   [CustomAnswerModeController]).
 * @param isBeingAnsweredElsewhere When true (host screen's composer is
 *   currently in answer mode for this question), the card hides its own
 *   answer pill and shows a short "Answering below" hint instead, so there
 *   is only ever one visible input on screen at a time.
 */
@Composable
fun UserQuestionCard(
    question: PendingUserQuestion,
    onSelectOption: (Int) -> Unit,
    onSubmitCustom: (String) -> Unit,
    onSkip: () -> Unit,
    modifier: Modifier = Modifier,
    customAnswerMode: CustomAnswerMode = CustomAnswerMode.Inline,
    onRequestCustomAnswerMode: ((PendingUserQuestion) -> Unit)? = null,
    isBeingAnsweredElsewhere: Boolean = false,
) {
    val colors = MaterialTheme.colorScheme
    var customAnswer by rememberSaveable(question.id) { mutableStateOf("") }

    Surface(
        modifier =
            modifier
                .fillMaxWidth()
                .animateContentSize()
                .semantics { paneTitle = "Question from assistant" },
        shape = ZeroAssistShapes.extraLarge,
        color = colors.surface,
        contentColor = colors.onSurface,
        border = BorderStroke(1.dp, colors.outline.copy(alpha = 0.24f)),
        shadowElevation = 0.dp,
    ) {
        Column(
            modifier = Modifier.padding(horizontal = ZeroAssistSpacing.Large, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(ZeroAssistSpacing.Medium),
        ) {
            QuestionHeader(expiresAtMillis = question.expiresAtMillis, onSkip = onSkip)

            QuestionText(question = question)

            if (question.options.isNotEmpty()) {
                QuestionChips(
                    options = question.options,
                    onSelectOption = onSelectOption,
                )
            }

            AnimatedVisibility(visible = !isBeingAnsweredElsewhere) {
                when (customAnswerMode) {
                    CustomAnswerMode.Inline ->
                        InlineCustomAnswerRow(
                            value = customAnswer,
                            fieldLabel =
                                if (question.options.isEmpty()) {
                                    "Your answer"
                                } else {
                                    "Or write your own answer"
                                },
                            placeholder =
                                if (question.options.isEmpty()) {
                                    "Type your answer…"
                                } else {
                                    "Or write your own answer…"
                                },
                            onValueChange = { customAnswer = it },
                            onSubmit = {
                                val trimmed = customAnswer.trim()
                                if (trimmed.isNotEmpty()) {
                                    onSubmitCustom(trimmed)
                                }
                            },
                        )
                    CustomAnswerMode.Delegated ->
                        DelegatedCustomAnswerRow(
                            label =
                                if (question.options.isEmpty()) {
                                    "Type your answer…"
                                } else {
                                    "Or write your own answer…"
                                },
                            onClick = {
                                checkNotNull(onRequestCustomAnswerMode) {
                                    "onRequestCustomAnswerMode must be set when customAnswerMode = Delegated"
                                }.invoke(question)
                            },
                        )
                }
            }

            AnimatedVisibility(visible = isBeingAnsweredElsewhere) {
                Text(
                    text = "Answering below ↓",
                    style = MaterialTheme.typography.labelMedium,
                    color = colors.primary,
                    modifier =
                        Modifier
                            .padding(vertical = 4.dp)
                            .semantics { liveRegion = LiveRegionMode.Polite },
                )
            }
        }
    }
}

@Composable
private fun QuestionHeader(
    expiresAtMillis: Long,
    onSkip: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    Row(
        modifier = Modifier.fillMaxWidth().heightIn(min = 44.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Box(
            modifier =
                Modifier
                    .size(7.dp)
                    .clip(CircleShape)
                    .background(colors.primary),
        )
        Text(
            text = "Assistant question",
            style = MaterialTheme.typography.labelMedium,
            color = colors.primary,
            fontWeight = FontWeight.Medium,
        )
        Text(
            text = rememberCountdownLabel(expiresAtMillis),
            style = MaterialTheme.typography.labelMedium,
            color = colors.onSurfaceVariant,
            modifier = Modifier.weight(1f),
        )
        TextButton(
            onClick = onSkip,
            contentPadding = PaddingValues(horizontal = 6.dp, vertical = 4.dp),
            modifier =
                Modifier
                    .heightIn(min = ZeroAssistDimens.MinTouchTarget)
                    .semantics {
                        contentDescription = "Skip question and let the assistant continue"
                    },
        ) {
            Text(
                text = "Skip",
                style = MaterialTheme.typography.labelLarge,
                color = colors.onSurfaceVariant,
            )
        }
    }
}

/** Ticking "m:ss left" label, recomputed every second until it hits 0. */
@Composable
private fun rememberCountdownLabel(expiresAtMillis: Long): String {
    val isPowerSave = LocalPowerSaveMode.current
    var remainingMillis by remember(expiresAtMillis) {
        mutableStateOf((expiresAtMillis - System.currentTimeMillis()).coerceAtLeast(NO_MILLIS_REMAINING))
    }
    LaunchedEffect(expiresAtMillis, isPowerSave) {
        remainingMillis = (expiresAtMillis - System.currentTimeMillis()).coerceAtLeast(NO_MILLIS_REMAINING)
        if (isPowerSave) return@LaunchedEffect
        while (remainingMillis > NO_MILLIS_REMAINING) {
            delay(COUNTDOWN_TICK_MILLIS)
            remainingMillis = (expiresAtMillis - System.currentTimeMillis()).coerceAtLeast(NO_MILLIS_REMAINING)
        }
    }
    return formatCountdown(remainingMillis)
}

/** Locale-independent countdown text used by [rememberCountdownLabel]. */
internal fun formatCountdown(remainingMillis: Long): String {
    val totalSeconds = remainingMillis.coerceAtLeast(NO_MILLIS_REMAINING) / MILLIS_PER_SECOND
    val minutes = totalSeconds / SECONDS_PER_MINUTE
    val seconds = totalSeconds % SECONDS_PER_MINUTE
    return "$minutes:${seconds.toString().padStart(SECONDS_LABEL_WIDTH, '0')} left"
}

@Composable
private fun QuestionText(question: PendingUserQuestion) {
    val colors = MaterialTheme.colorScheme
    var expanded by rememberSaveable(question.id) { mutableStateOf(false) }
    var hasOverflow by remember(question.id) { mutableStateOf(false) }
    val questionStyle =
        MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.Medium)

    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        if (expanded && hasOverflow) {
            Box(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .heightIn(max = MAX_QUESTION_HEIGHT)
                        .verticalScroll(rememberScrollState()),
            ) {
                Text(
                    text = question.question,
                    style = questionStyle,
                    color = colors.onSurface,
                    modifier = Modifier.semantics { heading() },
                )
            }
        } else {
            Text(
                text = question.question,
                style = questionStyle,
                color = colors.onSurface,
                maxLines = COLLAPSED_QUESTION_LINES,
                overflow = TextOverflow.Ellipsis,
                onTextLayout = { layoutResult ->
                    hasOverflow = layoutResult.hasVisualOverflow
                },
                modifier = Modifier.semantics { heading() },
            )
        }
        if (hasOverflow) {
            TextButton(
                onClick = { expanded = !expanded },
                contentPadding = PaddingValues(vertical = 2.dp),
                modifier = Modifier.heightIn(min = 32.dp),
            ) {
                Text(
                    text = if (expanded) "Show less" else "Show more",
                    style = MaterialTheme.typography.labelLarge,
                    color = colors.primary,
                )
            }
        }
    }
}

/** Quick-reply chips, one per [PendingUserQuestion.options] entry, wrapping onto multiple lines. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun QuestionChips(
    options: List<UserQuestionOption>,
    onSelectOption: (Int) -> Unit,
) {
    FlowRow(
        modifier =
            Modifier
                .fillMaxWidth()
                .heightIn(max = MAX_OPTIONS_HEIGHT)
                .verticalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        options.forEachIndexed { index, option ->
            ChipButton(
                option = option,
                index = index,
                onClick = { onSelectOption(index) },
            )
        }
    }
}

@Composable
private fun ChipButton(
    option: UserQuestionOption,
    index: Int,
    onClick: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val shape = ZeroAssistShapes.medium
    Row(
        modifier =
            Modifier
                .heightIn(min = ZeroAssistDimens.MinTouchTarget)
                .clip(shape)
                .background(colors.primary.copy(alpha = 0.07f))
                .border(
                    width = 1.dp,
                    color = colors.primary.copy(alpha = 0.55f),
                    shape = shape,
                )
                .clickable(role = Role.Button, onClick = onClick)
                .semantics(mergeDescendants = true) {
                    contentDescription =
                        buildString {
                            append("Option ")
                            append(index + 1)
                            append(": ")
                            append(option.label)
                            option.description?.let { append(". $it") }
                        }
                }.padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = option.label,
            style = MaterialTheme.typography.bodyMedium,
            color = colors.primary,
            fontWeight = FontWeight.Medium,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/** Original self-contained text field + send button (legacy/default behavior). */
@Composable
private fun InlineCustomAnswerRow(
    value: String,
    fieldLabel: String,
    placeholder: String,
    onValueChange: (String) -> Unit,
    onSubmit: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val canSubmit = value.isNotBlank()
    var isFocused by remember { mutableStateOf(false) }

    AnswerPillShell(isFocused = isFocused) {
        BasicTextField(
            value = value,
            onValueChange = onValueChange,
            modifier =
                Modifier
                    .weight(1f)
                    .heightIn(min = 44.dp)
                    .padding(vertical = 12.dp)
                    .onFocusChanged { state -> isFocused = state.isFocused }
                    .semantics { contentDescription = fieldLabel },
            singleLine = true,
            textStyle = MaterialTheme.typography.bodyMedium.copy(color = colors.onSurface),
            cursorBrush = SolidColor(colors.primary),
            keyboardOptions =
                KeyboardOptions(
                    capitalization = KeyboardCapitalization.Sentences,
                    imeAction = ImeAction.Send,
                ),
            keyboardActions = KeyboardActions(onSend = { if (canSubmit) onSubmit() }),
            decorationBox = { innerTextField ->
                Box(contentAlignment = Alignment.CenterStart) {
                    if (value.isEmpty()) {
                        Text(
                            text = placeholder,
                            style = MaterialTheme.typography.bodyMedium,
                            color = colors.onSurfaceVariant.copy(alpha = 0.75f),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    innerTextField()
                }
            },
        )
        SendCircleButton(
            enabled = canSubmit,
            onClick = onSubmit,
            contentDescription = "Send your answer",
        )
    }
}

/**
 * Looks identical to [InlineCustomAnswerRow] but contains no text field: the
 * whole pill is one tap target that hands off to the host screen's composer
 * via `onClick` (wired to `onRequestCustomAnswerMode` by the caller). This is
 * what makes "write your own answer" take over the app's normal chat input
 * instead of opening a second keyboard inside the card.
 */
@Composable
private fun DelegatedCustomAnswerRow(
    label: String,
    onClick: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    AnswerPillShell(
        isFocused = false,
        modifier =
            Modifier
                .clickable(role = Role.Button, onClick = onClick)
                .semantics(mergeDescendants = true) {
                    contentDescription = "$label Opens the main message box to answer."
                },
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodyMedium,
            color = colors.onSurfaceVariant.copy(alpha = 0.75f),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f).padding(vertical = 12.dp),
        )
        SendCircleButton(
            enabled = false,
            onClick = onClick,
            contentDescription = null,
        )
    }
}

@Composable
private fun AnswerPillShell(
    isFocused: Boolean,
    modifier: Modifier = Modifier,
    content: @Composable RowScope.() -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = ZeroAssistShapes.medium,
        color = colors.surfaceVariant.copy(alpha = if (isFocused) 0.55f else 0.35f),
        border =
            BorderStroke(
                width = 1.dp,
                color =
                    if (isFocused) {
                        colors.primary.copy(alpha = 0.55f)
                    } else {
                        colors.outline.copy(alpha = 0.22f)
                    },
            ),
    ) {
        Row(
            modifier = Modifier.padding(start = 14.dp, end = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(ZeroAssistSpacing.Small),
            content = content,
        )
    }
}

@Composable
private fun SendCircleButton(
    enabled: Boolean,
    onClick: () -> Unit,
    contentDescription: String?,
) {
    val colors = MaterialTheme.colorScheme
    IconButton(
        onClick = onClick,
        enabled = enabled,
        modifier =
            Modifier
                .size(ZeroAssistDimens.MinTouchTarget)
                .semantics { contentDescription?.let { this.contentDescription = it } },
    ) {
        Box(
            modifier =
                Modifier
                    .size(36.dp)
                    .clip(CircleShape)
                    .background(if (enabled) colors.primary else colors.surfaceVariant),
            contentAlignment = Alignment.Center,
        ) {
            UpArrowGlyph(
                tint = if (enabled) colors.onPrimary else colors.onSurfaceVariant.copy(alpha = 0.55f),
                modifier = Modifier.size(17.dp),
            )
        }
    }
}

/** Pixel-accurate redraw of the mock's up-arrow glyph (no extra icon dependency needed). */
@Composable
private fun UpArrowGlyph(
    tint: Color,
    modifier: Modifier = Modifier,
) {
    Canvas(modifier = modifier) {
        val scaleX = size.width / ARROW_VIEWPORT
        val scaleY = size.height / ARROW_VIEWPORT
        val stemBottom = Offset(ARROW_CENTER * scaleX, ARROW_STEM_BOTTOM * scaleY)
        val tip = Offset(ARROW_CENTER * scaleX, ARROW_TIP_Y * scaleY)
        val leftWing = Offset(ARROW_WING_LEFT * scaleX, ARROW_CENTER * scaleY)
        val rightWing = Offset(ARROW_WING_RIGHT * scaleX, ARROW_CENTER * scaleY)
        val path =
            Path().apply {
                moveTo(stemBottom.x, stemBottom.y)
                lineTo(tip.x, tip.y)
                moveTo(leftWing.x, leftWing.y)
                lineTo(tip.x, tip.y)
                lineTo(rightWing.x, rightWing.y)
            }
        drawPath(
            path = path,
            color = tint,
            style = Stroke(width = 2.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round),
        )
    }
}

/**
 * Compact banner shown directly above a screen-level composer while it is in
 * delegated answer mode for [questionText]. Announced politely by TalkBack
 * when it appears so the composer switch is not silent for screen readers.
 */
@Composable
fun AnsweringBanner(
    questionText: String,
    onCancel: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = MaterialTheme.colorScheme
    val label = remember(questionText) { answerBannerLabel(questionText) }
    Surface(
        modifier =
            modifier
                .fillMaxWidth()
                .semantics { liveRegion = LiveRegionMode.Polite },
        shape = ZeroAssistShapes.medium,
        color = colors.primaryContainer.copy(alpha = 0.55f),
        contentColor = colors.onSurface,
        border = BorderStroke(1.dp, colors.primary.copy(alpha = 0.28f)),
    ) {
        Row(
            modifier = Modifier.padding(start = 12.dp, end = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium,
                color = colors.onSurface,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            IconButton(
                onClick = onCancel,
                modifier =
                    Modifier
                        .size(32.dp)
                        .semantics {
                            contentDescription = "Cancel answering in the message box"
                        },
            ) {
                Icon(
                    imageVector = Icons.Default.Close,
                    contentDescription = null,
                    tint = colors.onSurfaceVariant,
                    modifier = Modifier.size(16.dp),
                )
            }
        }
    }
}

/** One-line "Answering: <question>" label with collapsed whitespace and an ellipsis. */
internal fun answerBannerLabel(questionText: String): String {
    val normalized = questionText.replace(WHITESPACE_REGEX, " ").trim()
    val snippet =
        if (normalized.length <= ANSWER_BANNER_MAX_CHARS) {
            normalized
        } else {
            normalized.take(ANSWER_BANNER_MAX_CHARS - 1).trimEnd() + "\u2026"
        }
    return "Answering: $snippet"
}

// ---------------------------------------------------------------------------
// Shared "answer mode" state for delegating free-text answers to a
// screen-level chat composer. One instance per screen (hoisted in the
// screen's ViewModel so it survives rotation).
// ---------------------------------------------------------------------------

/**
 * Tracks which [PendingUserQuestion] (if any) the screen's main chat
 * composer is currently answering on behalf of a [UserQuestionCard] in
 * [CustomAnswerMode.Delegated] mode.
 *
 * Wiring, per screen:
 *  1. `val answerMode = viewModel.customAnswerMode`
 *  2. Pass `customAnswerMode = CustomAnswerMode.Delegated`,
 *     `onRequestCustomAnswerMode = answerMode::activate`, and
 *     `isBeingAnsweredElsewhere = answerMode.activeQuestion?.id == question.id`
 *     into [UserQuestionCard].
 *  3. In the screen's own main composer, branch on
 *     `answerMode.activeQuestion`:
 *       - non-null → placeholder becomes "Type your own answer…", an
 *         [AnsweringBanner] appears above it, and the send action calls
 *         `onSubmitQuestionCustom(activeQuestion.id, text)` then `clear()`
 *         instead of sending a normal chat message.
 *       - null → composer behaves exactly as it does today.
 *  4. Also call `clearIfMatches()` when the question is answered via a chip,
 *     skipped, or expires, so the composer doesn't get stuck in answer mode
 *     for a question that's gone.
 *
 * [activate] intentionally overwrites any previous question: only one
 * composer session can be active at a time, so tapping "write your own
 * answer" on a second card simply retargets the composer to that question.
 */
class CustomAnswerModeController {
    /** The question the composer is currently answering, or null when idle. */
    var activeQuestion by mutableStateOf<PendingUserQuestion?>(null)
        private set

    /** Routes the composer to answer [question], replacing any active question. */
    fun activate(question: PendingUserQuestion) {
        activeQuestion = question
    }

    /** Returns the composer to normal chat mode without submitting anything. */
    fun clear() {
        activeQuestion = null
    }

    /** Call when a question card resolves (answered/skipped/expired), so an
     * active delegated session for that question doesn't linger. */
    fun clearIfMatches(questionId: String) {
        if (activeQuestion?.id == questionId) activeQuestion = null
    }
}
