/*
 * Copyright 2026 ZeroClaw Community
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 */

package com.zeroclaw.android.screen

import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.remember
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.zeroclaw.android.data.ProviderRegistry
import com.zeroclaw.android.data.StorageHealth
import com.zeroclaw.android.model.ApiKey
import com.zeroclaw.android.model.ProviderCategory
import com.zeroclaw.android.screen.helpers.fakeApiKeysState
import com.zeroclaw.android.ui.screen.settings.apikeys.ApiKeysContent
import com.zeroclaw.android.ui.screen.settings.apikeys.ApiKeysState
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Compose screen tests for [ApiKeysContent].
 */
@RunWith(AndroidJUnit4::class)
class ApiKeysScreenTest {
    @get:Rule
    val composeTestRule = createComposeRule()

    @Test
    fun keyList_showsProviderName() {
        composeTestRule.setContent {
            ApiKeysContent(
                state = fakeApiKeysState(),
                snackbarHostState = remember { SnackbarHostState() },
                edgeMargin = 16.dp,
                onNavigateToDetail = {},
                onRequestBiometric = {},
                onHideRevealedKey = {},
                onDeleteKey = { _, _ -> },
                onCountAgentsForKey = { 0 },
                onRotateKey = { _, _ -> },
                onExportKeys = { _, _ -> },
                onImportKeys = { _, _, _ -> },
                onShowSnackbar = {},
                onExportResult = {},
                onImportCredentials = {},
            )
        }
        composeTestRule
            .onNodeWithText("OpenAI")
            .assertIsDisplayed()
    }

    @Test
    fun fab_isVisible() {
        composeTestRule.setContent {
            ApiKeysContent(
                state = fakeApiKeysState(),
                snackbarHostState = remember { SnackbarHostState() },
                edgeMargin = 16.dp,
                onNavigateToDetail = {},
                onRequestBiometric = {},
                onHideRevealedKey = {},
                onDeleteKey = { _, _ -> },
                onCountAgentsForKey = { 0 },
                onRotateKey = { _, _ -> },
                onExportKeys = { _, _ -> },
                onImportKeys = { _, _, _ -> },
                onShowSnackbar = {},
                onExportResult = {},
                onImportCredentials = {},
            )
        }
        composeTestRule
            .onNodeWithContentDescription("Add API key")
            .assertIsDisplayed()
    }

    @Test
    fun emptyState_showsNoKeysMessage() {
        composeTestRule.setContent {
            ApiKeysContent(
                state =
                    ApiKeysState(
                        keys = emptyList(),
                        revealedKeyId = null,
                        corruptCount = 0,
                        unusedKeyIds = emptySet(),
                        unreachableKeyIds = emptySet(),
                        storageHealth = StorageHealth.Healthy,
                    ),
                snackbarHostState = remember { SnackbarHostState() },
                edgeMargin = 16.dp,
                onNavigateToDetail = {},
                onRequestBiometric = {},
                onHideRevealedKey = {},
                onDeleteKey = { _, _ -> },
                onCountAgentsForKey = { 0 },
                onRotateKey = { _, _ -> },
                onExportKeys = { _, _ -> },
                onImportKeys = { _, _, _ -> },
                onShowSnackbar = {},
                onExportResult = {},
                onImportCredentials = {},
            )
        }
        composeTestRule
            .onNodeWithText("No API keys stored")
            .assertIsDisplayed()
    }

    @Test
    fun exportImportButtons_areVisible() {
        composeTestRule.setContent {
            ApiKeysContent(
                state = fakeApiKeysState(),
                snackbarHostState = remember { SnackbarHostState() },
                edgeMargin = 16.dp,
                onNavigateToDetail = {},
                onRequestBiometric = {},
                onHideRevealedKey = {},
                onDeleteKey = { _, _ -> },
                onCountAgentsForKey = { 0 },
                onRotateKey = { _, _ -> },
                onExportKeys = { _, _ -> },
                onImportKeys = { _, _, _ -> },
                onShowSnackbar = {},
                onExportResult = {},
                onImportCredentials = {},
            )
        }
        composeTestRule
            .onNodeWithContentDescription("Export API keys")
            .assertIsDisplayed()
        composeTestRule
            .onNodeWithContentDescription("Import API keys")
            .assertIsDisplayed()
    }

    @Test
    fun degradedStorage_showsWarning() {
        composeTestRule.setContent {
            ApiKeysContent(
                state =
                    fakeApiKeysState().copy(
                        storageHealth = StorageHealth.Degraded,
                    ),
                snackbarHostState = remember { SnackbarHostState() },
                edgeMargin = 16.dp,
                onNavigateToDetail = {},
                onRequestBiometric = {},
                onHideRevealedKey = {},
                onDeleteKey = { _, _ -> },
                onCountAgentsForKey = { 0 },
                onRotateKey = { _, _ -> },
                onExportKeys = { _, _ -> },
                onImportKeys = { _, _, _ -> },
                onShowSnackbar = {},
                onExportResult = {},
                onImportCredentials = {},
            )
        }
        composeTestRule
            .onNodeWithText("Encrypted storage unavailable", substring = true)
            .assertIsDisplayed()
    }

