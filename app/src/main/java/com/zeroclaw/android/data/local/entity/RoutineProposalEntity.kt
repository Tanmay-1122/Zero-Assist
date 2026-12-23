/*
 * Copyright 2026 Zero-Assist Community
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 */

package com.zeroclaw.android.data.local.entity

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * Room entity for a chat-originated routine proposal awaiting user confirmation.
 *
 * @property id Stable proposal identifier.
 * @property scopeId Chat scope that owns the proposal.
 * @property action Proposed operation name.
 * @property status Proposal lifecycle status name.
 * @property payloadJson Serialized [com.zeroclaw.android.routine.RoutineProposalPayload].
 * @property createdAtEpochMs Creation timestamp in epoch milliseconds.
 * @property updatedAtEpochMs Last update timestamp in epoch milliseconds.
 * @property resolvedRoutineId Routine id created or updated after confirmation.
 * @property errorMessage Failure or stale explanation.
 */
@Entity(
    tableName = "routine_proposals",
    indices = [
        Index(value = ["scopeId", "createdAtEpochMs"]),
    ],
)
data class RoutineProposalEntity(
    @PrimaryKey
    val id: String,
    val scopeId: String,
    val action: String,
    val status: String,
    val payloadJson: String,
    val createdAtEpochMs: Long,
    val updatedAtEpochMs: Long,
    val resolvedRoutineId: String? = null,
    val errorMessage: String? = null,
)
