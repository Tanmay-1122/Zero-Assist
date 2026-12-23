/*
 * Copyright 2026 Zero-Assist Community
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 */

package com.zeroclaw.android.service.routine

import android.util.Log
import com.zeroclaw.android.data.repository.RoutineRepository
import com.zeroclaw.android.data.repository.SettingsRepository
import com.zeroclaw.android.routine.Routine
import com.zeroclaw.android.routine.RoutineScheduleCalculator
import com.zeroclaw.android.routine.RoutineTrigger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.time.ZoneId

/** Enqueues a routine run for a foreground app-open event. */
fun interface RoutineAppOpenEnqueuer {
    /**
     * Enqueues [routineId] with trigger [payload].
     *
     * @return Dispatcher outcome used for diagnostic logging.
     */
    suspend fun enqueue(routineId: String, payload: Map<String, String>): RoutineDispatchResult
}

/**
 * Keeps time-trigger work armed and app-open triggers cached for enabled routines.
 *
 * Observes routines and the global master switch after startup and reconciles
 * unique time work and persisted `nextRunAtEpochMs` values. Enabled app-open
 * routines are cached by package so foreground events from [AppOpenTriggerHub]
 * can be matched without touching the database. Also supports forced re-arming
 * from boot/timezone/time broadcasts.
 *
 * @param repository Routine repository.
 * @param settingsRepository Settings repository for the master switch.
 * @param timeScheduler Scheduler that arms/disarms time work.
 * @param appOpenEnqueuer Enqueuer for app-open triggered runs.
 * @param clock Wall-clock time source in epoch milliseconds.
 * @param zoneProvider Timezone used to compute occurrences.
 */
class RoutineTriggerCoordinator(
    private val repository: RoutineRepository,
    private val settingsRepository: SettingsRepository,
    private val timeScheduler: RoutineTimeScheduler,
    private val appOpenEnqueuer: RoutineAppOpenEnqueuer,
    private val clock: () -> Long = { System.currentTimeMillis() },
    private val zoneProvider: () -> ZoneId = { ZoneId.systemDefault() },
) {
    private val mutex = Mutex()
    private val armedNextByRoutine = mutableMapOf<String, Long>()
    private var started = false
    private var collectorJob: Job? = null

    @Volatile
    private var appOpenScope: CoroutineScope? = null

    @Volatile
    private var appOpenByPackage: Map<String, List<Routine>> = emptyMap()

    private val appOpenDeduplicator = AppOpenTriggerDeduplicator(clock = clock)
    private val appOpenListener =
        AppOpenTriggerHub.Listener { packageName ->
            onForegroundPackage(packageName)
        }

    /**
     * Starts observing routine and settings changes on [scope] and registers
     * for app-open events.
     *
     * Idempotent: repeated calls after the first are ignored.
     */
    @Synchronized
    fun start(scope: CoroutineScope) {
        if (started) return
        started = true
        appOpenScope = scope
        AppOpenTriggerHub.register(appOpenListener)
        collectorJob =
            scope.launch {
                combine(
                    repository.routines,
                    settingsRepository.settings
                        .map { it.proactiveRoutinesEnabled }
                        .distinctUntilChanged(),
                ) { routines, enabled -> routines to enabled }
                    .collect { (routines, enabled) ->
                        reconcile(routines, enabled, force = false)
                    }
            }
    }

    /** Stops observing triggers and unregisters from [AppOpenTriggerHub]. */
    @Synchronized
    fun stop() {
        AppOpenTriggerHub.unregister(appOpenListener)
        collectorJob?.cancel()
        collectorJob = null
        appOpenScope = null
        appOpenByPackage = emptyMap()
        started = false
    }

    /**
     * Forces a full reconciliation, re-arming every eligible time routine.
     *
     * Used on app startup and by boot/time/timezone receivers.
     */
    suspend fun rearmAll() {
        val routines = repository.routines.first()
        val enabled = settingsRepository.settings.first().proactiveRoutinesEnabled
        reconcile(routines, enabled, force = true)
    }

    private suspend fun reconcile(
        routines: List<Routine>,
        masterEnabled: Boolean,
        force: Boolean,
    ) {
        mutex.withLock {
            val appOpenRoutines =
                if (masterEnabled) {
                    AppOpenTriggerMatcher.groupByPackage(routines)
                } else {
                    emptyMap()
                }
            appOpenByPackage = appOpenRoutines
            appOpenDeduplicator.retainPackages(appOpenRoutines.keys)

            val timeRoutines = routines.filter { it.trigger is RoutineTrigger.Time }
            val eligible =
                if (masterEnabled) {
                    timeRoutines.filter { it.enabled }
                } else {
                    emptyList()
                }
            val eligibleIds = eligible.map { it.id }.toSet()
            val knownIds = (timeRoutines.map { it.id }.toSet() + armedNextByRoutine.keys) - eligibleIds
            for (id in knownIds) {
                timeScheduler.disarm(id)
                armedNextByRoutine.remove(id)
            }

            val now = clock()
            val zone = zoneProvider()
            for (routine in eligible) {
                val trigger = routine.trigger as? RoutineTrigger.Time ?: continue
                val next = RoutineScheduleCalculator.nextOccurrence(trigger, now, zone)
                if (next == null) {
                    timeScheduler.disarm(routine.id)
                    armedNextByRoutine.remove(routine.id)
                    continue
                }
                val stored = repository.getNextRunAt(routine.id)
                val armed = armedNextByRoutine[routine.id]
                if (force || armed != next || stored != next) {
                    val scheduled = timeScheduler.arm(routine, now)
                    if (scheduled != null) {
                        armedNextByRoutine[routine.id] = scheduled
                    } else {
                        armedNextByRoutine.remove(routine.id)
                    }
                }
            }
        }
    }

    /**
     * Handles a foreground package transition from [AppOpenTriggerHub].
     *
     * Runs on the accessibility service thread: matching uses only the
     * in-memory cache and debounce state, and dispatch launches asynchronously.
     */
    private fun onForegroundPackage(packageName: String) {
        val matching = appOpenByPackage[packageName].orEmpty()
        if (matching.isEmpty()) return
        if (!appOpenDeduplicator.shouldTrigger(packageName)) return
        val scope = appOpenScope ?: return
        val payload = mapOf(PAYLOAD_PACKAGE to packageName)
        scope.launch {
            matching.forEach { routine ->
                try {
                    val result = appOpenEnqueuer.enqueue(routine.id, payload)
                    Log.i(TAG, "App-open trigger for ${routine.id} package=$packageName: $result")
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (error: Exception) {
                    Log.w(TAG, "App-open enqueue failed for ${routine.id}", error)
                }
            }
        }
    }

    companion object {
        private const val TAG = "RoutineTriggerCoord"

        /** Trigger payload key carrying the foreground package name. */
        const val PAYLOAD_PACKAGE = "package"
    }
}
