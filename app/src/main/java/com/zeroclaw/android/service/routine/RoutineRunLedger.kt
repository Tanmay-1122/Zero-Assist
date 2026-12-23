/*
 * Copyright 2026 Zero-Assist Community
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 */

package com.zeroclaw.android.service.routine

import com.zeroclaw.android.data.repository.RoutineRepository
import com.zeroclaw.android.routine.RoutineConstraintEvaluator
import com.zeroclaw.android.routine.RoutineRun
import com.zeroclaw.android.routine.RoutineRunStatus
import java.time.ZoneId

/**
 * Snapshot of run history used to evaluate cooldown and daily-rate limits.
 *
 * @property latestRun Most recent non-skipped run, if any.
 * @property runsTodayCount Number of non-skipped runs started since local midnight.
 */
data class RoutineRunSnapshot(
    val latestRun: RoutineRun?,
    val runsTodayCount: Int,
) {
    /** Start timestamp of the most recent non-skipped run. */
    val lastRunAtEpochMs: Long? get() = latestRun?.startedAtEpochMs

    /** True when the most recent run is still queued or running. */
    val hasActiveRun: Boolean
        get() =
            latestRun?.status == RoutineRunStatus.QUEUED ||
                latestRun?.status == RoutineRunStatus.RUNNING
}

/**
 * Reads run history into a compact ledger snapshot for dispatcher/runner guards.
 */
object RoutineRunLedger {
    /**
     * Builds a snapshot for [routineId] relative to [nowEpochMs] in [zone].
     *
     * @param repository Routine repository to query.
     * @param routineId Routine identifier.
     * @param nowEpochMs Current wall-clock time.
     * @param zone Timezone used to find local midnight.
     * @param excludeRunId Optional run id to ignore (the in-flight run being evaluated).
     */
    suspend fun snapshot(
        repository: RoutineRepository,
        routineId: String,
        nowEpochMs: Long,
        zone: ZoneId,
        excludeRunId: String? = null,
    ): RoutineRunSnapshot {
        val startOfDay = RoutineConstraintEvaluator.startOfDayEpochMs(nowEpochMs, zone)
        val latestRun = repository.getLatestRun(routineId, excludeRunId)
        val count = repository.countRunsSince(routineId, startOfDay, excludeRunId)
        return RoutineRunSnapshot(
            latestRun = latestRun,
            runsTodayCount = count,
        )
    }
}
