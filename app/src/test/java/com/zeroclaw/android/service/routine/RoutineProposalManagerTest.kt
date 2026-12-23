/*
 * Copyright 2026 Zero-Assist Community
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 */

package com.zeroclaw.android.service.routine

import com.zeroclaw.android.data.local.dao.FakeRoutineDao
import com.zeroclaw.android.data.local.dao.FakeRoutineProposalDao
import com.zeroclaw.android.data.repository.RoutineProposalRepository
import com.zeroclaw.android.data.repository.RoutineRepository
import com.zeroclaw.android.routine.Routine
import com.zeroclaw.android.routine.RoutineAction
import com.zeroclaw.android.routine.RoutineProposalStatus
import com.zeroclaw.android.routine.RoutineTrigger
import com.zeroclaw.android.ui.screen.settings.TestSettingsRepository
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import java.time.ZoneOffset

@DisplayName("RoutineProposalManager")
class RoutineProposalManagerTest {
    private val zone = ZoneOffset.UTC
    private var now = 1_000L

    @Test
    @DisplayName("confirm create saves the routine and enables the master switch")
    fun `confirm create saves routine and enables master switch`() = runTest {
        val harness = harness(masterSwitchEnabled = false)
        val routine = routine()
        val created =
            harness.manager.proposeCreate(scopeId = SCOPE, routine = routine)
                as RoutineProposalCreationResult.Created

        assertTrue(harness.routineDao.routines.value.isEmpty())

        val result = harness.manager.confirmProposal(created.proposal.id)

        val resolved = result as RoutineProposalConfirmResult.Resolved
        assertEquals(RoutineProposalStatus.ADDED, resolved.proposal.status)
        assertEquals(routine.id, resolved.proposal.resolvedRoutineId)
        assertEquals(routine.id, harness.routineDao.routines.value.single().id)
        assertTrue(harness.settings.settings.first().proactiveRoutinesEnabled)
    }

    @Test
    @DisplayName("confirm create twice applies only one routine")
    fun `confirm create twice is idempotent`() = runTest {
        val harness = harness(masterSwitchEnabled = true)
        val created =
            harness.manager.proposeCreate(scopeId = SCOPE, routine = routine())
                as RoutineProposalCreationResult.Created

        val first = harness.manager.confirmProposal(created.proposal.id)
        val second = harness.manager.confirmProposal(created.proposal.id)

        assertTrue(first is RoutineProposalConfirmResult.Resolved)
        assertTrue(second is RoutineProposalConfirmResult.Resolved)
        assertEquals(1, harness.routineDao.routines.value.size)
        assertEquals(
            RoutineProposalStatus.ADDED,
            harness.proposalRepository.getById(created.proposal.id)?.status,
        )
    }

    @Test
    @DisplayName("confirm create leaves an enabled master switch untouched")
    fun `confirm create keeps master switch enabled`() = runTest {
        val harness = harness(masterSwitchEnabled = true)

        harness.manager.proposeCreate(scopeId = SCOPE, routine = routine())

        assertTrue(harness.settings.settings.first().proactiveRoutinesEnabled)
    }

    @Test
    @DisplayName("confirm update applies changes and preserves creation time")
    fun `confirm update applies changes and preserves creation time`() = runTest {
        val harness = harness(masterSwitchEnabled = true)
        harness.routineDao.routines.value = emptyList()
        harness.routineRepository.saveRoutine(routine())

        val proposed =
            routine(
                name = "Drink more water",
                updatedAtEpochMs = 9_999L,
            )
        val created =
            harness.manager.proposeUpdate(scopeId = SCOPE, routineId = "routine-1", proposedRoutine = proposed)
                as RoutineProposalCreationResult.Created
        now = 2_000L

        val result = harness.manager.confirmProposal(created.proposal.id)

        val resolved = result as RoutineProposalConfirmResult.Resolved
        assertEquals(RoutineProposalStatus.APPLIED, resolved.proposal.status)
        val stored = harness.routineRepository.getRoutine("routine-1")!!
        assertEquals("Drink more water", stored.name)
        assertEquals(100L, stored.createdAtEpochMs)
        assertEquals(2_000L, stored.updatedAtEpochMs)
    }

