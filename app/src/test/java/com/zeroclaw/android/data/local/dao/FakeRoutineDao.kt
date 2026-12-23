/*
 * Copyright 2026 Zero-Assist Community
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 */

package com.zeroclaw.android.data.local.dao

import com.zeroclaw.android.data.local.entity.RoutineEntity
import com.zeroclaw.android.data.local.entity.RoutineRunEntity
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map

/**
 * In-memory [RoutineDao] test double mirroring the SQL ordering and limits.
 */
class FakeRoutineDao : RoutineDao {
    val routines = MutableStateFlow<List<RoutineEntity>>(emptyList())
    val runs = MutableStateFlow<List<RoutineRunEntity>>(emptyList())

    var lastObservedRunsLimit: Int? = null
        private set
    var lastObservedRecentRunsLimit: Int? = null
        private set
    var lastTrimKeep: Int? = null
        private set
    var lastUpdatedNextRun: Pair<String, Long?>? = null
        private set
    var lastUpdatedLastRun: Pair<String, Long?>? = null
        private set
    val deletedRoutineIds = mutableListOf<String>()
    val deletedRunRoutineIds = mutableListOf<String>()

    override fun observeAll(): Flow<List<RoutineEntity>> = routines

    override fun observeEnabled(): Flow<List<RoutineEntity>> =
        routines.map { entities -> entities.filter { it.enabled } }

    override suspend fun getById(id: String): RoutineEntity? =
        routines.value.firstOrNull { it.id == id }

    override suspend fun getEnabled(): List<RoutineEntity> =
        routines.value.filter { it.enabled }.sortedByDescending { it.updatedAtEpochMs }

    override suspend fun getNextRunAt(id: String): Long? =
        routines.value.firstOrNull { it.id == id }?.nextRunAtEpochMs

    override suspend fun insert(entity: RoutineEntity) {
        routines.value = routines.value.filterNot { it.id == entity.id } + entity
    }

    override suspend fun update(entity: RoutineEntity) {
        routines.value = routines.value.map { if (it.id == entity.id) entity else it }
    }

    override suspend fun delete(id: String) {
        deletedRoutineIds += id
        routines.value = routines.value.filterNot { it.id == id }
    }

    override suspend fun updateNextRunAt(id: String, nextRunAtEpochMs: Long?) {
        lastUpdatedNextRun = id to nextRunAtEpochMs
        routines.value =
            routines.value.map { entity ->
                if (entity.id == id) entity.copy(nextRunAtEpochMs = nextRunAtEpochMs) else entity
            }
    }

    override suspend fun updateLastRunAt(id: String, lastRunAtEpochMs: Long?) {
        lastUpdatedLastRun = id to lastRunAtEpochMs
        routines.value =
            routines.value.map { entity ->
                if (entity.id == id) entity.copy(lastRunAtEpochMs = lastRunAtEpochMs) else entity
            }
    }

    override fun observeRuns(routineId: String, limit: Int): Flow<List<RoutineRunEntity>> {
        lastObservedRunsLimit = limit
        return runs.map { entities ->
            entities
                .filter { it.routineId == routineId }
                .sortedNewestFirst()
                .take(limit)
        }
    }

    override fun observeRecentRuns(limit: Int): Flow<List<RoutineRunEntity>> {
        lastObservedRecentRunsLimit = limit
        return runs.map { entities -> entities.sortedNewestFirst().take(limit) }
    }

    override suspend fun insertRun(entity: RoutineRunEntity) {
        runs.value = runs.value.filterNot { it.id == entity.id } + entity
    }

    override suspend fun getLatestRun(routineId: String, excludeRunId: String?): RoutineRunEntity? =
        runs.value
            .filter {
                it.routineId == routineId &&
                    it.status != "SKIPPED" &&
                    it.id != excludeRunId
            }
            .sortedNewestFirst()
            .firstOrNull()

    override suspend fun countRunsSince(
        routineId: String,
        sinceEpochMs: Long,
        excludeRunId: String?,
    ): Int =
        runs.value.count {
            it.routineId == routineId &&
                it.startedAtEpochMs >= sinceEpochMs &&
                it.status != "SKIPPED" &&
                it.id != excludeRunId
        }

    override suspend fun deleteRunsForRoutine(routineId: String) {
        deletedRunRoutineIds += routineId
        runs.value = runs.value.filterNot { it.routineId == routineId }
    }

    override suspend fun trimRuns(routineId: String, keep: Int) {
        lastTrimKeep = keep
        val keptIds =
            runs.value
                .filter { it.routineId == routineId }
                .sortedNewestFirst()
                .take(keep)
                .map { it.id }
                .toSet()
        runs.value =
            runs.value.filterNot { it.routineId == routineId && it.id !in keptIds }
    }

    private fun List<RoutineRunEntity>.sortedNewestFirst(): List<RoutineRunEntity> =
        sortedWith(
            compareByDescending<RoutineRunEntity> { it.startedAtEpochMs }
                .thenByDescending { it.id },
        )
}
