/* Copyright 2026 Zero-Assist Community. MIT License. */
package com.zeroclaw.android.service.wake

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.ln
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

internal const val SAMPLE_RATE = 16_000
internal const val BANDS = 80
internal const val SPEAKER_SIZE = 256
internal const val CEPSTRA = 16
internal const val FRAME_SIZE = CEPSTRA * 2

/** Separate WeSpeaker and NeMo feature paths sharing a 512-point FFT. Input is PCM16. */
internal object WakeFeatures {
    private const val WINDOW = 400 // 25 ms
    private const val HOP = 160 // 10 ms
    private const val FFT = 512
    private val hann = DoubleArray(WINDOW) { 0.5 - 0.5 * cos(2 * PI * it / (WINDOW - 1)) }
    private val window = DoubleArray(WINDOW) { hann[it].pow(.85) }
    private val realTwiddle = DoubleArray(FFT / 2) { cos(2 * PI * it / FFT) }
    private val imaginaryTwiddle = DoubleArray(FFT / 2) { -sin(2 * PI * it / FFT) }
    private val reverse = IntArray(FFT) { Integer.reverse(it) ushr (32 - Integer.numberOfTrailingZeros(FFT)) }
    private val dct = Array(CEPSTRA) { c ->
        FloatArray(BANDS) { cos(PI * (c + 1) * (it + .5) / BANDS).toFloat() }
    }

    private fun mel(hz: Double) = 1127 * ln(1 + hz / 700)

    // Each frequency contributes to at most two adjacent triangular filters.
    private val melBin = DoubleArray(FFT / 2) {
        (mel(it * SAMPLE_RATE.toDouble() / FFT) - mel(20.0)) * (BANDS + 1) / (mel(8000.0) - mel(20.0))
    }

    /** Keep Kaldi features stable for existing wake profiles and WeSpeaker. */
    fun banks(pcm: ShortArray): Array<FloatArray> {
        require(pcm.size >= WINDOW)
        val real = DoubleArray(FFT)
        val imag = DoubleArray(FFT)
        val samples = DoubleArray(WINDOW)
        return Array((pcm.size + HOP / 2) / HOP) { frame ->
            val start = frame * HOP + (HOP - WINDOW) / 2
            for (i in samples.indices) {
                val p = start + i
                val reflected = when {
                    p < 0 -> -p - 1
                    p >= pcm.size -> 2 * pcm.size - p - 1
                    else -> p
                }
                samples[i] = pcm[reflected].toDouble()
            }
            val dc = samples.average()
            real.fill(0.0)
            imag.fill(0.0)
            var previous = samples[0] - dc
            for (i in samples.indices) {
                val sample = samples[i] - dc
                real[reverse[i]] = (sample - .97 * previous) * window[i]
                previous = sample
            }
            fft(real, imag)
            val sums = FloatArray(BANDS)
            for (i in melBin.indices) {
                val right = melBin[i].toInt()
                val fraction = melBin[i] - right
                val power = real[i] * real[i] + imag[i] * imag[i]
                if (right in 1..BANDS) sums[right - 1] += (power * (1 - fraction)).toFloat()
                if (right in sums.indices && fraction > 0) sums[right] += (power * fraction).toFloat()
            }
            for (i in sums.indices) sums[i] = ln(sums[i].coerceAtLeast(1.1920929e-7f))
            sums
        }
    }

    // NeMo uses area-normalized Slaney filters, linear below 1 kHz and logarithmic above.
    // Store only the bins inside each triangle, and allocate them only on first transcription.
    private class Filter(val first: Int, val weights: DoubleArray)
    private val commandFilters by lazy {
        val logStep = ln(6.4) / 27
        val melMax = 15 + ln(SAMPLE_RATE / 2_000.0) / logStep
        val edges = DoubleArray(BANDS + 2) { i ->
            val m = i * melMax / (BANDS + 1)
            if (m < 15) m * 200 / 3 else 1_000 * kotlin.math.exp((m - 15) * logStep)
        }
        val hzPerBin = SAMPLE_RATE.toDouble() / FFT
        Array(BANDS) { band ->
            val left = edges[band]
            val mid = edges[band + 1]
            val right = edges[band + 2]
            val first = (left / hzPerBin).toInt() + 1
            val last = (right / hzPerBin).toInt().coerceAtMost(FFT / 2)
            Filter(first, DoubleArray(last - first + 1) { offset ->
                val hz = (first + offset) * hzPerBin
                val weight = minOf((hz - left) / (mid - left), (right - hz) / (right - mid))
                weight * 2 / (right - left)
            })
        }
    }