    @Test
    @DisplayName("confirm stale update marks the proposal stale")
    fun `confirm stale update marks proposal stale`() = runTest {
        val harness = harness(masterSwitchEnabled = true)
        harness.routineRepository.saveRoutine(routine())
        val created =
            harness.manager.proposeUpdate(
                scopeId = SCOPE,
                routineId = "routine-1",
                proposedRoutine = routine(name = "Proposed"),
            ) as RoutineProposalCreationResult.Created
        harness.routineRepository.saveRoutine(
            routine(name = "Changed elsewhere", updatedAtEpochMs = 5_000L),
        )

        val result = harness.manager.confirmProposal(created.proposal.id)

        val failed = result as RoutineProposalConfirmResult.Failed
        assertEquals(RoutineProposalStatus.STALE, failed.proposal.status)
        assertEquals("Changed elsewhere", harness.routineRepository.getRoutine("routine-1")?.name)
    }

    @Test
    @DisplayName("confirm update of a missing routine fails")
    fun `confirm update of missing routine fails`() = runTest {
        val harness = harness(masterSwitchEnabled = true)
        harness.routineRepository.saveRoutine(routine())
        val created =
            harness.manager.proposeUpdate(
                scopeId = SCOPE,
                routineId = "routine-1",
                proposedRoutine = routine(name = "Proposed"),
            ) as RoutineProposalCreationResult.Created
        harness.routineRepository.deleteRoutine("routine-1")

        val result = harness.manager.confirmProposal(created.proposal.id)

        val failed = result as RoutineProposalConfirmResult.Failed
        assertEquals(RoutineProposalStatus.FAILED, failed.proposal.status)
    }

    @Test
    @DisplayName("confirm delete removes routine and cancels scheduled work")
    fun `confirm delete removes routine and cancels scheduled work`() = runTest {
        val harness = harness(masterSwitchEnabled = true)
        harness.routineRepository.saveRoutine(routine())
        val created =
            harness.manager.proposeDelete(scopeId = SCOPE, routineId = "routine-1")
                as RoutineProposalCreationResult.Created

        val result = harness.manager.confirmProposal(created.proposal.id)

        val resolved = result as RoutineProposalConfirmResult.Resolved
        assertEquals(RoutineProposalStatus.DELETED, resolved.proposal.status)
        assertNull(harness.routineRepository.getRoutine("routine-1"))
        assertEquals(listOf("routine-1"), harness.scheduler.cancelledExecutionIds)
        assertEquals(listOf("routine-1"), harness.scheduler.cancelledTimeIds)
    }

    @Test
    @DisplayName("confirm delete of an already removed routine resolves as deleted")
    fun `confirm delete of missing routine resolves deleted`() = runTest {
        val harness = harness(masterSwitchEnabled = true)
        harness.routineRepository.saveRoutine(routine())
        val created =
            harness.manager.proposeDelete(scopeId = SCOPE, routineId = "routine-1")
                as RoutineProposalCreationResult.Created
        harness.routineRepository.deleteRoutine("routine-1")

        val result = harness.manager.confirmProposal(created.proposal.id)

        val resolved = result as RoutineProposalConfirmResult.Resolved
        assertEquals(RoutineProposalStatus.DELETED, resolved.proposal.status)
    }

