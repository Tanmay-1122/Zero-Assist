/* Copyright 2026 Zero-Assist Community. MIT License. */
package com.zeroclaw.android.service

import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager

/** Keep competing media out of the command recorder and let it duck during spoken replies. */
internal suspend fun <T> withAssistantAudioFocus(
    manager: AudioManager?,
    capture: Boolean,
    block: suspend () -> T,
): T {
    if (manager == null) return block()
    val gain = if (capture) AudioManager.AUDIOFOCUS_GAIN_TRANSIENT else AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK
    val request = AudioFocusRequest.Builder(gain)
        .setAudioAttributes(
            AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_ASSISTANT)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                .build(),
        )
        .build()
    val granted = runCatching { manager.requestAudioFocus(request) }.getOrNull() == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
    return try {
        block()
    } finally {
        if (granted) runCatching { manager.abandonAudioFocusRequest(request) }
    }
}
