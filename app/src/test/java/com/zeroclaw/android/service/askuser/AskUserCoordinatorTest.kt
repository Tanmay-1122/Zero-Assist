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
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test

@DisplayName("AskUserCoordinator")
class AskUserCoordinatorTest {
    @BeforeEach
    fun setUp() {
        AskUserCoordinator.resetForTest()
    }

    @AfterEach
    fun tearDown() {
        AskUserCoordinator.resetForTest()
    }

    private suspend fun <T> inTerminalScope(block: suspend () -> T): T =
        AskUserScope.withScope(AskUserScope.TERMINAL_SCOPE) { block() }

    private val questionWithOptions =
        """{"question":"Which browser should I use?","options":[{"label":"Chrome","description":"Use the installed Chrome app"},{"label":"Brave"}]}"""

    @Test
    fun `option answer resolves ask with option label and index`() =
        runBlocking {
            val result =
                inTerminalScope {
                    val ask = async { AskUserCoordinator.ask(questionWithOptions) }
                    val pending = awaitPending()
                    assertEquals(AskUserSurface.TERMINAL, pending.surface)
                    assertEquals("Which browser should I use?", pending.question)
                    assertEquals(2, pending.options.size)
                    assertEquals("Chrome", pending.options[0].label)
                    assertEquals("Use the installed Chrome app", pending.options[0].description)
                    assertTrue(AskUserCoordinator.submitOption(pending.id, 1))
                    withTimeout(2_000) { ask.await() }
                }
            val json = JSONObject(result)
            assertEquals(true, json.getBoolean("answered"))
            assertEquals("Brave", json.getString("answer"))
            assertEquals(1, json.getInt("selected_option"))
            assertEquals("option", json.getString("source"))
            assertNull(AskUserCoordinator.pending.value)
        }

    @Test
    fun `custom answer resolves ask with trimmed free text`() =
        runBlocking {
            val result =
                inTerminalScope {
                    val ask = async { AskUserCoordinator.ask(questionWithOptions) }
                    val pending = awaitPending()
                    assertFalse(AskUserCoordinator.submitCustom(pending.id, "   "))
                    assertTrue(AskUserCoordinator.submitCustom(pending.id, "  Firefox  "))
                    withTimeout(2_000) { ask.await() }
                }
            val json = JSONObject(result)
            assertEquals(true, json.getBoolean("answered"))
            assertEquals("Firefox", json.getString("answer"))
            assertTrue(json.isNull("selected_option"))
            assertEquals("custom", json.getString("source"))
            assertNull(AskUserCoordinator.pending.value)
        }

    @Test
    fun `skip resolves ask as not answered skipped`() =
        runBlocking {
            val result =
                inTerminalScope {
                    val ask = async { AskUserCoordinator.ask(questionWithOptions) }
                    val pending = awaitPending()
                    assertTrue(AskUserCoordinator.skip(pending.id))
                    withTimeout(2_000) { ask.await() }
                }
            val json = JSONObject(result)
            assertEquals(false, json.getBoolean("answered"))
            assertEquals("skipped", json.getString("reason"))
            assertTrue(json.getString("message").contains("Do not call ask_user again"))
            assertNull(AskUserCoordinator.pending.value)
        }

    @Test
    fun `cancelPending resolves ask as cancelled and late ask returns immediately`() =
        runBlocking {
            val result =
                inTerminalScope {
                    val ask = async { AskUserCoordinator.ask(questionWithOptions) }
                    val pending = awaitPending()
                    AskUserCoordinator.cancelPending()
                    withTimeout(2_000) { ask.await() }
                }
            assertEquals("cancelled", JSONObject(result).getString("reason"))
            assertNull(AskUserCoordinator.pending.value)

            // A late ask_user in the same (cancelled) turn must not block.
            val late = inTerminalScope { AskUserCoordinator.ask(questionWithOptions) }
            val lateJson = JSONObject(late)
            assertEquals(false, lateJson.getBoolean("answered"))
            assertEquals("cancelled", lateJson.getString("reason"))
        }

