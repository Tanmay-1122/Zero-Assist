/*
 * Copyright 2026 Zero-Assist Community
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 */

package com.zeroclaw.android.data.local.dao

import com.zeroclaw.android.data.local.entity.RoutineProposalEntity
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map

/**
 * In-memory [RoutineProposalDao] test double mirroring SQL ordering and
 * replace-on-insert semantics.
 */
class FakeRoutineProposalDao : RoutineProposalDao {
    val proposals = MutableStateFlow<List<RoutineProposalEntity>>(emptyList())
    val deletedScopeIds = mutableListOf<String>()

    override fun observeForScope(scopeId: String): Flow<List<RoutineProposalEntity>> =
        proposals.map { entities ->
            entities
                .filter { it.scopeId == scopeId }
                .sortedWith(compareBy<RoutineProposalEntity> { it.createdAtEpochMs }.thenBy { it.id })
        }

    override suspend fun getById(id: String): RoutineProposalEntity? =
        proposals.value.firstOrNull { it.id == id }

    override suspend fun insert(entity: RoutineProposalEntity) {
        proposals.value = proposals.value.filterNot { it.id == entity.id } + entity
    }

    override suspend fun update(entity: RoutineProposalEntity) {
        proposals.value = proposals.value.map { if (it.id == entity.id) entity else it }
    }

    override suspend fun deleteForScope(scopeId: String) {
        deletedScopeIds += scopeId
        proposals.value = proposals.value.filterNot { it.scopeId == scopeId }
    }
}
