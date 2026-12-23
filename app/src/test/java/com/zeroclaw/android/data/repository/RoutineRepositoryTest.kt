/*
 * Copyright 2026 Zero-Assist Community
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 */

package com.zeroclaw.android.data.repository

import com.zeroclaw.android.data.local.dao.FakeRoutineDao
import com.zeroclaw.android.data.local.entity.RoutineEntity
import com.zeroclaw.android.data.local.entity.RoutineRunEntity
import com.zeroclaw.android.routine.Routine
import com.zeroclaw.android.routine.RoutineAction
import com.zeroclaw.android.routine.RoutineConstraints
import com.zeroclaw.android.routine.RoutineJson
import com.zeroclaw.android.routine.RoutineRun
import com.zeroclaw.android.routine.RoutineRunStatus
import com.zeroclaw.android.routine.RoutineTrigger
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import java.time.Instant
import java.time.ZoneOffset

@DisplayName("RoutineRepository")
class RoutineRepositoryTest {
    private val zone = ZoneOffset.UTC
    private val now = Instant.parse("2026-01-05T06:00:00Z").toEpochMilli()

    @Test
    @DisplayName("save computes next run for enabled time routines")
    fun `save computes next run for enabled time routines`() = runTest {
        val dao = FakeRoutineDao()
        val repository = repository(dao)
        val routine = routine()

        repository.saveRoutine(routine)

        val stored = dao.routines.value.single()
        assertEquals(
            Instant.parse("2026-01-05T08:00:00Z").toEpochMilli(),
            stored.nextRunAtEpochMs,
        )
        assertEquals(RoutineJson.encodeTrigger(routine.trigger), stored.triggerJson)
        assertEquals(RoutineJson.encodeConstraints(routine.constraints), stored.constraintsJson)
        assertEquals(RoutineJson.encodeAction(routine.action), stored.actionJson)
        assertEquals(100L, stored.createdAtEpochMs)
        assertEquals(200L, stored.updatedAtEpochMs)
        assertEquals(routine, repository.getRoutine(routine.id))
    }

    @Test
    @DisplayName("disabled routines clear next run")
    fun `disabled routines clear next run`() = runTest {
        val dao = FakeRoutineDao()
        val repository = repository(dao)

        repository.saveRoutine(routine(enabled = false))

        assertNull(dao.routines.value.single().nextRunAtEpochMs)
    }

    @Test
    @DisplayName("enabled non-time triggers have no scheduled next run")
    fun `enabled charging trigger has no next run`() = runTest {
        val dao = FakeRoutineDao()
        val repository = repository(dao)

        repository.saveRoutine(routine(trigger = RoutineTrigger.Charging(onConnect = true)))

        assertNull(dao.routines.value.single().nextRunAtEpochMs)
    }

    @Test
    @DisplayName("updates preserve creation timestamp and last run metadata")
    fun `updates preserve creation timestamp and last run metadata`() = runTest {
        val dao = FakeRoutineDao()
        dao.routines.value =
            listOf(
                RoutineEntity(
                    id = "routine-1",
                    name = "Old",
                    enabled = false,
                    triggerJson = RoutineJson.encodeTrigger(
                        RoutineTrigger.Time(minuteOfDay = 60),
                    ),
                    constraintsJson = RoutineJson.encodeConstraints(RoutineConstraints()),
                    actionJson = RoutineJson.encodeAction(
                        RoutineAction.AgentPrompt(promptTemplate = "Old prompt"),
                    ),
                    createdAtEpochMs = 50L,
                    updatedAtEpochMs = 60L,
                    nextRunAtEpochMs = null,
                    lastRunAtEpochMs = 500L,
                ),
            )
        val repository = repository(dao)

        repository.saveRoutine(routine(createdAtEpochMs = 999L, updatedAtEpochMs = 1234L))

        val stored = dao.routines.value.single()
        assertEquals(50L, stored.createdAtEpochMs)
        assertEquals(1234L, stored.updatedAtEpochMs)
        assertEquals(500L, stored.lastRunAtEpochMs)
    }

    @Test
    @DisplayName("observes valid routines and skips malformed rows")
    fun `observes valid routines and skips malformed rows`() = runTest {
        val dao = FakeRoutineDao()
        val repository = repository(dao)
        val valid = routineEntity()
        val malformed = malformedEntity(id = "broken", triggerJson = "not-json")
        dao.routines.value = listOf(valid, malformed)

        val routines = repository.routines.first()

        assertEquals(listOf("routine-1"), routines.map { it.id })
        assertNull(repository.getRoutine("broken"))
    }

    @Test
    @DisplayName("deletes routine together with its run history")
    fun `deletes routine together with its run history`() = runTest {
        val dao = FakeRoutineDao()
        val repository = repository(dao)
        repository.saveRoutine(routine())
        repository.recordRun(run("run-1"))
        repository.recordRun(run("run-2", startedAtEpochMs = 300L))

        repository.deleteRoutine("routine-1")

        assertTrue(dao.routines.value.isEmpty())
        assertTrue(dao.runs.value.isEmpty())
        assertEquals(listOf("routine-1"), dao.deletedRunRoutineIds)
        assertEquals(listOf("routine-1"), dao.deletedRoutineIds)
    }

