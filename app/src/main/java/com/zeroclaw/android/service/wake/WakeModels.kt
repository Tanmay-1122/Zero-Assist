/* Copyright 2026 Zero-Assist Community. MIT License. */
package com.zeroclaw.android.service.wake

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import java.io.Closeable
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.nio.LongBuffer

internal const val BLOCK = 512 // Silero V5: 32 ms of mono 16 kHz PCM, plus 64 previous samples.

/** One instance per microphone session. No shared recurrent state, microphone or network access. */
internal class WakeModels(private val model: (String) -> ByteBuffer) : Closeable {
    private val env = OrtEnvironment.getEnvironment()
    private val vad = lazy { Vad() }
    private val speaker = lazy { session("wespeaker") }

    private fun session(name: String) = OrtSession.SessionOptions().use { options ->
        options.setIntraOpNumThreads(1)
        options.setInterOpNumThreads(1)
        options.setCPUArenaAllocator(false)
        env.createSession(model(name), options)
    }

    fun prepareListening() {
        vad.value
        speaker.value
    }

    fun reset() {
        if (vad.isInitialized()) vad.value.reset()
    }

    fun speechProbability(pcm: ShortArray, gain: Float = 1f): Float = vad.value.score(pcm, gain)

    // At 31.25 frames/s, allocating native tensors and direct buffers per frame creates
    // sustained GC pressure. Pin the outputs and reuse the same five tensors until shutdown.
    private inner class Vad : Closeable {
        private val session = session("silero")
        private val input = direct(BLOCK + 64)
        private val state = direct(256)
        private val next = direct(256)
        private val probability = direct(1)
        private val inputs = mapOf(
            "input" to OnnxTensor.createTensor(env, input, longArrayOf(1, input.capacity().toLong())),
            "state" to OnnxTensor.createTensor(env, state, longArrayOf(2, 1, 128)),
            "sr" to integer(SAMPLE_RATE.toLong()),
        )
        private val outputs = mapOf(
            "output" to OnnxTensor.createTensor(env, probability, longArrayOf(1, 1)),
            "stateN" to OnnxTensor.createTensor(env, next, longArrayOf(2, 1, 128)),
        )

        private fun direct(size: Int) = ByteBuffer.allocateDirect(size * 4).order(ByteOrder.nativeOrder()).asFloatBuffer()

        fun score(pcm: ShortArray, gain: Float): Float {
            require(pcm.size == BLOCK)
            // Gain is only for detecting quieter commands. ASR and enrollment keep the original PCM.
            for (i in pcm.indices) input.put(i + 64, (pcm[i] * gain / 32768f).coerceIn(-1f, 1f))
            session.run(inputs, outputs).close()
            state.rewind()
            next.rewind()
            state.put(next)
            for (i in 0 until 64) input.put(i, input.get(BLOCK + i))
            return probability.get(0)
        }

        fun reset() {
            for (i in 0 until input.capacity()) input.put(i, 0f)
            for (i in 0 until state.capacity()) state.put(i, 0f)
        }

        override fun close() {
            reset()
            inputs.values.forEach { it.close() }
            outputs.values.forEach { it.close() }
            session.close()
        }
    }

    fun embedding(banks: Array<FloatArray>): FloatArray {
        val features = WakeFeatures.modelInput(banks, command = false)
        val vector = FloatArray(SPEAKER_SIZE)
        tensor(features, 1, banks.size.toLong(), BANDS.toLong()).use { x ->
            speaker.value.run(mapOf("feats" to x)).use { outputs ->
                (outputs[0] as OnnxTensor).floatBuffer.get(vector)
            }
        }
        return unit(vector)
    }

    fun enroll(clip: WakeClip): WakeSample {
        val banks = WakeFeatures.banks(clip.pcm)
        return WakeSample(WakeFeatures.pronunciation(banks), embedding(banks))
    }

    fun match(profile: WakeProfile, clip: WakeClip): WakeMatch {
        val banks = WakeFeatures.banks(clip.pcm)
        return try {
            profile.match(banks) { embedding(banks) }
        } catch (_: SampleRejected) {
            // A degenerate segment must not take the microphone service down.
            WakeMatch.WrongName
        }
    }

    private fun tensor(data: FloatArray, vararg shape: Long) =
        OnnxTensor.createTensor(env, FloatBuffer.wrap(data), shape)

    private fun integer(value: Long, vararg shape: Long) =
        OnnxTensor.createTensor(env, LongBuffer.wrap(longArrayOf(value)), shape)

    /** The command model is loaded only for a captured, verified turn after unlock. */
    fun transcribe(pcm: ShortArray, tokens: List<String>): String {
        require(tokens.size == 1025 && tokens.last() == "<blk>")
        val banks = WakeFeatures.commandBanks(pcm)
        val features = WakeFeatures.modelInput(banks, command = true)
        val frames = banks.size.toLong()
        return session("command").use { asr ->
            tensor(features, 1, BANDS.toLong(), frames).use { x ->
                integer(frames, 1).use { length ->
                    asr.run(mapOf("audio_signal" to x, "length" to length)).use { outputs ->
                        decodeCommand((outputs[0] as OnnxTensor).floatBuffer, tokens)
                    }
                }
            }
        }
    }

    override fun close() {
        if (vad.isInitialized()) vad.value.close()
        if (speaker.isInitialized()) speaker.value.close()
    }
}

/** Greedy CTC: collapse consecutive repeats before dropping blanks. */
internal fun decodeCommand(scores: FloatBuffer, tokens: List<String>): String {
    require(scores.remaining() % tokens.size == 0)
    val result = StringBuilder()
    var last = -1
    while (scores.hasRemaining()) {
        var best = 0
        var max = Float.NEGATIVE_INFINITY
        for (i in tokens.indices) {
            val score = scores.get()
            if (score > max) {
                max = score
                best = i
            }
        }
        if (best != last && best != 0 && best != tokens.lastIndex) result.append(tokens[best])
        last = best
    }
    return result.toString().replace('▁', ' ').trim()
}
