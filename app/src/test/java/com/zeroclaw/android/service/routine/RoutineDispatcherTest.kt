/*
 * Copyright 2026 Zero-Assist Community
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 */

package com.zeroclaw.android.service.routine

import com.zeroclaw.android.data.local.dao.FakeRoutineDao
import com.zeroclaw.android.data.local.entity.RoutineRunEntity
import com.zeroclaw.android.data.repository.RoutineRepository
import com.zeroclaw.android.routine.Routine
import com.zeroclaw.android.routine.RoutineAction
import com.zeroclaw.android.routine.RoutineConstraints
import com.zeroclaw.android.routine.RoutineRunStatus
import com.zeroclaw.android.routine.RoutineTrigger
import com.zeroclaw.android.routine.RoutineTriggerSource
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import java.time.Instant
import java.time.ZoneOffset

@DisplayName("RoutineDispatcher")
class RoutineDispatcherTest {
    private val now = Instant.parse("2026-01-05T06:00:00Z").toEpochMilli() // Monday 06:00 UTC

    @Test
    @DisplayName("refuses to enqueue when the master switch is off")
    fun `master switch off rejects`() = runTest {
        val dao = FakeRoutineDao()
        val repository = repository(dao)
        repository.saveRoutine(routine())
        val scheduler = FakeRoutineWorkScheduler()
        val dispatcher = dispatcher(repository, scheduler, enabled = false)

        val result = dispatcher.enqueue("routine-1", RoutineTriggerSource.MANUAL)

        assertTrue(result is RoutineDispatchResult.Rejected)
        assertEquals(RoutineDispatcher.MASTER_SWITCH_OFF_MESSAGE, (result as RoutineDispatchResult.Rejected).reason)
        assertTrue(dao.runs.value.isEmpty())
        assertTrue(scheduler.executions.isEmpty())
    }

    @Test
    @DisplayName("returns missing for unknown routine")
    fun `missing routine`() = runTest {
        val scheduler = FakeRoutineWorkScheduler()
        val dispatcher = dispatcher(repository(FakeRoutineDao()), scheduler, enabled = true)

        val result = dispatcher.enqueue("missing", RoutineTriggerSource.MANUAL)

        assertEquals(RoutineDispatchResult.RoutineMissing, result)
        assertTrue(scheduler.executions.isEmpty())
    }

    @Test
    @DisplayName("rejects disabled routine")
    fun `disabled routine rejects`() = runTest {
        val repository = repository(FakeRoutineDao())
        repository.saveRoutine(routine(enabled = false))
        val scheduler = FakeRoutineWorkScheduler()
        val dispatcher = dispatcher(repository, scheduler, enabled = true)

        val result = dispatcher.enqueue("routine-1", RoutineTriggerSource.MANUAL)

        assertTrue(result is RoutineDispatchResult.Rejected)
        assertEquals("Routine is disabled", (result as RoutineDispatchResult.Rejected).reason)
        assertTrue(scheduler.executions.isEmpty())
    }

    @Test
    @DisplayName("records queued run and schedules unique execution work")
    fun `accepted manual run`() = runTest {
        val dao = FakeRoutineDao()
        val repository = repository(dao)
        repository.saveRoutine(
            routine(
                trigger = RoutineTrigger.Charging(onConnect = true),
                constraints = RoutineConstraints(minIntervalMinutes = 5, maxRunsPerDay = 3, requireNetwork = false),
            ),
        )
        val scheduler = FakeRoutineWorkScheduler()
        val dispatcher = dispatcher(repository, scheduler, enabled = true)

        val result = dispatcher.enqueue(
            routineId = "routine-1",
            source = RoutineTriggerSource.MANUAL,
            payload = mapOf("package" to "com.whatsapp", "title" to "Secret title"),
        )

        val accepted = result as RoutineDispatchResult.Accepted
        assertEquals("run-1", accepted.run.id)
        assertEquals(RoutineRunStatus.QUEUED, accepted.run.status)
        assertEquals("package=com.whatsapp; title=[redacted]", accepted.run.triggerPayloadRedacted)
        assertEquals(listOf("run-1"), dao.runs.value.map { it.id })
        assertEquals(now, dao.lastUpdatedLastRun?.second)
        assertEquals(1, scheduler.executions.size)
        val request = scheduler.executions.single()
        assertEquals("routine-1", request.routineId)
        assertEquals("run-1", request.runId)
        assertEquals(RoutineTriggerSource.MANUAL, request.source)
        assertEquals("com.whatsapp", request.payload["package"])
        assertEquals(RoutineExecutionConstraints(requireNetwork = false, requireCharging = false), scheduler.executionConstraints.single())
        assertEquals("routine_exec_routine-1", RoutineWorkNames.execution("routine-1"))
        assertEquals("routine_time_routine-1", RoutineWorkNames.time("routine-1"))
    }

    @Test
    @DisplayName("suppresses duplicate enqueue while a run is active")
    fun `active run rejects duplicates`() = runTest {
        val dao = FakeRoutineDao()
        val repository = repository(dao)
        repository.saveRoutine(routine(trigger = RoutineTrigger.Charging(onConnect = true)))
        dao.runs.value =
            listOf(
                runEntity(id = "active", status = RoutineRunStatus.RUNNING, startedAt = now - 1_000L),
            )
        val scheduler = FakeRoutineWorkScheduler()
        val dispatcher = dispatcher(repository, scheduler, enabled = true)

        val result = dispatcher.enqueue("routine-1", RoutineTriggerSource.CHARGING)

        assertTrue(result is RoutineDispatchResult.Rejected)
        assertEquals(RoutineDispatcher.ACTIVE_RUN_MESSAGE, (result as RoutineDispatchResult.Rejected).reason)
        assertTrue(scheduler.executions.isEmpty())
    }

