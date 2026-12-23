/* Copyright 2026 Zero-Assist Community. MIT License. */
package com.zeroclaw.android.service.wake

import kotlin.math.abs
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class WakeChimeTest {
    @Test
    fun `cue is audible with two distinct rising pitches and no clipping or clicks`() {
        val pcm = WakeChime.generate()
        assertEquals(240 * WakeChime.RATE / 1000, pcm.size)
        assertTrue(rms(pcm) > 14_000f)
        assertTrue(pcm.maxOf { abs(it.toInt()) } in 26_000..32_000)
        val split = WakeChime.RATE / 10
        for (i in listOf(0, split - 1, split, pcm.lastIndex)) assertTrue(abs(pcm[i].toInt()) < 4)
        fun frequency(start: Int, end: Int): Int =
            (start + 1 until end).count { pcm[it - 1] <= 0 && pcm[it] > 0 } * WakeChime.RATE / (end - start)
        assertTrue(frequency(0, split) in 770..800)
        assertTrue(frequency(split, pcm.size) in 1160..1190)
    }
}
