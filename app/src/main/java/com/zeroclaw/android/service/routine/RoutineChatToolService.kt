/*
 * Copyright 2026 Zero-Assist Community
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 */

package com.zeroclaw.android.service.routine

import com.zeroclaw.android.data.repository.AgentRepository
import com.zeroclaw.android.data.repository.RoutineRepository
import com.zeroclaw.android.data.repository.SettingsRepository
import com.zeroclaw.android.model.Agent
import com.zeroclaw.android.model.AgentRole
import com.zeroclaw.android.routine.Routine
import com.zeroclaw.android.routine.RoutineAction
import com.zeroclaw.android.routine.RoutineAgentResolver
import com.zeroclaw.android.routine.RoutineDraft
import com.zeroclaw.android.routine.RoutineDraftError
import com.zeroclaw.android.routine.RoutineDraftValidation
import com.zeroclaw.android.routine.RoutineEditorValidator
import com.zeroclaw.android.routine.RoutineNotifyPolicy
import com.zeroclaw.android.routine.RoutineProposalAction
import com.zeroclaw.android.routine.RoutineSummaryFormatter
import com.zeroclaw.android.routine.RoutineTrigger
import com.zeroclaw.android.routine.toDraft
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.first
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale
import java.util.UUID

/**
 * Executes `routine_manager` tool calls from the model inside a chat scope.
 *
 * Read-only actions (`list`, `get`) return JSON directly to the model.
 * Mutating actions never save routines: they validate the request and persist
 * a pending proposal that the chat UI shows as a confirmation card.
 *
 * @param proposalManager Persists pending routine proposals.
 * @param routineRepository Reads existing routine definitions and next-run state.
 * @param agentRepository Resolves agents and lists available agents.
 * @param settingsRepository Reads the global proactive routines master switch.
 * @param clock Wall-clock time source in epoch milliseconds.
 * @param idGenerator Generator for newly proposed routine identifiers.
 */
