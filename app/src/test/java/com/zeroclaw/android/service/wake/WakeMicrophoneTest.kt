/* Copyright 2026 Zero-Assist Community. MIT License. */
package com.zeroclaw.android.service.wake

import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class WakeMicrophoneTest {
    @Test
    fun `manual recording waits for release and wake resumes even when the sample is rejected`() = runBlocking {
        withTimeout(5_000) {
            val mic = WakeMicrophone()
            val recording = AtomicBoolean(false)
            val starts = Channel<Unit>(Channel.UNLIMITED)
            val listener = launch {
                mic.listen(paused = {}) {
                    assertTrue(recording.compareAndSet(false, true))
                    try {
                        starts.send(Unit)
                        awaitCancellation()
                    } finally {
                        recording.set(false)
                    }
                }
            }
            starts.receive()
            val result = runCatching {
                mic.foregroundUse {
                    assertFalse(recording.get())
                    throw SampleRejected("retry")
                }
            }
            assertTrue(result.exceptionOrNull() is SampleRejected)
            starts.receive()
            assertTrue(recording.get())
            listener.cancelAndJoin()
            assertFalse(recording.get())
        }
    }
}
