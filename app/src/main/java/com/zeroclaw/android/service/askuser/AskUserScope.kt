/*
 * Copyright 2026 Zero-Assist Community
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 */

package com.zeroclaw.android.service.askuser

import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Tracks which chat surface currently owns the tool-capable model turn so the
 * `ask_user` callback knows where to show its question card.
 *
 * Mirrors [com.zeroclaw.android.service.routine.RoutineChatScope]: each chat
 * surface wraps its `sessionBridge.send(...)` call in [withScope], and a
 * global mutex serializes tool-capable turns so concurrent sends cannot
 * overwrite each other's scope.
 */
object AskUserScope {
    /** Scope id for the Terminal chat surface. */
    const val TERMINAL_SCOPE = "terminal"

    /** Scope id for the Voice assistant surface. */
    const val VOICE_SCOPE = "voice"

    /** Scope id used for background routine execution (no interactive UI). */
    const val BACKGROUND_SCOPE = "background"

    private const val AGENT_SCOPE_PREFIX = "agent:"

    private val mutex = Mutex()

    @Volatile
    private var activeScope: String? = null

    /** Returns the chat scope id for an Agent Group Chat family. */
    fun agentScope(familyId: String): String = "$AGENT_SCOPE_PREFIX$familyId"

    /** Maps a scope id to the surface that can answer questions, or null when non-interactive. */
    fun surfaceFor(scopeId: String?): AskUserSurface? =
        when {
            scopeId == null -> null
            scopeId == TERMINAL_SCOPE -> AskUserSurface.TERMINAL
            scopeId == VOICE_SCOPE -> AskUserSurface.VOICE
            scopeId.startsWith(AGENT_SCOPE_PREFIX) &&
                scopeId.removePrefix(AGENT_SCOPE_PREFIX).isNotBlank() ->
                AskUserSurface.GROUP_CHAT
            else -> null
        }

    /**
     * Runs [block] with [scopeId] active for `ask_user` callbacks.
     *
     * Tool-capable turns are serialized through a mutex; nested calls restore
     * the previous scope when they finish.
     */
    suspend fun <T> withScope(
        scopeId: String,
        block: suspend () -> T,
    ): T =
        mutex.withLock {
            val previous = activeScope
            activeScope = scopeId
            try {
                block()
            } finally {
                activeScope = previous
            }
        }

    /** Returns the scope active for the current model turn, or null. */
    fun currentScope(): String? = activeScope

    /** Clears the active scope; intended for tests. */
    internal fun resetForTest() {
        activeScope = null
    }
}
