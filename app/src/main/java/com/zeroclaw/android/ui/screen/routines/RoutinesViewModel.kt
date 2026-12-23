/*
 * Copyright 2026 Zero-Assist Community
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 */

package com.zeroclaw.android.ui.screen.routines

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.zeroclaw.android.ZeroClawApplication
import com.zeroclaw.android.model.Agent
import com.zeroclaw.android.routine.Routine
import com.zeroclaw.android.routine.RoutineRun
import com.zeroclaw.android.routine.RoutineTemplate
import com.zeroclaw.android.routine.RoutineTemplates
import com.zeroclaw.android.routine.RoutineTriggerSource
import com.zeroclaw.android.service.routine.RoutineDispatchResult
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.util.UUID

/**
 * ViewModel for the proactive routines list screen.
 *
 * Observes persisted routines, recent runs, and agents for name resolution,
 * and handles enable/disable, delete, template creation, and temporary
 * manual-run requests.
 *
 * @param application Application context for accessing repositories.
 */
class RoutinesViewModel(
    application: Application,
) : AndroidViewModel(application) {
    private val app = application as ZeroClawApplication
    private val repository = app.routineRepository
    private val dispatcher = app.routineDispatcher
    private val clock: () -> Long = { System.currentTimeMillis() }

    /** All persisted routines ordered by most recent update. */
    val routines: StateFlow<List<Routine>> =
        repository.routines.stateIn(
            viewModelScope,
            SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS),
            emptyList(),
        )

    /** Recent runs across all routines, newest first. */
    val recentRuns: StateFlow<List<RoutineRun>> =
        repository.observeRecentRuns().stateIn(
            viewModelScope,
            SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS),
            emptyList(),
        )

    /** Known agents used to resolve target agent names in routine summaries. */
    val agents: StateFlow<List<Agent>> =
        app.agentRepository.agents.stateIn(
            viewModelScope,
            SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS),
            emptyList(),
        )

    /** Persisted next-run timestamps keyed by routine id. */
    val nextRuns: StateFlow<Map<String, Long?>> =
        repository.observeNextRunTimes().stateIn(
            viewModelScope,
            SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS),
            emptyMap(),
        )

    /** Whether the global proactive routines master switch is on. */
    val proactiveRoutinesEnabled: StateFlow<Boolean> =
        app.settingsRepository.settings
            .map { it.proactiveRoutinesEnabled }
            .stateIn(
                viewModelScope,
                SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS),
                false,
            )

    private val _messages = MutableSharedFlow<String>(extraBufferCapacity = MESSAGE_BUFFER)
    /** One-shot snackbar messages for user feedback. */
    val messages: SharedFlow<String> = _messages.asSharedFlow()

    /**
     * Enables or disables [routine], updating the stored next-run metadata.
     *
     * @param routine Routine to update.
     * @param enabled Whether the routine should be armed.
     */
    fun setEnabled(
        routine: Routine,
        enabled: Boolean,
    ) {
        viewModelScope.launch {
            runCatching {
                repository.saveRoutine(
                    routine.copy(enabled = enabled, updatedAtEpochMs = clock()),
                )
            }.onFailure { _messages.tryEmit("Could not update routine") }
        }
    }

    /**
     * Deletes [routineId] and its run history.
     *
     * @param routineId Identifier of the routine to delete.
     */
    fun deleteRoutine(routineId: String) {
        viewModelScope.launch {
            runCatching { repository.deleteRoutine(routineId) }
                .onFailure { _messages.tryEmit("Could not delete routine") }
        }
    }

    /**
     * Enables or disables the global proactive routines master switch.
     *
     * @param enabled Whether routines may run.
     */
    fun setProactiveRoutinesEnabled(enabled: Boolean) {
        viewModelScope.launch {
            runCatching { app.settingsRepository.setProactiveRoutinesEnabled(enabled) }
                .onFailure { _messages.tryEmit("Could not update routine settings") }
        }
    }

    /**
     * Requests a manual run of [routineId] through [RoutineDispatcher].
     *
     * @param routineId Identifier of the routine to run.
     */
    fun runNow(routineId: String) {
        viewModelScope.launch {
            runCatching { dispatcher.enqueue(routineId, RoutineTriggerSource.MANUAL) }
                .onSuccess { result ->
                    val message =
                        when (result) {
                            is RoutineDispatchResult.Accepted -> "Run queued"
                            is RoutineDispatchResult.Rejected -> result.reason
                            RoutineDispatchResult.RoutineMissing -> "Routine not found"
                        }
                    _messages.tryEmit(message)
                }.onFailure { _messages.tryEmit("Could not queue routine run") }
        }
    }

    /**
     * Creates and saves a routine from [template], then reports the new id.
     *
     * @param template Template to instantiate.
     * @param onCreated Callback invoked with the new routine id after saving.
     */
    fun createFromTemplate(
        template: RoutineTemplate,
        onCreated: (String) -> Unit,
    ) {
        viewModelScope.launch {
            val routine =
                RoutineTemplates.createRoutine(
                    template = template,
                    id = UUID.randomUUID().toString(),
                    nowEpochMs = clock(),
                )
            runCatching { repository.saveRoutine(routine) }
                .onSuccess { onCreated(routine.id) }
                .onFailure { _messages.tryEmit("Could not create routine") }
        }
    }

    private companion object {
        private const val STOP_TIMEOUT_MS = 5000L
        private const val MESSAGE_BUFFER = 4
    }
}
