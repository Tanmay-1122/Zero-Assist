/*
 * Copyright 2026 Zero-Assist Community
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 */

package com.zeroclaw.android.data.local.entity

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * Room entity representing a single entry in the terminal REPL history.
 *
 * @property id Auto-generated primary key.
 * @property content The text content of the entry.
 * @property entryType The kind of entry: "input", "response", "error", or "system".
 * @property timestamp Epoch milliseconds when the entry was created.
 * @property imageUris JSON array of image content URIs attached to this entry.
 * @property conversationId Owning conversation ID, or null for legacy entries created before conversations existed.
 */
@Entity(
    tableName = "terminal_entries",
    indices = [Index(value = ["conversation_id"])],
)
data class TerminalEntryEntity(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0,
    val content: String,
    @ColumnInfo(name = "entry_type")
    val entryType: String,
    val timestamp: Long,
    @ColumnInfo(name = "image_uris", defaultValue = "[]")
    val imageUris: String = "[]",
    @ColumnInfo(name = "conversation_id")
    val conversationId: String? = null,
)
