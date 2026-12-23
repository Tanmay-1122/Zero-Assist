/*
 * Copyright 2026 Zero-Assist Community
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 */

package com.zeroclaw.android.service.routine

import com.zeroclaw.android.data.repository.RoutineRepository
import com.zeroclaw.android.data.repository.SettingsRepository
import com.zeroclaw.android.routine.Routine
import com.zeroclaw.android.routine.RoutineScheduleCalculator
import com.zeroclaw.android.routine.RoutineTrigger
import kotlinx.coroutines.flow.first
import java.time.ZoneId

/**
 * Arms and disarms one-shot time-trigger work for routines.
 *
 * @param repository Routine repository used to persist next-run metadata.
 * @param settingsRepository Settings repository for the master switch.
 * @param workScheduler Scheduler that owns unique `routine_time_<id>` work.
 * @param clock Wall-clock time source in epoch milliseconds.
 * @param zoneProvider Timezone used to compute the next occurrence.
 */
class RoutineTimeScheduler(
    private val repository: RoutineRepository,
    private val settingsRepository: SettingsRepository,
    private val workScheduler: RoutineWorkScheduler,
    private val clock: () -> Long = { System.currentTimeMillis() },
    private val zoneProvider: () -> ZoneId = { ZoneId.systemDefault() },
) {
    /**
     * Arms the next occurrence for [routine] strictly after [afterEpochMs].
     *
     * Disabled routines, non-time triggers, routines missing from storage,
     * and the master-switch-off state disarm any pending work and clear the
     * persisted next-run timestamp.
     *
     * @return The armed next-run timestamp, or null when not armed.
     */
    suspend fun arm(
        routine: Routine,
        afterEpochMs: Long = clock(),
    ): Long? {
        val isTime = routine.trigger is RoutineTrigger.Time
        if (!routine.enabled || !isTime) {
            disarm(routine.id)
            return null
        }
        if (!settingsRepository.settings.first().proactiveRoutinesEnabled) {
            disarm(routine.id)
            return null
        }
        if (repository.getRoutine(routine.id) == null) {
            disarm(routine.id)
            return null
        }
        val next =
            RoutineScheduleCalculator.nextOccurrence(
                trigger = routine.trigger,
                afterEpochMs = afterEpochMs,
                zone = zoneProvider(),
            )
        if (next == null) {
            disarm(routine.id)
            return null
        }
        workScheduler.scheduleTime(RoutineTimeWorkRequest(routine.id, next))
        if (repository.getNextRunAt(routine.id) != next) {
            repository.updateNextRunAt(routine.id, next)
        }
        return next
    }

    /** Cancels pending time work for [routineId] and clears its next-run timestamp. */
    suspend fun disarm(routineId: String) {
        workScheduler.cancelTime(routineId)
        if (repository.getNextRunAt(routineId) != null) {
            repository.updateNextRunAt(routineId, null)
        }
    }
}