    @Test
    @DisplayName("confirm enable arms the routine and master switch")
    fun `confirm enable arms routine and master switch`() = runTest {
        val harness = harness(masterSwitchEnabled = false)
        harness.routineRepository.saveRoutine(routine(enabled = false))
        val created =
            harness.manager.proposeSetEnabled(scopeId = SCOPE, routineId = "routine-1", enabled = true)
                as RoutineProposalCreationResult.Created

        val result = harness.manager.confirmProposal(created.proposal.id)

        val resolved = result as RoutineProposalConfirmResult.Resolved
        assertEquals(RoutineProposalStatus.ENABLED, resolved.proposal.status)
        assertTrue(harness.routineRepository.getRoutine("routine-1")!!.enabled)
        assertTrue(harness.settings.settings.first().proactiveRoutinesEnabled)
    }

    @Test
    @DisplayName("confirm disable leaves the master switch untouched")
    fun `confirm disable leaves master switch untouched`() = runTest {
        val harness = harness(masterSwitchEnabled = false)
        harness.routineRepository.saveRoutine(routine(enabled = true))
        val created =
            harness.manager.proposeSetEnabled(scopeId = SCOPE, routineId = "routine-1", enabled = false)
                as RoutineProposalCreationResult.Created

        val result = harness.manager.confirmProposal(created.proposal.id)

        val resolved = result as RoutineProposalConfirmResult.Resolved
        assertEquals(RoutineProposalStatus.DISABLED, resolved.proposal.status)
        assertFalse(harness.routineRepository.getRoutine("routine-1")!!.enabled)
        assertFalse(harness.settings.settings.first().proactiveRoutinesEnabled)
    }

    @Test
    @DisplayName("dismiss resolves pending proposals without applying changes")
    fun `dismiss resolves pending proposals without applying changes`() = runTest {
        val harness = harness(masterSwitchEnabled = true)
        val created =
            harness.manager.proposeCreate(scopeId = SCOPE, routine = routine())
                as RoutineProposalCreationResult.Created

        val dismissed = harness.manager.dismissProposal(created.proposal.id)

        assertTrue(dismissed)
        assertEquals(
            RoutineProposalStatus.DISMISSED,
            harness.proposalRepository.getById(created.proposal.id)?.status,
        )
        assertTrue(harness.routineDao.routines.value.isEmpty())
        assertFalse(harness.manager.dismissProposal(created.proposal.id))
    }

    @Test
    @DisplayName("proposal creation rejects missing target routines")
    fun `proposal creation rejects missing target routines`() = runTest {
        val harness = harness(masterSwitchEnabled = true)

        val update =
            harness.manager.proposeUpdate(
                scopeId = SCOPE,
                routineId = "missing",
                proposedRoutine = routine(id = "missing"),
            )
        val delete = harness.manager.proposeDelete(scopeId = SCOPE, routineId = "missing")
        val enable = harness.manager.proposeSetEnabled(scopeId = SCOPE, routineId = "missing", enabled = true)

        assertTrue(update is RoutineProposalCreationResult.Rejected)
        assertTrue(delete is RoutineProposalCreationResult.Rejected)
        assertTrue(enable is RoutineProposalCreationResult.Rejected)
        assertTrue(harness.proposalDao.proposals.value.isEmpty())
    }

    @Test
    @DisplayName("editor resolution marks created proposals added and enables master switch")
    fun `editor resolution marks create added`() = runTest {
        val harness = harness(masterSwitchEnabled = false)
        val created =
            harness.manager.proposeCreate(scopeId = SCOPE, routine = routine())
                as RoutineProposalCreationResult.Created
        val saved = routine(id = "editor-created-id")

        val resolved = harness.manager.resolveProposalFromEditor(created.proposal.id, saved)

        assertTrue(resolved)
        val proposal = harness.proposalRepository.getById(created.proposal.id)!!
        assertEquals(RoutineProposalStatus.ADDED, proposal.status)
        assertEquals("editor-created-id", proposal.resolvedRoutineId)
        assertTrue(harness.settings.settings.first().proactiveRoutinesEnabled)
    }

