/*
 * Copyright 2026 Zero-Assist Community
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 */

package com.zeroclaw.android.service

import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class VoicePromptControllerTest {
    @Test
    fun `combines spoken text with existing draft`() {
        assertEquals("hello", combineVoicePromptText("", "  hello "))
        assertEquals("draft text", combineVoicePromptText("draft  ", "text"))
        assertEquals("draft", combineVoicePromptText("draft", "   "))
    }

    @Test
    fun `auto submits final transcript when starting from blank draft`() =
        runTest {
            val recognizer = FakeLocalSpeechRecognizer()
            val submitted = mutableListOf<String>()
            val controller = newController(recognizer, submitted)

            controller.start("")
            runCurrent()
            assertEquals(VoicePromptPhase.LISTENING, controller.state.value.phase)

            recognizer.emit(SpeechRecognitionEvent.PartialTranscript("open settings"))
            runCurrent()
            assertEquals("open settings", controller.state.value.liveText)
            assertEquals("open settings", controller.state.value.partialTranscript)

            recognizer.emit(SpeechRecognitionEvent.FinalTranscript("open settings now"))
            runCurrent()

            assertEquals(listOf("open settings now"), submitted)
            val state = controller.state.value
            assertEquals(VoicePromptPhase.IDLE, state.phase)
            assertFalse(state.isActive)
            val completion = state.completion
            assertTrue(completion != null && completion.autoSubmitted && !completion.cancelled)
            assertEquals("open settings now", completion?.text)
            assertEquals(1, recognizer.stopCalls)
        }

    @Test
    fun `preserves existing draft and does not auto submit`() =
        runTest {
            val recognizer = FakeLocalSpeechRecognizer()
            val submitted = mutableListOf<String>()
            val controller = newController(recognizer, submitted)

            controller.start("draft:")
            runCurrent()
            recognizer.emit(SpeechRecognitionEvent.PartialTranscript("summarize"))
            runCurrent()
            assertEquals("draft: summarize", controller.state.value.liveText)

            recognizer.emit(SpeechRecognitionEvent.FinalTranscript("summarize this page"))
            runCurrent()

            assertTrue(submitted.isEmpty())
            val completion = controller.state.value.completion
            assertTrue(completion != null && !completion.autoSubmitted && !completion.cancelled)
            assertEquals("draft: summarize this page", completion?.text)
        }

    @Test
    fun `respects auto submit gate`() =
        runTest {
            val recognizer = FakeLocalSpeechRecognizer()
            val submitted = mutableListOf<String>()
            val controller =
                VoicePromptController(
                    recognizer = recognizer,
                    scope = backgroundScope,
                    canAutoSubmit = { false },
                    onAutoSubmit = { submitted += it },
                    finishGraceMillis = 1_000L,
                )

            controller.start("")
            runCurrent()
            recognizer.emit(SpeechRecognitionEvent.FinalTranscript("remind me tomorrow"))
            runCurrent()

            assertTrue(submitted.isEmpty())
            assertEquals("remind me tomorrow", controller.state.value.completion?.text)
            assertFalse(controller.state.value.completion?.autoSubmitted ?: true)
        }

    @Test
    fun `finish promotes latest partial after grace period`() =
        runTest {
            val recognizer = FakeLocalSpeechRecognizer()
            val submitted = mutableListOf<String>()
            val controller = newController(recognizer, submitted)

            controller.start("")
            runCurrent()
            recognizer.emit(SpeechRecognitionEvent.PartialTranscript("remind me"))
            runCurrent()

            controller.finish()
            runCurrent()
            assertEquals(VoicePromptPhase.FINISHING, controller.state.value.phase)
            assertEquals(0f, controller.state.value.soundLevel)
            assertEquals(1, recognizer.finishCalls)

            advanceTimeBy(1_001L)
            runCurrent()

            assertEquals(listOf("remind me"), submitted)
            assertEquals(VoicePromptPhase.IDLE, controller.state.value.phase)
            assertEquals("remind me", controller.state.value.completion?.text)
        }

    @Test
    fun `cancel restores draft and marks completion cancelled`() =
        runTest {
            val recognizer = FakeLocalSpeechRecognizer()
            val submitted = mutableListOf<String>()
            val controller = newController(recognizer, submitted)

            controller.start("base")
            runCurrent()
            recognizer.emit(SpeechRecognitionEvent.PartialTranscript("spoken"))
            runCurrent()
            controller.cancel()

            assertTrue(submitted.isEmpty())
            val state = controller.state.value
            assertEquals(VoicePromptPhase.IDLE, state.phase)
            assertEquals("base", state.liveText)
            val completion = state.completion
            assertTrue(completion != null && completion.cancelled && !completion.autoSubmitted)
            assertEquals("base", completion?.text)
        }

    @Test
    fun `error event reports message and cancels session`() =
        runTest {
            val recognizer = FakeLocalSpeechRecognizer()
            val submitted = mutableListOf<String>()
            val controller = newController(recognizer, submitted)

            controller.start("")
            runCurrent()
            recognizer.emit(SpeechRecognitionEvent.Error("Microphone unavailable"))
            runCurrent()

            val state = controller.state.value
            assertEquals(VoicePromptPhase.IDLE, state.phase)
            assertEquals("Microphone unavailable", state.errorMessage)
            assertTrue(state.completion?.cancelled == true)
            controller.dismissError()
            assertNull(controller.state.value.errorMessage)
        }

    @Test
    fun `finish without speech fails with no speech message`() =
        runTest {
            val recognizer = FakeLocalSpeechRecognizer()
            val submitted = mutableListOf<String>()
            val controller = newController(recognizer, submitted)

            controller.start("")
            runCurrent()
            controller.finish()
            advanceTimeBy(1_001L)
            runCurrent()

            assertTrue(submitted.isEmpty())
            val state = controller.state.value
            assertEquals("No speech was recognized.", state.errorMessage)
            assertTrue(state.completion?.cancelled == true)
        }

    @Test
    fun `forwards sound level while listening and resets on completion`() =
        runTest {
            val recognizer = FakeLocalSpeechRecognizer()
            val submitted = mutableListOf<String>()
            val controller = newController(recognizer, submitted)

            controller.start("")
            runCurrent()
            recognizer.soundLevelValue.value = 0.72f
            runCurrent()
            assertEquals(0.72f, controller.state.value.soundLevel)

            recognizer.soundLevelValue.value = 5f
            runCurrent()
            assertEquals(1f, controller.state.value.soundLevel)

            recognizer.emit(SpeechRecognitionEvent.FinalTranscript("done"))
            runCurrent()
            assertEquals(0f, controller.state.value.soundLevel)
        }

    @Test
    fun `completion is cleared once consumed`() =
        runTest {
            val recognizer = FakeLocalSpeechRecognizer()
            val controller = newController(recognizer, mutableListOf())
            controller.start("")
            runCurrent()
            recognizer.emit(SpeechRecognitionEvent.FinalTranscript("hello"))
            runCurrent()

            val completionId = controller.state.value.completion?.id
            assertTrue(completionId != null)
            controller.consumeCompletion(completionId ?: -1L)
            assertNull(controller.state.value.completion)
        }

    private fun kotlinx.coroutines.test.TestScope.newController(
        recognizer: FakeLocalSpeechRecognizer,
        submitted: MutableList<String>,
    ) = VoicePromptController(
        recognizer = recognizer,
        scope = backgroundScope,
        canAutoSubmit = { true },
        onAutoSubmit = { submitted += it },
        finishGraceMillis = 1_000L,
    )

    private class FakeLocalSpeechRecognizer : LocalSpeechRecognizer {
        override val status: StateFlow<LocalSpeechEngineStatus> =
            MutableStateFlow(LocalSpeechEngineStatus.Ready)

        val soundLevelValue = MutableStateFlow(0f)
        override val soundLevel: StateFlow<Float> = soundLevelValue

        private val events = Channel<SpeechRecognitionEvent>(Channel.UNLIMITED)
        var stopCalls = 0
        var finishCalls = 0

        override fun listen(): Flow<SpeechRecognitionEvent> = events.receiveAsFlow()

        override fun finish() {
            finishCalls += 1
        }

        override fun stop() {
            stopCalls += 1
        }

        fun emit(event: SpeechRecognitionEvent) {
            events.trySend(event)
        }
    }
}
