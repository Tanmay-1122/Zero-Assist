/*
 * Copyright 2026 Zero-Assist Community
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 */

package com.zeroclaw.android.service.routine

import com.zeroclaw.android.data.local.dao.FakeRoutineDao
import com.zeroclaw.android.data.repository.RoutineRepository
import com.zeroclaw.android.routine.Routine
import com.zeroclaw.android.routine.RoutineAction
import com.zeroclaw.android.routine.RoutineConstraints
import com.zeroclaw.android.routine.RoutineTrigger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import java.time.Instant
import java.time.ZoneOffset

@DisplayName("RoutineTimeScheduler and RoutineTriggerCoordinator")
class RoutineTriggerCoordinatorTest {
    private val now = Instant.parse("2026-01-05T06:00:00Z").toEpochMilli() // Monday 06:00 UTC
    private val todayAtEight = Instant.parse("2026-01-05T08:00:00Z").toEpochMilli()

    @Test
    @DisplayName("arms next occurrence, persists nextRunAt, and replaces unique work")
    fun `arm schedules next occurrence`() = runTest {
        val dao = FakeRoutineDao()
        val repository = repository(dao)
        val routine = routine(trigger = RoutineTrigger.Time(minuteOfDay = 8 * 60, daysOfWeek = setOf(1)))
        repository.saveRoutine(routine)
        val scheduler = FakeRoutineWorkScheduler()
        val settings = routineSettings(true)
        val timeScheduler = timeScheduler(repository, settings, scheduler)

        val next = timeScheduler.arm(routine)

        assertEquals(todayAtEight, next)
        assertEquals(todayAtEight, scheduler.timeRequests.single().runAtEpochMs)
        assertEquals(todayAtEight, repository.getNextRunAt("routine-1"))

        val next2 = timeScheduler.arm(routine, afterEpochMs = todayAtEight + 1_000L)

        assertEquals(Instant.parse("2026-01-12T08:00:00Z").toEpochMilli(), next2)
        assertEquals(1, scheduler.timeRequests.size)
        assertEquals(next2, repository.getNextRunAt("routine-1"))
    }

    @Test
    @DisplayName("disarms when master switch is off")
    fun `arm with master switch off disarms`() = runTest {
        val dao = FakeRoutineDao()
        val repository = repository(dao)
        val routine = routine(trigger = RoutineTrigger.Time(minuteOfDay = 8 * 60))
        repository.saveRoutine(routine)
        val scheduler = FakeRoutineWorkScheduler()
        val settings = routineSettings(false)
        val timeScheduler = timeScheduler(repository, settings, scheduler)

        val next = timeScheduler.arm(routine)

        assertNull(next)
        assertEquals(listOf("routine-1"), scheduler.cancelledTimeIds)
        assertNull(repository.getNextRunAt("routine-1"))
    }

    @Test
    @DisplayName("does not schedule disabled or non-time routines")
    fun `arm ignores disabled and non-time routines`() = runTest {
        val dao = FakeRoutineDao()
        val repository = repository(dao)
        val disabled = routine(trigger = RoutineTrigger.Time(minuteOfDay = 8 * 60)).copy(enabled = false)
        val charging = routine(trigger = RoutineTrigger.Charging(onConnect = true))
        repository.saveRoutine(disabled)
        repository.saveRoutine(charging)
        val scheduler = FakeRoutineWorkScheduler()
        val settings = routineSettings(true)
        val timeScheduler = timeScheduler(repository, settings, scheduler)

        assertNull(timeScheduler.arm(disabled))
        assertNull(timeScheduler.arm(charging))

        assertTrue(scheduler.timeRequests.isEmpty())
        assertNull(repository.getNextRunAt(disabled.id))
        assertNull(repository.getNextRunAt(charging.id))
    }

    @Test
    @DisplayName("rearmAll schedules enabled time routines and clears disabled ones")
    fun `rearmAll reconciles enabled time routines`() = runTest {
        val dao = FakeRoutineDao()
        val repository = repository(dao)
        val enabled = routine(id = "time-1", trigger = RoutineTrigger.Time(minuteOfDay = 8 * 60))
        val disabled = routine(id = "disabled", trigger = RoutineTrigger.Time(minuteOfDay = 9 * 60)).copy(enabled = false)
        val charging = routine(id = "charging", trigger = RoutineTrigger.Charging(onConnect = true))
        repository.saveRoutine(enabled)
        repository.saveRoutine(disabled)
        repository.saveRoutine(charging)
        val scheduler = FakeRoutineWorkScheduler()
        val settings = routineSettings(true)
        val coordinator = coordinator(repository, settings, scheduler, zoneProvider = { ZoneOffset.UTC })

        coordinator.rearmAll()

        assertEquals(listOf("time-1"), scheduler.timeRequests.map { it.routineId })
        assertEquals(todayAtEight, scheduler.timeRequests.single().runAtEpochMs)
        assertEquals(todayAtEight, repository.getNextRunAt("time-1"))
        assertNull(repository.getNextRunAt("disabled"))
        assertNull(repository.getNextRunAt("charging"))
    }

