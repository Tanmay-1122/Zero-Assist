/*
 * Copyright 2026 Zero-Assist Community
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 */

package com.zeroclaw.android.service.routine

import android.content.Context
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.Data
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.workDataOf
import java.util.concurrent.TimeUnit

/**
 * WorkManager-backed [RoutineWorkScheduler].
 *
 * @param context Application context.
 * @param clock Wall-clock source used to compute time-work delays.
 */
class WorkManagerRoutineWorkScheduler(
    context: Context,
    private val clock: () -> Long = { System.currentTimeMillis() },
) : RoutineWorkScheduler {
    private val workManager = WorkManager.getInstance(context.applicationContext)

    override fun enqueueExecution(
        request: RoutineExecutionRequest,
        constraints: RoutineExecutionConstraints,
    ): Boolean {
        val dataBuilder = Data.Builder()
        RoutineExecutionRequestCodec.encode(request).forEach { (key, value) ->
            dataBuilder.putString(key, value)
        }
        val constraintsBuilder = Constraints.Builder()
        if (constraints.requireNetwork) {
            constraintsBuilder.setRequiredNetworkType(NetworkType.CONNECTED)
        }
        if (constraints.requireCharging) {
            constraintsBuilder.setRequiresCharging(true)
        }
        val workRequest =
            OneTimeWorkRequestBuilder<RoutineExecutionWorker>()
                .setInputData(dataBuilder.build())
                .setConstraints(constraintsBuilder.build())
                .setBackoffCriteria(
                    BackoffPolicy.EXPONENTIAL,
                    EXECUTION_BACKOFF_SECONDS,
                    TimeUnit.SECONDS,
                ).addTag(RoutineWorkNames.TAG_EXECUTION)
                .build()
        workManager.enqueueUniqueWork(
            RoutineWorkNames.execution(request.routineId),
            ExistingWorkPolicy.KEEP,
            workRequest,
        )
        return true
    }

    override fun cancelExecution(routineId: String) {
        workManager.cancelUniqueWork(RoutineWorkNames.execution(routineId))
    }

    override fun scheduleTime(request: RoutineTimeWorkRequest): Boolean {
        val delayMs = (request.runAtEpochMs - clock()).coerceAtLeast(0L)
        val workRequest =
            OneTimeWorkRequestBuilder<RoutineTimeTriggerWorker>()
                .setInputData(
                    workDataOf(
                        RoutineTimeTriggerWorker.KEY_ROUTINE_ID to request.routineId,
                    ),
                ).setInitialDelay(delayMs, TimeUnit.MILLISECONDS)
                .addTag(RoutineWorkNames.TAG_TIME)
                .build()
        workManager.enqueueUniqueWork(
            RoutineWorkNames.time(request.routineId),
            ExistingWorkPolicy.REPLACE,
            workRequest,
        )
        return true
    }

    override fun cancelTime(routineId: String) {
        workManager.cancelUniqueWork(RoutineWorkNames.time(routineId))
    }

    private companion object {
        private const val EXECUTION_BACKOFF_SECONDS = 30L
    }
}