class RoutineChatToolService(
    private val proposalManager: RoutineProposalManager,
    private val routineRepository: RoutineRepository,
    private val agentRepository: AgentRepository,
    private val settingsRepository: SettingsRepository,
    private val clock: () -> Long = { System.currentTimeMillis() },
    private val idGenerator: () -> String = { UUID.randomUUID().toString() },
) {
    /**
     * Handles one `routine_manager` call.
     *
     * @param paramsJson Raw JSON tool arguments supplied by the model.
     * @param scopeId Active chat scope (`agent:<familyId>` or `terminal`).
     * @return Structured JSON tool response; never throws for recoverable errors.
     */
    suspend fun handle(paramsJson: String, scopeId: String?): String {
        if (scopeId == null || !RoutineChatScope.isValidChatScope(scopeId)) {
            return errorJson(BACKGROUND_SCOPE_REJECTION)
        }
        val request =
            when (val parsed = RoutineToolRequestParser.parse(paramsJson)) {
                is RoutineToolParseResult.Error -> return errorJson(parsed.error, parsed.fieldErrors)
                is RoutineToolParseResult.Success -> parsed.request
            }
        return try {
            when (request.action) {
                RoutineToolAction.LIST -> handleList()
                RoutineToolAction.GET -> handleGet(request)
                RoutineToolAction.CREATE -> handleCreate(scopeId, request)
                RoutineToolAction.UPDATE -> handleUpdate(scopeId, request)
                RoutineToolAction.DELETE -> handleDelete(scopeId, request)
                RoutineToolAction.ENABLE -> handleSetEnabled(scopeId, request, enabled = true)
                RoutineToolAction.DISABLE -> handleSetEnabled(scopeId, request, enabled = false)
            }
        } catch (error: CancellationException) {
            throw error
        } catch (@Suppress("TooGenericExceptionCaught") error: Exception) {
            errorJson(error.message ?: "Routine tool failed")
        }
    }

    private suspend fun handleList(): String {
        val agents = agentRepository.agents.first()
        val agentsById = agents.associateBy { it.id }
        val routines =
            routineRepository.routines.first().sortedBy { it.name.lowercase(Locale.US) }
        val masterSwitchEnabled = settingsRepository.settings.first().proactiveRoutinesEnabled
        val agentsJson =
            JSONArray().apply {
                agents
                    .sortedWith(
                        compareByDescending<Agent> { it.isMaster || it.role == AgentRole.MASTER }
                            .thenBy { it.name.lowercase(Locale.US) },
                    )
                    .forEach { agent -> put(agentSummaryJson(agent)) }
            }
        val routinesJson =
            JSONArray().apply {
                for (routine in routines) {
                    val nextRunAtEpochMs = routineRepository.getNextRunAt(routine.id)
                    put(routineListJson(routine, agentsById, nextRunAtEpochMs))
                }
            }
        return JSONObject().apply {
            put("ok", true)
            put("master_switch_enabled", masterSwitchEnabled)
            put("agents", agentsJson)
            put("routines", routinesJson)
        }.toString()
    }

    private suspend fun handleGet(request: RoutineToolRequest): String {
        val routineId = request.routineId?.trim().orEmpty()
        if (routineId.isEmpty()) return missingRoutineIdError()
        val routine = routineRepository.getRoutine(routineId) ?: return routineNotFoundError(routineId)
        val agentsById = agentRepository.agents.first().associateBy { it.id }
        val nextRunAtEpochMs = routineRepository.getNextRunAt(routine.id)
        return JSONObject().apply {
            put("ok", true)
            put("routine", routineDetailJson(routine, agentsById, nextRunAtEpochMs))
        }.toString()
    }

    private suspend fun handleCreate(scopeId: String, request: RoutineToolRequest): String {
        val agentSelection = resolveAgentSelection(request)
        if (agentSelection is AgentSelection.Invalid) {
            return errorJson("Invalid routine details", agentSelection.errors)
        }
        val selection = agentSelection as AgentSelection.Valid
        val draft = applyRequest(RoutineDraft(), request, selection)
        val now = clock()
        val validation =
            RoutineEditorValidator.validate(
                draft = draft,
                id = idGenerator(),
                createdAtEpochMs = now,
                nowEpochMs = now,
            )
        val fieldErrors = collectFieldErrors(request, validation)
        if (fieldErrors.isNotEmpty()) {
            return errorJson("Invalid routine details", fieldErrors)
        }
        val routine = validation.routine ?: return errorJson("Invalid routine details")
        val result = proposalManager.proposeCreate(scopeId, routine)
        return proposalResult(result, "create", routine)
    }

    private suspend fun handleUpdate(scopeId: String, request: RoutineToolRequest): String {
        val routineId = request.routineId?.trim().orEmpty()
        if (routineId.isEmpty()) return missingRoutineIdError()
        val existing =
            routineRepository.getRoutine(routineId) ?: return routineNotFoundError(routineId)
        val agentSelection = resolveAgentSelection(request)
        if (agentSelection is AgentSelection.Invalid) {
            return errorJson("Invalid routine details", agentSelection.errors)
        }
        val selection = agentSelection as AgentSelection.Valid
        val draft = applyRequest(existing.toDraft(), request, selection)
        val validation =
            RoutineEditorValidator.validate(
                draft = draft,
                id = existing.id,
                createdAtEpochMs = existing.createdAtEpochMs,
                nowEpochMs = clock(),
            )
        val fieldErrors = collectFieldErrors(request, validation)
        if (fieldErrors.isNotEmpty()) {
            return errorJson("Invalid routine details", fieldErrors)
        }
        val proposed = validation.routine ?: return errorJson("Invalid routine details")
        val result = proposalManager.proposeUpdate(scopeId, existing.id, proposed)
        return proposalResult(result, "update", proposed)
    }

    private suspend fun handleDelete(scopeId: String, request: RoutineToolRequest): String {
        val routineId = request.routineId?.trim().orEmpty()
        if (routineId.isEmpty()) return missingRoutineIdError()
        val existing =
            routineRepository.getRoutine(routineId) ?: return routineNotFoundError(routineId)
        val result = proposalManager.proposeDelete(scopeId, existing.id)
        return proposalResult(result, "delete", existing)
    }

    private suspend fun handleSetEnabled(
        scopeId: String,
        request: RoutineToolRequest,
        enabled: Boolean,
    ): String {
        val routineId = request.routineId?.trim().orEmpty()
        if (routineId.isEmpty()) return missingRoutineIdError()
        val existing =
            routineRepository.getRoutine(routineId) ?: return routineNotFoundError(routineId)
        if (existing.enabled == enabled) {
            val state = if (enabled) "enabled" else "disabled"
            return errorJson("Routine \"${existing.name}\" is already $state.")
        }
        val result = proposalManager.proposeSetEnabled(scopeId, existing.id, enabled)
        return proposalResult(result, if (enabled) "enable" else "disable", existing)
    }

    private fun collectFieldErrors(
        request: RoutineToolRequest,
        validation: RoutineDraftValidation,
    ): Map<String, String> =
        linkedMapOf<String, String>().apply {
            putAll(activeHoursRequestErrors(request))
            putAll(validation.toFieldErrors())
        }

    private fun activeHoursRequestErrors(request: RoutineToolRequest): Map<String, String> {
        val startProvided = request.hasActiveHoursStart && request.activeHoursStart != null
        val endProvided = request.hasActiveHoursEnd && request.activeHoursEnd != null
        if (startProvided == endProvided) return emptyMap()
        return if (startProvided) {
            mapOf("active_hours_end" to "Provide active_hours_end to enable active hours")
        } else {
            mapOf("active_hours_start" to "Provide active_hours_start to enable active hours")
        }
    }

    private suspend fun resolveAgentSelection(request: RoutineToolRequest): AgentSelection {
        if (!request.hasAgentId && !request.hasAgentName) {
            return AgentSelection.Valid(agentId = null, hasSelection = false)
        }
        val agents = agentRepository.agents.first()
        val errors = linkedMapOf<String, String>()
        var resolvedId: String? = null
        var anyResolved = false

        if (request.hasAgentId) {
            val rawId = request.agentId?.trim().orEmpty()
            if (rawId.isEmpty()) {
                resolvedId = null
                anyResolved = true
            } else {
                val agent = agents.firstOrNull { it.id == rawId }
                when {
                    agent == null -> errors["agent_id"] = "Agent \"$rawId\" not found"
                    !agent.isEnabled -> errors["agent_id"] = "Agent \"${agent.name}\" is disabled"
                    else -> {
                        resolvedId = agent.id
                        anyResolved = true
                    }
                }
            }
        }

        if (request.hasAgentName) {
            val rawName = request.agentName?.trim().orEmpty()
            if (rawName.isEmpty()) {
                if (!request.hasAgentId || request.agentId.isNullOrBlank()) {
                    resolvedId = null
                    anyResolved = true
                }
            } else {
                val matches = agents.filter { it.name.trim().equals(rawName, ignoreCase = true) }
                when {
                    matches.isEmpty() ->
                        errors["agent_name"] = "Agent \"$rawName\" not found"
                    matches.size > 1 ->
                        errors["agent_name"] =
                            "Multiple agents are named \"$rawName\". Use agent_id instead."
                    else -> {
                        val agent = matches.first()
                        val explicitId = request.agentId?.trim().orEmpty()
                        when {
                            !agent.isEnabled ->
                                errors["agent_name"] = "Agent \"${agent.name}\" is disabled"
                            explicitId.isNotEmpty() && agent.id != explicitId ->
                                errors["agent_name"] = "agent_name does not match agent_id"
                            else -> {
                                resolvedId = agent.id
                                anyResolved = true
                            }
                        }
                    }
                }
            }
        }

        return if (errors.isNotEmpty()) {
            AgentSelection.Invalid(errors)
        } else {
            AgentSelection.Valid(agentId = resolvedId, hasSelection = anyResolved)
        }
    }

    private fun applyRequest(
        base: RoutineDraft,
        request: RoutineToolRequest,
        agentSelection: AgentSelection.Valid,
    ): RoutineDraft {
        var draft = base
        request.name?.let { draft = draft.copy(name = it) }
        request.enabled?.let { draft = draft.copy(enabled = it) }
        request.triggerType?.let { draft = draft.copy(triggerKind = it) }
        if (agentSelection.hasSelection) {
            draft = draft.copy(agentId = agentSelection.agentId)
        }
        request.promptTemplate?.let { draft = draft.copy(promptTemplate = it) }
        request.notifyPolicy?.let { draft = draft.copy(notifyPolicy = it) }

        request.minuteOfDay?.let { draft = draft.copy(minuteOfDay = it) }
        request.daysOfWeek?.let { draft = draft.copy(daysOfWeek = it) }
        request.chargingOnConnect?.let { draft = draft.copy(chargingOnConnect = it) }
        request.appPackage?.let { draft = draft.copy(packageName = it) }
        if (request.hasNotificationPackages) {
            draft =
                draft.copy(
                    notificationPackages =
                        request.notificationPackages.orEmpty().joinToString(", "),
                )
        }
        if (request.hasNotificationKeyword) {
            draft = draft.copy(notificationKeyword = request.notificationKeyword.orEmpty())
        }
        request.placeLabel?.let { draft = draft.copy(placeLabel = it) }
        request.latitude?.let { draft = draft.copy(latitude = formatCoordinate(it)) }
        request.longitude?.let { draft = draft.copy(longitude = formatCoordinate(it)) }
        request.radiusMeters?.let { draft = draft.copy(radiusMeters = formatRadius(it)) }
        request.locationEnter?.let { draft = draft.copy(locationEnter = it) }

        draft = applyActiveHours(draft, request)
        request.activeDays?.let { draft = draft.copy(activeDays = it) }
        request.minIntervalMinutes?.let { draft = draft.copy(minIntervalMinutes = it.toString()) }
        request.maxRunsPerDay?.let { draft = draft.copy(maxRunsPerDay = it.toString()) }
        request.requireCharging?.let { draft = draft.copy(requireCharging = it) }
        request.requireNetwork?.let { draft = draft.copy(requireNetwork = it) }
        return draft
    }

    private fun applyActiveHours(
        draft: RoutineDraft,
        request: RoutineToolRequest,
    ): RoutineDraft {
        val start = request.activeHoursStart
        val end = request.activeHoursEnd
        val startProvided = request.hasActiveHoursStart && start != null
        val endProvided = request.hasActiveHoursEnd && end != null
        if (startProvided && endProvided) {
            return draft.copy(
                activeHoursEnabled = true,
                activeHoursStart = start,
                activeHoursEnd = end,
            )
        }
        val cleared =
            (request.hasActiveHoursStart && start == null) ||
                (request.hasActiveHoursEnd && end == null)
        return if (cleared) {
            draft.copy(activeHoursEnabled = false)
        } else {
            draft
        }
    }

    private fun agentSummaryJson(agent: Agent): JSONObject =
        JSONObject().apply {
            put("id", agent.id)
            put("name", agent.name)
            put("enabled", agent.isEnabled)
            put("is_master", agent.isMaster || agent.role == AgentRole.MASTER)
        }

    private fun routineListJson(
        routine: Routine,
        agentsById: Map<String, Agent>,
        nextRunAtEpochMs: Long?,
    ): JSONObject =
        JSONObject().apply {
            put("id", routine.id)
            put("name", routine.name)
            put("enabled", routine.enabled)
            put("trigger_type", triggerTypeName(routine.trigger))
            put("trigger_summary", RoutineSummaryFormatter.triggerSummary(routine.trigger))
            put(
                "constraints_summary",
                RoutineSummaryFormatter.constraintsSummary(routine.constraints),
            )
            put("action_summary", actionSummary(routine.action, agentsById))
            put("next_run_at_epoch_ms", nextRunAtEpochMs ?: JSONObject.NULL)
        }

    private fun routineDetailJson(
        routine: Routine,
        agentsById: Map<String, Agent>,
        nextRunAtEpochMs: Long?,
    ): JSONObject =
        JSONObject().apply {
            put("id", routine.id)
            put("name", routine.name)
            put("enabled", routine.enabled)
            put("trigger_type", triggerTypeName(routine.trigger))
            put("trigger_summary", RoutineSummaryFormatter.triggerSummary(routine.trigger))
            putTriggerFields(routine.trigger)
            put(
                "constraints_summary",
                RoutineSummaryFormatter.constraintsSummary(routine.constraints),
            )
            put("active_days", dayArray(routine.constraints.activeDays))
            put("active_hours_start", routine.constraints.activeHoursStart ?: JSONObject.NULL)
            put("active_hours_end", routine.constraints.activeHoursEnd ?: JSONObject.NULL)
            put("min_interval_minutes", routine.constraints.minIntervalMinutes)
            put("max_runs_per_day", routine.constraints.maxRunsPerDay)
            put("require_charging", routine.constraints.requireCharging)
            put("require_network", routine.constraints.requireNetwork)
            put(
                "requires_notification_access",
                routine.constraints.requiresNotificationAccess,
            )
            val promptAction = routine.action as? RoutineAction.AgentPrompt
            val agentId = promptAction?.agentId
            put("agent_id", agentId ?: JSONObject.NULL)
            put("agent_name", agentId?.let { agentsById[it]?.name } ?: JSONObject.NULL)
            put("prompt_template", promptAction?.promptTemplate.orEmpty())
            put(
                "notify_policy",
                (promptAction?.notifyPolicy ?: RoutineNotifyPolicy.SUMMARY).name
                    .lowercase(Locale.US),
            )
            put("action_summary", actionSummary(routine.action, agentsById))
            put("created_at_epoch_ms", routine.createdAtEpochMs)
            put("updated_at_epoch_ms", routine.updatedAtEpochMs)
            put("next_run_at_epoch_ms", nextRunAtEpochMs ?: JSONObject.NULL)
        }

    private fun JSONObject.putTriggerFields(trigger: RoutineTrigger) {
        when (trigger) {
            is RoutineTrigger.Time -> {
                put("minute_of_day", trigger.minuteOfDay)
                put("days_of_week", dayArray(trigger.daysOfWeek))
            }
            is RoutineTrigger.Charging -> put("charging_on_connect", trigger.onConnect)
            is RoutineTrigger.AppOpened -> put("app_package", trigger.packageName)
            is RoutineTrigger.NotificationPosted -> {
                put("notification_packages", stringArray(trigger.packageNames))
                put("notification_keyword", trigger.keyword ?: JSONObject.NULL)
            }
            is RoutineTrigger.Location -> {
                put("place_label", trigger.place.label)
                put("latitude", trigger.place.latitude)
                put("longitude", trigger.place.longitude)
                put("radius_meters", trigger.place.radiusMeters.toDouble())
                put("location_enter", trigger.enter)
            }
        }
    }

    private fun actionSummary(
        action: RoutineAction,
        agentsById: Map<String, Agent>,
    ): String =
        when (action) {
            is RoutineAction.AgentPrompt ->
                RoutineSummaryFormatter.actionSummary(
                    action = action,
                    agentName =
                        if (action.agentId == null) {
                            RoutineAgentResolver.defaultAgentLabel(agentsById.values.toList())
                        } else {
                            agentsById[action.agentId]?.name
                        },
                )
        }

    private fun proposalResult(
        result: RoutineProposalCreationResult,
        action: String,
        routine: Routine,
    ): String =
        when (result) {
            is RoutineProposalCreationResult.Rejected ->
                errorJson("Could not create routine proposal", result.errors)
            is RoutineProposalCreationResult.Created -> {
                val proposal = result.proposal
                JSONObject().apply {
                    put("ok", true)
                    put("requires_confirmation", true)
                    put("proposal_id", proposal.id)
                    put("action", action)
                    put("summary", proposalSummary(proposal.action, routine))
                    put("instructions", CONFIRMATION_INSTRUCTIONS)
                }.toString()
            }
        }

    private fun proposalSummary(
        action: RoutineProposalAction,
        routine: Routine,
    ): String {
        val trigger = RoutineSummaryFormatter.triggerSummary(routine.trigger)
        return when (action) {
            RoutineProposalAction.CREATE,
            RoutineProposalAction.UPDATE -> "${routine.name} - $trigger"
            RoutineProposalAction.DELETE -> "Delete \"${routine.name}\" ($trigger)"
            RoutineProposalAction.ENABLE -> "Enable \"${routine.name}\""
            RoutineProposalAction.DISABLE -> "Disable \"${routine.name}\""
        }
    }

    private fun RoutineDraftValidation.toFieldErrors(): Map<String, String> =
        errors.entries.associate { (error, message) -> fieldNameFor(error) to message }

    private fun fieldNameFor(error: RoutineDraftError): String =
        when (error) {
            RoutineDraftError.NAME_REQUIRED,
            RoutineDraftError.NAME_TOO_LONG -> "name"
            RoutineDraftError.PROMPT_REQUIRED,
            RoutineDraftError.PROMPT_TOO_LONG -> "prompt_template"
            RoutineDraftError.TIME_INVALID -> "minute_of_day"
            RoutineDraftError.TIME_DAYS_REQUIRED -> "days_of_week"
            RoutineDraftError.PACKAGE_REQUIRED -> "app_package"
            RoutineDraftError.NOTIFICATION_FILTER_REQUIRED -> "notification_packages"
            RoutineDraftError.NOTIFICATION_KEYWORD_TOO_LONG -> "notification_keyword"
            RoutineDraftError.LOCATION_LABEL_REQUIRED -> "place_label"
            RoutineDraftError.LOCATION_COORDINATES_INVALID -> "latitude"
            RoutineDraftError.LOCATION_RADIUS_INVALID -> "radius_meters"
            RoutineDraftError.ACTIVE_DAYS_REQUIRED -> "active_days"
            RoutineDraftError.ACTIVE_HOURS_INVALID -> "active_hours_start"
            RoutineDraftError.MIN_INTERVAL_INVALID -> "min_interval_minutes"
            RoutineDraftError.MAX_RUNS_INVALID -> "max_runs_per_day"
        }

    private fun triggerTypeName(trigger: RoutineTrigger): String =
        when (trigger) {
            is RoutineTrigger.Time -> "time"
            is RoutineTrigger.Charging -> "charging"
            is RoutineTrigger.AppOpened -> "app_opened"
            is RoutineTrigger.NotificationPosted -> "notification_posted"
            is RoutineTrigger.Location -> "location"
        }

    private fun dayArray(days: Set<Int>): JSONArray =
        JSONArray().apply {
            days.sorted().forEach { put(it) }
        }

    private fun stringArray(values: Collection<String>): JSONArray =
        JSONArray().apply {
            values.sorted().forEach { put(it) }
        }

    private fun formatCoordinate(value: Double): String =
        if (value == 0.0) "0" else value.toString()

    private fun formatRadius(value: Float): String =
        if (value % 1f == 0f) value.toInt().toString() else value.toString()

    private fun missingRoutineIdError(): String =
        errorJson(
            "routine_id is required",
            mapOf("routine_id" to "routine_id is required"),
        )

    private fun routineNotFoundError(routineId: String): String =
        errorJson(
            "Routine not found",
            mapOf("routine_id" to "Routine \"$routineId\" not found"),
        )

    private fun errorJson(
        error: String,
        fieldErrors: Map<String, String> = emptyMap(),
    ): String =
        JSONObject().apply {
            put("ok", false)
            put("error", error)
            if (fieldErrors.isNotEmpty()) {
                put(
                    "field_errors",
                    JSONObject().apply {
                        fieldErrors.forEach { (field, message) -> put(field, message) }
                    },
                )
            }
        }.toString()

    private sealed interface AgentSelection {
        data class Valid(
            val agentId: String?,
            val hasSelection: Boolean,
        ) : AgentSelection

        data class Invalid(val errors: Map<String, String>) : AgentSelection
    }

    companion object {
        /** Error returned when `routine_manager` runs outside a chat scope. */
        const val BACKGROUND_SCOPE_REJECTION = "Routine tools are only available in user chat."

        /** Model-facing instructions appended to every pending proposal result. */
        const val CONFIRMATION_INSTRUCTIONS =
            "Tell the user to review and confirm the routine card. Do not claim it is saved yet."
    }
}
