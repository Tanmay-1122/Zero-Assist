/* Copyright 2026 Zero-Assist Community. MIT License. */
package com.zeroclaw.android.ui.screen.plugins

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.zeroclaw.android.model.AppSettings
import com.zeroclaw.android.ui.theme.ZeroAssistTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Plugin screen states without opening a real browser or connecting an account. */
@RunWith(AndroidJUnit4::class)
class ComposioSettingsTest {
    @get:Rule val compose = createComposeRule()
    private val settings = mutableStateOf(AppSettings())
    private val progress = mutableStateOf<ComposioStep?>(null)
    private val issue = mutableStateOf<String?>(null)
    private val actions = mutableListOf<String>()

    private fun render() {
        compose.setContent {
            ZeroAssistTheme(darkTheme = true) {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    ComposioSettingsContent(
                        settings = settings.value,
                        progress = progress.value,
                        message = null,
                        issue = issue.value,
                        signIn = { actions.add("signIn") },
                        disconnect = { actions.add("disconnect") },
                        cancel = { actions.add("cancel") },
                        updateKey = {},
                        updateEntity = {},
                    )
                }
            }
        }
    }

    @Test
    fun signInIsAvailableBeforeEnablingAndManualSettingsAreOptional() {
        render()
        compose.onNodeWithText("Sign in to Composio").assertIsDisplayed().assertIsEnabled().performClick()
        compose.onNode(hasSetTextAction()).assertDoesNotExist()
        compose.runOnIdle { progress.value = ComposioStep.Waiting }
        compose.onNodeWithText("Cancel sign-in").performClick()
        compose.runOnIdle {
            assertEquals(listOf("signIn", "cancel"), actions)
            progress.value = null
        }
        compose.onNodeWithText("Use an API key instead").performClick()
        compose.onNodeWithText("Composio key").assertIsNotEnabled()
        compose.runOnIdle { settings.value = AppSettings(composioEnabled = true) }
        compose.onNodeWithText("Composio key").assertIsEnabled()
    }

    @Test
    fun selectedAccountHidesManualCredentialsAndOffersRecovery() {
        settings.value = AppSettings(composioAccountSelected = true, composioEnabled = true, composioApiKey = "saved")
        render()
        compose.onNodeWithText("Disconnect account").assertIsDisplayed()
        compose.onNode(hasSetTextAction()).assertDoesNotExist()
        compose.onNodeWithText("Use an API key instead").assertDoesNotExist()
        compose.runOnIdle { issue.value = "Sign in again." }
        compose.onNodeWithText("Reconnect Composio").performClick()
        compose.onNodeWithText("Disconnect account").performClick()
        compose.runOnIdle { assertEquals(listOf("signIn", "disconnect"), actions) }
    }
}
