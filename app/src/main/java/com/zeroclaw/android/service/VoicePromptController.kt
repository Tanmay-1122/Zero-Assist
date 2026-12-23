/*
 * Copyright 2026 Zero-Assist Community
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 */

package com.zeroclaw.android.service

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** Lifecycle phase of in-app prompt dictation. */
enum class VoicePromptPhase {
    /** No dictation session in progress. */
    IDLE,

    /** Microphone is open and the recognizer is streaming partial transcripts. */
    LISTENING,

    /** User asked to finish; waiting briefly for the recognizer's final transcript. */
    FINISHING,
}

/**
 * One-shot result of a dictation session.
 *
 * @property id Monotonic identifier so the UI consumes each completion once.
 * @property text Text to place in the prompt field (base draft when cancelled).
 * @property autoSubmitted True when [VoicePromptController] already submitted the prompt.
 * @property cancelled True when the session was cancelled, failed, or produced no speech.
 */
data class VoicePromptCompletion(
    val id: Long,
    val text: String,
    val autoSubmitted: Boolean = false,
    val cancelled: Boolean = false,
)

/**
 * Observable state for the chat input's voice dictation mode.
 *
 * @property phase Current dictation phase.
 * @property baseText Draft text that was already in the input when dictation started.
 * @property partialTranscript Latest recognized words for this session.
 * @property liveText Prompt field contents while dictating (base draft plus partial transcript).
 * @property soundLevel Normalized microphone loudness (0f..1f) for waveform animation.
 * @property errorMessage Transient user-facing error to surface in a snackbar.
 * @property completion Last completed session result awaiting UI acknowledgement.
 */
data class VoicePromptState(
    val phase: VoicePromptPhase = VoicePromptPhase.IDLE,
    val baseText: String = "",
    val partialTranscript: String = "",
    val liveText: String = "",
    val soundLevel: Float = 0f,
    val errorMessage: String? = null,
    val completion: VoicePromptCompletion? = null,
) {
    /** True while listening or finalizing. */
    val isActive: Boolean
        get() = phase != VoicePromptPhase.IDLE

    /** True only while the microphone is actively capturing speech. */
    val isListening: Boolean
        get() = phase == VoicePromptPhase.LISTENING

    /** True while waiting for the recognizer to finalize after the user tapped done. */
    val isFinishing: Boolean
        get() = phase == VoicePromptPhase.FINISHING
}

/**
 * Appends a spoken transcript to any draft text already in the input field.
 */
internal fun combineVoicePromptText(
    baseText: String,
    transcript: String,
): String {
    val spoken = transcript.trim()
    if (spoken.isEmpty()) return baseText
    val draft = baseText.trimEnd()
    return if (draft.isEmpty()) spoken else "$draft $spoken"
}

/**
 * Drives dictation for the chat prompt field using the shared [LocalSpeechRecognizer].
 *
 * Partial transcripts update [VoicePromptState.liveText] in real time. When a final
 * transcript arrives, blank-draft prompts are auto-submitted (when [canAutoSubmit]
 * allows it) so the user can simply speak a prompt; otherwise the transcript is
 * handed back to the UI as a draft to review and edit.
 */
