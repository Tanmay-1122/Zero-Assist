/* Copyright 2026 Zero-Assist Community. MIT License. */
package com.zeroclaw.android.ui.screen.voice

import com.zeroclaw.android.model.VoiceAssistantSessionState
import com.zeroclaw.android.model.VoiceAssistantUiState
import com.zeroclaw.android.service.wake.WakeTurn
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class VoiceStageTest {
    @Test
    fun `wake capture and transcription take priority over the previous answer`() {
        val state = VoiceAssistantUiState(sessionState = VoiceAssistantSessionState.Speaking)
        val recording = WakeTurn(7L, recorded = false, needsReview = false)
        assertEquals(VoiceStage.Listening, voiceStage(state, WakeCommandUi(recording)))
        val recorded = recording.copy(recorded = true)
        assertEquals(VoiceStage.Transcribing, voiceStage(state, WakeCommandUi(recorded)))
        assertEquals(VoiceStage.Review, voiceStage(state, WakeCommandUi(recorded, "")))
        val locked = recorded.copy(needsReview = true)
        assertEquals(VoiceStage.Review, voiceStage(state, WakeCommandUi(locked, "Set a timer")))
        assertEquals(VoiceStage.Speaking, voiceStage(state, null))
    }

    @Test
    fun `manual voice phases work with or without a playback voice`() {
        val state = VoiceAssistantUiState()
        assertEquals(VoiceStage.Ready, voiceStage(state, null))
        assertEquals(VoiceStage.Ready, voiceStage(state.copy(sessionState = VoiceAssistantSessionState.Idle), null))
        assertEquals(VoiceStage.Listening, voiceStage(state.copy(sessionState = VoiceAssistantSessionState.Listening), null))
        assertEquals(VoiceStage.Thinking, voiceStage(state.copy(sessionState = VoiceAssistantSessionState.Processing), null))
        assertEquals(VoiceStage.Speaking, voiceStage(state.copy(sessionState = VoiceAssistantSessionState.Speaking), null))
    }
}