    @Test
    fun providerRow_expandsToShowStoredKeys() {
        val keys =
            listOf(
                ApiKey(
                    id = "key-1",
                    provider = "openai",
                    key = "sk-test-1234567890abcdef",
                    isActive = true,
                    createdAt = 2L,
                ),
                ApiKey(
                    id = "key-2",
                    provider = "openai",
                    key = "sk-standby-0000wxyz",
                    createdAt = 1L,
                ),
            )
        composeTestRule.setContent {
            ApiKeysContent(
                state = fakeApiKeysState().copy(keys = keys),
                snackbarHostState = remember { SnackbarHostState() },
                edgeMargin = 16.dp,
                onNavigateToDetail = {},
                onRequestBiometric = {},
                onHideRevealedKey = {},
                onDeleteKey = { _, _ -> },
                onCountAgentsForKey = { 0 },
                onRotateKey = { _, _ -> },
                onExportKeys = { _, _ -> },
                onImportKeys = { _, _, _ -> },
                onShowSnackbar = {},
                onExportResult = {},
                onImportCredentials = {},
            )
        }

        composeTestRule
            .onNodeWithContentDescription("Use OpenAI key ending wxyz")
            .assertDoesNotExist()
        composeTestRule
            .onNodeWithContentDescription("Expand OpenAI keys")
            .performClick()
        composeTestRule
            .onNodeWithText("Active")
            .assertIsDisplayed()
        composeTestRule
            .onNodeWithContentDescription("Use OpenAI key ending wxyz")
            .assertIsDisplayed()
    }

    @Test
    fun standbyKey_useActionActivatesKey() {
        var activatedKeyId: String? = null
        val keys =
            listOf(
                ApiKey(
                    id = "key-1",
                    provider = "openai",
                    key = "sk-test-1234567890abcdef",
                    isActive = true,
                    createdAt = 2L,
                ),
                ApiKey(
                    id = "key-2",
                    provider = "openai",
                    key = "sk-standby-0000wxyz",
                    createdAt = 1L,
                ),
            )
        composeTestRule.setContent {
            ApiKeysContent(
                state = fakeApiKeysState().copy(keys = keys),
                snackbarHostState = remember { SnackbarHostState() },
                edgeMargin = 16.dp,
                onNavigateToDetail = {},
                onRequestBiometric = {},
                onHideRevealedKey = {},
                onDeleteKey = { _, _ -> },
                onCountAgentsForKey = { 0 },
                onRotateKey = { _, _ -> },
                onExportKeys = { _, _ -> },
                onImportKeys = { _, _, _ -> },
                onShowSnackbar = {},
                onExportResult = {},
                onImportCredentials = {},
                onSetActiveKey = { activatedKeyId = it },
            )
        }

        composeTestRule
            .onNodeWithContentDescription("Expand OpenAI keys")
            .performClick()
        composeTestRule
            .onNodeWithContentDescription("Use OpenAI key ending wxyz")
            .performClick()

        assertEquals("key-2", activatedKeyId)
    }

    @Test
    fun unconfiguredProvider_showsAddKeyAction() {
        var addedProviderId: String? = null
        val firstProvider =
            ProviderRegistry.allProviders
                .filter { !it.internal && it.category != ProviderCategory.ON_DEVICE }
                .minByOrNull { it.displayName.lowercase() }!!
        composeTestRule.setContent {
            ApiKeysContent(
                state =
                    ApiKeysState(
                        keys = emptyList(),
                        revealedKeyId = null,
                        corruptCount = 0,
                        unusedKeyIds = emptySet(),
                        unreachableKeyIds = emptySet(),
                        storageHealth = StorageHealth.Healthy,
                    ),
                snackbarHostState = remember { SnackbarHostState() },
                edgeMargin = 16.dp,
                onNavigateToDetail = {},
                onRequestBiometric = {},
                onHideRevealedKey = {},
                onDeleteKey = { _, _ -> },
                onCountAgentsForKey = { 0 },
                onRotateKey = { _, _ -> },
                onExportKeys = { _, _ -> },
                onImportKeys = { _, _, _ -> },
                onShowSnackbar = {},
                onExportResult = {},
                onImportCredentials = {},
                onNavigateToAddKeyForProvider = { addedProviderId = it },
            )
        }

        val description = "Add ${firstProvider.displayName} key"
        composeTestRule
            .onNode(hasScrollAction())
            .performScrollToNode(hasContentDescription(description))
        composeTestRule
            .onNodeWithContentDescription(description)
            .performClick()

        assertEquals(firstProvider.id, addedProviderId)
    }
}
