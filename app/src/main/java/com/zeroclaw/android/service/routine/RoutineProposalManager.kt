/*
 * Copyright 2026 Zero-Assist Community
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 */

package com.zeroclaw.android.service.routine

import com.zeroclaw.android.data.repository.RoutineProposalRepository
import com.zeroclaw.android.data.repository.RoutineRepository
import com.zeroclaw.android.data.repository.SettingsRepository
import com.zeroclaw.android.routine.Routine
import com.zeroclaw.android.routine.RoutineProposal
import com.zeroclaw.android.routine.RoutineProposalAction
import com.zeroclaw.android.routine.RoutineProposalPayload
import com.zeroclaw.android.routine.RoutineProposalStatus
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.UUID

/** Outcome of creating a pending routine proposal. */
sealed interface RoutineProposalCreationResult {
    /** Pending proposal was persisted and can be shown as a card. */
    data class Created(val proposal: RoutineProposal) : RoutineProposalCreationResult

    /** Input failed validation or target resolution. */
    data class Rejected(val errors: Map<String, String>) : RoutineProposalCreationResult
}

/** Outcome of confirming a pending proposal. */
sealed interface RoutineProposalConfirmResult {
    /** Proposal transitioned to a resolved success status. */
    data class Resolved(val proposal: RoutineProposal) : RoutineProposalConfirmResult

    /** Proposal could not be applied (for example stale or missing target). */
    data class Failed(val proposal: RoutineProposal) : RoutineProposalConfirmResult

    /** No proposal exists for the requested id. */
    data object NotFound : RoutineProposalConfirmResult
}

/**
 * Owns persistence and confirmation semantics for chat-originated routine proposals.
 *
 * Mutating proposal creation never changes routines. Only [confirmProposal] and
 * [resolveProposalFromEditor] apply changes, and they are serialized to make
 * rapid double-confirms idempotent.
 *
 * @param proposalRepository Repository for persisted proposals.
 * @param routineRepository Repository for actual routine definitions.
 * @param settingsRepository Settings repository for the global master switch.
 * @param workScheduler Scheduler used to cancel pending work on delete.
 * @param clock Wall-clock time source in epoch milliseconds.
 * @param idGenerator Generator for proposal identifiers.
 */
