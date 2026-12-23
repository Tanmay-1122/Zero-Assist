/* Copyright 2026 Zero-Assist Community. MIT License. */
package com.zeroclaw.android.service.wake

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** Foreground work takes priority, but must wait for the previous AudioRecord to release. */
internal class WakeMicrophone {
    private val mic = Mutex()
    private val foregroundUsers = MutableStateFlow(0)

    suspend fun <T> foregroundUse(block: suspend () -> T): T {
        foregroundUsers.update { it + 1 }
        return try {
            mic.withLock { block() }
        } finally {
            foregroundUsers.update { it - 1 }
        }
    }

    suspend fun listen(paused: () -> Unit, capture: suspend () -> Unit) {
        foregroundUsers.collectLatest { users ->
            if (users != 0) {
                paused()
            } else {
                // AudioRecord.read is blocking. Dispatch it separately so the collector can
                // receive a new owner and cancel capture even during uninterrupted silence.
                coroutineScope {
                    launch(Dispatchers.IO) { mic.withLock { capture() } }
                }
            }
        }
    }
}
