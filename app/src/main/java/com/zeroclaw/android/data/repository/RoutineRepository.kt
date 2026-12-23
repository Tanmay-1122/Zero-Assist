/*
 * Copyright 2026 Zero-Assist Community
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 */

package com.zeroclaw.android.data.repository

import android.util.Log
import com.zeroclaw.android.data.local.dao.RoutineDao
import com.zeroclaw.android.data.local.entity.RoutineEntity
import com.zeroclaw.android.data.local.entity.RoutineRunEntity
import com.zeroclaw.android.routine.Routine
import com.zeroclaw.android.routine.RoutineJson
import com.zeroclaw.android.routine.RoutineRun
import com.zeroclaw.android.routine.RoutineRunStatus
import com.zeroclaw.android.routine.RoutineScheduleCalculator
import com.zeroclaw.android.routine.RoutineTrigger
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import java.time.ZoneId

/**
 * Repository for proactive routine definitions and run history.
 *
 * Maps between the Room persistence layer (JSON columns for trigger,
 * constraints, and action) and the domain [Routine] model.
 *
 * @param dao Room DAO for routine and run operations.
 * @param clock Wall-clock source used to compute next-run metadata.
 * @param zoneProvider Timezone used when computing next-run metadata.
 */
class RoutineRepository(
    private val dao: RoutineDao,
    private val clock: () -> Long = { System.currentTimeMillis() },
    private val zoneProvider: () -> ZoneId = { ZoneId.systemDefault() },
) {
    /** Observable stream of all routines, newest updates first. */
    val routines: Flow<List<Routine>> =
        dao.observeAll().map { entities -> entities.mapNotNull { it.toModelOrNull() } }

    /** Observable stream of enabled routines only. */
    val enabledRoutines: Flow<List<Routine>> =
        dao.observeEnabled().map { entities -> entities.mapNotNull { it.toModelOrNull() } }

    /**
     * Returns the routine with the given [id], or null when absent or unreadable.
     *
     * @param id Routine identifier.
     */
    suspend fun getRoutine(id: String): Routine? = dao.getById(id)?.toModelOrNull()

    /** Returns a one-shot snapshot of all enabled routines. */
    suspend fun getEnabledRoutines(): List<Routine> =
        dao.getEnabled().mapNotNull { it.toModelOrNull() }

    /**
     * Returns the persisted next-run timestamp for [id], or null.
     *
     * @param id Routine identifier.
     */
    suspend fun getNextRunAt(id: String): Long? = dao.getNextRunAt(id)

    /** Observable map of routine id to persisted next-run timestamp. */
    fun observeNextRunTimes(): Flow<Map<String, Long?>> =
        dao.observeAll().map { entities ->
            entities.associate { it.id to it.nextRunAtEpochMs }
        }

    /**
     * Persists a routine, creating or updating as appropriate.
     *
     * Recomputes [RoutineEntity.nextRunAtEpochMs] for time triggers relative
     * to [clock] and preserves the original creation timestamp and last-run
     * metadata on updates.
     *
     * @param routine Domain routine to persist.
     */
    suspend fun saveRoutine(routine: Routine) {
        val existing = dao.getById(routine.id)
        val now = clock()
        val nextRunAtEpochMs =
            if (routine.enabled && routine.trigger is RoutineTrigger.Time) {
                RoutineScheduleCalculator
                    .nextOccurrence(routine.trigger, now, zoneProvider())
            } else {
                null
            }
        val entity =
            routine.toEntity(
                existing = existing,
                nextRunAtEpochMs = nextRunAtEpochMs,
            )
        if (existing == null) {
            dao.insert(entity)
        } else {
            dao.update(entity)
        }
    }

    /**
     * Deletes a routine and its run history.
     *
     * @param id Routine identifier.
     */
    suspend fun deleteRoutine(id: String) {
        dao.deleteRunsForRoutine(id)
        dao.delete(id)
    }

    /**
     * Updates the next scheduled run timestamp for a routine.
     *
     * @param id Routine identifier.
     * @param nextRunAtEpochMs Next run timestamp, or null to clear.
     */
    suspend fun updateNextRunAt(id: String, nextRunAtEpochMs: Long?) {
        dao.updateNextRunAt(id, nextRunAtEpochMs)
    }

    /**
     * Updates the last-run timestamp for a routine.
     *
     * @param id Routine identifier.
     * @param lastRunAtEpochMs Most recent run start timestamp, or null to clear.
     */
    suspend fun updateLastRunAt(id: String, lastRunAtEpochMs: Long?) {
        dao.updateLastRunAt(id, lastRunAtEpochMs)
    }

    /**
     * Returns the most recent non-skipped run for [routineId], optionally
     * excluding [excludeRunId], or null.
     *
     * @param routineId Owning routine id.
     * @param excludeRunId Run id to ignore.
     */
    suspend fun getLatestRun(routineId: String, excludeRunId: String? = null): RoutineRun? =
        dao.getLatestRun(routineId, excludeRunId)?.toModel()

    /**
     * Counts non-skipped runs for [routineId] started at or after [sinceEpochMs],
     * optionally excluding [excludeRunId].
     *
     * @param routineId Owning routine id.
     * @param sinceEpochMs Inclusive lower bound on start timestamp.
     * @param excludeRunId Run id to ignore.
     */
    suspend fun countRunsSince(
        routineId: String,
        sinceEpochMs: Long,
        excludeRunId: String? = null,
    ): Int = dao.countRunsSince(routineId, sinceEpochMs, excludeRunId)

    /**
     * Observes run history for a single routine, newest first.
     *
     * @param routineId Owning routine id.
     * @param limit Maximum number of runs to return.
     */
    fun observeRuns(
        routineId: String,
        limit: Int = DEFAULT_RUN_HISTORY_LIMIT,
    ): Flow<List<RoutineRun>> =
        dao.observeRuns(routineId, limit.coerceAtLeast(1)).map { entities ->
            entities.map { it.toModel() }
        }

    /**
     * Observes recent runs across all routines, newest first.
     *
     * @param limit Maximum number of runs to return.
     */
    fun observeRecentRuns(limit: Int = DEFAULT_RECENT_RUNS_LIMIT): Flow<List<RoutineRun>> =
        dao.observeRecentRuns(limit.coerceAtLeast(1)).map { entities ->
            entities.map { it.toModel() }
        }

    /**
     * Records a run and trims the owning routine's history to the newest
     * [DEFAULT_RUN_HISTORY_LIMIT] records.
     *
     * @param run Run record to persist.
     */
    suspend fun recordRun(run: RoutineRun) {
        dao.insertRun(run.toEntity())
        dao.trimRuns(run.routineId, DEFAULT_RUN_HISTORY_LIMIT)
    }

    private fun RoutineEntity.toModelOrNull(): Routine? =
        runCatching { toModel() }
            .onFailure { error -> Log.w(TAG, "Skipping unreadable routine row $id", error) }
            .getOrNull()

    private fun RoutineEntity.toModel(): Routine =
        Routine(
            id = id,
            name = name,
            enabled = enabled,
            trigger = RoutineJson.decodeTrigger(triggerJson),
            constraints = RoutineJson.decodeConstraints(constraintsJson),
            action = RoutineJson.decodeAction(actionJson),
            createdAtEpochMs = createdAtEpochMs,
            updatedAtEpochMs = updatedAtEpochMs,
        )

    private fun Routine.toEntity(
        existing: RoutineEntity?,
        nextRunAtEpochMs: Long?,
    ): RoutineEntity =
        RoutineEntity(
            id = id,
            name = name,
            enabled = enabled,
            triggerJson = RoutineJson.encodeTrigger(trigger),
            constraintsJson = RoutineJson.encodeConstraints(constraints),
            actionJson = RoutineJson.encodeAction(action),
            createdAtEpochMs = existing?.createdAtEpochMs ?: createdAtEpochMs,
            updatedAtEpochMs = updatedAtEpochMs,
            nextRunAtEpochMs = nextRunAtEpochMs,
            lastRunAtEpochMs = existing?.lastRunAtEpochMs,
        )

    private fun RoutineRunEntity.toModel(): RoutineRun =
        RoutineRun(
            id = id,
            routineId = routineId,
            triggerType = triggerType,
            status = parseRunStatus(status),
            startedAtEpochMs = startedAtEpochMs,
            finishedAtEpochMs = finishedAtEpochMs,
            durationMs = durationMs,
            resultSummary = resultSummary,
            errorMessage = errorMessage,
            triggerPayloadRedacted = triggerPayloadRedacted,
        )

    private fun RoutineRun.toEntity(): RoutineRunEntity =
        RoutineRunEntity(
            id = id,
            routineId = routineId,
            triggerType = triggerType,
            status = status.name,
            startedAtEpochMs = startedAtEpochMs,
            finishedAtEpochMs = finishedAtEpochMs,
            durationMs = durationMs,
            resultSummary = resultSummary,
            errorMessage = errorMessage,
            triggerPayloadRedacted = triggerPayloadRedacted,
        )

    private fun parseRunStatus(raw: String): RoutineRunStatus =
        runCatching { RoutineRunStatus.valueOf(raw) }.getOrDefault(RoutineRunStatus.FAILED)

    companion object {
        private const val TAG = "RoutineRepository"

        /** Maximum number of run records retained per routine. */
        const val DEFAULT_RUN_HISTORY_LIMIT = 50

        /** Default number of recent runs observed across all routines. */
        const val DEFAULT_RECENT_RUNS_LIMIT = 100
    }
}