class VoicePromptController(
    private val recognizer: LocalSpeechRecognizer,
    private val scope: CoroutineScope,
    private val canAutoSubmit: () -> Boolean,
    private val onAutoSubmit: (String) -> Unit,
    private val finishGraceMillis: Long = DEFAULT_VOICE_FINISH_GRACE_MS,
) {
    private val _state = MutableStateFlow(VoicePromptState())

    /** Current dictation state collected by the chat UI. */
    val state: StateFlow<VoicePromptState> = _state.asStateFlow()

    private var listenJob: Job? = null
    private var levelJob: Job? = null
    private var finishTimeoutJob: Job? = null
    private var sessionGeneration = 0L
    private var nextCompletionId = 0L

    /**
     * Starts a dictation session, preserving any [baseText] already typed.
     */
    fun start(baseText: String) {
        if (_state.value.isActive) return
        val generation = ++sessionGeneration
        _state.value =
            VoicePromptState(
                phase = VoicePromptPhase.LISTENING,
                baseText = baseText,
                liveText = baseText,
            )
        startLevelCollection(generation)
        listenJob =
            scope.launch {
                try {
                    recognizer.listen().collect { event ->
                        if (generation != sessionGeneration) return@collect
                        handleRecognitionEvent(event)
                    }
                    if (generation == sessionGeneration && _state.value.isActive) {
                        resolveFromPartialOrFail()
                    }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (error: Throwable) {
                    if (generation == sessionGeneration && _state.value.isActive) {
                        fail(
                            error.message?.takeIf { it.isNotBlank() }
                                ?: "Voice input stopped unexpectedly.",
                        )
                    }
                }
            }
    }

    /**
     * Asks the recognizer to finalize the current utterance.
     *
     * If no final transcript arrives within [finishGraceMillis], the latest partial
     * transcript is promoted so the session never stalls.
     */
    fun finish() {
        if (_state.value.phase != VoicePromptPhase.LISTENING) return
        val generation = sessionGeneration
        _state.update { it.copy(phase = VoicePromptPhase.FINISHING, soundLevel = 0f) }
        finishTimeoutJob?.cancel()
        finishTimeoutJob =
            scope.launch {
                delay(finishGraceMillis)
                if (generation == sessionGeneration && _state.value.phase == VoicePromptPhase.FINISHING) {
                    resolveFromPartialOrFail()
                }
            }
        runCatching { recognizer.finish() }.onFailure {
            if (generation == sessionGeneration && _state.value.isActive) {
                resolveFromPartialOrFail()
            }
        }
    }

    /**
     * Cancels dictation and restores the draft text that existed before speaking.
     */
    fun cancel() {
        val current = _state.value
        if (!current.isActive) return
        finishSession(
            liveText = current.baseText,
            partialTranscript = "",
            completionText = current.baseText,
            autoSubmitted = false,
            cancelled = true,
        )
    }

    /**
     * Stops dictation and resets state without emitting a completion (used when the UI leaves).
     */
    fun abort() {
        if (!_state.value.isActive) return
        stopResources()
        _state.value = VoicePromptState()
    }

    /**
     * Clears [VoicePromptState.completion] once the UI has applied it.
     */
    fun consumeCompletion(id: Long) {
        _state.update { current ->
            if (current.completion?.id == id) current.copy(completion = null) else current
        }
    }

    /**
     * Clears [VoicePromptState.errorMessage] once the UI has shown it.
     */
    fun dismissError() {
        _state.update { current ->
            if (current.errorMessage == null) current else current.copy(errorMessage = null)
        }
    }

    private fun startLevelCollection(generation: Long) {
        levelJob?.cancel()
        levelJob =
            scope.launch {
                recognizer.soundLevel.collect { level ->
                    if (generation == sessionGeneration && _state.value.isListening) {
                        _state.update { it.copy(soundLevel = level.coerceIn(0f, 1f)) }
                    }
                }
            }
    }

    private fun handleRecognitionEvent(event: SpeechRecognitionEvent) {
        when (event) {
            is SpeechRecognitionEvent.PartialTranscript -> {
                val partial = event.text.trim()
                if (partial.isEmpty()) return
                _state.update { current ->
                    if (!current.isListening) {
                        current
                    } else {
                        current.copy(
                            partialTranscript = partial,
                            liveText = combineVoicePromptText(current.baseText, partial),
                        )
                    }
                }
            }
            is SpeechRecognitionEvent.FinalTranscript -> completeWithTranscript(event.text)
            is SpeechRecognitionEvent.Error -> fail(event.message)
        }
    }

    private fun resolveFromPartialOrFail() {
        val partial = _state.value.partialTranscript.trim()
        if (partial.isNotBlank()) {
            completeWithTranscript(partial)
        } else {
            fail("No speech was recognized.")
        }
    }

    private fun completeWithTranscript(rawTranscript: String) {
        val current = _state.value
        val transcript = rawTranscript.trim()
        if (transcript.isEmpty()) {
            fail("No speech was recognized.")
            return
        }
        val combined = combineVoicePromptText(current.baseText, transcript)
        val shouldAutoSubmit = current.baseText.isBlank() && canAutoSubmit()
        if (shouldAutoSubmit) {
            runCatching { onAutoSubmit(combined) }.onFailure { error ->
                finishSession(
                    liveText = combined,
                    partialTranscript = transcript,
                    completionText = combined,
                    autoSubmitted = false,
                    cancelled = false,
                    errorMessage =
                        error.message?.takeIf { it.isNotBlank() }
                            ?: "Could not send the voice prompt.",
                )
                return
            }
        }
        finishSession(
            liveText = combined,
            partialTranscript = transcript,
            completionText = combined,
            autoSubmitted = shouldAutoSubmit,
            cancelled = false,
        )
    }

    private fun fail(message: String) {
        val current = _state.value
        val cleaned = message.trim().ifEmpty { "Voice input failed." }
        finishSession(
            liveText = current.baseText,
            partialTranscript = "",
            completionText = current.baseText,
            autoSubmitted = false,
            cancelled = true,
            errorMessage = cleaned,
        )
    }

    private fun finishSession(
        liveText: String,
        partialTranscript: String,
        completionText: String,
        autoSubmitted: Boolean,
        cancelled: Boolean,
        errorMessage: String? = null,
    ) {
        val baseText = _state.value.baseText
        stopResources()
        val completion =
            VoicePromptCompletion(
                id = ++nextCompletionId,
                text = completionText,
                autoSubmitted = autoSubmitted,
                cancelled = cancelled,
            )
        _state.value =
            VoicePromptState(
                phase = VoicePromptPhase.IDLE,
                baseText = baseText,
                partialTranscript = partialTranscript,
                liveText = liveText,
                soundLevel = 0f,
                errorMessage = errorMessage,
                completion = completion,
            )
    }

    private fun stopResources() {
        sessionGeneration += 1
        finishTimeoutJob?.cancel()
        finishTimeoutJob = null
        levelJob?.cancel()
        levelJob = null
        val job = listenJob
        listenJob = null
        runCatching { recognizer.stop() }
        job?.cancel()
    }
}

/** Grace period after the user taps done before falling back to the latest partial transcript. */
internal const val DEFAULT_VOICE_FINISH_GRACE_MS = 2_500L
