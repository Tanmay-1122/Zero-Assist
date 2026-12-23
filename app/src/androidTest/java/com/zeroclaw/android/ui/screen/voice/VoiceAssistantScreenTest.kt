/* Copyright 2026 Zero-Assist Community. MIT License. */
package com.zeroclaw.android.ui.screen.voice

import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.zeroclaw.android.model.VoiceAssistantSessionState
import com.zeroclaw.android.model.VoiceAssistantUiState
import com.zeroclaw.android.service.LocalVoiceCatalogRepository
import com.zeroclaw.android.service.VoiceAssistantConversation
import com.zeroclaw.android.service.VoiceAssistantConversationResult
import com.zeroclaw.android.service.wake.WakeCommandSource
import com.zeroclaw.android.service.wake.WakeInbox
import com.zeroclaw.android.service.wake.WakeTurn
import com.zeroclaw.android.ui.theme.ZeroAssistTheme
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Simulated UI states only. No microphone, live recording or command execution. */
@RunWith(AndroidJUnit4::class)
class VoiceAssistantScreenTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun wakeShowsCaptureThenInlineReviewInTheSameScreen() {
        val capture = WakeTurn(id = 8, recorded = false, needsReview = true)
        val wake = mutableStateOf(WakeCommandUi(capture))
        val sends = mutableListOf<String>()
        compose.setContent {
            ZeroAssistTheme(darkTheme = true) {
                VoiceAssistantScreen(
                    state = VoiceAssistantUiState(lastTranscript = "Old transcript"),
                    wake = wake.value,
                    onListen = { error("Wake already owns the microphone") },
                    onSubmit = { sends.add(it) },
                    onSettings = {},
                    onClose = {},
                    onStop = {},
                )
            }
        }
        compose.onNodeWithText("Listening").assertIsDisplayed()
        compose.onNodeWithText("Old transcript").assertDoesNotExist()
        compose.onNodeWithContentDescription("Start listening").assertDoesNotExist()
        compose.onNode(isDialog()).assertDoesNotExist()
        compose.runOnIdle { wake.value = WakeCommandUi(capture.copy(recorded = true)) }
        compose.onNodeWithText("Transcribing").assertIsDisplayed()
        compose.runOnIdle { wake.value = wake.value.copy(transcript = "Set a timer") }
        compose.onNodeWithText("Review your command").assertIsDisplayed()
        compose.onNode(isDialog()).assertDoesNotExist()
        compose.onNode(hasSetTextAction()).performTextReplacement(" ")
        compose.onNodeWithText("Send").assertIsNotEnabled()
        compose.onNode(hasSetTextAction()).performTextReplacement("Set a timer for two minutes")
        compose.runOnIdle { assertEquals(0, sends.size) }
        compose.onNodeWithText("Send").performClick()
        compose.runOnIdle { assertEquals(listOf("Set a timer for two minutes"), sends) }
    }

    @Test
    fun typingAndSpeechUseOnePrimaryControl() {
        val state = mutableStateOf(VoiceAssistantUiState(speechRecognitionAvailable = true))
        val actions = mutableListOf<String>()
        compose.setContent {
            ZeroAssistTheme(darkTheme = false) {
                VoiceAssistantScreen(
                    state = state.value,
                    onListen = { actions.add("mic") },
                    onSubmit = { actions.add(it) },
                    onSettings = { actions.add("settings") },
                    onClose = { actions.add("close") },
                    onStop = { actions.add("stop") },
                )
            }
        }
        compose.onNodeWithContentDescription("Start listening").performClick()
        compose.onNode(hasSetTextAction()).performTextInput("Hello")
        compose.onNodeWithContentDescription("Start listening").assertDoesNotExist()
        compose.onNodeWithContentDescription("Send text request").performClick()
        compose.runOnIdle { state.value = state.value.copy(sessionState = VoiceAssistantSessionState.Processing) }
        compose.onNodeWithText("Thinking").assertIsDisplayed()
        compose.runOnIdle { state.value = state.value.copy(sessionState = VoiceAssistantSessionState.Speaking) }
        compose.onNodeWithContentDescription("Stop speaking").performClick()
        compose.runOnIdle { state.value = state.value.copy(sessionState = VoiceAssistantSessionState.Idle) }
        compose.onNodeWithContentDescription("Voice settings").performClick()
        compose.onNodeWithContentDescription("Close assistant").performClick()
        compose.runOnIdle { assertEquals(listOf("mic", "Hello", "stop", "settings", "close"), actions) }
    }

    @Test
    fun crossAppCaptureSubmitsOnceAndAnInterruptedCaptureRequiresReview() {
        val submitted = mutableListOf<String>()
        val source = object : WakeCommandSource {
            override val inbox = WakeInbox({ true }, { 0L })
            override val commandLevel = MutableStateFlow(.4f)
            override suspend fun transcribe(id: Long) = inbox.forTranscription(id)?.let { "Show my notes" }
        }
        val factory = VoiceAssistantViewModel.factory(
            repository = LocalVoiceCatalogRepository(),
            canInteract = source.inbox::canInteract,
            voiceAssistantConversation = object : VoiceAssistantConversation {
                override suspend fun submitTranscript(transcript: String): VoiceAssistantConversationResult {
                    submitted += transcript
                    return VoiceAssistantConversationResult.Success("Two notes found.")
                }
            },
        )
        val inbox = source.inbox
        val first = inbox.begin()
        compose.setContent {
            ZeroAssistTheme {
                VoiceAssistantHost(viewModel(factory = factory), {}, source, systemOverlay = true)
            }
        }
        compose.onNodeWithText("Listening").assertIsDisplayed()
        compose.runOnIdle {
            inbox.setOverlayFocused(true)
            inbox.startCommand(first)
            inbox.record(first, shortArrayOf(1))
        }
        compose.onNodeWithText("Two notes found.").assertIsDisplayed()
        compose.runOnIdle {
            assertEquals(listOf("Show my notes"), submitted)
            assertTrue(!inbox.hasForegroundHost.value)
            val next = inbox.begin()
            inbox.startCommand(next)
            inbox.setOverlayFocused(false)
            inbox.setOverlayFocused(true)
            inbox.record(next, shortArrayOf(2))
        }
        compose.onNodeWithText("Review your command").assertIsDisplayed()
        compose.onNodeWithText("Discard").performClick()
        compose.runOnIdle {
            assertEquals(listOf("Show my notes"), submitted)
            assertEquals(null, inbox.turn.value)
        }
    }

    @Test
    fun wakeUsesTheSameFullScreenScrimAndCompactPanelAsAssist() {
        var closes = 0
        compose.setContent {
            ZeroAssistTheme {
                VoiceAssistantScreen(
                    VoiceAssistantUiState(),
                    onClose = { closes++ }, onSettings = {}, onListen = {}, onStop = {}, onSubmit = {},
                    wake = WakeCommandUi(WakeTurn(1, recorded = false, needsReview = true)),
                )
            }
        }
        compose.onNodeWithText("Listening").assertIsDisplayed()
        val bounds = compose.onNodeWithTag("voice-assistant-panel").getUnclippedBoundsInRoot()
        assertTrue(bounds.bottom - bounds.top <= 192.dp)
        compose.onNodeWithTag("assistant-scrim").assertIsDisplayed().performClick()
        compose.runOnIdle { assertEquals(1, closes) }
    }
}
