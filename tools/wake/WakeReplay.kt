/* Copyright 2026 Zero-Assist Community. MIT License. */
package com.zeroclaw.android.service.wake

import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.channels.FileChannel
import javax.sound.sampled.AudioFormat
import javax.sound.sampled.AudioInputStream
import javax.sound.sampled.AudioSystem

/** Local JVM replay using the same models, segmentation and thresholds as the phone. */
fun main(args: Array<String>) {
    val assets = File("app/src/main/assets/wake")
    val corpus = File(args.first())
    val sensitivity = args.getOrNull(1)?.toInt() ?: 50
    fun files(group: String) = corpus.resolve(group).listFiles().orEmpty()
        .filter { it.extension.equals("wav", ignoreCase = true) }.sortedBy { it.name }
    WakeModels { name ->
        FileChannel.open(assets.resolve("$name.onnx").toPath()).use {
            it.map(FileChannel.MapMode.READ_ONLY, 0, it.size())
        }
    }.use { models ->
        val tokens by lazy { assets.resolve("tokens.txt").readLines().map { it.substringBeforeLast(' ') } }
        val single = corpus.resolve("command.wav")
        for (command in listOfNotNull(single.takeIf { it.exists() }) + files("commands")) {
            val samples = readPcm(command)
            println("Command ${command.name}: ${models.transcribe(samples, tokens)}")
            // Exercise the actual post-chime endpoint detector, including quieter versions.
            for (divisor in listOf(1, 4, 16)) {
                val clip = commandClip(samples, models, divisor)
                val result = if (clip == null) "miss" else models.transcribe(clip.pcm, tokens)
                println("Command capture 1/$divisor: $result")
            }
        }
        models.prepareListening()
        val enrollment = mutableListOf<WakeSample>()
        for (file in files("enroll")) {
            if (enrollment.size == ENROLLMENT_COUNT) break
            val clips = mutableListOf<WakeClip>()
            replay(file, models) { if (clips.size < 2) clips.add(it) }
            val clip = clips.singleOrNull()
            if (clip == null) {
                println("Rejected ${file.name}: expected one utterance")
                continue
            }
            val quality = clip.problem(enrolling = true)
            if (quality != null) {
                println("Rejected ${file.name}: $quality")
                continue
            }
            val sample = try {
                models.enroll(clip)
            } catch (e: SampleRejected) {
                println("Rejected ${file.name}: ${e.message}")
                continue
            }
            val problem = enrollmentProblem(enrollment, sample)
            if (problem == null) enrollment.add(sample) else println("Rejected ${file.name}: $problem")
        }
        require(enrollment.size == ENROLLMENT_COUNT) { "Need four valid enrollment WAVs; got ${enrollment.size}" }
        val profile = WakeProfile("replay", enrollment, sensitivity)
        println("Sound distance <= ${profile.soundLimit}; speaker similarity >= ${profile.voiceLimit} (+ up to 0.06 for borderline names)")
        for (group in listOf("positive", "other-speaker", "other-word", "ambient")) {
            var hits = 0
            var detected = 0
            var wrongSpeaker = 0
            var seconds = 0.0
            val distances = mutableListOf<Float>()
            val similarities = mutableListOf<Float>()
            val tests = files(group)
            for (file in tests) {
                var accepted = false
                seconds += replay(file, models) { clip ->
                    detected++
                    if (clip.problem(enrolling = false) != null) return@replay
                    if ("--scores" in args && group != "ambient") {
                        val sample = try {
                            models.enroll(clip)
                        } catch (_: SampleRejected) {
                            return@replay
                        }
                        distances.add(enrollment.map { soundDistance(it.sound, sample.sound) }.sorted()[1])
                        val centroid = unit(FloatArray(SPEAKER_SIZE) { i -> enrollment.sumOf { it.speaker[i].toDouble() }.toFloat() })
                        similarities.add(dot(centroid, sample.speaker))
                    }
                    when (models.match(profile, clip)) {
                        WakeMatch.Accepted -> {
                            if (group == "ambient" || !accepted) hits++
                            accepted = true
                        }
                        WakeMatch.WrongSpeaker -> wrongSpeaker++
                        WakeMatch.WrongName -> Unit
                    }
                }
            }
            println("$group: ${tests.size} files, ${seconds.toInt()} s, $detected segments, $hits hits, $wrongSpeaker speaker rejections")
            if (group == "ambient" && seconds > 0) println("  ${hits * 3600 / seconds} false wakes/hour")
            if (distances.isNotEmpty()) {
                fun quantiles(values: List<Float>) = listOf(0, 10, 50, 90, 100).map { values.sorted()[it * values.lastIndex / 100] }
                println("  ${distances.size} usable. min/p10/p50/p90/max sound ${quantiles(distances)}, voice ${quantiles(similarities)}")
            }
        }
    }
}

private fun commandClip(pcm: ShortArray, models: WakeModels, divisor: Int): WakeClip? {
    models.reset()
    val segments = SpeechSegments(command = true)
    val block = ShortArray(BLOCK)
    // One short pause before the command, and enough trailing silence to detect its end.
    for (start in -8 * BLOCK until pcm.size + 40 * BLOCK step BLOCK) {
        for (i in block.indices) block[i] = (pcm.getOrElse(start + i) { 0 } / divisor).toShort()
        segments.add(block, models)?.let { return it }
    }
    return segments.finish()
}

/** Stream long ambient WAVs with constant memory. Exclude boundary padding from measured time. */
private fun replay(file: File, models: WakeModels, onClip: (WakeClip) -> Unit): Double {
    models.reset()
    val vad = SpeechSegments()
    val block = ShortArray(BLOCK)
    val bytes = ByteArray(BLOCK * 2)
    val samples = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
    var frames = 0L
    fun feed() { vad.add(block, models)?.let(onClip) }
    repeat(15) { feed() }
    usePcm(file) { stream ->
        while (true) {
            val count = stream.readNBytes(bytes, 0, bytes.size)
            if (count == 0) break
            frames += count / 2
            bytes.fill(0, count)
            samples.rewind()
            samples.get(block)
            feed()
        }
    }
    block.fill(0)
    repeat(16) { feed() }
    return frames.toDouble() / SAMPLE_RATE
}

private fun <T> usePcm(file: File, block: (AudioInputStream) -> T): T {
    val format = AudioFormat(SAMPLE_RATE.toFloat(), 16, 1, true, false)
    return AudioSystem.getAudioInputStream(file).use { stream ->
        AudioSystem.getAudioInputStream(format, stream).use(block)
    }
}

private fun readPcm(file: File): ShortArray {
    val bytes = usePcm(file) { it.readNBytes(SAMPLE_RATE * 2 * 10) }
    return ShortArray(bytes.size / 2).also { ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer().get(it) }
}
