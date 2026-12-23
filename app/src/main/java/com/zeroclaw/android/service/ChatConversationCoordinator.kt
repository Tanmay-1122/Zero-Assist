/*
 * Copyright 2026 Zero-Assist Community
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 */

package com.zeroclaw.android.service

import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow

/** Maximum characters of the agent output shown in the completion popup. */
private const val COMPLETION_PREVIEW_MAX_CHARS = 160

/** Maximum characters kept in a completion popup title. */
private const val COMPLETION_TITLE_MAX_CHARS = 48

/** Chat surface that hosts a conversation. */
enum class ChatSurface {
    /** Single-agent terminal chat. */
    TERMINAL,

    /** Multi-agent group chat. */
    GROUP_CHAT,
}

/**
 * A finished chat turn that completed while the user was looking at another chat.
 *
 * @property id Monotonic event identifier used as a stable UI key.
 * @property conversationId Conversation that produced the response.
 * @property title Human-readable title or preview for the conversation.
 * @property outputPreview Short snippet of the response output.
 * @property timestamp Epoch milliseconds when the event was emitted.
 * @property surface Chat surface that should open when the popup is tapped.
 */
data class ChatCompletionEvent(
    val id: Long,
    val conversationId: String,
    val title: String,
    val outputPreview: String,
    val timestamp: Long,
    val surface: ChatSurface = ChatSurface.TERMINAL,
)

/**
 * Coordinates which chat conversation is currently visible and reports background
 * chat turns that finish while the user is elsewhere.
 */
class ChatConversationCoordinator {
    private val nextEventId = AtomicLong(0L)
    private val visibleConversations = LinkedHashMap<Any, String>()
    private val _visibleConversationId = MutableStateFlow<String?>(null)
    private val _pendingOpenConversationId = MutableStateFlow<String?>(null)
    private val _pendingOpenSurface = MutableStateFlow(ChatSurface.TERMINAL)
    private val _completionEvents =
        MutableSharedFlow<ChatCompletionEvent>(extraBufferCapacity = 16)

    /** Conversation currently displayed on screen, or null when no chat surface is visible. */
    val visibleConversationId: StateFlow<String?> = _visibleConversationId.asStateFlow()

    /** Conversation the UI should switch to after the user taps a completion popup. */
    val pendingOpenConversationId: StateFlow<String?> =
        _pendingOpenConversationId.asStateFlow()

    /** Chat surface that should host [pendingOpenConversationId]. */
    val pendingOpenSurface: StateFlow<ChatSurface> = _pendingOpenSurface.asStateFlow()

    /** One-shot completion events for chats the user switched away from. */
    val completionEvents: SharedFlow<ChatCompletionEvent> = _completionEvents.asSharedFlow()

    /**
     * Marks [conversationId] as visible for [owner].
     *
     * Each chat surface uses its own owner token so overlapping composition
     * during navigation transitions cannot clear another surface's visibility.
     */
    @Synchronized
    fun setVisibleConversation(
        conversationId: String?,
        owner: Any = DEFAULT_OWNER,
    ) {
        val cleanId = conversationId?.takeIf { it.isNotBlank() }
        if (cleanId == null) {
            visibleConversations.remove(owner)
        } else {
            // Re-insert so the most recently updated chat surface wins.
            visibleConversations.remove(owner)
            visibleConversations[owner] = cleanId
        }
        _visibleConversationId.value = visibleConversations.values.lastOrNull()
    }

    /**
     * Clears the visible marker only when it still points at [conversationId].
     */
    @Synchronized
    fun clearVisibleConversation(
        conversationId: String?,
        owner: Any = DEFAULT_OWNER,
    ) {
        val current = visibleConversations[owner] ?: return
        if (conversationId != null && current != conversationId) return
        visibleConversations.remove(owner)
        _visibleConversationId.value = visibleConversations.values.lastOrNull()
    }

    /**
     * Emits a completion popup event when [conversationId] is not the visible chat.
     *
     * @param conversationId Conversation whose turn completed.
     * @param title Conversation title or preview, falling back to "Chat".
     * @param output Final output or error text produced by the turn.
     * @param surface Chat surface that produced the turn.
     */
    fun notifyTurnCompleted(
        conversationId: String?,
        title: String?,
        output: String,
        surface: ChatSurface = ChatSurface.TERMINAL,
    ) {
        val id = conversationId?.takeIf { it.isNotBlank() } ?: return
        if (_visibleConversationId.value == id) return

        val collapsed = output.trim().replace(Regex("\\s+"), " ")
        if (collapsed.isEmpty()) return
        val preview =
            if (collapsed.length <= COMPLETION_PREVIEW_MAX_CHARS) {
                collapsed
            } else {
                collapsed.take(COMPLETION_PREVIEW_MAX_CHARS).trimEnd() + "\u2026"
            }
        val cleanTitle = title?.trim().orEmpty()
        val displayTitle =
            when {
                cleanTitle.isEmpty() -> DEFAULT_TITLE
                cleanTitle.length <= COMPLETION_TITLE_MAX_CHARS -> cleanTitle
                else -> cleanTitle.take(COMPLETION_TITLE_MAX_CHARS).trimEnd() + "\u2026"
            }

        _completionEvents.tryEmit(
            ChatCompletionEvent(
                id = nextEventId.incrementAndGet(),
                conversationId = id,
                title = displayTitle,
                outputPreview = preview,
                timestamp = System.currentTimeMillis(),
                surface = surface,
            ),
        )
    }

    /**
     * Requests that the chat UI switch to [conversationId].
     *
     * @param conversationId Conversation to open.
     * @param surface Chat surface that should host the conversation.
     */
    fun requestOpenConversation(
        conversationId: String,
        surface: ChatSurface = ChatSurface.TERMINAL,
    ) {
        if (conversationId.isBlank()) return
        _pendingOpenSurface.value = surface
        _pendingOpenConversationId.value = conversationId
    }

    /**
     * Consumes a pending open request once the chat UI has switched conversations.
     */
    fun consumeOpenRequest(conversationId: String) {
        if (_pendingOpenConversationId.value == conversationId) {
            _pendingOpenConversationId.value = null
        }
    }

    private companion object {
        private const val DEFAULT_TITLE = "Chat"
        private val DEFAULT_OWNER = Any()
    }
}
