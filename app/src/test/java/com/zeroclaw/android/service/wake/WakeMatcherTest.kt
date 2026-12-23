/* Copyright 2026 Zero-Assist Community. MIT License. */
package com.zeroclaw.android.service.wake

import java.nio.FloatBuffer
import kotlin.math.PI
import kotlin.math.sin
import kotlin.math.sqrt
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class WakeMatcherTest {
    private val banks = WakeFeatures.banks(ShortArray(9600) { i ->
        (3000 * sin(2 * PI * (300 + i / 25) * i / SAMPLE_RATE)).toInt().toShort()
    })
    private val sound = WakeFeatures.pronunciation(banks)
    private val owner = FloatArray(SPEAKER_SIZE).apply { this[0] = 1f }
    private val other = FloatArray(SPEAKER_SIZE).apply { this[1] = 1f }
    private val samples = List(ENROLLMENT_COUNT) { WakeSample(sound, owner) }
    private val profile = WakeProfile("नोवा", samples)

    @Test
    fun `NeMo input matches reference centered Hann STFT and area normalized Slaney filters`() {
        val pcm = ShortArray(1600) { ((it * 83) % 2048 - 1024).toShort() }
        val command = WakeFeatures.commandBanks(pcm)
        assertEquals(10, command.size)
        // Independently computed with NumPy rfft, 80 Slaney triangles and sample std deviation.
        val frames = intArrayOf(0, 1, 5, 9)
        val bands = intArrayOf(0, 11, 40, 79)
        val energy = floatArrayOf(-13.943712f, -11.756068f, -9.208247f, -7.012047f)
        val normalized = floatArrayOf(2.623227f, -.093488f, .456323f, .272677f)
        val input = WakeFeatures.modelInput(command, command = true)
        for (i in frames.indices) {
            assertEquals(energy[i], command[frames[i]][bands[i]], .0001f)
            assertEquals(normalized[i], input[bands[i] * command.size + frames[i]], .0001f)
        }
        val silence = WakeFeatures.commandBanks(ShortArray(1600))
        assertTrue(WakeFeatures.modelInput(silence, command = true).all { it == 0f })
    }

    @Test
    fun `right name must also match the voice even at high sensitivity`() {
        assertEquals(WakeMatch.Accepted, profile.match(banks) { owner })
        assertEquals(WakeMatch.WrongSpeaker, profile.copy(sensitivity = 100).match(banks) { other })
        val marginal = FloatArray(SPEAKER_SIZE).apply {
            this[0] = .56f
            this[1] = sqrt(1f - this[0] * this[0])
        }
        assertEquals(WakeMatch.WrongSpeaker, profile.copy(sensitivity = 0).match(banks) { marginal })
        assertEquals(WakeMatch.Accepted, profile.copy(sensitivity = 100).match(banks) { marginal })
    }

    @Test
    fun `sensitivity cannot remove the speaker floor for a variable enrollment`() {
        val varied = List(ENROLLMENT_COUNT) { index ->
            val voice = FloatArray(SPEAKER_SIZE).apply {
                this[0] = sqrt(.5f)
                this[index + 1] = sqrt(.5f)
            }
            WakeSample(sound, voice)
        }
        val sensitive = WakeProfile("Nova", varied, sensitivity = 100)
        assertTrue(sensitive.voiceLimit >= .46f)
    }

    @Test
    fun `the display label never changes the acoustic decision`() {
        assertEquals(WakeMatch.Accepted, profile.copy(name = "明日").match(banks) { owner })
        assertTrue(profile.soundLimit < .2f)
        assertTrue(profile.copy(sensitivity = 100).soundLimit > profile.soundLimit)
        assertTrue(profile.copy(sensitivity = 0).voiceLimit > profile.voiceLimit)
    }

    @Test
    fun `a flat spectrum and nonfinite embeddings fail as unusable samples`() {
        assertThrows(SampleRejected::class.java) {
            WakeFeatures.pronunciation(WakeFeatures.banks(ShortArray(7200)))
        }
        assertThrows(SampleRejected::class.java) { unit(floatArrayOf(Float.NaN)) }
        assertEquals(WakeMatch.WrongSpeaker, profile.match(banks) { FloatArray(SPEAKER_SIZE) { Float.NaN } })
    }

    @Test
    fun `acoustic mismatch never runs expensive speaker inference`() {
        val result = profile.match(banks.copyOfRange(0, banks.size / 2)) { error("unexpected inference") }
        assertEquals(WakeMatch.WrongName, result)
    }

    @Test
    fun `inconsistent samples and incomplete profiles are rejected`() {
        assertNull(enrollmentProblem(samples.take(2), WakeSample(sound, owner)))
        assertNotNull(enrollmentProblem(samples.take(2), WakeSample(sound, other)))
        assertNotNull(enrollmentProblem(samples.take(2), WakeSample(sound.copyOfRange(0, 13), owner)))
        assertThrows(IllegalArgumentException::class.java) { profile.copy(samples = samples.take(2)) }
    }

    @Test
    fun `quality distinguishes quiet noisy clipped short and valid clips`() {
        fun problem(level: Int, noise: Float = 20f, length: Int = 8000) =
            WakeClip(ShortArray(length) { level.toShort() }, noise).problem(enrolling = true)
        assertTrue(problem(120)!!.contains("quiet"))
        assertTrue(problem(700, 200f)!!.contains("noisy"))
        assertTrue(problem(32767)!!.contains("clipped"))
        assertTrue(problem(900, length = 1600)!!.contains("short"))
        assertNull(problem(900))
    }

    @Test
    fun `profile codec preserves decision and rejects corrupt versions`() {
        val bytes = WakeProfileCodec.encode(profile)
        val result = WakeProfileCodec.decode(bytes)
        assertEquals(profile.name, result.name)
        assertEquals(profile.sensitivity, result.sensitivity)
        assertEquals(WakeMatch.Accepted, result.match(banks) { owner })
        bytes[0] = 5
        assertThrows(IllegalArgumentException::class.java) { WakeProfileCodec.decode(bytes) }
    }

    @Test
    fun `room noise is estimated before the speech onset and excludes pre-roll`() {
        val segments = SpeechSegments()
        val room = ShortArray(BLOCK) { 300 }
        val voice = ShortArray(BLOCK) { 900 }
        repeat(16) { segments.add(room, 300f, 0f) }
        repeat(6) { segments.add(voice, 900f, 0f) }
        repeat(12) { segments.add(voice, 900f, .9f) }
        repeat(4) { segments.add(room, 300f, 0f) }
        val clip = segments.add(room, 300f, 0f)!!
        assertEquals(300f, clip.noiseRms)
        assertTrue(clip.problem(enrolling = true)!!.contains("noisy"))
    }

    @Test
    fun `only command capture publishes normalized energy for the listening animation`() {
        val levels = mutableListOf<Float>()
        val standby = SpeechSegments { levels.add(it) }
        val command = SpeechSegments(command = true) { levels.add(it) }
        val block = ShortArray(BLOCK)
        standby.add(block, 3000f, .9f)
        assertTrue(levels.isEmpty())
        command.add(block, 0f, 0f)
        command.add(block, 500f, .9f)
        command.add(block, 32767f, .9f)
        assertEquals(0f, levels.first())
        assertTrue(levels[1] in 0.45f..0.55f)
        assertEquals(1f, levels.last())
    }

    @Test
    fun `command without an endpoint is flagged as incomplete at the buffer limit`() {
        val segments = SpeechSegments(command = true)
        val voice = ShortArray(BLOCK) { 900 }
        repeat(312) { assertNull(segments.add(voice, 900f, .9f)) }
        assertTrue(segments.add(voice, 900f, .9f)!!.truncated)
    }

    @Test
    fun `command recording tolerates a mid sentence pause and stops after silence`() {
        val segments = SpeechSegments(command = true)
        val voice = ShortArray(BLOCK) { 900 }
        val quiet = ShortArray(BLOCK)
        repeat(2) {
            repeat(12) { assertNull(segments.add(voice, 900f, .9f)) }
            repeat(24) { assertNull(segments.add(quiet, 0f, 0f)) }
        }
        repeat(3) { assertNull(segments.add(quiet, 0f, 0f)) }
        assertTrue(segments.add(quiet, 0f, 0f)!!.pcm.size >= 48 * BLOCK)
    }

    @Test
    fun `a soft command still in progress at the deadline is retained for review`() {
        val segments = SpeechSegments(command = true)
        val voice = ShortArray(BLOCK) { 54 }
        repeat(16) { assertNull(segments.add(voice, 54f, .92f)) }
        val partial = segments.finish()!!
        assertTrue(partial.truncated)
        assertEquals(16 * BLOCK, partial.pcm.size)
        assertNull(segments.finish())
        assertNull(SpeechSegments(command = true).finish())
    }

    @Test
    fun `VAD waits for endpoint and resets after long speech`() {
        val vad = SpeechSegments()
        val block = ShortArray(BLOCK) { 900 }
        val silence = ShortArray(BLOCK)
        repeat(105) { assertNull(vad.add(block, 900f, .9f)) }
        repeat(4) { assertNull(vad.add(silence, 0f, 0f)) }
        assertNotNull(vad.add(silence, 0f, 0f)!!.problem(enrolling = false))
        repeat(13) { assertNull(vad.add(block, 900f, .9f)) }
        repeat(4) { assertNull(vad.add(silence, 0f, 0f)) }
        assertNull(vad.add(silence, 0f, 0f)!!.problem(enrolling = true))
    }

    @Test
    fun `CTC merges repeats except across blanks`() {
        val tokens = listOf("<unk>", "▁go", "o", "d", "<blk>")
        val ids = listOf(1, 1, 4, 1, 2, 2, 3, 4)
        val scores = FloatBuffer.wrap(FloatArray(ids.size * tokens.size) { i ->
            if (i % tokens.size == ids[i / tokens.size]) 1f else 0f
        })
        assertEquals("go good", decodeCommand(scores, tokens))
    }
}
