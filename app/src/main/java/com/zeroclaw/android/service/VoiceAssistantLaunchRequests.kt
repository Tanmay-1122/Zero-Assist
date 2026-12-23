/*
 * Copyright 2026 Zero-Assist Community
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 */

package com.zeroclaw.android.service

import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.receiveAsFlow

/** Buffered while the main activity starts or waits for the app lock. */
class VoiceAssistantLaunchRequests {
    enum class Destination { Assistant, Settings }

    private val channel = Channel<Destination>(Channel.CONFLATED)
    val requests: Flow<Destination> = channel.receiveAsFlow()

    fun requestOpen(destination: Destination = Destination.Assistant) {
        channel.trySend(destination)
    }
}
