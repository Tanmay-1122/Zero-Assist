/*
 * Copyright 2026 Zero-Assist Community
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 */

package com.zeroclaw.android.service.askuser

/**
 * The chat surface that currently owns an interactive agent turn.
 *
 * Used by the `ask_user` tool callback to decide which UI should render the
 * question card and, in the future, which surface may answer it.
 */
enum class AskUserSurface {
    /** Main Terminal / assistant chat screen. */
    TERMINAL,

    /** Agent Group Chat (standalone screen and embedded pane). */
    GROUP_CHAT,

    /** Voice assistant screen or Android Assist. */
    VOICE,
}

/** A single suggested answer shown as a tappable option on the question card. */
data class UserQuestionOption(
    val label: String,
    val description: String? = null,
)

/**
 * A question the agent is currently waiting on, rendered as an interactive
 * card above the active chat input.
 *
 * @property id Unique id for this pending question.
 * @property surface Chat surface that asked the question.
 * @property scopeId Scope id from [AskUserScope] (e.g. `"terminal"` or
 *   `"agent:<familyId>"`).
 * @property question The question text supplied by the model.
 * @property options Suggested answers; may be empty (free-text only).
 * @property askedAtMillis Epoch millis when the question was shown.
 * @property expiresAtMillis Epoch millis when the wait times out.
 */
data class PendingUserQuestion(
    val id: String,
    val surface: AskUserSurface,
    val scopeId: String,
    val question: String,
    val options: List<UserQuestionOption> = emptyList(),
    val askedAtMillis: Long,
    val expiresAtMillis: Long,
) {
    /** Human-readable source key for the agent tool result. */
    val surfaceKey: String
        get() =
            when (surface) {
                AskUserSurface.TERMINAL -> "terminal"
                AskUserSurface.GROUP_CHAT -> "group_chat"
                AskUserSurface.VOICE -> "voice"
            }
}
