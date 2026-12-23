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
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import java.time.Instant
import java.time.ZoneOffset

@DisplayName("App-open trigger matching, debounce, and coordinator wiring")
class AppOpenTriggerTest {
    private var now = Instant.parse("2026-01-05T06:00:00Z").toEpochMilli()

    @Test
    @DisplayName("matcher accepts only enabled app-open routines for the exact package")
    fun `matcher requires enabled app trigger and exact package`() {
        val appRoutine = routine(id = "app", trigger = RoutineTrigger.AppOpened("com.whatsapp"))
        val disabled = appRoutine.copy(id = "disabled", enabled = false)
        val other = routine(id = "other", trigger = RoutineTrigger.AppOpened("org.telegram.messenger"))
        val time = routine(id = "time", trigger = RoutineTrigger.Time(minuteOfDay = 480))

        assertTrue(AppOpenTriggerMatcher.matches(appRoutine, "com.whatsapp"))
        assertFalse(AppOpenTriggerMatcher.matches(disabled, "com.whatsapp"))
        assertFalse(AppOpenTriggerMatcher.matches(other, "com.whatsapp"))
        assertFalse(AppOpenTriggerMatcher.matches(time, "com.whatsapp"))
        assertFalse(AppOpenTriggerMatcher.matches(appRoutine, "com.whatsapp.other"))
        assertFalse(AppOpenTriggerMatcher.matches(appRoutine, " "))
    }

    @Test
    @DisplayName("groupByPackage caches only enabled app-open routines")
    fun `groupByPackage filters disabled and non-app routines`() {
        val appRoutine = routine(id = "app", trigger = RoutineTrigger.AppOpened("com.whatsapp"))
        val disabled = appRoutine.copy(id = "disabled", enabled = false)
        val other = routine(id = "other", trigger = RoutineTrigger.AppOpened("org.telegram.messenger"))
        val time = routine(id = "time", trigger = RoutineTrigger.Time(minuteOfDay = 480))
        val blank = routine(id = "blank", trigger = RoutineTrigger.AppOpened("  "))

        val grouped =
            AppOpenTriggerMatcher.groupByPackage(
                listOf(appRoutine, disabled, other, time, blank),
            )

        assertEquals(listOf("app"), grouped["com.whatsapp"]?.map { it.id })
        assertEquals(listOf("other"), grouped["org.telegram.messenger"]?.map { it.id })
        assertEquals(2, grouped.size)
        assertNull(grouped[""])
    }

    @Test
    @DisplayName("deduplicator suppresses repeated events per package within the window")
    fun `deduplicator debounces per package`() {
        var clock = 1_000L
        val dedupe = AppOpenTriggerDeduplicator(debounceMs = 5_000L, clock = { clock })

        assertTrue(dedupe.shouldTrigger("com.whatsapp"))
        clock += 4_999L
        assertFalse(dedupe.shouldTrigger("com.whatsapp"))
        assertTrue(dedupe.shouldTrigger("org.telegram.messenger"))

        clock += 1L
        assertTrue(dedupe.shouldTrigger("com.whatsapp"))
        assertFalse(dedupe.shouldTrigger("org.telegram.messenger"))
        assertFalse(dedupe.shouldTrigger("  "))

        dedupe.retainPackages(setOf("org.telegram.messenger"))
        clock += 1_000L
        assertTrue(dedupe.shouldTrigger("com.whatsapp"))
        assertFalse(dedupe.shouldTrigger("org.telegram.messenger"))
    }

