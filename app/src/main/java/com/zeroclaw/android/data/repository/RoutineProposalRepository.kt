/*
 * Copyright 2026 Zero-Assist Community
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 */

package com.zeroclaw.android.data.repository

import android.util.Log
import com.zeroclaw.android.data.local.dao.RoutineProposalDao
import com.zeroclaw.android.data.local.entity.RoutineProposalEntity
import com.zeroclaw.android.routine.RoutineProposal
import com.zeroclaw.android.routine.RoutineProposalAction
import com.zeroclaw.android.routine.RoutineProposalJson
import com.zeroclaw.android.routine.RoutineProposalStatus
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

/**
 * Repository for persisted chat routine proposals.
 *
 * @param dao Room DAO for proposal operations.
 */
class RoutineProposalRepository(
    private val dao: RoutineProposalDao,
) {
    /**
     * Observes proposals for [scopeId], oldest first, skipping malformed rows.
     */
    fun observeForScope(scopeId: String): Flow<List<RoutineProposal>> =
        dao.observeForScope(scopeId).map { entities ->
            entities.mapNotNull { it.toModelOrNull() }
        }

    /** Returns the proposal with [id], or null when absent or unreadable. */
    suspend fun getById(id: String): RoutineProposal? = dao.getById(id)?.toModelOrNull()

    /** Persists a new or updated proposal. */
    suspend fun save(proposal: RoutineProposal) {
        val existing = dao.getById(proposal.id)
        val entity = proposal.toEntity()
        if (existing == null) {
            dao.insert(entity)
        } else {
            dao.update(entity)
        }
    }

    /** Deletes all proposals belonging to [scopeId]. */
    suspend fun deleteForScope(scopeId: String) {
        dao.deleteForScope(scopeId)
    }

    private fun RoutineProposalEntity.toModelOrNull(): RoutineProposal? =
        runCatching { toModel() }
            .onFailure { error -> Log.w(TAG, "Skipping unreadable routine proposal row $id", error) }
            .getOrNull()

    private fun RoutineProposalEntity.toModel(): RoutineProposal =
        RoutineProposal(
            id = id,
            scopeId = scopeId,
            action = RoutineProposalAction.valueOf(action),
            status = RoutineProposalStatus.valueOf(status),
            payload = RoutineProposalJson.decodePayload(payloadJson),
            createdAtEpochMs = createdAtEpochMs,
            updatedAtEpochMs = updatedAtEpochMs,
            resolvedRoutineId = resolvedRoutineId,
            errorMessage = errorMessage,
        )

    private fun RoutineProposal.toEntity(): RoutineProposalEntity =
        RoutineProposalEntity(
            id = id,
            scopeId = scopeId,
            action = action.name,
            status = status.name,
            payloadJson = RoutineProposalJson.encodePayload(payload),
            createdAtEpochMs = createdAtEpochMs,
            updatedAtEpochMs = updatedAtEpochMs,
            resolvedRoutineId = resolvedRoutineId,
            errorMessage = errorMessage,
        )

    private companion object {
        private const val TAG = "RoutineProposalRepo"
    }
}
