/*
 * Copyright 2026 Zero-Assist Community
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 */

package com.zeroclaw.android.routine

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import java.time.Instant
import java.time.ZoneOffset

@DisplayName("RoutineSummaryFormatter")
class RoutineSummaryFormatterTest {
    private val utc = ZoneOffset.UTC
    private val now = Instant.parse("2026-01-05T00:00:00Z").toEpochMilli()

    @Test
    @DisplayName("formats minute of day and hour with clamping")
    fun `formats minute of day and hour`() {
        assertEquals("08:05", RoutineSummaryFormatter.formatMinuteOfDay(8 * 60 + 5))
        assertEquals("00:00", RoutineSummaryFormatter.formatMinuteOfDay(-10))
        assertEquals("23:59", RoutineSummaryFormatter.formatMinuteOfDay(10_000))
        assertEquals("07:00", RoutineSummaryFormatter.formatHour(7))
        assertEquals("23:00", RoutineSummaryFormatter.formatHour(99))
    }

    @Test
    @DisplayName("summarizes time trigger day presets")
    fun `summarizes time trigger presets`() {
        assertEquals(
            "Daily at 07:30",
            RoutineSummaryFormatter.triggerSummary(
                RoutineTrigger.Time(minuteOfDay = 7 * 60 + 30),
            ),
        )
        assertEquals(
            "Weekdays at 08:00",
            RoutineSummaryFormatter.triggerSummary(
                RoutineTrigger.Time(
                    minuteOfDay = 8 * 60,
                    daysOfWeek = setOf(1, 2, 3, 4, 5),
                ),
            ),
        )
        assertEquals(
            "Weekends at 09:15",
            RoutineSummaryFormatter.triggerSummary(
                RoutineTrigger.Time(
                    minuteOfDay = 9 * 60 + 15,
                    daysOfWeek = setOf(6, 7),
                ),
            ),
        )
        assertEquals(
            "Mon, Wed at 10:00",
            RoutineSummaryFormatter.triggerSummary(
                RoutineTrigger.Time(minuteOfDay = 10 * 60, daysOfWeek = setOf(1, 3)),
            ),
        )
        assertEquals(
            "No days at 10:00",
            RoutineSummaryFormatter.triggerSummary(
                RoutineTrigger.Time(minuteOfDay = 10 * 60, daysOfWeek = emptySet()),
            ),
        )
    }

    @Test
    @DisplayName("summarizes charging, app, notification, and location triggers")
    fun `summarizes event triggers`() {
        assertEquals(
            "When charger connects",
            RoutineSummaryFormatter.triggerSummary(RoutineTrigger.Charging(onConnect = true)),
        )
        assertEquals(
            "When charger disconnects",
            RoutineSummaryFormatter.triggerSummary(RoutineTrigger.Charging(onConnect = false)),
        )
        assertEquals(
            "When whatsapp opens",
            RoutineSummaryFormatter.triggerSummary(
                RoutineTrigger.AppOpened(packageName = "com.whatsapp"),
            ),
        )
        assertEquals(
            "On notification from whatsapp",
            RoutineSummaryFormatter.triggerSummary(
                RoutineTrigger.NotificationPosted(packageNames = setOf("com.whatsapp")),
            ),
        )
        assertEquals(
            "On notification from 2 apps containing \"urgent\"",
            RoutineSummaryFormatter.triggerSummary(
                RoutineTrigger.NotificationPosted(
                    packageNames = setOf("com.whatsapp", "org.telegram.messenger"),
                    keyword = "urgent",
                ),
            ),
        )
        assertEquals(
            "On notification from any app containing \"otp\"",
            RoutineSummaryFormatter.triggerSummary(
                RoutineTrigger.NotificationPosted(keyword = "otp"),
            ),
        )
        assertEquals(
            "When arriving at Home",
            RoutineSummaryFormatter.triggerSummary(
                RoutineTrigger.Location(
                    place = RoutinePlace("Home", 1.0, 2.0),
                    enter = true,
                ),
            ),
        )
        assertEquals(
            "When leaving Work",
            RoutineSummaryFormatter.triggerSummary(
                RoutineTrigger.Location(
                    place = RoutinePlace("Work", 1.0, 2.0),
                    enter = false,
                ),
            ),
        )
    }

