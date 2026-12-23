/*
 * Copyright 2026 Zero-Assist Community
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 */

package com.zeroclaw.android.service

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test

@OptIn(ExperimentalCoroutinesApi::class)
@DisplayName("ChatConversationCoordinator")
class ChatConversationCoordinatorTest {
    @Test
    fun `visible conversation completion is suppressed`() =
        runTest {
            val coordinator = ChatConversationCoordinator()
            val events = mutableListOf<ChatCompletionEvent>()
            backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
                coordinator.completionEvents.collect { event -> events += event }
            }

            coordinator.setVisibleConversation("chat-a")
            coordinator.notifyTurnCompleted("chat-a", "Title A", "Finished output")
            runCurrent()

            assertTrue(events.isEmpty())
        }

    @Test
    fun `background conversation emits completion with preview and title`() =
        runTest {
            val coordinator = ChatConversationCoordinator()
            val events = mutableListOf<ChatCompletionEvent>()
            backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
                coordinator.completionEvents.collect { event -> events += event }
            }

            coordinator.setVisibleConversation("chat-b")
            coordinator.notifyTurnCompleted("chat-a", "Research summary", "The answer is 42.")
            runCurrent()

            val event = events.single()
            assertEquals("chat-a", event.conversationId)
            assertEquals("Research summary", event.title)
            assertEquals("The answer is 42.", event.outputPreview)
        }

    @Test
    fun `completion preview collapses whitespace and truncates long output`() =
        runTest {
            val coordinator = ChatConversationCoordinator()
            val events = mutableListOf<ChatCompletionEvent>()
            backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
                coordinator.completionEvents.collect { event -> events += event }
            }

            coordinator.setVisibleConversation("chat-b")
            coordinator.notifyTurnCompleted("chat-a", "  ", "line one\n\n line two   " + "x".repeat(300))
            runCurrent()

            val event = events.single()
            assertEquals("Chat", event.title)
            assertTrue(event.outputPreview.startsWith("line one line two"))
            assertTrue(event.outputPreview.endsWith("\u2026"))
            assertEquals(161, event.outputPreview.length)
        }

    @Test
    fun `blank conversation id or output is ignored`() =
        runTest {
            val coordinator = ChatConversationCoordinator()
            val events = mutableListOf<ChatCompletionEvent>()
            backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
                coordinator.completionEvents.collect { event -> events += event }
            }

            coordinator.setVisibleConversation("chat-a")
            coordinator.notifyTurnCompleted(null, "Title", "output")
            coordinator.notifyTurnCompleted("chat-b", "Title", "   ")
            coordinator.notifyTurnCompleted("chat-b", "Title", "done")
            runCurrent()

            assertEquals(listOf("chat-b"), events.map { it.conversationId })
        }

    @Test
    fun `clearVisibleConversation only clears matching conversation`() {
        val coordinator = ChatConversationCoordinator()
        coordinator.setVisibleConversation("chat-a")

        coordinator.clearVisibleConversation("chat-b")
        assertEquals("chat-a", coordinator.visibleConversationId.value)

        coordinator.clearVisibleConversation("chat-a")
        assertNull(coordinator.visibleConversationId.value)
    }

    @Test
    fun `overlapping chat surfaces keep shared conversation visible until all leave`() {
        val coordinator = ChatConversationCoordinator()
        val terminalOwner = Any()
        val groupChatOwner = Any()

        coordinator.setVisibleConversation("chat-a", terminalOwner)
        coordinator.setVisibleConversation("chat-a", groupChatOwner)
        coordinator.clearVisibleConversation("chat-a", terminalOwner)

        assertEquals("chat-a", coordinator.visibleConversationId.value)

        coordinator.clearVisibleConversation("chat-a", groupChatOwner)
        assertNull(coordinator.visibleConversationId.value)
    }

    @Test
    fun `pending open request is consumed only for matching conversation`() {
        val coordinator = ChatConversationCoordinator()
        coordinator.requestOpenConversation("chat-a")

        assertEquals("chat-a", coordinator.pendingOpenConversationId.value)
        coordinator.consumeOpenRequest("chat-b")
        assertEquals("chat-a", coordinator.pendingOpenConversationId.value)
        coordinator.consumeOpenRequest("chat-a")
        assertNull(coordinator.pendingOpenConversationId.value)
    }

    @Test
    fun `completion event carries originating chat surface`() =
        runTest {
            val coordinator = ChatConversationCoordinator()
            val events = mutableListOf<ChatCompletionEvent>()
            backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
                coordinator.completionEvents.collect { event -> events += event }
            }

            coordinator.setVisibleConversation("chat-b")
            coordinator.notifyTurnCompleted(
                conversationId = "family-a",
                title = "Group chat",
                output = "Delegated result",
                surface = ChatSurface.GROUP_CHAT,
            )
            coordinator.notifyTurnCompleted("chat-a", "Terminal chat", "Direct result")
            runCurrent()

            assertEquals(ChatSurface.GROUP_CHAT, events[0].surface)
            assertEquals("family-a", events[0].conversationId)
            assertEquals(ChatSurface.TERMINAL, events[1].surface)
        }

    @Test
    fun `open request keeps target surface until replaced`() {
        val coordinator = ChatConversationCoordinator()

        assertEquals(ChatSurface.TERMINAL, coordinator.pendingOpenSurface.value)
        coordinator.requestOpenConversation("family-a", ChatSurface.GROUP_CHAT)
        assertEquals(ChatSurface.GROUP_CHAT, coordinator.pendingOpenSurface.value)
        assertEquals("family-a", coordinator.pendingOpenConversationId.value)

        coordinator.consumeOpenRequest("family-a")
        coordinator.requestOpenConversation("chat-a")
        assertEquals(ChatSurface.TERMINAL, coordinator.pendingOpenSurface.value)
        assertEquals("chat-a", coordinator.pendingOpenConversationId.value)
    }
}
