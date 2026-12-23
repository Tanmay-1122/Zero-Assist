/*
 * Copyright 2026 Zero-Assist Community
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 */

package com.zeroclaw.android.routine

import java.time.Instant
import java.time.ZoneId

/**
 * Runtime snapshot used to evaluate [RoutineConstraints].
 *
 * Null device state fields represent "unknown" and fail closed for the
 * corresponding requirement.
 *
 * @property nowEpochMs Current wall clock in epoch milliseconds.
 * @property zone Timezone used for active-day/hour checks.
 * @property lastRunAtEpochMs Start time of the most recent triggered run.
 * @property runsTodayCount Number of triggered runs started since local midnight.
 * @property isCharging Whether the device is currently charging, or null if unknown.
 * @property isNetworkAvailable Whether a network is available, or null if unknown.
 * @property hasNotificationAccess Whether notification listener access is granted, or null if unknown.
 */
data class RoutineConstraintContext(
    val nowEpochMs: Long,
    val zone: ZoneId = ZoneId.systemDefault(),
    val lastRunAtEpochMs: Long? = null,
    val runsTodayCount: Int = 0,
    val isCharging: Boolean? = null,
    val isNetworkAvailable: Boolean? = null,
    val hasNotificationAccess: Boolean? = null,
)

/** Reasons a routine run may be blocked. */
enum class RoutineConstraintViolation {
    DISABLED,
    ACTIVE_DAY,
    ACTIVE_HOURS,
    COOLDOWN,
    MAX_RUNS_PER_DAY,
    REQUIRE_CHARGING,
    REQUIRE_NETWORK,
    REQUIRE_NOTIFICATION_ACCESS,
}

/**
 * Result of evaluating a routine against its constraints.
 *
 * @property violations All violated rules; empty means execution is allowed.
 */
data class RoutineConstraintEvaluation(
    val violations: List<RoutineConstraintViolation>,
) {
    /** True when no constraints were violated. */
    val isAllowed: Boolean get() = violations.isEmpty()

    /** Short user-facing explanation of the first violation, or null if allowed. */
    fun reason(): String? = violations.firstOrNull()?.let(RoutineConstraintMessages::message)
}

/** Human-readable descriptions for constraint violations. */
object RoutineConstraintMessages {
    /** Returns a short explanation for [violation]. */
    fun message(violation: RoutineConstraintViolation): String =
        when (violation) {
            RoutineConstraintViolation.DISABLED -> "Routine is disabled"
            RoutineConstraintViolation.ACTIVE_DAY -> "Not an active weekday for this routine"
            RoutineConstraintViolation.ACTIVE_HOURS -> "Outside the routine's active hours"
            RoutineConstraintViolation.COOLDOWN -> "Routine is in its cooldown window"
            RoutineConstraintViolation.MAX_RUNS_PER_DAY -> "Daily run limit reached"
            RoutineConstraintViolation.REQUIRE_CHARGING -> "Device must be charging"
            RoutineConstraintViolation.REQUIRE_NETWORK -> "Network connection required"
            RoutineConstraintViolation.REQUIRE_NOTIFICATION_ACCESS ->
                "Notification access permission required"
        }
}

/**
 * Pure evaluator for [RoutineConstraints].
 */
object RoutineConstraintEvaluator {
    /**
     * Evaluates every constraint for [routine] against [context].
     * All violations are returned so diagnostics can explain every blocker.
     */
    fun evaluate(
        routine: Routine,
        context: RoutineConstraintContext,
    ): RoutineConstraintEvaluation {
        val violations = mutableListOf<RoutineConstraintViolation>()
        if (!routine.enabled) violations += RoutineConstraintViolation.DISABLED

        val now = Instant.ofEpochMilli(context.nowEpochMs).atZone(context.zone)
        if (now.dayOfWeek.value !in routine.constraints.activeDays) {
            violations += RoutineConstraintViolation.ACTIVE_DAY
        }
        if (!isWithinActiveHours(now.hour, routine.constraints)) {
            violations += RoutineConstraintViolation.ACTIVE_HOURS
        }

        val minIntervalMs = routine.constraints.minIntervalMinutes.coerceAtLeast(0) * MILLIS_PER_MINUTE
        val lastRun = context.lastRunAtEpochMs
        if (minIntervalMs > 0 && lastRun != null) {
            val elapsed = context.nowEpochMs - lastRun
            if (elapsed in 0 until minIntervalMs) {
                violations += RoutineConstraintViolation.COOLDOWN
            }
        }
        if (context.runsTodayCount >= routine.constraints.maxRunsPerDay.coerceAtLeast(1)) {
            violations += RoutineConstraintViolation.MAX_RUNS_PER_DAY
        }
        if (routine.constraints.requireCharging && context.isCharging != true) {
            violations += RoutineConstraintViolation.REQUIRE_CHARGING
        }
        if (routine.constraints.requireNetwork && context.isNetworkAvailable != true) {
            violations += RoutineConstraintViolation.REQUIRE_NETWORK
        }
        if (routine.constraints.requiresNotificationAccess && context.hasNotificationAccess != true) {
            violations += RoutineConstraintViolation.REQUIRE_NOTIFICATION_ACCESS
        }
        return RoutineConstraintEvaluation(violations)
    }

    /**
     * Returns true when [hour] falls inside the configured active-hours window.
     * Supports overnight windows where start > end (e.g. 22..6).
     */
    internal fun isWithinActiveHours(
        hour: Int,
        constraints: RoutineConstraints,
    ): Boolean {
        val start = constraints.activeHoursStart ?: return true
        val end = constraints.activeHoursEnd ?: return true
        if (start == end) return true
        return if (start < end) {
            hour in start..end
        } else {
            hour >= start || hour <= end
        }
    }

    /** Returns epoch milliseconds for local midnight of [nowEpochMs] in [zone]. */
    fun startOfDayEpochMs(
        nowEpochMs: Long,
        zone: ZoneId = ZoneId.systemDefault(),
    ): Long =
        Instant
            .ofEpochMilli(nowEpochMs)
            .atZone(zone)
            .toLocalDate()
            .atStartOfDay(zone)
            .toInstant()
            .toEpochMilli()

    private const val MILLIS_PER_MINUTE = 60_000L
}