    @Test
    @DisplayName("master switch off cancels armed time work and clears next run")
    fun `rearmAll with master switch off cancels`() = runTest {
        val dao = FakeRoutineDao()
        val repository = repository(dao)
        val routine = routine(trigger = RoutineTrigger.Time(minuteOfDay = 8 * 60))
        repository.saveRoutine(routine)
        val scheduler = FakeRoutineWorkScheduler()
        val settings = routineSettings(true)
        coordinator(repository, settings, scheduler, zoneProvider = { ZoneOffset.UTC }).rearmAll()
        assertEquals(1, scheduler.timeRequests.size)

        val offSettings = routineSettings(false)
        coordinator(repository, offSettings, scheduler, zoneProvider = { ZoneOffset.UTC }).rearmAll()

        assertTrue(scheduler.timeRequests.isEmpty())
        assertTrue(scheduler.cancelledTimeIds.contains("routine-1"))
        assertNull(repository.getNextRunAt("routine-1"))
    }

    @Test
    @DisplayName("timezone change recomputes next occurrence epoch")
    fun `rearmAll respects timezone provider`() = runTest {
        val dao = FakeRoutineDao()
        val repository = routineRepositoryWithZone(dao, ZoneOffset.UTC)
        val routine = routine(trigger = RoutineTrigger.Time(minuteOfDay = 8 * 60))
        repository.saveRoutine(routine)
        val scheduler = FakeRoutineWorkScheduler()
        val settings = routineSettings(true)
        var zone = ZoneOffset.UTC
        val timeScheduler =
            RoutineTimeScheduler(
                repository = repository,
                settingsRepository = settings,
                workScheduler = scheduler,
                clock = { now },
                zoneProvider = { zone },
            )
        val coordinator =
            RoutineTriggerCoordinator(
                repository = repository,
                settingsRepository = settings,
                timeScheduler = timeScheduler,
                appOpenEnqueuer = noOpAppOpenEnqueuer(),
                clock = { now },
                zoneProvider = { zone },
            )

        coordinator.rearmAll()
        val utcNext = scheduler.timeRequests.single().runAtEpochMs

        zone = ZoneOffset.ofHours(2)
        coordinator.rearmAll()
        val shiftedNext = scheduler.timeRequests.single().runAtEpochMs

        assertEquals(todayAtEight, utcNext)
        assertEquals(Instant.parse("2026-01-06T06:00:00Z").toEpochMilli(), shiftedNext)
    }

    @Test
    @DisplayName("start observes routine creation and schedules time work")
    fun `start observes routine flow`() = runTest {
        val dao = FakeRoutineDao()
        val repository = repository(dao)
        val scheduler = FakeRoutineWorkScheduler()
        val settings = routineSettings(true)
        val coordinator = coordinator(repository, settings, scheduler, zoneProvider = { ZoneOffset.UTC })
        val scope = CoroutineScope(UnconfinedTestDispatcher(testScheduler))
        try {
            coordinator.start(scope)
            advanceUntilIdle()
            assertTrue(scheduler.timeRequests.isEmpty())

            repository.saveRoutine(routine(trigger = RoutineTrigger.Time(minuteOfDay = 8 * 60)))
            advanceUntilIdle()

            assertEquals(listOf("routine-1"), scheduler.timeRequests.map { it.routineId })
            assertEquals(todayAtEight, repository.getNextRunAt("routine-1"))
        } finally {
            scope.cancel()
        }
    }

    private fun repository(dao: FakeRoutineDao): RoutineRepository =
        RoutineRepository(dao = dao, clock = { now }, zoneProvider = { ZoneOffset.UTC })

    private fun routineRepositoryWithZone(
        dao: FakeRoutineDao,
        zone: ZoneOffset,
    ): RoutineRepository =
        RoutineRepository(dao = dao, clock = { now }, zoneProvider = { zone })

    private fun timeScheduler(
        repository: RoutineRepository,
        settings: com.zeroclaw.android.ui.screen.settings.TestSettingsRepository,
        scheduler: FakeRoutineWorkScheduler,
    ): RoutineTimeScheduler =
        RoutineTimeScheduler(
            repository = repository,
            settingsRepository = settings,
            workScheduler = scheduler,
            clock = { now },
            zoneProvider = { ZoneOffset.UTC },
        )

    private fun coordinator(
        repository: RoutineRepository,
        settings: com.zeroclaw.android.ui.screen.settings.TestSettingsRepository,
        scheduler: FakeRoutineWorkScheduler,
        zoneProvider: () -> ZoneOffset,
    ): RoutineTriggerCoordinator =
        RoutineTriggerCoordinator(
            repository = repository,
            settingsRepository = settings,
            timeScheduler =
                RoutineTimeScheduler(
                    repository = repository,
                    settingsRepository = settings,
                    workScheduler = scheduler,
                    clock = { now },
                    zoneProvider = zoneProvider,
                ),
            appOpenEnqueuer = noOpAppOpenEnqueuer(),
            clock = { now },
            zoneProvider = zoneProvider,
        )

    private fun noOpAppOpenEnqueuer(): RoutineAppOpenEnqueuer =
        RoutineAppOpenEnqueuer { _, _ -> RoutineDispatchResult.Rejected("not configured") }

    private fun routine(
        id: String = "routine-1",
        trigger: RoutineTrigger,
    ): Routine =
        Routine(
            id = id,
            name = "Morning Briefing",
            enabled = true,
            trigger = trigger,
            constraints = RoutineConstraints(requireNetwork = false),
            action = RoutineAction.AgentPrompt(promptTemplate = "Summarize today"),
            createdAtEpochMs = 100L,
            updatedAtEpochMs = 200L,
        )
}
