/*
 * Copyright 2026 Zero-Assist Community
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 */

package com.zeroclaw.android.routine

import java.time.ZoneId
import java.time.ZonedDateTime
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test

@DisplayName("RoutineConstraintEvaluator")
class RoutineConstraintEvaluatorTest {
    private val utc = ZoneId.of("UTC")

    // 2026-12-14 is a Monday.
    private val mondayNoon: Long =
        ZonedDateTime
            .of(2026, 12, 14, 12, 0, 0, 0, utc)
            .toInstant()
            .toEpochMilli()

    private fun routine(
        enabled: Boolean = true,
        constraints: RoutineConstraints =
            RoutineConstraints(requireNetwork = false, minIntervalMinutes = 5),
    ): Routine =
        Routine(
            id = "r1",
            name = "Test",
            enabled = enabled,
            trigger = RoutineTrigger.Time(minuteOfDay = 12 * 60),
            constraints = constraints,
            action = RoutineAction.AgentPrompt(promptTemplate = "hello"),
            createdAtEpochMs = 0,
            updatedAtEpochMs = 0,
        )

    private fun context(
        now: Long = mondayNoon,
        lastRunAt: Long? = null,
        runsToday: Int = 0,
        charging: Boolean? = false,
        network: Boolean? = true,
        notificationAccess: Boolean? = true,
    ): RoutineConstraintContext =
        RoutineConstraintContext(
            nowEpochMs = now,
            zone = utc,
            lastRunAtEpochMs = lastRunAt,
            runsTodayCount = runsToday,
            isCharging = charging,
            isNetworkAvailable = network,
            hasNotificationAccess = notificationAccess,
        )

    @Test
    @DisplayName("allows when all constraints pass")
    fun `allows valid routine`() {
        val result = RoutineConstraintEvaluator.evaluate(routine(), context())
        assertTrue(result.isAllowed, "Unexpected violations: ${result.violations}")
    }

    @Test
    @DisplayName("blocks disabled routine")
    fun `blocks disabled routine`() {
        val result = RoutineConstraintEvaluator.evaluate(routine(enabled = false), context())
        assertTrue(RoutineConstraintViolation.DISABLED in result.violations)
        assertEquals("Routine is disabled", result.reason())
    }

    @Test
    @DisplayName("blocks inactive weekday")
    fun `blocks inactive weekday`() {
        val r = routine(constraints = RoutineConstraints(activeDays = setOf(2), requireNetwork = false))
        val result = RoutineConstraintEvaluator.evaluate(r, context())
        assertTrue(RoutineConstraintViolation.ACTIVE_DAY in result.violations)
    }

    @Test
    @DisplayName("checks normal active hours inclusively")
    fun `checks normal active hours`() {
        val constraints =
            RoutineConstraints(
                activeHoursStart = 8,
                activeHoursEnd = 18,
                requireNetwork = false,
            )
        val r = routine(constraints = constraints)
        assertTrue(RoutineConstraintEvaluator.evaluate(r, context(now = atHour(8))).isAllowed)
        assertTrue(RoutineConstraintEvaluator.evaluate(r, context(now = atHour(18))).isAllowed)
        assertFalse(RoutineConstraintEvaluator.evaluate(r, context(now = atHour(7))).isAllowed)
        assertFalse(RoutineConstraintEvaluator.evaluate(r, context(now = atHour(19))).isAllowed)
    }

    @Test
    @DisplayName("supports overnight active hours")
    fun `supports overnight active hours`() {
        val constraints =
            RoutineConstraints(
                activeHoursStart = 22,
                activeHoursEnd = 6,
                requireNetwork = false,
            )
        val r = routine(constraints = constraints)
        assertTrue(RoutineConstraintEvaluator.evaluate(r, context(now = atHour(23))).isAllowed)
        assertTrue(RoutineConstraintEvaluator.evaluate(r, context(now = atHour(5))).isAllowed)
        assertFalse(RoutineConstraintEvaluator.evaluate(r, context(now = atHour(12))).isAllowed)
    }

    @Test
    @DisplayName("blocks during cooldown window and allows after")
    fun `blocks cooldown`() {
        val r = routine(constraints = RoutineConstraints(minIntervalMinutes = 10, requireNetwork = false))
        val blocked = RoutineConstraintEvaluator.evaluate(r, context(lastRunAt = mondayNoon - 4 * 60_000L))
        assertTrue(RoutineConstraintViolation.COOLDOWN in blocked.violations)
        val allowed = RoutineConstraintEvaluator.evaluate(r, context(lastRunAt = mondayNoon - 11 * 60_000L))
        assertTrue(allowed.isAllowed)
    }

    @Test
    @DisplayName("blocks when daily run cap reached")
    fun `blocks max runs per day`() {
        val r = routine(constraints = RoutineConstraints(maxRunsPerDay = 3, requireNetwork = false))
        assertTrue(RoutineConstraintEvaluator.evaluate(r, context(runsToday = 2)).isAllowed)
        val blocked = RoutineConstraintEvaluator.evaluate(r, context(runsToday = 3))
        assertTrue(RoutineConstraintViolation.MAX_RUNS_PER_DAY in blocked.violations)
    }

    @Test
    @DisplayName("requires charging when configured and unknown fails closed")
    fun `requires charging`() {
        val r = routine(constraints = RoutineConstraints(requireCharging = true, requireNetwork = false))
        assertTrue(RoutineConstraintEvaluator.evaluate(r, context(charging = true)).isAllowed)
        assertTrue(RoutineConstraintViolation.REQUIRE_CHARGING in RoutineConstraintEvaluator.evaluate(r, context(charging = false)).violations)
        assertTrue(RoutineConstraintViolation.REQUIRE_CHARGING in RoutineConstraintEvaluator.evaluate(r, context(charging = null)).violations)
    }

    @Test
    @DisplayName("requires network when configured")
    fun `requires network`() {
        val r = routine(constraints = RoutineConstraints(requireNetwork = true))
        assertTrue(RoutineConstraintEvaluator.evaluate(r, context(network = true)).isAllowed)
        assertTrue(RoutineConstraintViolation.REQUIRE_NETWORK in RoutineConstraintEvaluator.evaluate(r, context(network = false)).violations)
    }

    @Test
    @DisplayName("requires notification access when configured")
    fun `requires notification access`() {
        val r = routine(constraints = RoutineConstraints(requireNetwork = false, requiresNotificationAccess = true))
        assertTrue(RoutineConstraintEvaluator.evaluate(r, context(notificationAccess = true)).isAllowed)
        assertTrue(
            RoutineConstraintViolation.REQUIRE_NOTIFICATION_ACCESS in
                RoutineConstraintEvaluator.evaluate(r, context(notificationAccess = false)).violations,
        )
    }

    @Test
    @DisplayName("computes local start of day")
    fun `computes start of day`() {
        assertEquals(
            ZonedDateTime.of(2026, 12, 14, 0, 0, 0, 0, utc).toInstant().toEpochMilli(),
            RoutineConstraintEvaluator.startOfDayEpochMs(mondayNoon, utc),
        )
    }

    private fun atHour(hour: Int): Long =
        ZonedDateTime
            .of(2026, 12, 14, hour, 0, 0, 0, utc)
            .toInstant()
            .toEpochMilli()
}