class RoutineProposalManager(
    private val proposalRepository: RoutineProposalRepository,
    private val routineRepository: RoutineRepository,
    private val settingsRepository: SettingsRepository,
    private val workScheduler: RoutineWorkScheduler,
    private val clock: () -> Long = { System.currentTimeMillis() },
    private val idGenerator: () -> String = { UUID.randomUUID().toString() },
) {
    private val mutex = Mutex()

    /**
     * Creates a pending CREATE proposal for an already validated [routine].
     *
     * @param scopeId Chat scope that owns the card.
     * @param routine Validated routine ready to save on confirmation.
     */
    suspend fun proposeCreate(
        scopeId: String,
        routine: Routine,
    ): RoutineProposalCreationResult {
        val now = clock()
        val proposal =
            RoutineProposal(
                id = idGenerator(),
                scopeId = scopeId,
                action = RoutineProposalAction.CREATE,
                status = RoutineProposalStatus.PENDING,
                payload = RoutineProposalPayload(proposedRoutine = routine),
                createdAtEpochMs = now,
                updatedAtEpochMs = now,
            )
        return saveProposal(proposal)
    }

    /**
     * Creates a pending UPDATE proposal after checking [routineId] exists.
     *
     * @param scopeId Chat scope that owns the card.
     * @param routineId Existing routine identifier.
     * @param proposedRoutine Validated replacement routine sharing [routineId].
     */
    suspend fun proposeUpdate(
        scopeId: String,
        routineId: String,
        proposedRoutine: Routine,
    ): RoutineProposalCreationResult {
        val existing =
            routineRepository.getRoutine(routineId)
                ?: return RoutineProposalCreationResult.Rejected(
                    mapOf("routine_id" to "Routine not found"),
                )
        if (proposedRoutine.id != routineId) {
            return RoutineProposalCreationResult.Rejected(
                mapOf("routine_id" to "Proposed routine does not match target routine"),
            )
        }
        val now = clock()
        val proposal =
            RoutineProposal(
                id = idGenerator(),
                scopeId = scopeId,
                action = RoutineProposalAction.UPDATE,
                status = RoutineProposalStatus.PENDING,
                payload =
                    RoutineProposalPayload(
                        proposedRoutine = proposedRoutine,
                        targetRoutineId = routineId,
                        targetRoutineSnapshot = existing,
                        expectedUpdatedAtEpochMs = existing.updatedAtEpochMs,
                    ),
                createdAtEpochMs = now,
                updatedAtEpochMs = now,
            )
        return saveProposal(proposal)
    }

    /**
     * Creates a pending DELETE proposal for [routineId].
     */
    suspend fun proposeDelete(
        scopeId: String,
        routineId: String,
    ): RoutineProposalCreationResult =
        proposeTargetAction(
            scopeId = scopeId,
            routineId = routineId,
            action = RoutineProposalAction.DELETE,
        )

    /**
     * Creates a pending ENABLE or DISABLE proposal for [routineId].
     */
    suspend fun proposeSetEnabled(
        scopeId: String,
        routineId: String,
        enabled: Boolean,
    ): RoutineProposalCreationResult =
        proposeTargetAction(
            scopeId = scopeId,
            routineId = routineId,
            action = if (enabled) RoutineProposalAction.ENABLE else RoutineProposalAction.DISABLE,
        )

    /**
     * Confirms a pending proposal and applies its routine change.
     */
    suspend fun confirmProposal(proposalId: String): RoutineProposalConfirmResult {
        val existing = proposalRepository.getById(proposalId)
            ?: return RoutineProposalConfirmResult.NotFound
        if (existing.status != RoutineProposalStatus.PENDING) {
            return resultForExistingStatus(existing)
        }
        mutex.withLock {
            val proposal = proposalRepository.getById(proposalId)
                ?: return RoutineProposalConfirmResult.NotFound
            if (proposal.status != RoutineProposalStatus.PENDING) {
                return resultForExistingStatus(proposal)
            }
            return applyProposal(proposal)
        }
    }

    /**
     * Marks a pending proposal dismissed without applying changes.
     */
    suspend fun dismissProposal(proposalId: String): Boolean =
        mutex.withLock {
            val proposal = proposalRepository.getById(proposalId) ?: return@withLock false
            if (proposal.status != RoutineProposalStatus.PENDING) return@withLock false
            val now = clock()
            proposalRepository.save(
                proposal.copy(
                    status = RoutineProposalStatus.DISMISSED,
                    updatedAtEpochMs = now,
                ),
            )
            true
        }

    /**
     * Resolves a proposal after the user saved changes from the prefilled editor.
     *
     * @param proposalId Proposal that opened the editor.
     * @param savedRoutine Routine persisted by the editor.
     */
    suspend fun resolveProposalFromEditor(
        proposalId: String,
        savedRoutine: Routine,
    ): Boolean =
        mutex.withLock {
            val proposal = proposalRepository.getById(proposalId) ?: return@withLock false
            if (proposal.status != RoutineProposalStatus.PENDING) return@withLock false
            val targetStatus =
                when (proposal.action) {
                    RoutineProposalAction.CREATE -> RoutineProposalStatus.ADDED
                    RoutineProposalAction.UPDATE -> RoutineProposalStatus.APPLIED
                    else -> return@withLock false
                }
            if (proposal.action == RoutineProposalAction.CREATE) {
                enableMasterSwitchIfNeeded()
            }
            val now = clock()
            proposalRepository.save(
                proposal.copy(
                    status = targetStatus,
                    updatedAtEpochMs = now,
                    resolvedRoutineId = savedRoutine.id,
                    errorMessage = null,
                ),
            )
            true
        }

    private suspend fun proposeTargetAction(
        scopeId: String,
        routineId: String,
        action: RoutineProposalAction,
    ): RoutineProposalCreationResult {
        val existing =
            routineRepository.getRoutine(routineId)
                ?: return RoutineProposalCreationResult.Rejected(
                    mapOf("routine_id" to "Routine not found"),
                )
        val now = clock()
        val proposal =
            RoutineProposal(
                id = idGenerator(),
                scopeId = scopeId,
                action = action,
                status = RoutineProposalStatus.PENDING,
                payload =
                    RoutineProposalPayload(
                        targetRoutineId = routineId,
                        targetRoutineSnapshot = existing,
                        expectedUpdatedAtEpochMs = existing.updatedAtEpochMs,
                    ),
                createdAtEpochMs = now,
                updatedAtEpochMs = now,
            )
        return saveProposal(proposal)
    }

    private suspend fun saveProposal(proposal: RoutineProposal): RoutineProposalCreationResult {
        proposalRepository.save(proposal)
        return RoutineProposalCreationResult.Created(proposal)
    }

    private suspend fun applyProposal(proposal: RoutineProposal): RoutineProposalConfirmResult =
        when (proposal.action) {
            RoutineProposalAction.CREATE -> applyCreate(proposal)
            RoutineProposalAction.UPDATE -> applyUpdate(proposal)
            RoutineProposalAction.DELETE -> applyDelete(proposal)
            RoutineProposalAction.ENABLE -> applySetEnabled(proposal, enabled = true)
            RoutineProposalAction.DISABLE -> applySetEnabled(proposal, enabled = false)
        }

    private suspend fun applyCreate(proposal: RoutineProposal): RoutineProposalConfirmResult {
        val routine =
            proposal.payload.proposedRoutine
                ?: return markFailed(proposal, "Proposal is missing routine details")
        return persistResolution(
            proposal = proposal,
            status = RoutineProposalStatus.ADDED,
            resolvedRoutineId = routine.id,
            apply = {
                routineRepository.saveRoutine(routine)
                enableMasterSwitchIfNeeded()
            },
        )
    }

    private suspend fun applyUpdate(proposal: RoutineProposal): RoutineProposalConfirmResult {
        val targetId = proposal.payload.targetRoutineId
        val proposed = proposal.payload.proposedRoutine
        if (targetId.isNullOrBlank() || proposed == null) {
            return markFailed(proposal, "Proposal is missing update details")
        }
        val current =
            routineRepository.getRoutine(targetId)
                ?: return markFailed(proposal, "Routine no longer exists")
        val expected = proposal.payload.expectedUpdatedAtEpochMs
        if (expected != null && current.updatedAtEpochMs != expected) {
            return markStale(proposal, "Routine changed since this proposal was created")
        }
        val now = clock()
        val updated =
            proposed.copy(
                id = targetId,
                createdAtEpochMs = current.createdAtEpochMs,
                updatedAtEpochMs = now,
            )
        return persistResolution(
            proposal = proposal,
            status = RoutineProposalStatus.APPLIED,
            resolvedRoutineId = targetId,
            apply = { routineRepository.saveRoutine(updated) },
        )
    }

    private suspend fun applyDelete(proposal: RoutineProposal): RoutineProposalConfirmResult {
        val targetId =
            proposal.payload.targetRoutineId
                ?: return markFailed(proposal, "Proposal is missing routine id")
        workScheduler.cancelExecution(targetId)
        workScheduler.cancelTime(targetId)
        return persistResolution(
            proposal = proposal,
            status = RoutineProposalStatus.DELETED,
            resolvedRoutineId = targetId,
            apply = { routineRepository.deleteRoutine(targetId) },
        )
    }

    private suspend fun applySetEnabled(
        proposal: RoutineProposal,
        enabled: Boolean,
    ): RoutineProposalConfirmResult {
        val targetId =
            proposal.payload.targetRoutineId
                ?: return markFailed(proposal, "Proposal is missing routine id")
        val current =
            routineRepository.getRoutine(targetId)
                ?: return markFailed(proposal, "Routine no longer exists")
        val now = clock()
        val updated = current.copy(enabled = enabled, updatedAtEpochMs = now)
        return persistResolution(
            proposal = proposal,
            status = if (enabled) RoutineProposalStatus.ENABLED else RoutineProposalStatus.DISABLED,
            resolvedRoutineId = targetId,
            apply = {
                routineRepository.saveRoutine(updated)
                if (enabled) {
                    enableMasterSwitchIfNeeded()
                }
            },
        )
    }

    private suspend fun persistResolution(
        proposal: RoutineProposal,
        status: RoutineProposalStatus,
        resolvedRoutineId: String?,
        apply: suspend () -> Unit,
    ): RoutineProposalConfirmResult {
        @Suppress("TooGenericExceptionCaught")
        try {
            apply()
        } catch (error: Exception) {
            return markFailed(proposal, error.message ?: "Could not apply routine change")
        }
        val updated =
            proposal.copy(
                status = status,
                updatedAtEpochMs = clock(),
                resolvedRoutineId = resolvedRoutineId,
                errorMessage = null,
            )
        proposalRepository.save(updated)
        return RoutineProposalConfirmResult.Resolved(updated)
    }

    private suspend fun markFailed(
        proposal: RoutineProposal,
        message: String,
    ): RoutineProposalConfirmResult.Failed {
        val updated =
            proposal.copy(
                status = RoutineProposalStatus.FAILED,
                updatedAtEpochMs = clock(),
                errorMessage = message,
            )
        proposalRepository.save(updated)
        return RoutineProposalConfirmResult.Failed(updated)
    }

    private suspend fun markStale(
        proposal: RoutineProposal,
        message: String,
    ): RoutineProposalConfirmResult.Failed {
        val updated =
            proposal.copy(
                status = RoutineProposalStatus.STALE,
                updatedAtEpochMs = clock(),
                errorMessage = message,
            )
        proposalRepository.save(updated)
        return RoutineProposalConfirmResult.Failed(updated)
    }

    private suspend fun enableMasterSwitchIfNeeded() {
        if (!settingsRepository.settings.first().proactiveRoutinesEnabled) {
            settingsRepository.setProactiveRoutinesEnabled(true)
        }
    }

    private fun resultForExistingStatus(proposal: RoutineProposal): RoutineProposalConfirmResult =
        if (
            proposal.status == RoutineProposalStatus.FAILED ||
            proposal.status == RoutineProposalStatus.STALE
        ) {
            RoutineProposalConfirmResult.Failed(proposal)
        } else {
            RoutineProposalConfirmResult.Resolved(proposal)
        }
}
