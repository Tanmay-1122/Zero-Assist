/* Copyright 2026 Zero-Assist Community. MIT License. */
package com.zeroclaw.android.service.wake

import android.Manifest
import android.annotation.SuppressLint
import android.app.KeyguardManager
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.PowerManager
import android.os.SystemClock
import android.provider.Settings
import com.zeroclaw.android.service.LocalSpeechRecognizer
import com.zeroclaw.android.service.SpeechRecognitionEvent
import com.zeroclaw.android.service.VoiceTurnTrace
import com.zeroclaw.android.service.VoiceWakeupDetector
import com.zeroclaw.android.service.VoiceWakeupDetectorStatus
import com.zeroclaw.android.service.withAssistantAudioFocus
import java.io.Closeable
import java.io.FileInputStream
import java.nio.channels.FileChannel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

internal class PersonalWakeDetector(
    private val context: Context,
    scope: CoroutineScope,
    private val appUnlocked: () -> Boolean,
) : VoiceWakeupDetector, WakeCommandSource {
    val profiles = WakeProfileStore(context, scope)
    override val inbox = WakeInbox(
        unlocked = ::unlocked,
        clock = SystemClock::elapsedRealtime,
        overlayAllowed = { Settings.canDrawOverlays(context) },
    )
    private val _commandLevel = MutableStateFlow(0f)
    override val commandLevel = _commandLevel.asStateFlow()

    fun unlocked(): Boolean {
        val keyguard = context.getSystemService(KeyguardManager::class.java) ?: return false
        return appUnlocked() && !keyguard.isKeyguardLocked && !keyguard.isDeviceLocked &&
            context.getSystemService(PowerManager::class.java)?.isInteractive == true
    }

    val activity = MutableStateFlow<String?>(null)
    override fun reportStartFailure(message: String) {
        activity.value = message
    }

    private val mic = WakeMicrophone()
    override val status = profiles.state.map { state ->
        val ready = state.profile != null
        VoiceWakeupDetectorStatus(
            available = ready,
            foregroundServiceReady = ready,
            requiresRecordAudioPermission = true,
            message = when {
                state.loading -> "Checking your wake profile…"
                state.unreadable -> "Could not read the wake profile. Delete it and record again."
                ready -> "Your wake profile is ready."
                else -> "Record a name and your voice to enable wake-up."
            },
        )
    }.stateIn(scope, SharingStarted.Eagerly, VoiceWakeupDetectorStatus.Unavailable)

    private fun model(name: String) = context.assets.openFd("wake/$name.onnx").use { fd ->
        FileInputStream(fd.fileDescriptor).use {
            it.channel.map(FileChannel.MapMode.READ_ONLY, fd.startOffset, fd.length)
        }
    }

    fun coordinate(recognizer: LocalSpeechRecognizer): LocalSpeechRecognizer =
        object : LocalSpeechRecognizer by recognizer {
            override val coordinatesWakeMicrophone = true

            override fun listen(): Flow<SpeechRecognitionEvent> = flow {
                mic.foregroundUse { emitAll(recognizer.listen()) }
            }

            override fun listen(trace: VoiceTurnTrace): Flow<SpeechRecognitionEvent> = flow {
                mic.foregroundUse { emitAll(recognizer.listen(trace)) }
            }
        }

    suspend fun sample(previous: List<WakeSample>, ready: () -> Unit): WakeSample =
        recordOnce(ready, enrolling = true) { models, clip ->
            val sample = models.enroll(clip)
            enrollmentProblem(previous, sample)?.let { throw SampleRejected(it) }
            sample
        }

    suspend fun test(profile: WakeProfile, ready: () -> Unit): WakeMatch =
        recordOnce(ready, enrolling = false) { models, clip -> models.match(profile, clip) }

    private suspend fun <T> recordOnce(
        ready: () -> Unit,
        enrolling: Boolean,
        evaluate: (WakeModels, WakeClip) -> T,
    ): T = withContext(Dispatchers.IO) {
        mic.foregroundUse {
            WakeModels(::model).use { models ->
                models.prepareListening()
                val clip = Microphone(context).use { microphone ->
                    val segments = microphone.measureRoom(models)
                    withContext(Dispatchers.Main.immediate) { ready() }
                    microphone.next(models, segments, maxBlocks = 188)
                } ?: throw SampleRejected("No clear speech. Move closer, reduce background noise and try again.")
                try {
                    clip.problem(enrolling)?.let { throw SampleRejected(it) }
                    evaluate(models, clip)
                } finally {
                    clip.pcm.fill(0)
                }
            }
        }
    }

    /** This coroutine, including any outstanding capture, is a child of the microphone service. */
    override suspend fun listen() = withContext(Dispatchers.IO) {
        WakeModels(::model).use { models ->
            models.prepareListening()
            mic.listen(paused = { activity.value = "Paused while the microphone is in use." }) {
                while (currentCoroutineContext().isActive) {
                    models.reset()
                    awaitWake(models)
                    currentCoroutineContext().ensureActive()
                    captureCommand(models)
                    delay(900)
                }
            }
        }
    }

    private suspend fun awaitWake(models: WakeModels) {
        val segments = SpeechSegments()
        Microphone(context).use { microphone ->
            activity.value = "Listening locally for your wake name."
            while (currentCoroutineContext().isActive) {
                val clip = microphone.next(models, segments) ?: continue
                try {
                    val profile = profiles.state.value.profile ?: error("Wake profile unavailable.")
                    if (clip.problem(enrolling = false) == null && models.match(profile, clip) == WakeMatch.Accepted) return
                } finally {
                    clip.pcm.fill(0)
                }
            }
        }
    }

    suspend fun previewChime(): Boolean = withContext(Dispatchers.IO) {
        withAssistantAudioFocus(context.getSystemService(AudioManager::class.java), capture = false) {
            WakeChime.play { delay(8) }
        }
    }

    private suspend fun captureCommand(models: WakeModels) {
        // A fresh recorder prevents queued pre-activation audio from entering the command.
        models.reset()
        val id = inbox.begin()
        try {
            val command = withAssistantAudioFocus(context.getSystemService(AudioManager::class.java), capture = true) {
                Microphone(context).use { microphone ->
                    activity.value = "Listening for a command…"
                    if (!WakeChime.play { microphone.read() }) {
                        activity.value = "Couldn't play the chime. Listening will resume."
                        return@use null
                    }
                    inbox.startCommand(id)
                    val segments = SpeechSegments(command = true) { _commandLevel.value = it }
                    try {
                        microphone.next(models, segments, maxBlocks = 500) { inbox.turn.value?.id == id }
                    } finally {
                        _commandLevel.value = 0f
                    }
                }
            }
            if (command == null || command.pcm.size < SAMPLE_RATE / 6) {
                command?.pcm?.fill(0)
                activity.value = "No command captured. Listening will resume."
                return
            }
            inbox.record(id, command.pcm, command.truncated)
            activity.value = "Command ready. Tap to review within one minute."
            withTimeoutOrNull(REVIEW_MS) { inbox.turn.first { it?.id != id } }
        } finally {
            inbox.discard(id)
        }
    }

    override suspend fun transcribe(id: Long): String? = withContext(Dispatchers.Default) {
        val pcm = inbox.forTranscription(id) ?: return@withContext null
        try {
            val tokens = context.assets.open("wake/tokens.txt").bufferedReader().useLines { lines ->
                lines.map { it.substringBeforeLast(' ') }.toList()
            }
            WakeModels(::model).use { it.transcribe(pcm, tokens) }
        } finally {
            pcm.fill(0)
        }
    }
}

