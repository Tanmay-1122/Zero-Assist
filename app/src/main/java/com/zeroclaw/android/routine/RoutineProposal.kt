/*
 * Copyright 2026 Zero-Assist Community
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 */

package com.zeroclaw.android.routine

import kotlinx.serialization.Serializable

/** Kind of routine mutation proposed by the chat assistant. */
enum class RoutineProposalAction {
    CREATE,
    UPDATE,
    DELETE,
    ENABLE,
    DISABLE,
}

/** Lifecycle status of a routine proposal card. */
enum class RoutineProposalStatus {
    PENDING,
    ADDED,
    APPLIED,
    DELETED,
    ENABLED,
    DISABLED,
    DISMISSED,
    FAILED,
    STALE,
}

/**
 * Data needed to display and later apply a routine proposal.
 *
 * @property proposedRoutine Fully validated routine for CREATE/UPDATE proposals.
 * @property targetRoutineId Routine identifier for UPDATE/DELETE/ENABLE/DISABLE.
 * @property targetRoutineSnapshot Existing routine snapshot captured at proposal time.
 * @property expectedUpdatedAtEpochMs Optimistic-concurrency checkpoint for updates.
 */
@Serializable
data class RoutineProposalPayload(
    val proposedRoutine: Routine? = null,
    val targetRoutineId: String? = null,
    val targetRoutineSnapshot: Routine? = null,
    val expectedUpdatedAtEpochMs: Long? = null,
)

/**
 * Persisted chat proposal that must be confirmed by the user before any routine
 * change is applied.
 *
 * @property id Stable proposal identifier.
 * @property scopeId Chat scope that owns the proposal (for example `agent:<familyId>` or `terminal`).
 * @property action Operation proposed.
 * @property status Current proposal status.
 * @property payload Serialized proposal payload.
 * @property createdAtEpochMs Creation timestamp in epoch milliseconds.
 * @property updatedAtEpochMs Last status-change timestamp in epoch milliseconds.
 * @property resolvedRoutineId Routine id created or updated by confirmation, if any.
 * @property errorMessage Readable failure/stale explanation, if any.
 */
data class RoutineProposal(
    val id: String,
    val scopeId: String,
    val action: RoutineProposalAction,
    val status: RoutineProposalStatus,
    val payload: RoutineProposalPayload,
    val createdAtEpochMs: Long,
    val updatedAtEpochMs: Long,
    val resolvedRoutineId: String? = null,
    val errorMessage: String? = null,
) {
    /** True while the user can confirm, edit, or dismiss this proposal. */
    val isPending: Boolean get() = status == RoutineProposalStatus.PENDING

    /** Routine to preview on the card: proposed routine when available, else target snapshot. */
    val displayRoutine: Routine?
        get() = payload.proposedRoutine ?: payload.targetRoutineSnapshot
}

/** JSON codec helpers for [RoutineProposalPayload]. */
object RoutineProposalJson {
    fun encodePayload(payload: RoutineProposalPayload): String =
        RoutineJson.json.encodeToString(RoutineProposalPayload.serializer(), payload)

    fun decodePayload(raw: String): RoutineProposalPayload =
        RoutineJson.json.decodeFromString(RoutineProposalPayload.serializer(), raw)
}
