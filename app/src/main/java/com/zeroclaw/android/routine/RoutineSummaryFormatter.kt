/*
 * Copyright 2026 Zero-Assist Community
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 */

package com.zeroclaw.android.routine

import java.time.Instant
import java.time.ZoneId
import java.util.Locale

/**
 * Pure formatting helpers for displaying [Routine] metadata in the UI.
 *
 * All date/time formatting is explicit and locale-stable (`HH:mm`) so labels
 * remain predictable across devices and unit tests.
 */
object RoutineSummaryFormatter {
    private const val MAX_PROMPT_PREVIEW = 72
    private const val MINUTES_PER_HOUR = 60L
    private const val MINUTES_PER_DAY = 24L * 60L

    private val DAY_LABELS =
        mapOf(
            1 to "Mon",
            2 to "Tue",
            3 to "Wed",
            4 to "Thu",
            5 to "Fri",
            6 to "Sat",
            7 to "Sun",
        )

    /**
     * Formats [minuteOfDay] (0..1439) as a 24-hour `HH:mm` clock string.
     */
    fun formatMinuteOfDay(minuteOfDay: Int): String {
        val clamped = minuteOfDay.coerceIn(0, (MINUTES_PER_DAY - 1).toInt())
        return String.format(Locale.US, "%02d:%02d", clamped / 60, clamped % 60)
    }

    /**
     * Formats an hour (0..23) as `HH:00`.
     */
    fun formatHour(hour: Int): String =
        String.format(Locale.US, "%02d:00", hour.coerceIn(0, MAX_HOUR))

    /**
     * Formats a set of ISO weekdays (1=Mon..7=Sun) as a compact label.
     */
    fun formatDaysOfWeek(days: Set<Int>): String {
        val valid = days.filter { it in 1..7 }.toSet()
        return when (valid) {
            emptySet<Int>() -> "No days"
            RoutineTrigger.Time.ALL_DAYS -> "Daily"
            setOf(1, 2, 3, 4, 5) -> "Weekdays"
            setOf(6, 7) -> "Weekends"
            else -> valid.sorted().joinToString(", ") { DAY_LABELS[it] ?: it.toString() }
        }
    }

    /**
     * Returns a one-line human-readable summary of [trigger].
     */
    fun triggerSummary(trigger: RoutineTrigger): String =
        when (trigger) {
            is RoutineTrigger.Time -> timeSummary(trigger)
            is RoutineTrigger.AppOpened ->
                "When ${displayPackage(trigger.packageName)} opens"
            is RoutineTrigger.NotificationPosted -> notificationSummary(trigger)
            is RoutineTrigger.Charging ->
                if (trigger.onConnect) "When charger connects" else "When charger disconnects"
            is RoutineTrigger.Location ->
                if (trigger.enter) {
                    "When arriving at ${trigger.place.label}"
                } else {
                    "When leaving ${trigger.place.label}"
                }
        }

    /**
     * Returns a summary such as `Daily at 07:30` or `Weekdays at 08:00`.
     */
    fun timeSummary(trigger: RoutineTrigger.Time): String =
        "${formatDaysOfWeek(trigger.daysOfWeek)} at ${formatMinuteOfDay(trigger.minuteOfDay)}"

    /**
     * Returns a one-line action summary.
     *
     * @param action Routine action to describe.
     * @param agentName Optional resolved display name for the target agent.
     */
    fun actionSummary(
        action: RoutineAction,
        agentName: String? = null,
    ): String =
        when (action) {
            is RoutineAction.AgentPrompt -> {
                val target =
                    when {
                        !agentName.isNullOrBlank() -> agentName
                        action.agentId == null -> "Master agent"
                        else -> "selected agent"
                    }
                val prompt = action.promptTemplate.trim().replace(WHITESPACE_REGEX, " ")
                val preview =
                    if (prompt.length > MAX_PROMPT_PREVIEW) {
                        prompt.take(MAX_PROMPT_PREVIEW).trimEnd() + "…"
                    } else {
                        prompt
                    }
                "Ask $target: $preview"
            }
        }

