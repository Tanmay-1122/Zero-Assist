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
import com.zeroclaw.android.startup.AppStartupTrace
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull

/**
 * WorkManager worker executing one routine run.
 *
 * Follows the cold-start/repository-ready deferral pattern used by
 * [com.zeroclaw.android.service.hardware.HardwareScheduledCommandWorker], then
 * delegates the run to [RoutineRunner].
 */
class RoutineExecutionWorker(
    context: Context,
    params: WorkerParameters,
) : CoroutineWorker(context, params) {
    @Suppress("TooGenericExceptionCaught")
    override suspend fun doWork(): Result {
        val app = applicationContext as? ZeroClawApplication ?: return Result.failure()
        if (app.isColdStartCriticalPathActive()) {
            AppStartupTrace.mark("routine_execution_worker_deferred", "reason=cold_start")
            Log.i(TAG, "Routine execution deferred: cold-start critical path is still active")
            return Result.retry()
        }
        if (!app.repositoriesReady.value) {
            val ready =
                withTimeoutOrNull(REPOSITORY_READY_TIMEOUT_MS) {
                    app.repositoriesReady.first { it }
                } != null
            if (!ready) {
                Log.w(TAG, "Routine execution deferred: repositories are still warming up")
                return Result.retry()
            }
        }

        val stringData =
            inputData.keyValueMap.mapNotNull { (key, value) ->
                (value as? String)?.let { key to it }
            }.toMap()
        val request =
            RoutineExecutionRequestCodec.decode(stringData)
                ?: run {
                    Log.w(TAG, "Routine execution worker received malformed input data")
                    return Result.failure()
                }

        return AppStartupTrace.suspendSection("routine_execution_worker") {
            try {
                app.routineRunner.run(request)
                Result.success()
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                Log.e(TAG, "Routine execution worker failed", error)
                Result.retry()
            }
        }
    }

    companion object {
        private const val TAG = "RoutineExecWorker"
        private const val REPOSITORY_READY_TIMEOUT_MS = 15_000L
    }
}
