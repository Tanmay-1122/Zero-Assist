/*
 * Copyright 2026 Zero-Assist Community
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 */

package com.zeroclaw.android.data.repository

import com.zeroclaw.android.data.local.dao.TerminalEntryDao
import com.zeroclaw.android.data.local.entity.TerminalEntryEntity
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test

@DisplayName("RoomTerminalEntryRepository")
class RoomTerminalEntryRepositoryTest {
    @Test
    fun `observes bounded recent scrollback`() =
        runTest {
            val dao = FakeTerminalEntryDao()
            val repository =
                RoomTerminalEntryRepository(
                    dao = dao,
                    ioScope = this,
                    scrollbackLimit = 2,
                )

            dao.recentEntries.value =
                listOf(
                    terminalEntity(id = 2, content = "two"),
                    terminalEntity(id = 3, content = "three"),
                )

            val entries = repository.entries.first()

            assertEquals(2, dao.lastObservedLimit)
            assertEquals(listOf("two", "three"), entries.map { it.content })
        }

    @Test
    fun `coerces invalid scrollback limit to at least one`() =
        runTest {
            val dao = FakeTerminalEntryDao()

            RoomTerminalEntryRepository(
                dao = dao,
                ioScope = this,
                scrollbackLimit = 0,
            )

            assertEquals(1, dao.lastObservedLimit)
        }

    @Test
    fun `observing conversation claims legacy entries and scopes the query`() =
        runTest {
            val dao = FakeTerminalEntryDao()
            val repository = RoomTerminalEntryRepository(dao = dao, ioScope = this)

            dao.scopedEntries.value =
                listOf(
                    terminalEntity(id = 1, content = "hello", conversationId = null),
                    terminalEntity(id = 2, content = "legacy", conversationId = null),
                )

            val entries = repository.observeEntries("conversation-a").first()

            assertEquals(listOf("conversation-a"), dao.claimedBy)
            assertEquals("conversation-a", dao.lastObservedConversationId)
            assertEquals(listOf("hello", "legacy"), entries.map { it.content })
            assertTrue(entries.all { it.conversationId == "conversation-a" })
        }

    @Test
    fun `append stores the owning conversation`() =
        runTest {
            val dao = FakeTerminalEntryDao()
            val repository = RoomTerminalEntryRepository(dao = dao, ioScope = this)

            val entry =
                repository.append(
                    content = "response",
                    entryType = "response",
                    conversationId = "conversation-a",
                )

            assertEquals("conversation-a", dao.insertedEntities.single().conversationId)
            assertEquals("conversation-a", entry.conversationId)
        }

    @Test
    fun `clearConversation deletes only the requested conversation`() =
        runTest {
            val dao = FakeTerminalEntryDao()
            val repository = RoomTerminalEntryRepository(dao = dao, ioScope = this)

            repository.clearConversation("conversation-a")

            assertEquals(listOf("conversation-a"), dao.deletedConversations)
        }

    @Test
    fun `scoped flow ignores entries belonging to other conversations`() =
        runTest {
            val dao = FakeTerminalEntryDao()
            val repository = RoomTerminalEntryRepository(dao = dao, ioScope = this)
            dao.scopedEntries.value =
                listOf(
                    terminalEntity(id = 1, content = "mine", conversationId = "conversation-a"),
                    terminalEntity(id = 2, content = "theirs", conversationId = "conversation-b"),
                )

            val entries = repository.observeEntries("conversation-a").first()

            assertEquals(listOf("mine"), entries.map { it.content })
            assertTrue(entries.none { it.conversationId == "conversation-b" })
        }

    private fun terminalEntity(
        id: Long,
        content: String,
        conversationId: String? = null,
    ): TerminalEntryEntity =
        TerminalEntryEntity(
            id = id,
            content = content,
            entryType = "response",
            timestamp = id,
            conversationId = conversationId,
        )

    private class FakeTerminalEntryDao : TerminalEntryDao {
        val recentEntries = MutableStateFlow<List<TerminalEntryEntity>>(emptyList())
        val scopedEntries = MutableStateFlow<List<TerminalEntryEntity>>(emptyList())
        val insertedEntities = mutableListOf<TerminalEntryEntity>()
        val claimedBy = mutableListOf<String>()
        val deletedConversations = mutableListOf<String>()
        var lastObservedLimit: Int? = null
        var lastObservedConversationId: String? = null

        override fun observeAll(): Flow<List<TerminalEntryEntity>> =
            MutableStateFlow(emptyList())

        override fun observeRecent(limit: Int): Flow<List<TerminalEntryEntity>> {
            lastObservedLimit = limit
            return recentEntries
        }

        override fun observeRecentForConversation(
            conversationId: String,
            limit: Int,
        ): Flow<List<TerminalEntryEntity>> {
            lastObservedConversationId = conversationId
            lastObservedLimit = limit
            return scopedEntries.map { entities ->
                entities
                    .filter { entity -> entity.conversationId == conversationId }
                    .sortedBy { entity -> entity.timestamp }
                    .takeLast(limit)
            }
        }

        override suspend fun claimLegacyEntries(conversationId: String) {
            claimedBy += conversationId
            scopedEntries.value =
                scopedEntries.value.map { entity ->
                    if (entity.conversationId == null) {
                        entity.copy(conversationId = conversationId)
                    } else {
                        entity
                    }
                }
        }

        override suspend fun insert(entity: TerminalEntryEntity): Long {
            insertedEntities += entity
            return entity.id
        }

        override suspend fun deleteAll() = Unit

        override suspend fun deleteForConversation(conversationId: String) {
            deletedConversations += conversationId
        }
    }
}