private class Microphone(context: Context) : Closeable {
    private val block = ShortArray(BLOCK)
    private val recorder: AudioRecord

    init {
        check(context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED)
        check(context.getSystemService(AudioManager::class.java)?.isMicrophoneMute != true)
        val minimum = AudioRecord.getMinBufferSize(SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        check(minimum > 0)
        @SuppressLint("MissingPermission")
        val source = AudioRecord(
            MediaRecorder.AudioSource.VOICE_RECOGNITION,
            SAMPLE_RATE,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT,
            maxOf(minimum, 32 * BLOCK),
        )
        recorder = source
        try {
            check(source.state == AudioRecord.STATE_INITIALIZED)
            source.startRecording()
            check(source.recordingState == AudioRecord.RECORDSTATE_RECORDING)
        } catch (e: Exception) {
            source.release()
            throw e
        }
    }

    suspend fun read() {
        var offset = 0
        while (offset < BLOCK) {
            currentCoroutineContext().ensureActive()
            val read = recorder.read(block, offset, BLOCK - offset, AudioRecord.READ_BLOCKING)
            check(read > 0) { "Microphone stopped ($read)." }
            offset += read
        }
    }

    // Collect half a second before prompting, so a quick response still has a noise estimate.
    suspend fun measureRoom(models: WakeModels): SpeechSegments {
        val segments = SpeechSegments()
        repeat(16) {
            read()
            val probability = models.speechProbability(block)
            if (probability >= .5f) throw SampleRejected("Wait for “Say” before speaking. Try again in a quiet room.")
            segments.add(block, rms(block), probability)
        }
        return segments
    }

    suspend fun next(
        models: WakeModels,
        segments: SpeechSegments,
        maxBlocks: Int = Int.MAX_VALUE,
        active: () -> Boolean = { true },
    ): WakeClip? {
        repeat(maxBlocks) {
            if (!active()) return null
            read()
            segments.add(block, models)?.let { return it }
        }
        return segments.finish()
    }

    override fun close() {
        runCatching { recorder.stop() }
        recorder.release()
        block.fill(0)
    }
}
