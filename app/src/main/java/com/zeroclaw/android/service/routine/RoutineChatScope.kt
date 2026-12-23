/*
 * Copyright 2026 Zero-Assist Community
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 */

package com.zeroclaw.android.service.routine

import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Tracks which chat conversation currently owns the model turn that can call
 * routine tools.
 *
 * The Rust `routine_manager` tool calls back into Kotlin without carrying any
 * chat identity, so the app sets the active scope around every routine-capable
 * model send. A global mutex serializes tool-capable turns so concurrent sends
 * can never observe or overwrite each other's scope.
 */
object RoutineChatScope {
    /** Scope id for the Terminal chat surface. */
    const val TERMINAL_SCOPE = "terminal"

    /** Scope id used for background routine execution. */
    const val BACKGROUND_SCOPE = "background"

    private val mutex = Mutex()

    @Volatile
    private var activeScope: String? = null

    /** Returns the chat scope id for an Agent Group Chat family. */
    fun agentScope(familyId: String): String = "agent:$familyId"

    /** True when [scopeId] identifies a user-visible chat surface. */
    fun isValidChatScope(scopeId: String): Boolean =
        scopeId == TERMINAL_SCOPE || isValidAgentScope(scopeId)

    /**
     * Runs [block] with [scopeId] active for routine tool callbacks.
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

    private fun isValidAgentScope(scopeId: String): Boolean {
        val prefix = "agent:"
        return scopeId.startsWith(prefix) && scopeId.removePrefix(prefix).isNotBlank()
    }
}
