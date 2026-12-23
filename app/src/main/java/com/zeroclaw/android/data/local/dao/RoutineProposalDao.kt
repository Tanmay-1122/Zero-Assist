/*
 * Copyright 2026 Zero-Assist Community
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 */

package com.zeroclaw.android.data.local.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Update
import com.zeroclaw.android.data.local.entity.RoutineProposalEntity
import kotlinx.coroutines.flow.Flow

/** Data access object for persisted routine proposals. */
@Dao
interface RoutineProposalDao {
    /** Observes proposals for [scopeId] ordered oldest first. */
    @Query(
        """
        SELECT * FROM routine_proposals
        WHERE scopeId = :scopeId
        ORDER BY createdAtEpochMs ASC, id ASC
        """,
    )
    fun observeForScope(scopeId: String): Flow<List<RoutineProposalEntity>>

    /** Returns the proposal with [id], or null when absent. */
    @Query("SELECT * FROM routine_proposals WHERE id = :id")
    suspend fun getById(id: String): RoutineProposalEntity?

    /** Inserts or replaces a proposal row. */
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(entity: RoutineProposalEntity)

    /** Updates an existing proposal row. */
    @Update
    suspend fun update(entity: RoutineProposalEntity)

    /** Deletes all proposals belonging to [scopeId]. */
    @Query("DELETE FROM routine_proposals WHERE scopeId = :scopeId")
    suspend fun deleteForScope(scopeId: String)
}
