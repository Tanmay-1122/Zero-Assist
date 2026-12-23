/*
 * Copyright 2026 Zero-Assist Community
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 */

package com.zeroclaw.android.routine

import java.time.ZoneId
import java.time.ZonedDateTime
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test

@DisplayName("RoutineScheduleCalculator")
class RoutineScheduleCalculatorTest {
    private val utc = ZoneId.of("UTC")
    private val newYork = ZoneId.of("America/New_York")

    private fun epochMs(
        year: Int,
        month: Int,
        day: Int,
        hour: Int,
        minute: Int,
        zone: ZoneId = utc,
    ): Long =
        ZonedDateTime
            .of(year, month, day, hour, minute, 0, 0, zone)
            .toInstant()
            .toEpochMilli()

    @Test
    @DisplayName("daily trigger returns today when time is still ahead")
    fun `daily trigger returns today`() {
        val trigger = RoutineTrigger.Time(minuteOfDay = 8 * 60)
        val after = epochMs(2026, 12, 14, 7, 0) // Monday 07:00
        assertEquals(epochMs(2026, 12, 14, 8, 0), RoutineScheduleCalculator.nextOccurrence(trigger, after, utc))
    }

    @Test
    @DisplayName("daily trigger rolls to tomorrow at exact scheduled minute")
    fun `daily trigger rolls over`() {
        val trigger = RoutineTrigger.Time(minuteOfDay = 8 * 60)
        val after = epochMs(2026, 12, 14, 8, 0)
        assertEquals(epochMs(2026, 12, 15, 8, 0), RoutineScheduleCalculator.nextOccurrence(trigger, after, utc))
    }

    @Test
    @DisplayName("weekday-only trigger skips weekend")
    fun `weekday only skips weekend`() {
        val trigger =
            RoutineTrigger.Time(
                minuteOfDay = 8 * 60,
                daysOfWeek = setOf(1, 2, 3, 4, 5),
            )
        val fridayAfter = epochMs(2026, 12, 18, 9, 0) // Friday 09:00
        assertEquals(epochMs(2026, 12, 21, 8, 0), RoutineScheduleCalculator.nextOccurrence(trigger, fridayAfter, utc))
    }

    @Test
    @DisplayName("monday-only trigger rolls from Sunday to Monday")
    fun `monday only from sunday`() {
        val trigger = RoutineTrigger.Time(minuteOfDay = 8 * 60, daysOfWeek = setOf(1))
        val sundayAfter = epochMs(2026, 12, 13, 12, 0)
        assertEquals(epochMs(2026, 12, 14, 8, 0), RoutineScheduleCalculator.nextOccurrence(trigger, sundayAfter, utc))
    }

    @Test
    @DisplayName("DST spring-forward gap shifts candidate forward")
    fun `dst spring forward`() {
        // 2026-03-08 02:00 America/New_York jumps to 03:00.
        val trigger = RoutineTrigger.Time(minuteOfDay = 2 * 60 + 30, daysOfWeek = setOf(7))
        val after = epochMs(2026, 3, 7, 12, 0, newYork)
        val expected = epochMs(2026, 3, 8, 3, 30, newYork)
        assertEquals(expected, RoutineScheduleCalculator.nextOccurrence(trigger, after, newYork))
    }

    @Test
    @DisplayName("DST fall-back overlap uses first occurrence only")
    fun `dst fall back`() {
        // 2026-11-01 01:30 occurs twice in America/New_York.
        val trigger = RoutineTrigger.Time(minuteOfDay = 60 + 30, daysOfWeek = setOf(7))
        val after = epochMs(2026, 10, 31, 12, 0, newYork)
        val expectedFirst = epochMs(2026, 11, 1, 1, 30, newYork)
        assertEquals(expectedFirst, RoutineScheduleCalculator.nextOccurrence(trigger, after, newYork))

        // Once the first occurrence passed, the next occurrence is the following Sunday.
        val afterFirst = expectedFirst + 60_000L
        val nextSunday = epochMs(2026, 11, 8, 1, 30, newYork)
        assertEquals(nextSunday, RoutineScheduleCalculator.nextOccurrence(trigger, afterFirst, newYork))
    }

    @Test
    @DisplayName("non-time triggers have no schedule")
    fun `non time trigger returns null`() {
        assertNull(
            RoutineScheduleCalculator.nextOccurrence(
                RoutineTrigger.Charging(onConnect = true),
                epochMs(2026, 12, 14, 0, 0),
                utc,
            ),
        )
    }

    @Test
    @DisplayName("empty weekday set returns null")
    fun `empty weekday set returns null`() {
        val trigger = RoutineTrigger.Time(minuteOfDay = 60, daysOfWeek = emptySet())
        assertNull(RoutineScheduleCalculator.nextOccurrence(trigger, epochMs(2026, 12, 14, 0, 0), utc))
    }

    @Test
    @DisplayName("disabled routine has no next occurrence")
    fun `disabled routine returns null`() {
        val routine =
            Routine(
                id = "r1",
                name = "Morning",
                enabled = false,
                trigger = RoutineTrigger.Time(minuteOfDay = 8 * 60),
                action = RoutineAction.AgentPrompt(promptTemplate = "hi"),
                createdAtEpochMs = 0,
                updatedAtEpochMs = 0,
            )
        assertNull(RoutineScheduleCalculator.nextOccurrence(routine, epochMs(2026, 12, 14, 7, 0), utc))
    }
}
