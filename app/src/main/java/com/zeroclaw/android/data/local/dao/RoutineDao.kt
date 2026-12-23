/*
 * Copyright 2026 Zero-Assist Community
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 */

package com.zeroclaw.android.data.local.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Update
import com.zeroclaw.android.data.local.entity.RoutineEntity
import com.zeroclaw.android.data.local.entity.RoutineRunEntity
import kotlinx.coroutines.flow.Flow

/**
 * Data access object for routine and routine run persistence.
 */
@Dao
interface RoutineDao {
    /**
     * Observes all routines, newest updates first.
     *
     * @return A [Flow] emitting the current routine list on every change.
     */
    @Query("SELECT * FROM routines ORDER BY updatedAtEpochMs DESC, name ASC")
    fun observeAll(): Flow<List<RoutineEntity>>

    /**
     * Observes only enabled routines, newest updates first.
     *
     * @return A [Flow] emitting enabled routines on every change.
     */
    @Query("SELECT * FROM routines WHERE enabled = 1 ORDER BY updatedAtEpochMs DESC, name ASC")
    fun observeEnabled(): Flow<List<RoutineEntity>>

    /**
     * Returns the routine with the given [id], or null if not found.
     *
     * @param id Routine identifier.
     */
    @Query("SELECT * FROM routines WHERE id = :id")
    suspend fun getById(id: String): RoutineEntity?

    /**
     * Returns all enabled routines as a one-shot query.
     */
    @Query("SELECT * FROM routines WHERE enabled = 1 ORDER BY updatedAtEpochMs DESC, name ASC")
    suspend fun getEnabled(): List<RoutineEntity>

    /**
     * Returns the persisted next-run timestamp for [id], or null.
     *
     * @param id Routine identifier.
     */
    @Query("SELECT nextRunAtEpochMs FROM routines WHERE id = :id")
    suspend fun getNextRunAt(id: String): Long?

    /**
     * Inserts a routine row.
     *
     * Uses REPLACE so callers can upsert without an extra existence query.
     *
     * @param entity Routine entity to insert.
     */
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(entity: RoutineEntity)

    /**
     * Updates an existing routine row.
     *
     * @param entity Routine entity to update.
     */
    @Update
    suspend fun update(entity: RoutineEntity)

    /**
     * Deletes the routine with the given [id].
     *
     * @param id Routine identifier.
     */
    @Query("DELETE FROM routines WHERE id = :id")
    suspend fun delete(id: String)

    /**
     * Updates the next scheduled run timestamp for a routine.
     *
     * @param id Routine identifier.
     * @param nextRunAtEpochMs Next run timestamp, or null to clear.
     */
    @Query("UPDATE routines SET nextRunAtEpochMs = :nextRunAtEpochMs WHERE id = :id")
    suspend fun updateNextRunAt(id: String, nextRunAtEpochMs: Long?)

    /**
     * Updates the last-run timestamp for a routine.
     *
     * @param id Routine identifier.
     * @param lastRunAtEpochMs Most recent run start timestamp, or null to clear.
     */
    @Query("UPDATE routines SET lastRunAtEpochMs = :lastRunAtEpochMs WHERE id = :id")
    suspend fun updateLastRunAt(id: String, lastRunAtEpochMs: Long?)

    /**
     * Observes run history for a single routine, newest first.
     *
     * @param routineId Owning routine id.
     * @param limit Maximum number of runs to return.
     * @return A [Flow] emitting the bounded run history on every change.
     */
    @Query(
        """
        SELECT * FROM routine_runs
        WHERE routineId = :routineId
        ORDER BY startedAtEpochMs DESC, id DESC
        LIMIT :limit
        """,
    )
    fun observeRuns(routineId: String, limit: Int): Flow<List<RoutineRunEntity>>

    /**
     * Observes the newest run records across all routines.
     *
     * @param limit Maximum number of runs to return.
     * @return A [Flow] emitting recent runs newest first.
     */
    @Query(
        """
        SELECT * FROM routine_runs
        ORDER BY startedAtEpochMs DESC, id DESC
        LIMIT :limit
        """,
    )
    fun observeRecentRuns(limit: Int): Flow<List<RoutineRunEntity>>

    /**
     * Inserts a routine run row.
     *
     * @param entity Run entity to insert.
     */
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertRun(entity: RoutineRunEntity)

    /**
     * Returns the most recent non-skipped run for [routineId], optionally
     * excluding [excludeRunId], or null when none exists.
     *
     * @param routineId Owning routine id.
     * @param excludeRunId Run id to ignore (for example the queued run being evaluated).
     */
    @Query(
        """
        SELECT * FROM routine_runs
        WHERE routineId = :routineId
          AND status != 'SKIPPED'
          AND (:excludeRunId IS NULL OR id != :excludeRunId)
        ORDER BY startedAtEpochMs DESC, id DESC
        LIMIT 1
        """,
    )
    suspend fun getLatestRun(routineId: String, excludeRunId: String?): RoutineRunEntity?

    /**
     * Counts non-skipped runs for [routineId] started at or after [sinceEpochMs],
     * optionally excluding [excludeRunId].
     *
     * @param routineId Owning routine id.
     * @param sinceEpochMs Inclusive lower bound on start timestamp.
     * @param excludeRunId Run id to ignore (for example the queued run being evaluated).
     */
    @Query(
        """
        SELECT COUNT(*) FROM routine_runs
        WHERE routineId = :routineId
          AND startedAtEpochMs >= :sinceEpochMs
          AND status != 'SKIPPED'
          AND (:excludeRunId IS NULL OR id != :excludeRunId)
        """,
    )
    suspend fun countRunsSince(
        routineId: String,
        sinceEpochMs: Long,
        excludeRunId: String?,
    ): Int

    /**
     * Deletes all run rows belonging to [routineId].
     *
     * @param routineId Owning routine id.
     */
    @Query("DELETE FROM routine_runs WHERE routineId = :routineId")
    suspend fun deleteRunsForRoutine(routineId: String)

    /**
     * Trims run history for [routineId] to the newest [keep] records.
     *
     * @param routineId Owning routine id.
     * @param keep Number of newest runs to retain.
     */
    @Query(
        """
        DELETE FROM routine_runs
        WHERE routineId = :routineId
          AND id NOT IN (
              SELECT id FROM routine_runs
              WHERE routineId = :routineId
              ORDER BY startedAtEpochMs DESC, id DESC
              LIMIT :keep
          )
        """,
    )
    suspend fun trimRuns(routineId: String, keep: Int)
}