    @Test
    @DisplayName("coordinator enqueues cached app-open routines once per debounced transition")
    fun `coordinator dispatches app-open routines`() = runTest {
        val dao = FakeRoutineDao()
        val repository =
            RoutineRepository(dao = dao, clock = { now }, zoneProvider = { ZoneOffset.UTC })
        repository.saveRoutine(routine(id = "app-1", trigger = RoutineTrigger.AppOpened("com.whatsapp")))
        repository.saveRoutine(
            routine(id = "app-disabled", trigger = RoutineTrigger.AppOpened("com.whatsapp"))
                .copy(enabled = false),
        )
        repository.saveRoutine(
            routine(id = "app-other", trigger = RoutineTrigger.AppOpened("org.telegram.messenger")),
        )
        val settings = routineSettings(true)
        val scheduler = FakeRoutineWorkScheduler()
        val calls = mutableListOf<Pair<String, Map<String, String>>>()
        val coordinator = coordinator(repository, settings, scheduler, calls)
        val scope = CoroutineScope(UnconfinedTestDispatcher(testScheduler))
        try {
            coordinator.start(scope)
            advanceUntilIdle()

            AppOpenTriggerHub.onForegroundPackage("com.whatsapp")
            advanceUntilIdle()
            assertEquals(1, calls.size)
            assertEquals("app-1", calls.single().first)
            assertEquals(mapOf("package" to "com.whatsapp"), calls.single().second)

            AppOpenTriggerHub.onForegroundPackage("com.whatsapp")
            advanceUntilIdle()
            assertEquals(1, calls.size, "Repeated events inside the debounce window are ignored")

            AppOpenTriggerHub.onForegroundPackage("org.telegram.messenger")
            advanceUntilIdle()
            assertEquals(2, calls.size)
            assertEquals("app-other", calls[1].first)

            now += AppOpenTriggerDeduplicator.DEFAULT_DEBOUNCE_MS
            AppOpenTriggerHub.onForegroundPackage("com.whatsapp")
            advanceUntilIdle()
            assertEquals(3, calls.size)
            assertEquals("app-1", calls[2].first)
        } finally {
            coordinator.stop()
            scope.cancel()
        }
    }

    @Test
    @DisplayName("coordinator ignores app-open events when master switch is off")
    fun `coordinator respects master switch for app-open triggers`() = runTest {
        val dao = FakeRoutineDao()
        val repository =
            RoutineRepository(dao = dao, clock = { now }, zoneProvider = { ZoneOffset.UTC })
        repository.saveRoutine(routine(id = "app-1", trigger = RoutineTrigger.AppOpened("com.whatsapp")))
        val settings = routineSettings(false)
        val scheduler = FakeRoutineWorkScheduler()
        val calls = mutableListOf<Pair<String, Map<String, String>>>()
        val coordinator = coordinator(repository, settings, scheduler, calls)
        val scope = CoroutineScope(UnconfinedTestDispatcher(testScheduler))
        try {
            coordinator.start(scope)
            advanceUntilIdle()

            AppOpenTriggerHub.onForegroundPackage("com.whatsapp")
            advanceUntilIdle()
            assertTrue(calls.isEmpty())

            settings.setProactiveRoutinesEnabled(true)
            advanceUntilIdle()
            AppOpenTriggerHub.onForegroundPackage("com.whatsapp")
            advanceUntilIdle()
            assertEquals(listOf("app-1"), calls.map { it.first })
        } finally {
            coordinator.stop()
            scope.cancel()
        }
    }

    @Test
    @DisplayName("hub isolates listener failures and ignores blank packages")
    fun `hub forwards non-blank packages and isolates failures`() {
        val received = mutableListOf<String>()
        val failing =
            AppOpenTriggerHub.Listener { error("listener failure") }
        val recording = AppOpenTriggerHub.Listener { packageName -> received += packageName }
        AppOpenTriggerHub.register(failing)
        AppOpenTriggerHub.register(recording)
        try {
            AppOpenTriggerHub.onForegroundPackage("com.example.app")
            AppOpenTriggerHub.onForegroundPackage("   ")
            assertEquals(listOf("com.example.app"), received)
        } finally {
            AppOpenTriggerHub.unregister(failing)
            AppOpenTriggerHub.unregister(recording)
        }
    }

    private fun coordinator(
        repository: RoutineRepository,
        settings: com.zeroclaw.android.ui.screen.settings.TestSettingsRepository,
        scheduler: FakeRoutineWorkScheduler,
        calls: MutableList<Pair<String, Map<String, String>>>,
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
                    zoneProvider = { ZoneOffset.UTC },
                ),
            appOpenEnqueuer =
                RoutineAppOpenEnqueuer { routineId, payload ->
                    calls += routineId to payload
                    RoutineDispatchResult.Rejected("test")
                },
            clock = { now },
            zoneProvider = { ZoneOffset.UTC },
        )

    private fun routine(
        id: String,
        trigger: RoutineTrigger,
    ): Routine =
        Routine(
            id = id,
            name = "Routine $id",
            enabled = true,
            trigger = trigger,
            constraints = RoutineConstraints(requireNetwork = false),
            action = RoutineAction.AgentPrompt(promptTemplate = "Summarize"),
            createdAtEpochMs = 100L,
            updatedAtEpochMs = 200L,
        )
}
