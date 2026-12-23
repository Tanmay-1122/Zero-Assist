/*
 * Copyright 2026 Zero-Assist Community
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 */

package com.zeroclaw.android.routine

import java.time.Instant
import java.time.LocalTime
import java.time.ZoneId

/**
 * Pure calculations for arming time-based routines.
 *
 * All evaluations happen in the supplied [ZoneId] (device timezone by
 * default) using [java.time] rules:
 * - DST spring-forward gaps shift the candidate forward by the gap length,
 *   which yields the next valid local time.
 * - DST fall-back overlaps use the earlier offset (the first occurrence) so a
 *   routine never fires twice for the same scheduled minute.
 */
object RoutineScheduleCalculator {
    private const val MINUTES_PER_DAY = 24 * 60
    private const val MAX_DAYS_TO_SEARCH = 8

    /**
     * Returns the next scheduled run strictly after [afterEpochMs], or null
     * when [trigger] is not a time trigger or selects no valid weekdays.
     */
    fun nextOccurrence(
        trigger: RoutineTrigger,
        afterEpochMs: Long,
        zone: ZoneId = ZoneId.systemDefault(),
    ): Long? {
        if (trigger !is RoutineTrigger.Time) return null
        val days = trigger.daysOfWeek.filter { it in 1..7 }.toSet()
        if (days.isEmpty()) return null
        val minuteOfDay = trigger.minuteOfDay.coerceIn(0, MINUTES_PER_DAY - 1)
        val hour = minuteOfDay / 60
        val minute = minuteOfDay % 60
        var date = Instant.ofEpochMilli(afterEpochMs).atZone(zone).toLocalDate()
        repeat(MAX_DAYS_TO_SEARCH) {
            if (date.dayOfWeek.value in days) {
                val candidateMs =
                    date
                        .atTime(LocalTime.of(hour, minute))
                        .atZone(zone)
                        .toInstant()
                        .toEpochMilli()
                if (candidateMs > afterEpochMs) return candidateMs
            }
            date = date.plusDays(1)
        }
        return null
    }

    /**
     * Convenience overload that returns the next run for an enabled routine,
     * or null for disabled routines and non-time triggers.
     */
    fun nextOccurrence(
        routine: Routine,
        afterEpochMs: Long,
        zone: ZoneId = ZoneId.systemDefault(),
    ): Long? = if (routine.enabled) nextOccurrence(routine.trigger, afterEpochMs, zone) else null
}
