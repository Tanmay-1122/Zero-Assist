/*
 * Copyright 2026 Zero-Assist Community
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 */

package com.zeroclaw.android.ui.screen.routines

import android.app.Application
import android.util.Log
import androidx.core.app.NotificationManagerCompat
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.zeroclaw.android.ZeroClawApplication
import com.zeroclaw.android.model.Agent
import com.zeroclaw.android.model.ServiceState
import com.zeroclaw.android.routine.Routine
import com.zeroclaw.android.routine.RoutineDraft
import com.zeroclaw.android.routine.RoutineDraftError
import com.zeroclaw.android.routine.RoutineEditorValidator
import com.zeroclaw.android.routine.RoutineNotifyPolicy
import com.zeroclaw.android.routine.RoutinePreflightEvaluator
import com.zeroclaw.android.routine.RoutinePreflightReport
import com.zeroclaw.android.routine.RoutineProposalAction
import com.zeroclaw.android.routine.RoutineProposalStatus
import com.zeroclaw.android.routine.toDraft
import com.zeroclaw.android.service.routine.RoutineCredentialChecker
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.util.UUID

/** One-shot navigation outcomes emitted by [RoutineEditorViewModel]. */
sealed interface RoutineEditorEvent {
    /** Routine was saved successfully; navigation should return to the list. */
    data object Saved : RoutineEditorEvent

    /** Requested routine no longer exists; navigation should return to the list. */
    data object NotFound : RoutineEditorEvent
}

/**
 * ViewModel for the routine create/edit screen.
 *
 * Owns the editable [RoutineDraft], validation errors, and save actions.
 *
 * @param application Application context for accessing repositories.
 */