    @Test
    fun `ask outside an interactive scope returns unavailable without blocking`() =
        runBlocking {
            val outside = JSONObject(AskUserCoordinator.ask(questionWithOptions))
            assertEquals(false, outside.getBoolean("answered"))
            assertEquals("unavailable", outside.getString("reason"))
            assertNull(AskUserCoordinator.pending.value)

            val background =
                AskUserScope.withScope(AskUserScope.BACKGROUND_SCOPE) {
                    JSONObject(AskUserCoordinator.ask(questionWithOptions))
                }
            assertEquals("unavailable", background.getString("reason"))
            assertNull(AskUserCoordinator.pending.value)
        }

    @Test
    fun `second concurrent ask returns busy while first is pending`() =
        runBlocking {
            inTerminalScope {
                val first = async { AskUserCoordinator.ask(questionWithOptions) }
                val pending = awaitPending()
                val second = JSONObject(AskUserCoordinator.ask(questionWithOptions))
                assertEquals(false, second.getBoolean("answered"))
                assertEquals("busy", second.getString("reason"))
                assertEquals(pending.id, AskUserCoordinator.pending.value?.id)
                assertTrue(AskUserCoordinator.skip(pending.id))
                withTimeout(2_000) { first.await() }
            }
        }

    @Test
    fun `account confirmation issues single-use token only on approval`() =
        runBlocking {
            inTerminalScope {
                val confirm =
                    async {
                        AskUserCoordinator.requestAccountConfirmation(
                            recipient = "@alice",
                            content = "Hello from the sandbox",
                        ) { }
                    }
                val pending = awaitPending()
                assertTrue(pending.question.contains("Recipient: @alice"))
                assertTrue(pending.question.contains("Hello from the sandbox"))
                assertEquals(listOf("Confirm", "Cancel"), pending.options.map { it.label })
                assertTrue(AskUserCoordinator.submitOption(pending.id, 0))
                val result = withTimeout(2_000) { confirm.await() }
                assertTrue(result.isSuccess)
                val token = result.getOrThrow()
                assertTrue(token.startsWith("acct-confirm-"))
                assertTrue(AskUserCoordinator.consumeAccountConfirmation(token))
                assertFalse(AskUserCoordinator.consumeAccountConfirmation(token))
            }
        }

    @Test
    fun `account confirmation cancel does not issue a token`() =
        runBlocking {
            inTerminalScope {
                val confirm =
                    async {
                        AskUserCoordinator.requestAccountConfirmation(
                            recipient = "@alice",
                            content = "Delete this",
                        ) { }
                    }
                val pending = awaitPending()
                assertTrue(AskUserCoordinator.submitOption(pending.id, 1))
                val result = withTimeout(2_000) { confirm.await() }
                assertTrue(result.isFailure)
                assertFalse(AskUserCoordinator.consumeAccountConfirmation("acct-confirm-fake"))
            }
        }

    @Test
    fun `wait resolves as timeout and clears the pending card`() =
        runBlocking {
            AskUserCoordinator.waitTimeoutMs = 150L
            val result =
                inTerminalScope {
                    AskUserCoordinator.ask(questionWithOptions)
                }
            val json = JSONObject(result)
            assertEquals(false, json.getBoolean("answered"))
            assertEquals("timeout", json.getString("reason"))
            assertNull(AskUserCoordinator.pending.value)
        }

    @Test
    fun `endTurn resolves pending question as cancelled`() =
        runBlocking {
            val turnId =
                AskUserScope.withScope(AskUserScope.TERMINAL_SCOPE) {
                    val id = AskUserCoordinator.beginTurn()
                    val ask = async { AskUserCoordinator.ask(questionWithOptions) }
                    val pending = awaitPending()
                    AskUserCoordinator.endTurn(id)
                    val result = withTimeout(2_000) { ask.await() }
                    assertEquals("cancelled", JSONObject(result).getString("reason"))
                    assertNull(AskUserCoordinator.pending.value)
                    id
                }
            assertEquals(turnId, 1L)
        }

