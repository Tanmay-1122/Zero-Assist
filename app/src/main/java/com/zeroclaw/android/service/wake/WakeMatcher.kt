/* Copyright 2026 Zero-Assist Community. MIT License. */
package com.zeroclaw.android.service.wake

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

internal const val ENROLLMENT_COUNT = 4

internal class SampleRejected(message: String) : Exception(message)

internal data class WakeSample(val sound: Array<FloatArray>, val speaker: FloatArray)

internal data class WakeProfile(
    val name: String,
    val samples: List<WakeSample>,
    val sensitivity: Int = 50,
) {
    init {
        require(name.isNotBlank() && name.length <= 48)
        require(samples.size == ENROLLMENT_COUNT && sensitivity in 0..100)
    }

    private val centroid = unit(FloatArray(SPEAKER_SIZE) { i -> samples.sumOf { it.speaker[i].toDouble() }.toFloat() })

    // Calibrate from *other* takes. Keep hard bounds even when enrollment varies.
    private val typicalSound = samples.mapIndexed { index, a ->
        samples.filterIndexed { i, _ -> i != index }.map { soundDistance(a.sound, it.sound) }.sorted()[1]
    }.average().toFloat()
    private val typicalVoice = samples.mapIndexed { index, a ->
        samples.filterIndexed { i, _ -> i != index }.map { dot(a.speaker, it.speaker) }.average()
    }.average().toFloat()
    private val adjustment = (sensitivity - 50) / 50f
    val soundLimit = (typicalSound * 2.15f - .015f).coerceIn(.10f, .39f) + adjustment * .055f
    // Sensitivity can relax an unusually strict enrollment, but preserve the speaker floor.
    val voiceLimit = ((typicalVoice * .76f).coerceIn(.46f, .63f) - adjustment * .08f).coerceAtLeast(.46f)

    fun match(banks: Array<FloatArray>, speaker: () -> FloatArray): WakeMatch {
        val sound = WakeFeatures.pronunciation(banks)
        // Two votes prevent one atypical sample from acting as a second wake word.
        val distance = samples.map { soundDistance(sound, it.sound) }.sorted()[1]
        if (!distance.isFinite() || distance > soundLimit) return WakeMatch.WrongName
        val embedding = speaker()
        val score = dot(embedding, centroid)
        // If the pronunciation is borderline, require stronger speaker evidence.
        val margin = (distance - soundLimit + .06f).coerceAtLeast(0f)
        return if (score.isFinite() && score >= voiceLimit + margin) WakeMatch.Accepted else WakeMatch.WrongSpeaker
    }
}

internal enum class WakeMatch { Accepted, WrongName, WrongSpeaker }

internal fun enrollmentProblem(previous: List<WakeSample>, next: WakeSample): String? {
    if (previous.isEmpty()) return null
    val majority = previous.size / 2 + 1
    if (previous.count { soundDistance(it.sound, next.sound) <= .39f } < majority) {
        return "That sounded different. Say just the same name at a natural pace."
    }
    if (previous.count { dot(it.speaker, next.speaker) >= .36f } < majority) {
        return "The voice changed. Use your own voice at the same distance."
    }
    return null
}

/** Banded dynamic time warping. Penalize stretches and require both ends of the utterance. */
internal fun soundDistance(a: Array<FloatArray>, b: Array<FloatArray>): Float {
    if (min(a.size, b.size) * 1.65f < max(a.size, b.size)) return 1f
    var last = FloatArray(b.size + 1) { Float.POSITIVE_INFINITY }
    var row = last.copyOf()
    last[0] = 0f
    val radius = max(3, b.size / 4)
    for (i in 1..a.size) {
        row.fill(Float.POSITIVE_INFINITY)
        val center = i * b.size / a.size
        for (j in max(1, center - radius)..min(b.size, center + radius)) {
            val cost = 1 - dot(a[i - 1], b[j - 1]).coerceIn(-1f, 1f)
            row[j] = min(last[j - 1] + 2 * cost, min(last[j], row[j - 1]) + cost + .09f)
        }
        val swap = last
        last = row
        row = swap
    }
    return last[b.size] / (a.size + b.size)
}

internal fun rms(samples: ShortArray, start: Int = 0, length: Int = samples.size): Float {
    var energy = 0.0
    for (i in start until start + length) energy += (samples[i].toInt() * samples[i]).toDouble()
    return sqrt(energy / length).toFloat()
}

internal data class WakeClip(val pcm: ShortArray, val noiseRms: Float, val truncated: Boolean = false) {
    fun problem(enrolling: Boolean): String? {
        val level = rms(pcm)
        return when {
            pcm.size < SAMPLE_RATE / 4 -> "Too short. Try a name with two or more syllables."
            pcm.size > SAMPLE_RATE * 2.4 -> "Too long. Say only the name, then pause."
            level < (if (enrolling) 230 else 105) -> "Too quiet. Move closer and speak clearly."
            pcm.count { abs(it.toInt()) >= 32_700 } > pcm.size / 100 -> "Audio clipped. Move back a little."
            level < noiseRms * (if (enrolling) 4f else 2f) -> "Too noisy. Find a quieter spot."
            else -> null
        }
    }
}
