/* Copyright 2026 Zero-Assist Community. MIT License. */
package com.zeroclaw.android.ui.screen.voice

import android.view.WindowManager.LayoutParams
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.material3.Text
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextReplacement
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.zeroclaw.android.navigation.DashboardRoute
import com.zeroclaw.android.navigation.VoiceAssistantLayer
import com.zeroclaw.android.navigation.VoiceAssistantSettingsRoute
import com.zeroclaw.android.service.LocalVoiceCatalogRepository
import com.zeroclaw.android.service.VoiceAssistantConversation
import com.zeroclaw.android.service.VoiceAssistantConversationResult
import com.zeroclaw.android.service.VoiceAssistantLaunchRequests
import com.zeroclaw.android.service.wake.WakeCommandSource
import com.zeroclaw.android.service.wake.WakeInbox
import com.zeroclaw.android.ui.theme.ZeroAssistTheme
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Real navigation, inbox and ViewModel with simulated capture and a local test conversation. */
@RunWith(AndroidJUnit4::class)
class VoiceAssistantNavigationTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private var unlocked = true
    private val requests = VoiceAssistantLaunchRequests()
    private val source = object : WakeCommandSource {
        override val inbox = WakeInbox(unlocked = { unlocked }, clock = { 100L })
        override val commandLevel = MutableStateFlow(.6f)
        override suspend fun transcribe(id: Long) = inbox.forTranscription(id)?.let { "Read the notes" }
    }
    private val submitted = mutableListOf<String>()

    @Before
    fun launch() {
        val factory = VoiceAssistantViewModel.factory(
            repository = LocalVoiceCatalogRepository(),
            canInteract = source.inbox::canInteract,
            voiceAssistantConversation = object : VoiceAssistantConversation {
                override suspend fun submitTranscript(transcript: String): VoiceAssistantConversationResult {
                    submitted.add(transcript)
                    return VoiceAssistantConversationResult.Success("Here are your notes.")
                }
            },
        )
        compose.setContent {
            ZeroAssistTheme {
                val nav = rememberNavController()
                val assistant: VoiceAssistantViewModel = viewModel(factory = factory)
                Box {
                    NavHost(nav, startDestination = DashboardRoute) {
                        composable<DashboardRoute> { Text("Dashboard") }
                        composable<VoiceAssistantSettingsRoute> { Text("Voice preferences") }
                    }
                    VoiceAssistantLayer(source, requests, assistant, nav)
                }
            }
        }
        compose.onNodeWithText("Dashboard").assertIsDisplayed()
    }

    @Test
    fun verifiedWakeOpensBeforeCaptureEndsAndOnlySubmitsOnce() {
        val id = compose.runOnIdle { source.inbox.begin() }
        compose.onNodeWithText("Listening").assertIsDisplayed()
        compose.onNodeWithText("Dashboard").assertIsDisplayed()
        compose.onNode(isDialog()).assertDoesNotExist()
        compose.runOnIdle {
            requests.requestOpen()
            assertEquals(emptyList<String>(), submitted)
            source.inbox.record(id, shortArrayOf(1))
        }
        compose.onNodeWithText("Here are your notes.").assertIsDisplayed()
        compose.onNodeWithText("Dashboard").assertIsDisplayed()
        compose.runOnIdle {
            assertNull(source.inbox.turn.value)
            assertEquals(listOf("Read the notes"), submitted)
            compose.activity.onBackPressedDispatcher.onBackPressed()
        }
        compose.onNodeWithText("Dashboard").assertIsDisplayed()
        compose.onNodeWithText("Here are your notes.").assertDoesNotExist()
    }

    @Test
    fun aLockBetweenTypingAndSendingDoesNotSubmitTheText() {
        compose.runOnIdle { requests.requestOpen() }
        compose.onNode(hasSetTextAction()).performTextReplacement("Read the notes")
        compose.runOnIdle { unlocked = false }
        compose.onNodeWithContentDescription("Send text request").performClick()
        compose.runOnIdle { assertEquals(emptyList<String>(), submitted) }
    }

    @Test
    fun unlockingAndTappingNotificationStillRequiresReview() {
        val originalFlags = compose.runOnIdle { compose.activity.window.attributes.flags }
        compose.runOnIdle {
            unlocked = false
            val id = source.inbox.begin()
            source.inbox.record(id, shortArrayOf(1))
            unlocked = true
            requests.requestOpen()
        }
        compose.onNodeWithText("Review your command").assertIsDisplayed()
        compose.runOnIdle {
            assertTrue(compose.activity.window.attributes.flags and LayoutParams.FLAG_SECURE != 0)
        }
        compose.onNode(hasSetTextAction()).performTextReplacement("Read the new notes")
        compose.runOnIdle { assertEquals(emptyList<String>(), submitted) }
        compose.onNodeWithText("Send").performClick()
        compose.onNodeWithText("Here are your notes.").assertIsDisplayed()
        compose.runOnIdle {
            assertEquals(listOf("Read the new notes"), submitted)
            assertEquals(originalFlags and LayoutParams.FLAG_SECURE, compose.activity.window.attributes.flags and LayoutParams.FLAG_SECURE)
        }
    }

    @Test
    fun discardCancelsCaptureAndSettingsOpensWithoutStackingTheAssistant() {
        compose.runOnIdle { source.inbox.begin() }
        compose.onNodeWithContentDescription("Close assistant").performClick()
        compose.onNodeWithText("Dashboard").assertIsDisplayed()
        compose.runOnIdle {
            assertNull(source.inbox.turn.value)
            requests.requestOpen()
        }
        compose.onNodeWithText("How can I help?").assertIsDisplayed()
        compose.runOnIdle { requests.requestOpen() }
        compose.onNodeWithContentDescription("Voice settings").performClick()
        compose.onNodeWithText("Voice preferences").assertIsDisplayed()
        compose.runOnIdle { compose.activity.onBackPressedDispatcher.onBackPressed() }
        compose.onNodeWithText("Dashboard").assertIsDisplayed()
        compose.runOnIdle { assertEquals(emptyList<String>(), submitted) }
    }
}