    @Test
    fun `malformed or missing question returns error`() =
        runBlocking {
            val malformed = inTerminalScope { JSONObject(AskUserCoordinator.ask("{")) }
            assertEquals("error", malformed.getString("reason"))
            val missing =
                inTerminalScope {
                    JSONObject(AskUserCoordinator.ask("""{"question":"   "}"""))
                }
            assertEquals("error", missing.getString("reason"))
            assertNull(AskUserCoordinator.pending.value)
        }

    @Test
    fun `question without options is supported and string options are accepted`() =
        runBlocking {
            val result =
                inTerminalScope {
                    val ask =
                        async {
                            AskUserCoordinator.ask(
                                """{"question":"Project name?","options":["Alpha","Beta"]}""",
                            )
                        }
                    val pending = awaitPending()
                    assertEquals(listOf("Alpha", "Beta"), pending.options.map { it.label })
                    assertTrue(AskUserCoordinator.submitOption(pending.id, 0))
                    withTimeout(2_000) { ask.await() }
                }
            assertEquals("Alpha", JSONObject(result).getString("answer"))

            val freeText =
                inTerminalScope {
                    val ask = async { AskUserCoordinator.ask("""{"question":"Name?"}""") }
                    val pending = awaitPending()
                    assertTrue(pending.options.isEmpty())
                    assertTrue(AskUserCoordinator.submitCustom(pending.id, "Nova"))
                    withTimeout(2_000) { ask.await() }
                }
            assertEquals("Nova", JSONObject(freeText).getString("answer"))
        }

    @Test
    fun `stale answers do not resolve a different question`() =
        runBlocking {
            inTerminalScope {
                val ask = async { AskUserCoordinator.ask(questionWithOptions) }
                val pending = awaitPending()
                assertFalse(AskUserCoordinator.submitOption("some-other-id", 0))
                assertFalse(AskUserCoordinator.submitOption(pending.id, 99))
                assertFalse(AskUserCoordinator.submitCustom("some-other-id", "hi"))
                assertFalse(AskUserCoordinator.skip("some-other-id"))
                assertNotNull(AskUserCoordinator.pending.value)
                assertTrue(AskUserCoordinator.skip(pending.id))
                withTimeout(2_000) { ask.await() }
            }
        }

    @Test
    fun `group chat and voice scopes map to their surfaces`() =
        runBlocking {
            val agentScope = AskUserScope.agentScope("family-1")
            val groupResult =
                AskUserScope.withScope(agentScope) {
                    val ask = async { AskUserCoordinator.ask(questionWithOptions) }
                    val pending = awaitPending()
                    assertEquals(AskUserSurface.GROUP_CHAT, pending.surface)
                    assertEquals(agentScope, pending.scopeId)
                    assertTrue(AskUserCoordinator.skip(pending.id))
                    withTimeout(2_000) { ask.await() }
                }
            assertEquals("skipped", JSONObject(groupResult).getString("reason"))

            val voiceResult =
                AskUserScope.withScope(AskUserScope.VOICE_SCOPE) {
                    val ask = async { AskUserCoordinator.ask(questionWithOptions) }
                    val pending = awaitPending()
                    assertEquals(AskUserSurface.VOICE, pending.surface)
                    assertTrue(AskUserCoordinator.submitOption(pending.id, 0))
                    withTimeout(2_000) { ask.await() }
                }
            assertEquals("Chrome", JSONObject(voiceResult).getString("answer"))
        }

    private suspend fun awaitPending(): PendingUserQuestion =
        withTimeout(2_000) {
            AskUserCoordinator.pending.filterNotNull().first()
        }
}
