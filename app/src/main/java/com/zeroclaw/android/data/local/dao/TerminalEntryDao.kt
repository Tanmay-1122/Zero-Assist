/*
 * Copyright 2026 Zero-Assist Community
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 */

package com.zeroclaw.android.data.local.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.Query
import com.zeroclaw.android.data.local.entity.TerminalEntryEntity
import kotlinx.coroutines.flow.Flow

/**
 * Data access object for terminal REPL entry operations.
 */
@Dao
interface TerminalEntryDao {
    /**
     * Observes all terminal entries in chronological order (oldest first).
     *
     * @return A [Flow] emitting the current list of entries on every change.
     */
    @Query("SELECT * FROM terminal_entries ORDER BY timestamp ASC, id ASC")
    fun observeAll(): Flow<List<TerminalEntryEntity>>

    /**
     * Observes the most recent terminal entries, returned oldest first for display.
     */
    @Query(
        """
        SELECT * FROM (
            SELECT * FROM terminal_entries
            ORDER BY timestamp DESC, id DESC
            LIMIT :limit
        )
        ORDER BY timestamp ASC, id ASC
        """,
    )
    fun observeRecent(limit: Int): Flow<List<TerminalEntryEntity>>

    /**
     * Observes the most recent terminal entries owned by [conversationId].
     *
     * Results are returned oldest first for display.
     */
    @Query(
        """
        SELECT * FROM (
            SELECT * FROM terminal_entries
            WHERE conversation_id = :conversationId
            ORDER BY timestamp DESC, id DESC
            LIMIT :limit
        )
        ORDER BY timestamp ASC, id ASC
        """,
    )
    fun observeRecentForConversation(
        conversationId: String,
        limit: Int,
    ): Flow<List<TerminalEntryEntity>>

    /**
     * Assigns any legacy entries without an owner to [conversationId].
     */
    @Query("UPDATE terminal_entries SET conversation_id = :conversationId WHERE conversation_id IS NULL")
    suspend fun claimLegacyEntries(conversationId: String)

    /**
     * Inserts a new terminal entry and returns its auto-generated ID.
     *
     * @param entity The terminal entry entity to insert.
     * @return The auto-generated row ID.
     */
    @Insert
    suspend fun insert(entity: TerminalEntryEntity): Long

    /**
     * Deletes all terminal entries.
     */
    @Query("DELETE FROM terminal_entries")
    suspend fun deleteAll()

    /**
     * Deletes all terminal entries owned by [conversationId].
     */
    @Query("DELETE FROM terminal_entries WHERE conversation_id = :conversationId")
    suspend fun deleteForConversation(conversationId: String)
}
