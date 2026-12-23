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
import com.zeroclaw.android.routine.Routine
import com.zeroclaw.android.routine.RoutineTrigger
import com.zeroclaw.android.routine.RoutineTriggerSource

/**
 * Enqueues charging-triggered routines when the charger connects or disconnects.
 */
class RoutinePowerReceiver : BroadcastReceiver() {
    override fun onReceive(
        context: Context,
        intent: Intent,
    ) {
        val onConnect =
            when (intent.action) {
                Intent.ACTION_POWER_CONNECTED -> true
                Intent.ACTION_POWER_DISCONNECTED -> false
                else -> return
            }
        val pendingResult = goAsync()
        val app = context.applicationContext as? ZeroClawApplication
        if (app == null) {
            pendingResult.finish()
            return
        }
        RoutineReceiverSupport.launchAsync(pendingResult, TAG) {
            if (!RoutineReceiverSupport.awaitRepositoriesReady(app)) {
                Log.w(TAG, "Skipping power trigger: repositories still warming up")
                return@launchAsync
            }
            val matching =
                app.routineRepository
                    .getEnabledRoutines()
                    .filter { RoutineTriggerMatcher.matchesCharging(it, onConnect) }
            val payload = mapOf(PAYLOAD_ON_CONNECT to onConnect.toString())
            matching.forEach { routine ->
                val result =
                    app.routineDispatcher.enqueue(
                        routineId = routine.id,
                        source = RoutineTriggerSource.CHARGING,
                        payload = payload,
                    )
                Log.i(TAG, "Charging trigger for ${routine.id} onConnect=$onConnect: $result")
            }
        }
    }

    companion object {
        private const val TAG = "RoutinePower"
        private const val PAYLOAD_ON_CONNECT = "onConnect"
    }
}

/** Pure trigger matching helpers shared by receivers and tests. */
object RoutineTriggerMatcher {
    /** Returns true when [routine] fires for a charger connect/disconnect event. */
    fun matchesCharging(
        routine: Routine,
        onConnect: Boolean,
    ): Boolean {
        val trigger = routine.trigger as? RoutineTrigger.Charging ?: return false
        return routine.enabled && trigger.onConnect == onConnect
    }
}
