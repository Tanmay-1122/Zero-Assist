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
import com.zeroclaw.android.routine.RoutineRun
import com.zeroclaw.android.routine.RoutineRunStatus
import com.zeroclaw.android.routine.RoutineTrigger
import com.zeroclaw.android.routine.RoutineTriggerSource
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import java.time.Instant
import java.time.ZoneOffset

@DisplayName("RoutineRunner")
class RoutineRunnerTest {
    private val now = Instant.parse("2026-01-05T06:00:00Z").toEpochMilli()

    @Test
    @DisplayName("executes action, records success, and notifies")
    fun `success records result and notifies`() = runTest {
        val dao = FakeRoutineDao()
        val repository = repository(dao)
        repository.saveRoutine(routine(trigger = RoutineTrigger.Charging(onConnect = true)))
        val notifier = RecordingNotifier()
        val executed = mutableListOf<RoutineActionContext>()
        val runner =
            runner(
                repository = repository,
                actionExecutor = { context ->
                    executed += context
                    RoutineActionResult.Success("  Morning summary  ")
                },
                notifier = notifier,
            )

        val result =
            runner.run(request(source = RoutineTriggerSource.MANUAL, payload = mapOf("package" to "com.app", "title" to "raw")))

        assertEquals(RoutineRunStatus.SUCCESS, result.status)
        assertEquals("Morning summary", result.resultSummary)
        assertEquals(0L, result.durationMs)
        assertEquals(now, dao.routines.value.single().lastRunAtEpochMs)
        assertEquals("package=com.app; title=[redacted]", result.triggerPayloadRedacted)
        assertEquals(1, executed.size)
        assertEquals("com.app", executed.single().payload["package"])
        assertEquals(result.routineId, notifier.notified.single().routineId)
        val stored = dao.runs.value.single()
        assertEquals("SUCCESS", stored.status)
        assertEquals("Morning summary", stored.resultSummary)
    }

    @Test
    @DisplayName("records failed run when action fails")
    fun `failure records error and notifies`() = runTest {
        val dao = FakeRoutineDao()
        val repository = repository(dao)
        repository.saveRoutine(routine(trigger = RoutineTrigger.Charging(onConnect = true)))
        val notifier = RecordingNotifier()
        val runner =
            runner(
                repository = repository,
                actionExecutor = { RoutineActionResult.Failure("Provider rejected request") },
                notifier = notifier,
            )

        val result = runner.run(request())

        assertEquals(RoutineRunStatus.FAILED, result.status)
        assertEquals("Provider rejected request", result.errorMessage)
        assertNull(result.resultSummary)
        assertEquals(RoutineRunStatus.FAILED, notifier.notified.single().status)
        assertEquals("Provider rejected request", dao.runs.value.single().errorMessage)
    }

    @Test
    @DisplayName("catches unexpected executor exceptions as failures")
    fun `executor exception becomes failure`() = runTest {
        val repository = repository(FakeRoutineDao())
        repository.saveRoutine(routine(trigger = RoutineTrigger.Charging(onConnect = true)))
        val runner =
            runner(
                repository = repository,
                actionExecutor = { error("boom") },
            )

        val result = runner.run(request())

        assertEquals(RoutineRunStatus.FAILED, result.status)
        assertEquals("boom", result.errorMessage)
    }

    @Test
    @DisplayName("truncates long stored results safely")
    fun `long result truncated`() = runTest {
        val repository = repository(FakeRoutineDao())
        repository.saveRoutine(routine(trigger = RoutineTrigger.Charging(onConnect = true)))
        val longText = "x".repeat(RoutineResultFormatter.MAX_STORED_RESULT_CHARS + 250)
        val runner = runner(repository, { RoutineActionResult.Success(longText) })

        val result = runner.run(request())

        assertEquals(RoutineRunStatus.SUCCESS, result.status)
        assertEquals(
            RoutineResultFormatter.MAX_STORED_RESULT_CHARS,
            result.resultSummary?.length,
        )
        assertTrue(result.resultSummary.orEmpty().endsWith("..."))
    }

    @Test
    @DisplayName("skips when constraints fail and does not execute action")
    fun `constraint violation skips`() = runTest {
        val dao = FakeRoutineDao()
        val repository = repository(dao)
        repository.saveRoutine(
            routine(
                trigger = RoutineTrigger.Charging(onConnect = true),
                constraints = RoutineConstraints(requireCharging = true, requireNetwork = false),
            ),
        )
        var called = false
        val notifier = RecordingNotifier()
        val runner =
            runner(
                repository = repository,
                actionExecutor = {
                    called = true
                    RoutineActionResult.Success("never")
                },
                notifier = notifier,
                deviceState = { RoutineDeviceState(isCharging = false, isNetworkAvailable = true) },
            )

        val result = runner.run(request(source = RoutineTriggerSource.CHARGING))

        assertEquals(RoutineRunStatus.SKIPPED, result.status)
        assertTrue(result.errorMessage.orEmpty().contains("Device must be charging"))
        assertEquals(false, called)
        assertTrue(notifier.notified.isEmpty())
        assertNull(dao.routines.value.single().lastRunAtEpochMs)
    }

