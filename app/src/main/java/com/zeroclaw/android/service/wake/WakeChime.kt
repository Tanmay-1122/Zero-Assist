/* Copyright 2026 Zero-Assist Community. MIT License. */
package com.zeroclaw.android.service.wake

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.media.ToneGenerator
import android.os.SystemClock
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/** Two rising notes with a soft attack and release. No file load, system volume change or network. */
internal object WakeChime {
    const val RATE = 24_000
    const val DURATION_MS = 240
    private const val TAIL_MS = 32
    private val pcm by lazy { generate() }

    fun generate(): ShortArray = ShortArray(RATE * DURATION_MS / 1_000) { index ->
        val ms = index * 1_000.0 / RATE
        val first = ms < 100
        val elapsed = if (first) ms else ms - 100
        val duration = if (first) 100 else DURATION_MS - 100
        val phase = 2 * PI * (if (first) 784.0 else 1174.66) * elapsed / 1_000
        val envelope = .5 - .5 * cos(PI * minOf(1.0, elapsed / 7, (duration - elapsed) / 34))
        val note = .86 * sin(phase) + .14 * sin(2 * phase)
        (Short.MAX_VALUE * .96 * envelope * note).toInt().toShort()
    }

    /** During real capture, drain AudioRecord in real time so the cue cannot become a command. */
    suspend fun play(tick: suspend () -> Unit): Boolean {
        val audio = pcm
        val track = runCatching {
            AudioTrack.Builder()
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_ASSISTANT)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                        .build(),
                )
                .setAudioFormat(
                    AudioFormat.Builder().setSampleRate(RATE)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT).build(),
                )
                .setTransferMode(AudioTrack.MODE_STATIC)
                .setBufferSizeInBytes(audio.size * 2)
                .build()
        }.getOrNull() ?: return fallback(tick)
        try {
            val playing = runCatching {
                check(track.write(audio, 0, audio.size) == audio.size)
                track.setVolume(1f)
                track.play()
            }.isSuccess
            if (!playing) return fallback(tick)
            // Bluetooth and cold audio routes can start late. Wait for the playback head,
            // with a bound for devices that reset it to zero as soon as the track finishes.
            val start = SystemClock.elapsedRealtime()
            val deadline = start + DURATION_MS + 320
            while (SystemClock.elapsedRealtime() < deadline) {
                tick()
                if (SystemClock.elapsedRealtime() - start >= DURATION_MS &&
                    runCatching { track.playbackHeadPosition }.getOrDefault(audio.size) >= audio.size
                ) break
            }
            val drainedAt = SystemClock.elapsedRealtime()
            while (SystemClock.elapsedRealtime() - drainedAt < TAIL_MS) tick()
            return true
        } finally {
            track.release()
        }
    }

    private suspend fun fallback(tick: suspend () -> Unit): Boolean {
        val tone = runCatching { ToneGenerator(AudioManager.STREAM_MUSIC, 100) }.getOrNull() ?: return false
        try {
            if (!tone.startTone(ToneGenerator.TONE_PROP_ACK, DURATION_MS)) return false
            val start = SystemClock.elapsedRealtime()
            while (SystemClock.elapsedRealtime() - start < DURATION_MS + TAIL_MS) tick()
            return true
        } finally {
            tone.release()
        }
    }
}
