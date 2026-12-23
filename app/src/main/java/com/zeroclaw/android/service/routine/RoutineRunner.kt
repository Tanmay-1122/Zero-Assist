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
import com.zeroclaw.android.routine.RoutineRun
import com.zeroclaw.android.routine.RoutineRunStatus
import com.zeroclaw.android.routine.RoutineTrigger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.first
import java.time.ZoneId

/**
 * Trigger-independent routine runner extracted for unit testing.
 *
 * Re-checks the master switch, routine enabled state, and constraints, then
 * executes the routine action, records RUNNING/SUCCESS/FAILED/SKIPPED, posts
 * result notifications, and re-arms time triggers after completion.
 *
 * @param repository Routine repository.
 * @param settingsRepository Settings repository containing the master switch.
 * @param actionExecutor Executes the configured routine action.
 * @param notifier Optional result notifier.
 * @param deviceStateProvider Supplies device state for execution-time constraints.
 * @param timeScheduler Optional time scheduler re-armed after completion.
 * @param clock Wall-clock time source in epoch milliseconds.
 * @param zoneProvider Timezone used for active-day/hour and midnight checks.
 * @param logger Sink for diagnostic log lines.
 */
@Suppress("LongParameterList")
class RoutineRunner(
    private val repository: RoutineRepository,
    private val settingsRepository: SettingsRepository,
    private val actionExecutor: RoutineActionExecutor,
    private val notifier: RoutineResultNotifier? = null,
    private val deviceStateProvider: () -> RoutineDeviceState = { RoutineDeviceState() },
    private val timeScheduler: RoutineTimeScheduler? = null,
    private val clock: () -> Long = { System.currentTimeMillis() },
    private val zoneProvider: () -> ZoneId = { ZoneId.systemDefault() },
    private val logger: (String) -> Unit = { message -> Log.i(TAG, message) },
) {
    /**
     * Executes [request] and returns the final recorded run.
     */
    @Suppress("TooGenericExceptionCaught")
    suspend fun run(request: RoutineExecutionRequest): RoutineRun {
        val now = clock()
        val routine = repository.getRoutine(request.routineId)
        if (routine == null) {
            val failed =
                RoutineRun(
                    id = request.runId,
                    routineId = request.routineId,
                    triggerType = request.source.name,
                    status = RoutineRunStatus.FAILED,
                    startedAtEpochMs = now,
                    finishedAtEpochMs = now,
                    durationMs = 0L,
                    errorMessage = ROUTINE_NOT_FOUND_MESSAGE,
                    triggerPayloadRedacted =
                        RoutinePayloadRedactor.summary(request.source, request.payload),
                )
            repository.recordRun(failed)
            logger("Routine ${request.routineId} not found; run ${request.runId} marked failed")
            return failed
        }

        if (!settingsRepository.settings.first().proactiveRoutinesEnabled) {
            val skipped =
                recordTerminal(
                    routine = routine,
                    request = request,
                    status = RoutineRunStatus.SKIPPED,
                    startedAt = now,
                    finishedAt = now,
                    errorMessage = SKIPPED_MASTER_SWITCH_MESSAGE,
                )
            rescheduleTime(routine, now)
            return skipped
        }

        val zone = zoneProvider()
        val snapshot =
            RoutineRunLedger.snapshot(
                repository = repository,
                routineId = routine.id,
                nowEpochMs = now,
                zone = zone,
                excludeRunId = request.runId,
            )
        val deviceState = deviceStateProvider()
        val evaluation =
            RoutineConstraintEvaluator.evaluate(
                routine = routine,
                context =
                    RoutineConstraintContext(
                        nowEpochMs = now,
                        zone = zone,
                        lastRunAtEpochMs = snapshot.lastRunAtEpochMs,
                        runsTodayCount = snapshot.runsTodayCount,
                        isCharging = deviceState.isCharging,
                        isNetworkAvailable = deviceState.isNetworkAvailable,
                        hasNotificationAccess = deviceState.hasNotificationAccess,
                    ),
            )
        if (!evaluation.isAllowed) {
            val reason = evaluation.reason() ?: DEFAULT_SKIP_REASON
            val skipped =
                recordTerminal(
                    routine = routine,
                    request = request,
                    status = RoutineRunStatus.SKIPPED,
                    startedAt = now,
                    finishedAt = now,
                    errorMessage = "Skipped: $reason",
                )
            logger("Routine '${routine.name}' (${routine.id}) skipped: $reason")
            rescheduleTime(routine, now)
            return skipped
        }

        val running =
            RoutineRun(
                id = request.runId,
                routineId = routine.id,
                triggerType = request.source.name,
                status = RoutineRunStatus.RUNNING,
                startedAtEpochMs = now,
                triggerPayloadRedacted =
                    RoutinePayloadRedactor.summary(request.source, request.payload),
            )
        repository.recordRun(running)
        repository.updateLastRunAt(routine.id, now)

        val result =
            try {
                actionExecutor.execute(
                    RoutineActionContext(
                        routine = routine,
                        source = request.source,
                        payload = request.payload,
                    ),
                )
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                RoutineActionResult.Failure(error.message ?: DEFAULT_FAILURE_MESSAGE)
            }

        val finishedAt = clock()
        val durationMs = (finishedAt - now).coerceAtLeast(0L)
        val terminal =
            when (result) {
                is RoutineActionResult.Success -> {
                    val trimmed = result.output.trim()
                    if (trimmed.isEmpty()) {
                        running.copy(
                            status = RoutineRunStatus.FAILED,
                            finishedAtEpochMs = finishedAt,
                            durationMs = durationMs,
                            errorMessage = EMPTY_RESULT_MESSAGE,
                        )
                    } else {
                        running.copy(
                            status = RoutineRunStatus.SUCCESS,
                            finishedAtEpochMs = finishedAt,
                            durationMs = durationMs,
                            resultSummary =
                                RoutineResultFormatter.truncate(
                                    trimmed,
                                    RoutineResultFormatter.MAX_STORED_RESULT_CHARS,
                                ),
                        )
                    }
                }

                is RoutineActionResult.Failure ->
                    running.copy(
                        status = RoutineRunStatus.FAILED,
                        finishedAtEpochMs = finishedAt,
                        durationMs = durationMs,
                        errorMessage =
                            RoutineResultFormatter.truncate(
                                result.message.ifBlank { DEFAULT_FAILURE_MESSAGE },
                                RoutineResultFormatter.MAX_ERROR_CHARS,
                            ),
                    )
            }
        repository.recordRun(terminal)
        if (terminal.status == RoutineRunStatus.SUCCESS || terminal.status == RoutineRunStatus.FAILED) {
            notify(routine, terminal)
        }
        logger(
            "Routine '${routine.name}' (${routine.id}) run ${terminal.id} " +
                "finished with ${terminal.status} in ${durationMs}ms",
        )
        rescheduleTime(routine, finishedAt)
        return terminal
    }

    private suspend fun recordTerminal(
        routine: Routine,
        request: RoutineExecutionRequest,
        status: RoutineRunStatus,
        startedAt: Long,
        finishedAt: Long,
        errorMessage: String?,
    ): RoutineRun {
        val run =
            RoutineRun(
                id = request.runId,
                routineId = routine.id,
                triggerType = request.source.name,
                status = status,
                startedAtEpochMs = startedAt,
                finishedAtEpochMs = finishedAt,
                durationMs = (finishedAt - startedAt).coerceAtLeast(0L),
                errorMessage = errorMessage,
                triggerPayloadRedacted =
                    RoutinePayloadRedactor.summary(request.source, request.payload),
            )
        repository.recordRun(run)
        return run
    }

    @Suppress("TooGenericExceptionCaught")
    private suspend fun notify(
        routine: Routine,
        run: RoutineRun,
    ) {
        val notifierInstance = notifier ?: return
        try {
            notifierInstance.notifyResult(routine, run)
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            logger("Routine notification failed for ${routine.id}: ${error.message}")
        }
    }

    @Suppress("TooGenericExceptionCaught")
    private suspend fun rescheduleTime(
        routine: Routine,
        afterEpochMs: Long,
    ) {
        val scheduler = timeScheduler ?: return
        if (routine.trigger !is RoutineTrigger.Time) return
        try {
            scheduler.arm(routine, afterEpochMs)
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            logger("Failed to re-arm time routine ${routine.id}: ${error.message}")
        }
    }

    companion object {
        private const val TAG = "RoutineRunner"
        private const val SKIPPED_MASTER_SWITCH_MESSAGE = "Proactive routines are disabled"
        private const val ROUTINE_NOT_FOUND_MESSAGE = "Routine not found"
        private const val EMPTY_RESULT_MESSAGE = "Agent returned an empty response."
        private const val DEFAULT_FAILURE_MESSAGE = "Routine execution failed"
        private const val DEFAULT_SKIP_REASON = "Routine constraints not met"
    }
}
