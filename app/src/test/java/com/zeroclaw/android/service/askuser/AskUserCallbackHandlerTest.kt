/*
 * Copyright 2026 Zero-Assist Community
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 */

package com.zeroclaw.android.service.askuser

import kotlinx.coroutines.async
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.json.JSONObject
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test

@DisplayName("AskUserCallbackHandler")
class AskUserCallbackHandlerTest {
    private lateinit var handler: AskUserCallbackHandler

    @BeforeEach
    fun setUp() {
        AskUserCoordinator.resetForTest()
        handler = AskUserCallbackHandler()
    }

    @AfterEach
    fun tearDown() {
        AskUserCoordinator.resetForTest()
    }

    @Test
    fun `handler returns unavailable when no interactive surface is active`() {
        val response = JSONObject(handler.askUser("""{"question":"Pick one?"}"""))
        assertFalse(response.getBoolean("answered"))
        assertEquals("unavailable", response.getString("reason"))
    }

    @Test
    fun `handler blocks until the user picks an option and returns answer json`() =
        runBlocking {
            val request = """{"question":"Which browser?","options":[{"label":"Chrome"},{"label":"Brave"}]}"""
            val response =
                AskUserScope.withScope(AskUserScope.TERMINAL_SCOPE) {
                    val answerJob = async(kotlinx.coroutines.Dispatchers.IO) { handler.askUser(request) }
                    val pending = awaitPending()
                    assertTrue(AskUserCoordinator.submitOption(pending.id, 1))
                    withTimeout(3_000) { answerJob.await() }
                }
            val json = JSONObject(response)
            assertTrue(json.getBoolean("answered"))
            assertEquals("Brave", json.getString("answer"))
            assertEquals(1, json.getInt("selected_option"))
            assertEquals("option", json.getString("source"))
        }

    @Test
    fun `handler returns closed json when the request is malformed`() =
        runBlocking {
            val response =
                AskUserScope.withScope(AskUserScope.TERMINAL_SCOPE) {
                    handler.askUser("not-json")
                }
            val json = JSONObject(response)
            assertFalse(json.getBoolean("answered"))
            assertEquals("error", json.getString("reason"))
        }

    private suspend fun awaitPending(): PendingUserQuestion =
        withTimeout(2_000) {
            AskUserCoordinator.pending.filterNotNull().first()
        }
}
