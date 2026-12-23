/*
 * Copyright 2026 Zero-Assist Community
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 */

package com.zeroclaw.android.service.routine

import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.receiveAsFlow

/** App-wide one-shot requests to open the routines screen from notifications. */
class RoutineOpenRequests {
    private val channel = Channel<Unit>(Channel.BUFFERED)

    /** Flow emitting once per open request. */
    val requests: Flow<Unit> = channel.receiveAsFlow()

    /** Requests navigation to the routines screen. */
    fun requestOpen() {
        channel.trySend(Unit)
    }
}