class RoutineEditorViewModel(
    application: Application,
) : AndroidViewModel(application) {
    private val app = application as ZeroClawApplication
    private val repository = app.routineRepository
    private val proposalRepository = app.routineProposalRepository
    private val proposalManager = app.routineProposalManager
    private val clock: () -> Long = { System.currentTimeMillis() }

    private val _isEditing = MutableStateFlow(false)
    /** Whether the loaded target is an existing routine (shows Save Changes). */
    val isEditing: StateFlow<Boolean> = _isEditing.asStateFlow()

    private val _draft = MutableStateFlow(RoutineDraft())
    /** Current editable draft state. */
    val draft: StateFlow<RoutineDraft> = _draft.asStateFlow()

    private val _errors = MutableStateFlow<Map<RoutineDraftError, String>>(emptyMap())
    /** Field-level validation errors from the most recent save attempt. */
    val errors: StateFlow<Map<RoutineDraftError, String>> = _errors.asStateFlow()

    private val _saveError = MutableStateFlow<String?>(null)
    /** Persistence failure message, if the last save threw. */
    val saveError: StateFlow<String?> = _saveError.asStateFlow()

    private val _loaded = MutableStateFlow(false)
    /** Whether the requested routine (or new-routine defaults) has loaded. */
    val loaded: StateFlow<Boolean> = _loaded.asStateFlow()

    private val _events = MutableSharedFlow<RoutineEditorEvent>(extraBufferCapacity = EVENT_BUFFER)
    /** One-shot navigation events. */
    val events: SharedFlow<RoutineEditorEvent> = _events.asSharedFlow()

    /** Agents available as prompt targets. */
    val agents: StateFlow<List<Agent>> =
        app.agentRepository.agents.stateIn(
            viewModelScope,
            SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS),
            emptyList(),
        )

    private val preflightRefresh = MutableStateFlow(0)

    private val editorTarget =
        combine(
            _draft,
            agents,
            app.agentRepository.masterAgent,
        ) { draft, agentList, master -> Triple(draft, agentList, master) }

    private val editorEnvironment =
        combine(
            app.daemonBridge.serviceState,
            app.settingsRepository.settings,
            preflightRefresh,
        ) { state, settings, _ ->
            EditorEnvironment(
                daemonRunning = state == ServiceState.RUNNING,
                masterSwitchEnabled = settings.proactiveRoutinesEnabled,
            )
        }

    /** Preflight checks for the selected agent, credentials, daemon, and notifications. */
    val preflight: StateFlow<RoutinePreflightReport> =
        combine(
            editorTarget,
            editorEnvironment,
            app.apiKeyRepository.keys,
        ) { target, environment, apiKeys ->
            val (draft, agentList, master) = target
            val resolvedMaster = master ?: RoutinePreflightEvaluator.findMaster(agentList)
            val notificationsAllowed =
                NotificationManagerCompat.from(getApplication<Application>()).areNotificationsEnabled()
            RoutinePreflightEvaluator.evaluate(
                agentId = draft.agentId,
                agents = agentList,
                masterAgent = resolvedMaster,
                credentialConfigured = { provider ->
                    RoutineCredentialChecker.isConfigured(provider, apiKeys)
                },
                daemonRunning = environment.daemonRunning,
                notificationsAllowed = notificationsAllowed,
                notificationsRequired = draft.notifyPolicy != RoutineNotifyPolicy.SILENT,
                masterSwitchEnabled = environment.masterSwitchEnabled,
            )
        }.stateIn(
            viewModelScope,
            SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS),
            RoutinePreflightReport(),
        )

    /** Recomputes the preflight report, for example after returning from system settings. */
    fun refreshPreflight() {
        preflightRefresh.value += 1
    }

    private var loadedKey: String? = null
    private var hasLoaded = false
    private var existingRoutine: Routine? = null
    private var newRoutineId: String = UUID.randomUUID().toString()
    private var activeProposalId: String? = null

    /**
     * Loads the routine with [routineId], a pending [proposalId], or prepares a
     * blank draft when both are null.
     *
     * Idempotent for the same ids so recomposition does not reload edits.
     *
     * @param routineId Identifier of the routine to edit, or null for a new routine.
     * @param proposalId Identifier of a pending chat proposal to prefill from, or null.
     */
    fun loadRoutine(routineId: String?, proposalId: String? = null) {
        val loadKey = "${routineId.orEmpty()}|${proposalId.orEmpty()}"
        if (hasLoaded && loadedKey == loadKey) return
        hasLoaded = true
        loadedKey = loadKey
        if (routineId == null && proposalId == null) {
            existingRoutine = null
            activeProposalId = null
            newRoutineId = UUID.randomUUID().toString()
            _isEditing.value = false
            applyLoadedDraft(RoutineDraft())
            return
        }
        viewModelScope.launch {
            if (proposalId != null) {
                loadFromProposal(proposalId)
            } else {
                loadExistingRoutine(routineId!!)
            }
        }
    }

    private suspend fun loadExistingRoutine(routineId: String) {
        val routine = runCatching { repository.getRoutine(routineId) }.getOrNull()
        if (routine == null) {
            _events.tryEmit(RoutineEditorEvent.NotFound)
            return
        }
        existingRoutine = routine
        activeProposalId = null
        newRoutineId = routine.id
        _isEditing.value = true
        applyLoadedDraft(routine.toDraft())
    }

    private suspend fun loadFromProposal(proposalId: String) {
        val proposal = runCatching { proposalRepository.getById(proposalId) }.getOrNull()
        if (proposal == null || proposal.status != RoutineProposalStatus.PENDING) {
            _events.tryEmit(RoutineEditorEvent.NotFound)
            return
        }
        when (proposal.action) {
            RoutineProposalAction.CREATE -> {
                val proposed = proposal.payload.proposedRoutine
                if (proposed == null) {
                    _events.tryEmit(RoutineEditorEvent.NotFound)
                    return
                }
                existingRoutine = null
                activeProposalId = proposalId
                newRoutineId = proposed.id
                _isEditing.value = false
                applyLoadedDraft(proposed.toDraft())
            }

            RoutineProposalAction.UPDATE -> {
                val proposed = proposal.payload.proposedRoutine
                if (proposed == null) {
                    _events.tryEmit(RoutineEditorEvent.NotFound)
                    return
                }
                val targetId = proposal.payload.targetRoutineId ?: proposed.id
                val current = runCatching { repository.getRoutine(targetId) }.getOrNull()
                if (current == null) {
                    _events.tryEmit(RoutineEditorEvent.NotFound)
                    return
                }
                existingRoutine = current
                activeProposalId = proposalId
                newRoutineId = current.id
                _isEditing.value = true
                applyLoadedDraft(proposed.toDraft())
            }

            else -> _events.tryEmit(RoutineEditorEvent.NotFound)
        }
    }

    private fun applyLoadedDraft(draft: RoutineDraft) {
        _draft.value = draft
        _errors.value = emptyMap()
        _saveError.value = null
        _loaded.value = true
    }

    /**
     * Applies [transform] to the current draft and clears stale errors.
     *
     * @param transform Pure draft update function.
     */
    fun updateDraft(transform: (RoutineDraft) -> RoutineDraft) {
        _draft.value = transform(_draft.value)
        if (_errors.value.isNotEmpty()) {
            _errors.value = emptyMap()
        }
        if (_saveError.value != null) {
            _saveError.value = null
        }
    }

    /**
     * Validates the draft and persists the routine when valid.
     */
    fun save() {
        val current = _draft.value
        val existing = existingRoutine
        val now = clock()
        val validation =
            RoutineEditorValidator.validate(
                draft = current,
                id = existing?.id ?: newRoutineId,
                createdAtEpochMs = existing?.createdAtEpochMs ?: now,
                nowEpochMs = now,
            )
        val routine = validation.routine
        if (!validation.isValid || routine == null) {
            _errors.value = validation.errors
            return
        }

        _errors.value = emptyMap()
        _saveError.value = null
        val proposalId = activeProposalId
        viewModelScope.launch {
            val saved = runCatching { repository.saveRoutine(routine) }
            if (saved.isFailure) {
                _saveError.value =
                    saved.exceptionOrNull()?.message ?: "Could not save routine"
                return@launch
            }
            existingRoutine = routine
            if (proposalId != null) {
                runCatching { proposalManager.resolveProposalFromEditor(proposalId, routine) }
                    .onFailure { error ->
                        Log.w(
                            TAG,
                            "Failed to resolve routine proposal $proposalId after editor save",
                            error,
                        )
                    }
            }
            _events.tryEmit(RoutineEditorEvent.Saved)
        }
    }

    private data class EditorEnvironment(
        val daemonRunning: Boolean,
        val masterSwitchEnabled: Boolean,
    )

    private companion object {
        private const val TAG = "RoutineEditorVM"
        private const val STOP_TIMEOUT_MS = 5000L
        private const val EVENT_BUFFER = 2
    }
}