    @Test
    @DisplayName("editor resolution marks update proposals applied")
    fun `editor resolution marks update applied`() = runTest {
        val harness = harness(masterSwitchEnabled = true)
        harness.routineRepository.saveRoutine(routine())
        val created =
            harness.manager.proposeUpdate(
                scopeId = SCOPE,
                routineId = "routine-1",
                proposedRoutine = routine(name = "Edited"),
            ) as RoutineProposalCreationResult.Created

        val resolved =
            harness.manager.resolveProposalFromEditor(
                created.proposal.id,
                routine(name = "Edited"),
            )

        assertTrue(resolved)
        val proposal = harness.proposalRepository.getById(created.proposal.id)!!
        assertEquals(RoutineProposalStatus.APPLIED, proposal.status)
        assertEquals("routine-1", proposal.resolvedRoutineId)
    }

    @Test
    @DisplayName("editor resolution ignores non-editable actions")
    fun `editor resolution ignores delete proposals`() = runTest {
        val harness = harness(masterSwitchEnabled = true)
        harness.routineRepository.saveRoutine(routine())
        val created =
            harness.manager.proposeDelete(scopeId = SCOPE, routineId = "routine-1")
                as RoutineProposalCreationResult.Created

        val resolved = harness.manager.resolveProposalFromEditor(created.proposal.id, routine())

        assertFalse(resolved)
        assertEquals(
            RoutineProposalStatus.PENDING,
            harness.proposalRepository.getById(created.proposal.id)?.status,
        )
    }

    @Test
    @DisplayName("unknown proposal ids report not found")
    fun `unknown proposal ids report not found`() = runTest {
        val harness = harness(masterSwitchEnabled = true)

        val result = harness.manager.confirmProposal("missing")

        assertTrue(result is RoutineProposalConfirmResult.NotFound)
        assertFalse(harness.manager.dismissProposal("missing"))
        assertFalse(harness.manager.resolveProposalFromEditor("missing", routine()))
    }

    private suspend fun harness(masterSwitchEnabled: Boolean): Harness {
        val proposalDao = FakeRoutineProposalDao()
        val routineDao = FakeRoutineDao()
        val settings =
            TestSettingsRepository().also {
                it.setProactiveRoutinesEnabled(masterSwitchEnabled)
            }
        val scheduler = FakeRoutineWorkScheduler()
        val proposalRepository = RoutineProposalRepository(proposalDao)
        val routineRepository =
            RoutineRepository(
                dao = routineDao,
                clock = { now },
                zoneProvider = { zone },
            )
        var nextId = 1
        val manager =
            RoutineProposalManager(
                proposalRepository = proposalRepository,
                routineRepository = routineRepository,
                settingsRepository = settings,
                workScheduler = scheduler,
                clock = { now },
                idGenerator = { "proposal-${nextId++}" },
            )
        return Harness(
            manager = manager,
            proposalDao = proposalDao,
            routineDao = routineDao,
            proposalRepository = proposalRepository,
            routineRepository = routineRepository,
            settings = settings,
            scheduler = scheduler,
        )
    }

    private fun routine(
        id: String = "routine-1",
        name: String = "Drink water",
        enabled: Boolean = true,
        createdAtEpochMs: Long = 100L,
        updatedAtEpochMs: Long = 200L,
    ): Routine =
        Routine(
            id = id,
            name = name,
            enabled = enabled,
            trigger = RoutineTrigger.Time(minuteOfDay = 23 * 60),
            action = RoutineAction.AgentPrompt(promptTemplate = "Remind me to drink water"),
            createdAtEpochMs = createdAtEpochMs,
            updatedAtEpochMs = updatedAtEpochMs,
        )

    private data class Harness(
        val manager: RoutineProposalManager,
        val proposalDao: FakeRoutineProposalDao,
        val routineDao: FakeRoutineDao,
        val proposalRepository: RoutineProposalRepository,
        val routineRepository: RoutineRepository,
        val settings: TestSettingsRepository,
        val scheduler: FakeRoutineWorkScheduler,
    )

    private companion object {
        private const val SCOPE = "agent:family-1"
    }
}