    @Test
    @DisplayName("skips when master switch is off")
    fun `master switch off skips`() = runTest {
        val dao = FakeRoutineDao()
        val repository = repository(dao)
        repository.saveRoutine(routine(trigger = RoutineTrigger.Charging(onConnect = true)))
        var called = false
        val runner =
            runner(
                repository = repository,
                actionExecutor = {
                    called = true
                    RoutineActionResult.Success("never")
                },
                enabled = false,
            )

        val result = runner.run(request())

        assertEquals(RoutineRunStatus.SKIPPED, result.status)
        assertEquals("Proactive routines are disabled", result.errorMessage)
        assertEquals(false, called)
    }

    @Test
    @DisplayName("records failed run when routine no longer exists")
    fun `missing routine fails`() = runTest {
        val dao = FakeRoutineDao()
        val repository = repository(dao)
        val runner = runner(repository, { RoutineActionResult.Success("ok") })

        val result = runner.run(request())

        assertEquals(RoutineRunStatus.FAILED, result.status)
        assertEquals("Routine not found", result.errorMessage)
        assertEquals(1, dao.runs.value.size)
    }

    @Test
    @DisplayName("re-arms next occurrence after a time routine finishes")
    fun `time routine reschedules next occurrence`() = runTest {
        val dao = FakeRoutineDao()
        val repository = repository(dao)
        repository.saveRoutine(routine(trigger = RoutineTrigger.Time(minuteOfDay = 8 * 60)))
        val scheduler = FakeRoutineWorkScheduler()
        val runner =
            runner(
                repository = repository,
                actionExecutor = { RoutineActionResult.Success("done") },
                workScheduler = scheduler,
            )

        val result = runner.run(request(source = RoutineTriggerSource.TIME))

        assertEquals(RoutineRunStatus.SUCCESS, result.status)
        val expectedNext = Instant.parse("2026-01-05T08:00:00Z").toEpochMilli()
        val scheduled = scheduler.timeRequests.single()
        assertEquals("routine-1", scheduled.routineId)
        assertEquals(expectedNext, scheduled.runAtEpochMs)
        assertEquals(expectedNext, repository.getNextRunAt("routine-1"))
    }

    @Test
    @DisplayName("reschedules a time routine skipped for constraints to next occurrence")
    fun `skipped time routine reschedules`() = runTest {
        val dao = FakeRoutineDao()
        val repository = repository(dao)
        repository.saveRoutine(
            routine(
                trigger = RoutineTrigger.Time(minuteOfDay = 8 * 60),
                constraints = RoutineConstraints(requireNetwork = true),
            ),
        )
        val scheduler = FakeRoutineWorkScheduler()
        val runner =
            runner(
                repository = repository,
                actionExecutor = { RoutineActionResult.Success("never") },
                workScheduler = scheduler,
                deviceState = { RoutineDeviceState(isCharging = false, isNetworkAvailable = false) },
            )

        val result = runner.run(request(source = RoutineTriggerSource.TIME))

        assertEquals(RoutineRunStatus.SKIPPED, result.status)
        val expectedNext = Instant.parse("2026-01-05T08:00:00Z").toEpochMilli()
        assertEquals(expectedNext, scheduler.timeRequests.single().runAtEpochMs)
        assertEquals(expectedNext, repository.getNextRunAt("routine-1"))
    }

    private fun repository(dao: FakeRoutineDao): RoutineRepository =
        RoutineRepository(dao = dao, clock = { now }, zoneProvider = { ZoneOffset.UTC })

    private suspend fun runner(
        repository: RoutineRepository,
        actionExecutor: RoutineActionExecutor,
        notifier: RoutineResultNotifier? = null,
        deviceState: () -> RoutineDeviceState = { RoutineDeviceState(isCharging = true, isNetworkAvailable = true) },
        workScheduler: FakeRoutineWorkScheduler? = null,
        enabled: Boolean = true,
        settingsRepository: com.zeroclaw.android.ui.screen.settings.TestSettingsRepository? = null,
    ): RoutineRunner {
        val settings = settingsRepository ?: routineSettings(enabled)
        val timeScheduler =
            workScheduler?.let { scheduler ->
                RoutineTimeScheduler(
                    repository = repository,
                    settingsRepository = settings,
                    workScheduler = scheduler,
                    clock = { now },
                    zoneProvider = { ZoneOffset.UTC },
                )
            }
        return RoutineRunner(
            repository = repository,
            settingsRepository = settings,
            actionExecutor = actionExecutor,
            notifier = notifier,
            deviceStateProvider = deviceState,
            timeScheduler = timeScheduler,
            clock = { now },
            zoneProvider = { ZoneOffset.UTC },
            logger = {},
        )
    }

    private fun routine(
        trigger: RoutineTrigger,
        constraints: RoutineConstraints = RoutineConstraints(requireNetwork = false),
    ): Routine =
        Routine(
            id = "routine-1",
            name = "Morning Briefing",
            enabled = true,
            trigger = trigger,
            constraints = constraints,
            action = RoutineAction.AgentPrompt(promptTemplate = "Summarize today"),
            createdAtEpochMs = 100L,
            updatedAtEpochMs = 200L,
        )

    private fun request(
        source: RoutineTriggerSource = RoutineTriggerSource.MANUAL,
        payload: Map<String, String> = emptyMap(),
    ): RoutineExecutionRequest =
        RoutineExecutionRequest(
            routineId = "routine-1",
            runId = "run-1",
            source = source,
            payload = payload,
        )

    private class RecordingNotifier : RoutineResultNotifier {
        val notified = mutableListOf<RoutineRun>()

        override suspend fun notifyResult(
            routine: Routine,
            run: RoutineRun,
        ) {
            notified += run
        }
    }
}
