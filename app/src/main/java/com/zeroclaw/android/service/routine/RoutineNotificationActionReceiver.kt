/*
 * Copyright 2026 Zero-Assist Community
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 */

package com.zeroclaw.android.service.routine

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import com.zeroclaw.android.ZeroClawApplication

/**
 * Handles routine notification actions such as "Disable routine".
 */
class RoutineNotificationActionReceiver : BroadcastReceiver() {
    override fun onReceive(
        context: Context,
        intent: Intent,
    ) {
        if (intent.action != RoutineNotificationManager.ACTION_DISABLE_ROUTINE) return
        val routineId =
            intent.getStringExtra(RoutineNotificationManager.EXTRA_ROUTINE_ID)
                ?.takeIf { it.isNotBlank() } ?: return
        val pendingResult = goAsync()
        val app = context.applicationContext as? ZeroClawApplication
        if (app == null) {
            pendingResult.finish()
            return
        }
        RoutineReceiverSupport.launchAsync(pendingResult, TAG) {
            if (!RoutineReceiverSupport.awaitRepositoriesReady(app)) {
                Log.w(TAG, "Skipping routine disable action: repositories still warming up")
                return@launchAsync
            }
            val routine = app.routineRepository.getRoutine(routineId)
            if (routine != null) {
                app.routineRepository.saveRoutine(
                    routine.copy(
                        enabled = false,
                        updatedAtEpochMs = System.currentTimeMillis(),
                    ),
                )
                app.routineWorkScheduler.cancelExecution(routineId)
                app.routineTimeScheduler.disarm(routineId)
            }
            app.routineNotificationManager.cancel(routineId)
            Log.i(TAG, "Disabled routine $routineId from notification")
        }
    }

    private companion object {
        private const val TAG = "RoutineAction"
    }
}
