/*
 * Copyright 2026 Zero-Assist Community
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 */

package com.zeroclaw.android.data.repository

import com.zeroclaw.android.data.local.dao.FakeRoutineProposalDao
import com.zeroclaw.android.data.local.entity.RoutineProposalEntity
import com.zeroclaw.android.routine.Routine
import com.zeroclaw.android.routine.RoutineAction
import com.zeroclaw.android.routine.RoutineProposal
import com.zeroclaw.android.routine.RoutineProposalAction
import com.zeroclaw.android.routine.RoutineProposalJson
import com.zeroclaw.android.routine.RoutineProposalPayload
import com.zeroclaw.android.routine.RoutineProposalStatus
import com.zeroclaw.android.routine.RoutineTrigger
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test

@DisplayName("RoutineProposalRepository")
class RoutineProposalRepositoryTest {
    @Test
    @DisplayName("observes proposals for a scope oldest first")
    fun `observes proposals for a scope oldest first`() = runTest {
        val dao = FakeRoutineProposalDao()
        val repository = RoutineProposalRepository(dao)
        dao.proposals.value =
            listOf(
                entity(id = "newer", createdAtEpochMs = 200L),
                entity(id = "other-scope", scopeId = "terminal", createdAtEpochMs = 50L),
                entity(id = "older", createdAtEpochMs = 100L),
            )

        val proposals = repository.observeForScope("agent:family-1").first()

        assertEquals(listOf("older", "newer"), proposals.map { it.id })
    }

    @Test
    @DisplayName("round-trips payloads through JSON persistence")
    fun `round-trips payloads through JSON persistence`() = runTest {
        val dao = FakeRoutineProposalDao()
        val repository = RoutineProposalRepository(dao)
        val routine = routine()
        val proposal =
            proposal(
                id = "proposal-1",
                payload =
                    RoutineProposalPayload(
                        proposedRoutine = routine,
                        targetRoutineId = routine.id,
                        targetRoutineSnapshot = routine,
                        expectedUpdatedAtEpochMs = 200L,
                    ),
            )

        repository.save(proposal)

        val stored = repository.getById("proposal-1")
        assertEquals(proposal, stored)
    }

    @Test
    @DisplayName("updates existing proposals in place")
    fun `updates existing proposals in place`() = runTest {
        val dao = FakeRoutineProposalDao()
        val repository = RoutineProposalRepository(dao)
        val proposal = proposal(id = "proposal-1")
        repository.save(proposal)

        repository.save(
            proposal.copy(
                status = RoutineProposalStatus.ADDED,
                resolvedRoutineId = "routine-1",
                updatedAtEpochMs = 999L,
            ),
        )

        val stored = repository.getById("proposal-1")
        assertEquals(1, dao.proposals.value.size)
        assertEquals(RoutineProposalStatus.ADDED, stored?.status)
        assertEquals("routine-1", stored?.resolvedRoutineId)
        assertEquals(999L, stored?.updatedAtEpochMs)
    }

    @Test
    @DisplayName("skips malformed payload rows")
    fun `skips malformed payload rows`() = runTest {
        val dao = FakeRoutineProposalDao()
        val repository = RoutineProposalRepository(dao)
        dao.proposals.value =
            listOf(
                entity(id = "valid"),
                entity(id = "broken", payloadJson = "not-json"),
            )

        val proposals = repository.observeForScope("agent:family-1").first()

        assertEquals(listOf("valid"), proposals.map { it.id })
        assertNull(repository.getById("broken"))
    }

    @Test
    @DisplayName("deletes proposals for a scope")
    fun `deletes proposals for a scope`() = runTest {
        val dao = FakeRoutineProposalDao()
        val repository = RoutineProposalRepository(dao)
        dao.proposals.value =
            listOf(
                entity(id = "agent-proposal", scopeId = "agent:family-1"),
                entity(id = "terminal-proposal", scopeId = "terminal"),
            )

        repository.deleteForScope("terminal")

        assertEquals(listOf("terminal"), dao.deletedScopeIds)
        assertEquals(listOf("agent-proposal"), dao.proposals.value.map { it.id })
    }

    private fun entity(
        id: String = "proposal-1",
        scopeId: String = "agent:family-1",
        createdAtEpochMs: Long = 100L,
        payloadJson: String = RoutineProposalJson.encodePayload(RoutineProposalPayload()),
    ): RoutineProposalEntity =
        RoutineProposalEntity(
            id = id,
            scopeId = scopeId,
            action = RoutineProposalAction.CREATE.name,
            status = RoutineProposalStatus.PENDING.name,
            payloadJson = payloadJson,
            createdAtEpochMs = createdAtEpochMs,
            updatedAtEpochMs = createdAtEpochMs,
        )

    private fun proposal(
        id: String,
        payload: RoutineProposalPayload = RoutineProposalPayload(proposedRoutine = routine()),
    ): RoutineProposal =
        RoutineProposal(
            id = id,
            scopeId = "agent:family-1",
            action = RoutineProposalAction.CREATE,
            status = RoutineProposalStatus.PENDING,
            payload = payload,
            createdAtEpochMs = 100L,
            updatedAtEpochMs = 100L,
        )

    private fun routine(): Routine =
        Routine(
            id = "routine-1",
            name = "Drink water",
            trigger = RoutineTrigger.Time(minuteOfDay = 23 * 60),
            action = RoutineAction.AgentPrompt(promptTemplate = "Remind me to drink water"),
            createdAtEpochMs = 100L,
            updatedAtEpochMs = 200L,
        )
}
