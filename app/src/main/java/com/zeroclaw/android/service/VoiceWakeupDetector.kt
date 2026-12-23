/*
 * Copyright 2026 Zero-Assist Community
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 */

package com.zeroclaw.android.service

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow

private const val MISSING_WAKEUP_DETECTOR_MESSAGE =
    "Background wake word is unavailable until a local detector is bundled."

/** Local wake-word detector capability exposed to settings and foreground service startup. */
data class VoiceWakeupDetectorStatus(
    val available: Boolean,
    val foregroundServiceReady: Boolean,
    val requiresRecordAudioPermission: Boolean,
    val message: String,
) {
    companion object {
        val Unavailable: VoiceWakeupDetectorStatus =
            VoiceWakeupDetectorStatus(
                available = false,
                foregroundServiceReady = false,
                requiresRecordAudioPermission = true,
                message = MISSING_WAKEUP_DETECTOR_MESSAGE,
            )
    }
}

/** Only the microphone foreground service owns the listening coroutine. Cancellation releases it. */
interface VoiceWakeupDetector {
    val status: Flow<VoiceWakeupDetectorStatus>

    fun reportStartFailure(message: String) = Unit

    suspend fun listen()
}

/** Fail closed for hosts without an Android detector. */
class MissingVoiceWakeupDetector : VoiceWakeupDetector {
    override val status: Flow<VoiceWakeupDetectorStatus> =
        MutableStateFlow(VoiceWakeupDetectorStatus.Unavailable)

    override suspend fun listen(): Nothing = error(MISSING_WAKEUP_DETECTOR_MESSAGE)
}
