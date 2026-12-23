/*
 * Copyright 2026 Zero-Assist Community
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 */

package com.zeroclaw.android.service.askuser

import android.util.Log
import com.zeroclaw.ffi.AskUserHandler
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.json.JSONObject

/**
 * Implements the UniFFI [AskUserHandler] callback so the Rust `ask_user`
 * tool can dispatch into Kotlin and block until the user answers the question
 * card.
 *
 * All exceptions are contained and converted into a structured JSON response
 * so no raw exception crosses the FFI boundary.
 */
class AskUserCallbackHandler : AskUserHandler {
    @Suppress("TooGenericExceptionCaught")
    override fun askUser(requestJson: String): String =
        try {
            runBlocking(Dispatchers.IO) { AskUserCoordinator.ask(requestJson) }
        } catch (error: CancellationException) {
            Log.w(TAG, "ask_user callback cancelled", error)
            errorJson("The question was cancelled.")
        } catch (error: Exception) {
            Log.e(
                TAG,
                "unhandled exception in ask_user callback: " +
                    "${error::class.simpleName}: ${error.message}",
                error,
            )
            errorJson("Interactive question failed: ${error::class.simpleName}: ${error.message}")
        }

    private fun errorJson(message: String): String =
        JSONObject().apply {
            put("answered", false)
            put("reason", "error")
            put("message", message)
        }.toString()

    companion object {
        private const val TAG = "AskUserCB"
    }
}