    @Test
    @DisplayName("maps unknown stored run status to failed")
    fun `maps unknown run status to failed`() = runTest {
        val dao = FakeRoutineDao()
        val repository = repository(dao)
        dao.runs.value =
            listOf(
                RoutineRunEntity(
                    id = "run-1",
                    routineId = "routine-1",
                    triggerType = "MANUAL",
                    status = "BOGUS",
                    startedAtEpochMs = 10L,
                ),
            )

        val runs = repository.observeRuns("routine-1").first()

        assertEquals(RoutineRunStatus.FAILED, runs.single().status)
    }

    @Test
    @DisplayName("record run inserts entity and trims history to limit")
    fun `record run inserts entity and trims history to limit`() = runTest {
        val dao = FakeRoutineDao()
        val repository = repository(dao)

        repository.recordRun(run("run-1"))

        assertEquals(RoutineRepository.DEFAULT_RUN_HISTORY_LIMIT, dao.lastTrimKeep)
        assertEquals(listOf("run-1"), dao.runs.value.map { it.id })
    }

    @Test
    @DisplayName("run observation limits coerce to at least one")
    fun `run observation limits coerce to at least one`() = runTest {
        val dao = FakeRoutineDao()
        val repository = repository(dao)

        repository.observeRuns("routine-1", limit = 0).first()
        repository.observeRecentRuns(limit = 0).first()

        assertEquals(1, dao.lastObservedRunsLimit)
        assertEquals(1, dao.lastObservedRecentRunsLimit)
    }

    @Test
    @DisplayName("forwards next-run updates and filters enabled routines")
    fun `forwards next run updates and filters enabled routines`() = runTest {
        val dao = FakeRoutineDao()
        val repository = repository(dao)
        dao.routines.value =
            listOf(
                routineEntity(id = "enabled", enabled = true),
                routineEntity(id = "disabled", enabled = false),
            )

        repository.updateNextRunAt("enabled", 777L)

        assertEquals("enabled" to 777L, dao.lastUpdatedNextRun)
        assertEquals(listOf("enabled"), repository.enabledRoutines.first().map { it.id })
    }

    private fun repository(dao: FakeRoutineDao): RoutineRepository =
        RoutineRepository(
            dao = dao,
            clock = { now },
            zoneProvider = { zone },
        )

    private fun routine(
        id: String = "routine-1",
        enabled: Boolean = true,
        trigger: RoutineTrigger = RoutineTrigger.Time(minuteOfDay = 8 * 60),
        createdAtEpochMs: Long = 100L,
        updatedAtEpochMs: Long = 200L,
    ): Routine =
        Routine(
            id = id,
            name = "Morning Briefing",
            enabled = enabled,
            trigger = trigger,
            constraints =
                RoutineConstraints(
                    minIntervalMinutes = 15,
                    maxRunsPerDay = 3,
                ),
            action = RoutineAction.AgentPrompt(promptTemplate = "Summarize today"),
            createdAtEpochMs = createdAtEpochMs,
            updatedAtEpochMs = updatedAtEpochMs,
        )

    private fun routineEntity(
        id: String = "routine-1",
        enabled: Boolean = true,
    ): RoutineEntity =
        RoutineEntity(
            id = id,
            name = "Morning Briefing",
            enabled = enabled,
            triggerJson = RoutineJson.encodeTrigger(
                RoutineTrigger.Time(minuteOfDay = 8 * 60),
            ),
            constraintsJson = RoutineJson.encodeConstraints(RoutineConstraints()),
            actionJson = RoutineJson.encodeAction(
                RoutineAction.AgentPrompt(promptTemplate = "Summarize today"),
            ),
            createdAtEpochMs = 100L,
            updatedAtEpochMs = 200L,
        )

    private fun malformedEntity(
        id: String,
        triggerJson: String,
    ): RoutineEntity =
        RoutineEntity(
            id = id,
            name = "Broken",
            enabled = true,
            triggerJson = triggerJson,
            constraintsJson = RoutineJson.encodeConstraints(RoutineConstraints()),
            actionJson = RoutineJson.encodeAction(
                RoutineAction.AgentPrompt(promptTemplate = "Prompt"),
            ),
            createdAtEpochMs = 100L,
            updatedAtEpochMs = 200L,
        )

    private fun run(
        id: String,
        startedAtEpochMs: Long = 100L,
    ): RoutineRun =
        RoutineRun(
            id = id,
            routineId = "routine-1",
            triggerType = "MANUAL",
            status = RoutineRunStatus.QUEUED,
            startedAtEpochMs = startedAtEpochMs,
            triggerPayloadRedacted = "manual",
        )
}
