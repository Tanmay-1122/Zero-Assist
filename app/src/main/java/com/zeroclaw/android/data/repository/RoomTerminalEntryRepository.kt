/*
 * Copyright 2026 Zero-Assist Community
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 */

package com.zeroclaw.android.data.repository

import com.zeroclaw.android.data.local.dao.TerminalEntryDao
import com.zeroclaw.android.data.local.entity.TerminalEntryEntity
import com.zeroclaw.android.data.local.entity.toModel
import com.zeroclaw.android.model.TerminalEntry
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/**
 * Room-backed [TerminalEntryRepository] implementation.
 *
 * The [append] method is suspend because the ViewModel needs the generated
 * ID back for immediate UI update. The [clear] method is fire-and-forget
 * via the provided [ioScope].
 *
 * @param dao The data access object for terminal entry operations.
 * @param ioScope Coroutine scope for background database writes.
 */
class RoomTerminalEntryRepository(
    private val dao: TerminalEntryDao,
    private val ioScope: CoroutineScope,
    scrollbackLimit: Int = DEFAULT_TERMINAL_SCROLLBACK_LIMIT,
) : TerminalEntryRepository {
    private val boundedScrollbackLimit = scrollbackLimit.coerceAtLeast(MIN_TERMINAL_SCROLLBACK_LIMIT)

    override val entries: Flow<List<TerminalEntry>> =
        dao.observeRecent(boundedScrollbackLimit).map { entities ->
            entities.map { it.toModel() }
        }

    override fun observeEntries(conversationId: String): Flow<List<TerminalEntry>> =
        flow {
            dao.claimLegacyEntries(conversationId)
            emitAll(
                dao.observeRecentForConversation(conversationId, boundedScrollbackLimit)
                    .map { entities -> entities.map { it.toModel() } },
            )
        }

    override suspend fun append(
        content: String,
        entryType: String,
        imageUris: List<String>,
        conversationId: String?,
    ): TerminalEntry {
        val now = System.currentTimeMillis()
        val urisJson = if (imageUris.isEmpty()) "[]" else Json.encodeToString(imageUris)
        val entity =
            TerminalEntryEntity(
                content = content,
                entryType = entryType,
                timestamp = now,
                imageUris = urisJson,
                conversationId = conversationId,
            )
        val generatedId = dao.insert(entity)
        return TerminalEntry(
            id = generatedId,
            content = content,
            entryType = entryType,
            timestamp = now,
            imageUris = imageUris,
            conversationId = conversationId,
        )
    }

    override fun clear() {
        ioScope.launch {
            dao.deleteAll()
        }
    }

    override suspend fun clearConversation(conversationId: String) {
        dao.deleteForConversation(conversationId)
    }

    override suspend fun clearConversationEntries(conversationId: String) {
        dao.deleteForConversation(conversationId)
    }

    companion object {
        internal const val DEFAULT_TERMINAL_SCROLLBACK_LIMIT = 180
        private const val MIN_TERMINAL_SCROLLBACK_LIMIT = 1
    }
}
