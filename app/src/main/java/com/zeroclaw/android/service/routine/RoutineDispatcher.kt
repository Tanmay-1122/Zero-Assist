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
import com.zeroclaw.android.routine.RoutineConstraintContext
import com.zeroclaw.android.routine.RoutineConstraintEvaluator
import com.zeroclaw.android.routine.RoutineConstraintMessages
import com.zeroclaw.android.routine.RoutineConstraintViolation
import com.zeroclaw.android.routine.RoutineRun
import com.zeroclaw.android.routine.RoutineRunStatus
import com.zeroclaw.android.routine.RoutineTriggerSource
import kotlinx.coroutines.flow.first
import java.time.ZoneId
import java.util.UUID

/** Outcome of a dispatcher enqueue request. */
sealed interface RoutineDispatchResult {
    /** Work was recorded and enqueued for execution. */
    data class Accepted(val run: RoutineRun) : RoutineDispatchResult

    /** Routine exists but a guard prevented enqueueing. */
    data class Rejected(val reason: String) : RoutineDispatchResult

    /** No routine exists for the requested id. */
    data object RoutineMissing : RoutineDispatchResult
}

/**
 * Single entry point for manual and triggered routine execution requests.
 *
 * Validates the master switch, routine enabled state, schedule constraints,
 * cooldown, daily limits, and duplicate in-flight runs before recording a
 * queued run and scheduling unique WorkManager execution.
 *
 * @param repository Routine repository for definitions and run history.
 * @param settingsRepository Settings repository for the global master switch.
 * @param workScheduler Scheduler used to enqueue unique WorkManager work.
 * @param clock Wall-clock time source in epoch milliseconds.
 * @param zoneProvider Timezone used for active-day/hour and midnight checks.
 * @param idGenerator Generator for run identifiers.
 * @param logger Sink for diagnostic log lines.
 */
class RoutineDispatcher(
    private val repository: RoutineRepository,
    private val settingsRepository: SettingsRepository,
    private val workScheduler: RoutineWorkScheduler,
    private val clock: () -> Long = { System.currentTimeMillis() },
    private val zoneProvider: () -> ZoneId = { ZoneId.systemDefault() },
    private val idGenerator: () -> String = { UUID.randomUUID().toString() },
    private val logger: (String) -> Unit = { message -> Log.i(TAG, message) },
) {
    /**
     * Validates and enqueues a run for [routineId].
     *
     * @param routineId Routine identifier to run.
     * @param source Trigger source requesting the run.
     * @param payload Trigger metadata available to prompt templates.
     */
    suspend fun enqueue(
        routineId: String,
        source: RoutineTriggerSource,
        payload: Map<String, String> = emptyMap(),
    ): RoutineDispatchResult {
        val routine = repository.getRoutine(routineId) ?: return RoutineDispatchResult.RoutineMissing
        if (!settingsRepository.settings.first().proactiveRoutinesEnabled) {
            return RoutineDispatchResult.Rejected(MASTER_SWITCH_OFF_MESSAGE)
        }
        if (!routine.enabled) {
            return RoutineDispatchResult.Rejected(
                RoutineConstraintMessages.message(RoutineConstraintViolation.DISABLED),
            )
        }

        val now = clock()
        val zone = zoneProvider()
        val snapshot = RoutineRunLedger.snapshot(repository, routine.id, now, zone)
        if (snapshot.hasActiveRun) {
            return RoutineDispatchResult.Rejected(ACTIVE_RUN_MESSAGE)
        }
        val evaluation = evaluateDispatchConstraints(routine, snapshot, now, zone)
        if (!evaluation.isAllowed) {
            return RoutineDispatchResult.Rejected(
                evaluation.reason() ?: DEFAULT_REJECTION,
            )
        }

        val run =
            RoutineRun(
                id = idGenerator(),
                routineId = routine.id,
                triggerType = source.name,
                status = RoutineRunStatus.QUEUED,
                startedAtEpochMs = now,
                triggerPayloadRedacted = RoutinePayloadRedactor.summary(source, payload),
            )
        repository.recordRun(run)
        repository.updateLastRunAt(routine.id, now)

        val request = RoutineExecutionRequest(routine.id, run.id, source, payload)
        val constraints =
            RoutineExecutionConstraints(
                requireNetwork = routine.constraints.requireNetwork,
                requireCharging = routine.constraints.requireCharging,
            )
        val scheduled = workScheduler.enqueueExecution(request, constraints)
        if (!scheduled) {
            val failed =
                run.copy(
                    status = RoutineRunStatus.FAILED,
                    finishedAtEpochMs = now,
                    durationMs = 0L,
                    errorMessage = SCHEDULE_FAILED_MESSAGE,
                )
            repository.recordRun(failed)
            return RoutineDispatchResult.Rejected(SCHEDULE_FAILED_MESSAGE)
        }
        logger("Queued '${routine.name}' (${routine.id}) run ${run.id} from ${source.name}")
        return RoutineDispatchResult.Accepted(run)
    }

    /**
     * Evaluates schedule-time constraints only.
     *
     * Device-dependent checks (charging, network, notification access) are
     * intentionally bypassed here and enforced by WorkManager constraints and
     * the worker's race-safe reevaluation.
     */
    private fun evaluateDispatchConstraints(
        routine: Routine,
        snapshot: RoutineRunSnapshot,
        nowEpochMs: Long,
        zone: ZoneId,
    ) = RoutineConstraintEvaluator.evaluate(
        routine = routine,
        context =
            RoutineConstraintContext(
                nowEpochMs = nowEpochMs,
                zone = zone,
                lastRunAtEpochMs = snapshot.lastRunAtEpochMs,
                runsTodayCount = snapshot.runsTodayCount,
                isCharging = true,
                isNetworkAvailable = true,
                hasNotificationAccess = true,
            ),
    )

    companion object {
        private const val TAG = "RoutineDispatcher"

        /** Rejection reason when the global master switch is off. */
        const val MASTER_SWITCH_OFF_MESSAGE = "Proactive routines are disabled"

        /** Rejection reason when a previous run is still queued or running. */
        const val ACTIVE_RUN_MESSAGE = "Routine run is already in progress"

        private const val SCHEDULE_FAILED_MESSAGE = "Could not schedule routine work"

        private const val DEFAULT_REJECTION = "Routine constraints not met"
    }
}
