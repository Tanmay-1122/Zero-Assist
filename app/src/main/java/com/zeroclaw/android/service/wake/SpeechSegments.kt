/* Copyright 2026 Zero-Assist Community. MIT License. */
package com.zeroclaw.android.service.wake

import kotlin.math.log10
import kotlin.math.max

/** Bounded pre-roll covers VAD onset latency. Long conversations are skipped until a pause. */
internal class SpeechSegments(
    private val command: Boolean = false,
    private val onCommandLevel: ((Float) -> Unit)? = null,
) {
    private val lead = Array(6) { ShortArray(BLOCK) }
    private val levels = FloatArray(lead.size)
    private val room = FloatArray(32)
    private val trail = if (command) 28 else 5
    private val buffer = ShortArray(BLOCK * if (command) 313 else 84)
    private var roomCount = 0
    private var written = 0
    private var cursor = 0
    private var quiet = 0
    private var speech = 0
    private var noise = 0f
    private var overflow = false
    private var silentBlocks = 0

    fun add(block: ShortArray, models: WakeModels): WakeClip? {
        val level = rms(block)
        // Bypass the neural VAD in sustained silence. Flush its context at the transition.
        if (written == 0 && level < if (command) 18f else 36f) {
            if (silentBlocks == 2) models.reset()
            silentBlocks = (silentBlocks + 1).coerceAtMost(3)
        } else {
            silentBlocks = 0
        }
        val probability = if (silentBlocks >= 3) 0f else models.speechProbability(block, if (command) 2f else 1f)
        return add(block, level, probability)
    }

    internal fun add(block: ShortArray, level: Float, probability: Float): WakeClip? {
        // Reuse the RMS already computed for segmentation. Map about -56..-16 dBFS to 0..1.
        if (command) onCommandLevel?.invoke(((log10(level.coerceAtLeast(1f)) - 1.7f) / 2f).coerceIn(0f, 1f))
        if (written == 0) {
            if (probability < .5f) {
                if (cursor >= lead.size) {
                    room[roomCount % room.size] = levels[cursor % lead.size]
                    roomCount++
                }
                block.copyInto(lead[cursor % lead.size])
                levels[cursor % lead.size] = level
                cursor++
                return null
            }
            val count = minOf(room.size, roomCount)
            noise = if (count == 0) 0f else room.copyOf(count).sortedArray()[count / 2]
            for (i in max(0, cursor - lead.size) until cursor) append(lead[i % lead.size])
        }
        if (written < buffer.size) append(block) else overflow = true
        if (probability >= .32f) {
            speech++
            quiet = 0
        } else {
            quiet++
        }
        if (quiet < trail && !(command && written == buffer.size)) return null
        val result = when {
            speech < 3 -> null
            overflow -> WakeClip(buffer.copyOf(), noise)
            else -> trim()
        }
        written = 0
        quiet = 0
        speech = 0
        cursor = 0
        overflow = false
        buffer.fill(0)
        return result
    }

    private fun append(block: ShortArray) {
        block.copyInto(buffer, written)
        written += BLOCK
    }

    /** A late start can reach the wall-clock limit before the PCM buffer fills. Keep it for review. */
    fun finish(): WakeClip? {
        if (!command || speech < 3) return null
        return trim().also {
            buffer.fill(0)
            written = 0
            speech = 0
        }
    }

    private fun trim(): WakeClip {
        // Resolve wake boundaries to 8 ms to reduce variation from the microphone block phase.
        val step = if (command) BLOCK else BLOCK / 4
        val threshold = if (command) maxOf(36f, noise * 1.4f) else maxOf(75f, noise * 1.8f, rms(buffer, length = written) * .12f)
        var start = 0
        var end = written
        fun quietBlock(i: Int) = rms(buffer, i, step) < threshold
        while (start + step < end && quietBlock(start)) start += step
        while (end > start + step && quietBlock(end - step)) end -= step
        val pad = if (command) 5 * BLOCK else 2 * step
        return WakeClip(
            buffer.copyOfRange(max(0, start - pad), minOf(written, end + pad)),
            noise,
            truncated = command && quiet < trail,
        )
    }
}