    /**
     * Returns a compact description of the routine's execution constraints.
     */
    fun constraintsSummary(constraints: RoutineConstraints): String =
        buildList {
            if (constraints.activeDays.filter { it in 1..7 }.toSet() != RoutineTrigger.Time.ALL_DAYS) {
                add(formatDaysOfWeek(constraints.activeDays))
            }
            if (constraints.activeHoursStart != null && constraints.activeHoursEnd != null) {
                add(
                    "${formatHour(constraints.activeHoursStart)}–" +
                        formatHour(constraints.activeHoursEnd),
                )
            }
            if (constraints.minIntervalMinutes > 0) {
                add("min ${constraints.minIntervalMinutes}m apart")
            }
            add("max ${constraints.maxRunsPerDay}/day")
            if (constraints.requireCharging) add("charging only")
            if (constraints.requireNetwork) add("network required")
        }.joinToString(" · ")

    /**
     * Returns a relative or absolute next-run description.
     *
     * @param nextRunAtEpochMs Next scheduled run, or null when unscheduled.
     * @param nowEpochMs Current wall-clock time in epoch milliseconds.
     * @param zone Timezone used for the absolute fallback label.
     */
    fun nextRunSummary(
        nextRunAtEpochMs: Long?,
        nowEpochMs: Long,
        zone: ZoneId = ZoneId.systemDefault(),
    ): String {
        if (nextRunAtEpochMs == null) return "Not scheduled"
        val deltaMs = nextRunAtEpochMs - nowEpochMs
        if (deltaMs <= 0L) return "Due now"
        val minutes = deltaMs / MILLIS_PER_MINUTE
        return when {
            minutes < 1L -> "In under a minute"
            minutes < MINUTES_PER_HOUR -> "In ${minutes}m"
            minutes < MINUTES_PER_DAY ->
                "In ${minutes / MINUTES_PER_HOUR}h ${minutes % MINUTES_PER_HOUR}m"
            minutes < 2L * MINUTES_PER_DAY -> "In ${minutes / MINUTES_PER_DAY}d"
            else -> {
                val target = Instant.ofEpochMilli(nextRunAtEpochMs).atZone(zone).toLocalDateTime()
                val time =
                    String.format(Locale.US, "%02d:%02d", target.hour, target.minute)
                "On ${target.monthValue}/${target.dayOfMonth} at $time"
            }
        }
    }

    /**
     * Returns a human-readable label for a run status.
     */
    fun runStatusLabel(status: RoutineRunStatus): String =
        when (status) {
            RoutineRunStatus.QUEUED -> "Queued"
            RoutineRunStatus.RUNNING -> "Running"
            RoutineRunStatus.SUCCESS -> "Succeeded"
            RoutineRunStatus.FAILED -> "Failed"
            RoutineRunStatus.SKIPPED -> "Skipped"
        }

    /**
     * Returns a short last-run summary such as `Succeeded · 5m ago`.
     */
    fun lastRunSummary(
        run: RoutineRun?,
        nowEpochMs: Long,
    ): String {
        if (run == null) return "Never run"
        val deltaMs = nowEpochMs - run.startedAtEpochMs
        val ago =
            when {
                deltaMs < MILLIS_PER_MINUTE -> "just now"
                deltaMs < MILLIS_PER_HOUR -> "${deltaMs / MILLIS_PER_MINUTE}m ago"
                deltaMs < MILLIS_PER_DAY -> "${deltaMs / MILLIS_PER_HOUR}h ago"
                else -> "${deltaMs / MILLIS_PER_DAY}d ago"
            }
        return "${runStatusLabel(run.status)} · $ago"
    }

    private fun notificationSummary(trigger: RoutineTrigger.NotificationPosted): String {
        val packages = trigger.packageNames.map { displayPackage(it) }.sorted()
        val keyword = trigger.keyword?.trim().orEmpty()
        val source =
            when {
                packages.isEmpty() -> "any app"
                packages.size == 1 -> packages.first()
                else -> "${packages.size} apps"
            }
        return if (keyword.isBlank()) {
            "On notification from $source"
        } else {
            "On notification from $source containing \"$keyword\""
        }
    }

    private fun displayPackage(packageName: String): String {
        val trimmed = packageName.trim()
        if (trimmed.isEmpty()) return "an app"
        val lastSegment = trimmed.substringAfterLast('.')
        return lastSegment.ifBlank { trimmed }
    }

    private const val MAX_HOUR = 23
    private const val MILLIS_PER_MINUTE = 60_000L
    private const val MILLIS_PER_HOUR = 60L * MILLIS_PER_MINUTE
    private const val MILLIS_PER_DAY = 24L * MILLIS_PER_HOUR
    private val WHITESPACE_REGEX = Regex("\\s+")
}
