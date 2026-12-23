/*
 * Copyright 2026 Zero-Assist Community
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 */

package com.zeroclaw.android.service.routine

import android.content.Context
import android.util.Log
import com.zeroclaw.android.ZeroClawApplication
import com.zeroclaw.ffi.RoutineHandler
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject

/**
 * Implements the UniFFI [RoutineHandler] callback so the Rust
 * `routine_manager` tool can dispatch into Kotlin repositories.
 *
 * Reads the active [RoutineChatScope] set by the chat surface sending the
 * model turn, waits for [ZeroClawApplication.repositoriesReady], and delegates
 * to [RoutineChatToolService]. All exceptions are contained and converted into
 * structured JSON error responses so no raw exception crosses the FFI boundary.
 *
 * @param context Android context whose application is a [ZeroClawApplication].
 */
class RoutineToolCallbackHandler(
    private val context: Context,
) : RoutineHandler {
    @Suppress("TooGenericExceptionCaught")
    override fun executeRoutineTool(paramsJson: String): String {
        val scopeId = RoutineChatScope.currentScope()
        if (scopeId == null || !RoutineChatScope.isValidChatScope(scopeId)) {
            return errorJson(RoutineChatToolService.BACKGROUND_SCOPE_REJECTION)
        }
        return try {
            val app =
                context.applicationContext as? ZeroClawApplication
                    ?: return errorJson(
                        "Routine tools are unavailable: application is not initialized.",
                    )
            runBlocking(Dispatchers.IO) {
                val ready =
                    withTimeoutOrNull(REPOSITORY_READY_TIMEOUT_MS) {
                        app.repositoriesReady.first { it }
                        true
                    } ?: false
                if (!ready) {
                    errorJson("Routine tools are unavailable: app storage is still starting.")
                } else {
                    RoutineChatToolService(
                        proposalManager = app.routineProposalManager,
                        routineRepository = app.routineRepository,
                        agentRepository = app.agentRepository,
                        settingsRepository = app.settingsRepository,
                    ).handle(paramsJson, scopeId)
                }
            }
        } catch (error: CancellationException) {
            Log.w(TAG, "routine_manager callback cancelled", error)
            errorJson("Routine tool cancelled")
        } catch (error: Exception) {
            Log.e(
                TAG,
                "unhandled exception in routine_manager callback: " +
                    "${error::class.simpleName}: ${error.message}",
                error,
            )
            errorJson("Routine tool internal error: ${error::class.simpleName}: ${error.message}")
        }
    }

    private fun errorJson(message: String): String =
        JSONObject().apply {
            put("ok", false)
            put("error", message)
        }.toString()

    companion object {
        private const val TAG = "RoutineToolCB"
        private const val REPOSITORY_READY_TIMEOUT_MS = 15_000L
    }
}