    @Test
    @DisplayName("suppresses triggers inside cooldown window")
    fun `cooldown rejects`() = runTest {
        val dao = FakeRoutineDao()
        val repository = repository(dao)
        repository.saveRoutine(
            routine(
                trigger = RoutineTrigger.Charging(onConnect = true),
                constraints = RoutineConstraints(minIntervalMinutes = 30, maxRunsPerDay = 5, requireNetwork = false),
            ),
        )
        dao.runs.value =
            listOf(
                runEntity(id = "previous", status = RoutineRunStatus.SUCCESS, startedAt = now - 10 * 60_000L),
            )
        val scheduler = FakeRoutineWorkScheduler()
        val dispatcher = dispatcher(repository, scheduler, enabled = true)

        val result = dispatcher.enqueue("routine-1", RoutineTriggerSource.CHARGING)

        assertTrue(result is RoutineDispatchResult.Rejected)
        assertEquals("Routine is in its cooldown window", (result as RoutineDispatchResult.Rejected).reason)
        assertTrue(scheduler.executions.isEmpty())
    }

    @Test
    @DisplayName("suppresses triggers after daily limit is reached")
    fun `daily limit rejects`() = runTest {
        val dao = FakeRoutineDao()
        val repository = repository(dao)
        repository.saveRoutine(
            routine(
                trigger = RoutineTrigger.Charging(onConnect = true),
                constraints = RoutineConstraints(minIntervalMinutes = 0, maxRunsPerDay = 2, requireNetwork = false),
            ),
        )
        dao.runs.value =
            listOf(
                runEntity(id = "first", status = RoutineRunStatus.SUCCESS, startedAt = now - 3 * 60 * 60_000L),
                runEntity(id = "second", status = RoutineRunStatus.SUCCESS, startedAt = now - 2 * 60 * 60_000L),
            )
        val scheduler = FakeRoutineWorkScheduler()
        val dispatcher = dispatcher(repository, scheduler, enabled = true)

        val result = dispatcher.enqueue("routine-1", RoutineTriggerSource.CHARGING)

        assertTrue(result is RoutineDispatchResult.Rejected)
        assertEquals("Daily run limit reached", (result as RoutineDispatchResult.Rejected).reason)
        assertTrue(scheduler.executions.isEmpty())
    }

    @Test
    @DisplayName("rejects triggers on inactive weekday or outside active hours")
    fun `schedule constraints reject`() = runTest {
        val repository = repository(FakeRoutineDao())
        repository.saveRoutine(
            routine(
                trigger = RoutineTrigger.Charging(onConnect = true),
                constraints =
                    RoutineConstraints(
                        activeDays = setOf(2, 3),
                        minIntervalMinutes = 0,
                        maxRunsPerDay = 5,
                        requireNetwork = false,
                    ),
            ),
        )
        val scheduler = FakeRoutineWorkScheduler()
        val dispatcher = dispatcher(repository, scheduler, enabled = true)

        val result = dispatcher.enqueue("routine-1", RoutineTriggerSource.CHARGING)

        assertTrue(result is RoutineDispatchResult.Rejected)
        assertEquals("Not an active weekday for this routine", (result as RoutineDispatchResult.Rejected).reason)
        assertTrue(scheduler.executions.isEmpty())
    }

    @Test
    @DisplayName("marks run failed and rejects when work scheduling fails")
    fun `scheduler failure marks run failed`() = runTest {
        val dao = FakeRoutineDao()
        val repository = repository(dao)
        repository.saveRoutine(routine(trigger = RoutineTrigger.Charging(onConnect = true)))
        val scheduler = FakeRoutineWorkScheduler().apply { failExecutionEnqueue = true }
        val dispatcher = dispatcher(repository, scheduler, enabled = true)

        val result = dispatcher.enqueue("routine-1", RoutineTriggerSource.MANUAL)

        assertTrue(result is RoutineDispatchResult.Rejected)
        val stored = dao.runs.value.single()
        assertEquals(RoutineRunStatus.FAILED, RoutineRunStatus.valueOf(stored.status))
        assertFalse(stored.errorMessage.isNullOrBlank())
    }

    private fun repository(dao: FakeRoutineDao): RoutineRepository =
        RoutineRepository(dao = dao, clock = { now }, zoneProvider = { ZoneOffset.UTC })

    private suspend fun dispatcher(
        repository: RoutineRepository,
        scheduler: FakeRoutineWorkScheduler,
        enabled: Boolean,
    ): RoutineDispatcher =
        RoutineDispatcher(
            repository = repository,
            settingsRepository = routineSettings(enabled),
            workScheduler = scheduler,
            clock = { now },
            zoneProvider = { ZoneOffset.UTC },
            idGenerator = { "run-1" },
            logger = {},
        )

    private fun routine(
        id: String = "routine-1",
        enabled: Boolean = true,
        trigger: RoutineTrigger = RoutineTrigger.Charging(onConnect = true),
        constraints: RoutineConstraints =
            RoutineConstraints(
                minIntervalMinutes = 5,
                maxRunsPerDay = 3,
                requireNetwork = false,
            ),
    ): Routine =
        Routine(
            id = id,
            name = "Morning Briefing",
            enabled = enabled,
            trigger = trigger,
            constraints = constraints,
            action = RoutineAction.AgentPrompt(promptTemplate = "Summarize today"),
            createdAtEpochMs = 100L,
            updatedAtEpochMs = 200L,
        )

    private fun runEntity(
        id: String,
        status: RoutineRunStatus,
        startedAt: Long,
    ): RoutineRunEntity =
        RoutineRunEntity(
            id = id,
            routineId = "routine-1",
            triggerType = "CHARGING",
            status = status.name,
            startedAtEpochMs = startedAt,
        )
}