    /** Centered Hann frames, continuous pre-emphasis and a linear-power log guard for NeMo. */
    fun commandBanks(pcm: ShortArray): Array<FloatArray> {
        require(pcm.size >= WINDOW)
        val filters = commandFilters
        val real = DoubleArray(FFT)
        val imag = DoubleArray(FFT)
        val power = DoubleArray(FFT / 2 + 1)
        return Array(pcm.size / HOP) { frame ->
            val start = frame * HOP - WINDOW / 2
            real.fill(0.0)
            imag.fill(0.0)
            for (i in maxOf(0, -start) until minOf(WINDOW, pcm.size - start)) {
                val p = start + i
                val previous = if (p == 0) 0.0 else pcm[p - 1].toDouble()
                real[reverse[i]] = (pcm[p] - .97 * previous) * hann[i] / 32768.0
            }
            fft(real, imag)
            for (i in power.indices) power[i] = real[i] * real[i] + imag[i] * imag[i]
            FloatArray(BANDS) { band ->
                val filter = filters[band]
                var energy = 0.0
                for (i in filter.weights.indices) energy += power[filter.first + i] * filter.weights[i]
                ln(energy + 1.0 / (1 shl 24)).toFloat()
            }
        }
    }

    private fun fft(real: DoubleArray, imag: DoubleArray) {
        var half = 1
        while (half < FFT) {
            val stride = FFT / (2 * half)
            for (start in 0 until FFT step 2 * half) {
                for (j in 0 until half) {
                    val a = start + j
                    val b = a + half
                    val c = realTwiddle[j * stride]
                    val s = imaginaryTwiddle[j * stride]
                    val r = real[b] * c - imag[b] * s
                    val i = real[b] * s + imag[b] * c
                    real[b] = real[a] - r
                    imag[b] = imag[a] - i
                    real[a] += r
                    imag[a] += i
                }
            }
            half *= 2
        }
    }

    /** WeSpeaker expects [time, mel] mean-normalized; NeMo expects [mel, time] standardized. */
    fun modelInput(banks: Array<FloatArray>, command: Boolean): FloatArray {
        val result = FloatArray(banks.size * BANDS)
        for (b in 0 until BANDS) {
            val mean = banks.sumOf { it[b].toDouble() } / banks.size
            val scale = if (command) {
                sqrt(banks.sumOf { (it[b] - mean).pow(2) } / (banks.size - 1).coerceAtLeast(1)) + 1e-5
            } else {
                1.0
            }
            for (t in banks.indices) {
                val index = if (command) b * banks.size + t else t * BANDS + b
                result[index] = ((banks[t][b] - mean) / scale).toFloat()
            }
        }
        return result
    }

    /** Time-varying pronunciation. Omit absolute volume, smooth over 30 ms and include spectral motion. */
    fun pronunciation(banks: Array<FloatArray>): Array<FloatArray> {
        val cepstra = Array(banks.size) { t ->
            // Limit the influence of very weak bins (e.g. mic roll-off) to a 60 dB range.
            val peak = banks[t].maxOrNull()!!
            val relative = FloatArray(BANDS) { (banks[t][it] - peak).coerceAtLeast(-13.82f) }
            FloatArray(CEPSTRA) { dot(relative, dct[it]) }
        }
        val mean = FloatArray(CEPSTRA) { k -> cepstra.sumOf { it[k].toDouble() }.toFloat() / cepstra.size }
        fun frame(i: Int) = cepstra[i.coerceIn(cepstra.indices)]
        return Array((banks.size + 1) / 2) { i ->
            val t = i * 2
            val features = FloatArray(FRAME_SIZE)
            for (k in 0 until CEPSTRA) {
                features[k] = (frame(t - 1)[k] + frame(t)[k] + frame(t + 1)[k]) / 3 - .65f * mean[k]
                features[CEPSTRA + k] = .4f * (frame(t + 2)[k] - frame(t - 2)[k])
            }
            unit(features)
        }
    }
}

internal fun dot(a: FloatArray, b: FloatArray): Float {
    var sum = 0f
    for (i in a.indices) sum += a[i] * b[i]
    return sum
}

internal fun unit(vector: FloatArray): FloatArray {
    val norm = sqrt(dot(vector, vector))
    if (!norm.isFinite() || norm <= 1e-6f) throw SampleRejected("No usable voice signal. Please try again.")
    for (i in vector.indices) vector[i] /= norm
    return vector
}