    @Test
    @DisplayName("summarizes actions with agent resolution and truncation")
    fun `summarizes actions`() {
        val masterAction =
            RoutineAction.AgentPrompt(promptTemplate = "  Summarize   today  ")
        assertEquals("Ask Master agent: Summarize today", RoutineSummaryFormatter.actionSummary(masterAction))

        val namedAction =
            RoutineAction.AgentPrompt(agentId = "agent-1", promptTemplate = "Plan the day")
        assertEquals(
            "Ask Planner: Plan the day",
            RoutineSummaryFormatter.actionSummary(namedAction, agentName = "Planner"),
        )
        assertEquals(
            "Ask selected agent: Plan the day",
            RoutineSummaryFormatter.actionSummary(namedAction, agentName = null),
        )

        val longPrompt = RoutineAction.AgentPrompt(promptTemplate = "a".repeat(90))
        val summary = RoutineSummaryFormatter.actionSummary(longPrompt)
        assertTrue(summary.endsWith("…"))
        assertTrue(summary.length < 120)
    }

    @Test
    @DisplayName("summarizes constraints compactly")
    fun `summarizes constraints`() {
        val defaults = RoutineConstraints()
        assertEquals(
            "min 5m apart · max 20/day · network required",
            RoutineSummaryFormatter.constraintsSummary(defaults),
        )

        val custom =
            RoutineConstraints(
                activeDays = setOf(1, 3),
                activeHoursStart = 22,
                activeHoursEnd = 6,
                minIntervalMinutes = 0,
                maxRunsPerDay = 3,
                requireCharging = true,
                requireNetwork = false,
            )
        assertEquals(
            "Mon, Wed · 22:00–06:00 · max 3/day · charging only",
            RoutineSummaryFormatter.constraintsSummary(custom),
        )
    }

    @Test
    @DisplayName("formats relative and absolute next-run labels")
    fun `formats next run summary`() {
        assertEquals(
            "Not scheduled",
            RoutineSummaryFormatter.nextRunSummary(null, now, utc),
        )
        assertEquals(
            "Due now",
            RoutineSummaryFormatter.nextRunSummary(now, now, utc),
        )
        assertEquals(
            "In under a minute",
            RoutineSummaryFormatter.nextRunSummary(now + 30_000L, now, utc),
        )
        assertEquals(
            "In 45m",
            RoutineSummaryFormatter.nextRunSummary(now + 45 * 60_000L, now, utc),
        )
        assertEquals(
            "In 2h 10m",
            RoutineSummaryFormatter.nextRunSummary(now + 130 * 60_000L, now, utc),
        )
        assertEquals(
            "In 1d",
            RoutineSummaryFormatter.nextRunSummary(now + 30 * 60 * 60_000L, now, utc),
        )
        val absolute = Instant.parse("2026-01-10T07:30:00Z").toEpochMilli()
        assertEquals(
            "On 1/10 at 07:30",
            RoutineSummaryFormatter.nextRunSummary(absolute, now, utc),
        )
    }

    @Test
    @DisplayName("formats last-run summaries and status labels")
    fun `formats last run summaries`() {
        assertEquals("Never run", RoutineSummaryFormatter.lastRunSummary(null, now))

        val successRun = run(RoutineRunStatus.SUCCESS, startedAt = now - 5 * 60_000L)
        assertEquals(
            "Succeeded · 5m ago",
            RoutineSummaryFormatter.lastRunSummary(successRun, now),
        )

        val failedRun = run(RoutineRunStatus.FAILED, startedAt = now - 2 * 3_600_000L)
        assertEquals("Failed · 2h ago", RoutineSummaryFormatter.lastRunSummary(failedRun, now))

        val queuedRun = run(RoutineRunStatus.QUEUED, startedAt = now - 10_000L)
        assertEquals("Queued · just now", RoutineSummaryFormatter.lastRunSummary(queuedRun, now))

        assertEquals("Running", RoutineSummaryFormatter.runStatusLabel(RoutineRunStatus.RUNNING))
        assertEquals("Skipped", RoutineSummaryFormatter.runStatusLabel(RoutineRunStatus.SKIPPED))
    }

    private fun run(
        status: RoutineRunStatus,
        startedAt: Long,
    ): RoutineRun =
        RoutineRun(
            id = "run-1",
            routineId = "routine-1",
            triggerType = "TIME",
            status = status,
            startedAtEpochMs = startedAt,
        )
}
