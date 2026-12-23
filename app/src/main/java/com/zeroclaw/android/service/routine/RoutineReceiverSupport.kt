/*
 * Copyright 2026 Zero-Assist Community
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 */

package com.zeroclaw.android.service.routine

import android.content.BroadcastReceiver
import android.util.Log
import com.zeroclaw.android.ZeroClawApplication
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** Shared helpers for routine broadcast receivers. */
internal object RoutineReceiverSupport {
    /** Maximum time receivers wait for repository initialization. */
    const val REPOSITORY_READY_TIMEOUT_MS = 15_000L

    /**
     * Returns true once repositories are ready, or false after timeout.
     */
    suspend fun awaitRepositoriesReady(app: ZeroClawApplication): Boolean {
        if (app.repositoriesReady.value) return true
        return withTimeoutOrNull(REPOSITORY_READY_TIMEOUT_MS) {
            app.repositoriesReady.first { it }
        } != null
    }

    /**
     * Runs [block] on an IO coroutine and finishes [pendingResult] when done.
     */
    @Suppress("TooGenericExceptionCaught")
    fun launchAsync(
        pendingResult: BroadcastReceiver.PendingResult,
        tag: String,
        block: suspend () -> Unit,
    ) {
        CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
            try {
                block()
            } catch (error: Exception) {
                Log.w(tag, "Routine receiver work failed", error)
            } finally {
                pendingResult.finish()
            }
        }
    }
}
