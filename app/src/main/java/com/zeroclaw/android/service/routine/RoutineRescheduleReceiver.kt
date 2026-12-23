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
 * Re-arms enabled time routines after boot, timezone changes, or clock changes.
 */
class RoutineRescheduleReceiver : BroadcastReceiver() {
    override fun onReceive(
        context: Context,
        intent: Intent,
    ) {
        if (intent.action !in HANDLED_ACTIONS) return
        val pendingResult = goAsync()
        val app = context.applicationContext as? ZeroClawApplication
        if (app == null) {
            pendingResult.finish()
            return
        }
        RoutineReceiverSupport.launchAsync(pendingResult, TAG) {
            if (!RoutineReceiverSupport.awaitRepositoriesReady(app)) {
                Log.w(TAG, "Skipping routine reschedule: repositories still warming up")
                return@launchAsync
            }
            app.routineTriggerCoordinator.rearmAll()
            Log.i(TAG, "Re-armed time routines after ${intent.action}")
        }
    }

    companion object {
        private const val TAG = "RoutineReschedule"

        /** System broadcast actions that require time routine rescheduling. */
        val HANDLED_ACTIONS: Set<String> =
            setOf(
                Intent.ACTION_BOOT_COMPLETED,
                Intent.ACTION_TIMEZONE_CHANGED,
                Intent.ACTION_TIME_CHANGED,
            )
    }
}
