/*
 * Copyright 2026 Zero-Assist Community
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 */

package com.zeroclaw.android.service.routine

import com.zeroclaw.android.routine.RoutineNotifyPolicy
import com.zeroclaw.android.routine.RoutineRunStatus

/** Content for a routine result notification. */
data class RoutineNotificationContent(
    val title: String,
    val text: String,
    val expandedText: String? = null,
)

/** Pure formatting and truncation helpers for routine results. */
object RoutineResultFormatter {
    /** Maximum result characters persisted to run history. */
    const val MAX_STORED_RESULT_CHARS = 2_000

    /** Maximum error characters persisted to run history. */
    const val MAX_ERROR_CHARS = 500

    /** Maximum preview characters shown for SUMMARY notifications. */
    const val MAX_SUMMARY_CHARS = 280

    /** Maximum characters shown for FULL notifications. */
    const val MAX_FULL_CHARS = 1_000

    /**
     * Truncates [text] to at most [maxChars] characters, appending an ellipsis
     * when content was removed.
     */
    fun truncate(
        text: String,
        maxChars: Int,
    ): String {
        if (maxChars <= 0) return ""
        val normalized = text.trim().replace(WHITESPACE_REGEX, " ")
        if (normalized.length <= maxChars) return normalized
        if (maxChars <= ELLIPSIS.length) return normalized.take(maxChars)
        return normalized.take(maxChars - ELLIPSIS.length).trimEnd() + ELLIPSIS
    }

    /**
     * Builds notification content for [routineName], [status], and [policy].
     *
     * Returns null when the policy is SILENT or the status does not produce a
     * notification.
     */
    fun buildNotification(
        routineName: String,
        status: RoutineRunStatus,
        resultSummary: String?,
        errorMessage: String?,
        policy: RoutineNotifyPolicy,
    ): RoutineNotificationContent? {
        if (policy == RoutineNotifyPolicy.SILENT) return null
        return when (status) {
            RoutineRunStatus.SUCCESS -> {
                val raw = resultSummary?.trim().orEmpty()
                if (raw.isEmpty()) return null
                val title = routineName
                when (policy) {
                    RoutineNotifyPolicy.SUMMARY ->
                        RoutineNotificationContent(
                            title = title,
                            text = truncate(raw, MAX_SUMMARY_CHARS),
                        )

                    RoutineNotifyPolicy.FULL -> {
                        val expanded = truncate(raw, MAX_FULL_CHARS)
                        RoutineNotificationContent(
                            title = title,
                            text = truncate(raw, MAX_SUMMARY_CHARS),
                            expandedText = expanded,
                        )
                    }

                    RoutineNotifyPolicy.SILENT -> null
                }
            }

            RoutineRunStatus.FAILED -> {
                val error = errorMessage?.trim().orEmpty().ifBlank { "Routine failed" }
                RoutineNotificationContent(
                    title = "$routineName failed",
                    text = truncate(error, MAX_SUMMARY_CHARS),
                    expandedText = truncate(error, MAX_FULL_CHARS),
                )
            }

            RoutineRunStatus.QUEUED,
            RoutineRunStatus.RUNNING,
            RoutineRunStatus.SKIPPED,
            -> null
        }
    }

    private const val ELLIPSIS = "..."
    private val WHITESPACE_REGEX = Regex("\\s+")
}
