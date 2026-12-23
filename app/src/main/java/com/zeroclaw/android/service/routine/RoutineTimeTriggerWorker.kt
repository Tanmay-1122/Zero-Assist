/*
 * Copyright 2026 Zero-Assist Community
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 */

package com.zeroclaw.android.service.routine

import android.content.Context
import android.util.Log
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.zeroclaw.android.ZeroClawApplication
import com.zeroclaw.android.routine.RoutineTriggerSource
import com.zeroclaw.android.startup.AppStartupTrace
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull

/**
 * One-shot WorkManager worker that fires at a time trigger's next occurrence.
 *
 * Hands the trigger to [RoutineDispatcher] (so validation and manual runs use
 * the same path) and then re-arms the next occurrence even when the dispatcher
 * rejects the trigger.
 */
class RoutineTimeTriggerWorker(
    context: Context,
    params: WorkerParameters,
) : CoroutineWorker(context, params) {
    @Suppress("TooGenericExceptionCaught")
    override suspend fun doWork(): Result {
        val routineId = inputData.getString(KEY_ROUTINE_ID)?.takeIf { it.isNotBlank() }
        if (routineId == null) {
            Log.w(TAG, "Time trigger worker missing routine id")
            return Result.failure()
        }
        val app = applicationContext as? ZeroClawApplication ?: return Result.failure()
        if (app.isColdStartCriticalPathActive()) {
            AppStartupTrace.mark("routine_time_worker_deferred", "reason=cold_start")
            Log.i(TAG, "Time routine trigger deferred: cold-start critical path is still active")
            return Result.retry()
        }
        if (!app.repositoriesReady.value) {
            val ready =
                withTimeoutOrNull(REPOSITORY_READY_TIMEOUT_MS) {
                    app.repositoriesReady.first { it }
                } != null
            if (!ready) {
                Log.w(TAG, "Time routine trigger deferred: repositories are still warming up")
                return Result.retry()
            }
        }

        return AppStartupTrace.suspendSection("routine_time_trigger_worker") {
            try {
                val dispatchResult =
                    app.routineDispatcher.enqueue(routineId, RoutineTriggerSource.TIME)
                Log.i(TAG, "Time trigger for $routineId dispatched: $dispatchResult")
                val routine = app.routineRepository.getRoutine(routineId)
                if (routine != null) {
                    app.routineTimeScheduler.arm(routine)
                }
                Result.success()
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                Log.e(TAG, "Time routine trigger worker failed", error)
                Result.retry()
            }
        }
    }

    companion object {
        /** WorkManager input key carrying the routine id. */
        const val KEY_ROUTINE_ID = "routine_id"

        private const val TAG = "RoutineTimeWorker"
        private const val REPOSITORY_READY_TIMEOUT_MS = 15_000L
    }
}
