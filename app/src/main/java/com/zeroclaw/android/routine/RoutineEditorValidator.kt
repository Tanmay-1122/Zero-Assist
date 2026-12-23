/*
 * Copyright 2026 Zero-Assist Community
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 */

package com.zeroclaw.android.routine

/** Field-level validation errors surfaced by the routine editor. */
enum class RoutineDraftError {
    NAME_REQUIRED,
    NAME_TOO_LONG,
    PROMPT_REQUIRED,
    PROMPT_TOO_LONG,
    TIME_INVALID,
    TIME_DAYS_REQUIRED,
    PACKAGE_REQUIRED,
    NOTIFICATION_FILTER_REQUIRED,
    NOTIFICATION_KEYWORD_TOO_LONG,
    LOCATION_LABEL_REQUIRED,
    LOCATION_COORDINATES_INVALID,
    LOCATION_RADIUS_INVALID,
    ACTIVE_DAYS_REQUIRED,
    ACTIVE_HOURS_INVALID,
    MIN_INTERVAL_INVALID,
    MAX_RUNS_INVALID,
}

/**
 * Result of validating a [RoutineDraft].
 *
 * @property routine The persisted-ready routine when valid, or null.
 * @property errors Human-readable error messages keyed by field error type.
 */
data class RoutineDraftValidation(
    val routine: Routine?,
    val errors: Map<RoutineDraftError, String>,
) {
    /** Whether validation produced a valid [routine]. */
    val isValid: Boolean get() = routine != null
}

/**
 * Pure validation and draft-to-[Routine] conversion for the routine editor.
 */
object RoutineEditorValidator {
    /** Maximum routine name length. */
    const val MAX_NAME_LENGTH = 80

    /** Maximum prompt template length. */
    const val MAX_PROMPT_LENGTH = 4000

    /** Maximum notification keyword length. */
    const val MAX_KEYWORD_LENGTH = 100

    /** Maximum accepted geofence radius in meters. */
    const val MAX_RADIUS_METERS = 10_000f

    /** Valid ISO weekday numbers, Monday (1) through Sunday (7). */
    val ISO_WEEKDAYS: Set<Int> = (1..7).toSet()

    /** Valid local clock hours. */
    val VALID_HOURS: IntRange = 0..23

    /** Valid minute-of-day values. */
    val VALID_MINUTES_OF_DAY: IntRange = 0 until 24 * 60

    /** Valid latitude range in degrees. */
    val VALID_LATITUDE: ClosedFloatingPointRange<Double> = -90.0..90.0

    /** Valid longitude range in degrees. */
    val VALID_LONGITUDE: ClosedFloatingPointRange<Double> = -180.0..180.0

    /**
     * Validates [draft] and builds a [Routine] when every field is valid.
     *
     * @param draft Editable draft state.
     * @param id Routine id to use (existing id or newly generated id).
     * @param createdAtEpochMs Original creation timestamp for new routines.
     * @param nowEpochMs Current wall-clock timestamp written as `updatedAtEpochMs`.
     */
    fun validate(
        draft: RoutineDraft,
        id: String,
        createdAtEpochMs: Long,
        nowEpochMs: Long,
    ): RoutineDraftValidation {
        val errors = linkedMapOf<RoutineDraftError, String>()
        validateName(draft, errors)
        validatePrompt(draft, errors)
        val trigger = buildTrigger(draft, errors)
        val constraints = buildConstraints(draft, trigger, errors)
        if (errors.isNotEmpty() || trigger == null || constraints == null) {
            return RoutineDraftValidation(routine = null, errors = errors)
        }

        val action =
            RoutineAction.AgentPrompt(
                agentId = draft.agentId?.trim()?.takeIf { it.isNotEmpty() },
                promptTemplate = draft.promptTemplate.trim(),
                notifyPolicy = draft.notifyPolicy,
            )

        val routine =
            Routine(
                id = id,
                name = draft.name.trim(),
                enabled = draft.enabled,
                trigger = trigger,
                constraints = constraints,
                action = action,
                createdAtEpochMs = createdAtEpochMs,
                updatedAtEpochMs = nowEpochMs.coerceAtLeast(createdAtEpochMs),
            )
        return RoutineDraftValidation(routine = routine, errors = emptyMap())
    }

    private fun validateName(
        draft: RoutineDraft,
        errors: MutableMap<RoutineDraftError, String>,
    ) {
        val name = draft.name.trim()
        when {
            name.isEmpty() -> {
                errors[RoutineDraftError.NAME_REQUIRED] = "Name is required"
            }
            name.length > MAX_NAME_LENGTH -> {
                errors[RoutineDraftError.NAME_TOO_LONG] =
                    "Name must be $MAX_NAME_LENGTH characters or fewer"
            }
        }
    }

    private fun validatePrompt(
        draft: RoutineDraft,
        errors: MutableMap<RoutineDraftError, String>,
    ) {
        val prompt = draft.promptTemplate.trim()
        when {
            prompt.isEmpty() -> {
                errors[RoutineDraftError.PROMPT_REQUIRED] = "Prompt is required"
            }
            prompt.length > MAX_PROMPT_LENGTH -> {
                errors[RoutineDraftError.PROMPT_TOO_LONG] =
                    "Prompt must be $MAX_PROMPT_LENGTH characters or fewer"
            }
        }
    }

    private fun buildConstraints(
        draft: RoutineDraft,
        trigger: RoutineTrigger?,
        errors: MutableMap<RoutineDraftError, String>,
    ): RoutineConstraints? {
        val minInterval = parseMinInterval(draft, errors)
        val maxRuns = parseMaxRuns(draft, errors)
        val activeDays = draft.activeDays.filter { it in ISO_WEEKDAYS }.toSet()
        if (activeDays.isEmpty()) {
            errors[RoutineDraftError.ACTIVE_DAYS_REQUIRED] = "Pick at least one active day"
        }
        val activeHours = resolveActiveHours(draft, errors)
        if (errors.isNotEmpty() || minInterval == null || maxRuns == null || activeHours == null) {
            return null
        }
        return RoutineConstraints(
            activeDays = activeDays,
            activeHoursStart = activeHours.first,
            activeHoursEnd = activeHours.second,
            minIntervalMinutes = minInterval,
            maxRunsPerDay = maxRuns,
            requireCharging = draft.requireCharging,
            requireNetwork = draft.requireNetwork,
            requiresNotificationAccess = trigger is RoutineTrigger.NotificationPosted,
        )
    }

    private fun parseMinInterval(
        draft: RoutineDraft,
        errors: MutableMap<RoutineDraftError, String>,
    ): Int? {
        val minutes = draft.minIntervalMinutes.trim().toIntOrNull()
        if (minutes == null || minutes < 0) {
            errors[RoutineDraftError.MIN_INTERVAL_INVALID] = "Enter 0 or more minutes"
            return null
        }
        return minutes
    }

    private fun parseMaxRuns(
        draft: RoutineDraft,
        errors: MutableMap<RoutineDraftError, String>,
    ): Int? {
        val runs = draft.maxRunsPerDay.trim().toIntOrNull()
        if (runs == null || runs < 1) {
            errors[RoutineDraftError.MAX_RUNS_INVALID] = "Enter at least 1 run per day"
            return null
        }
        return runs
    }

    /**
     * Returns `(start, end)` where both are null when hour gating is disabled.
     */
    private fun resolveActiveHours(
        draft: RoutineDraft,
        errors: MutableMap<RoutineDraftError, String>,
    ): Pair<Int?, Int?>? {
        if (!draft.activeHoursEnabled) return Pair(null, null)
        val start = draft.activeHoursStart
        val end = draft.activeHoursEnd
        val valid = start in VALID_HOURS && end in VALID_HOURS && start != end
        if (!valid) {
            errors[RoutineDraftError.ACTIVE_HOURS_INVALID] =
                "Active hours must be different hours from 0 to 23"
            return null
        }
        return Pair(start, end)
    }

    private fun buildTrigger(
        draft: RoutineDraft,
        errors: MutableMap<RoutineDraftError, String>,
    ): RoutineTrigger? =
        when (draft.triggerKind) {
            RoutineTriggerKind.TIME -> buildTimeTrigger(draft, errors)
            RoutineTriggerKind.CHARGING ->
                RoutineTrigger.Charging(onConnect = draft.chargingOnConnect)
            RoutineTriggerKind.APP_OPENED -> buildAppTrigger(draft, errors)
            RoutineTriggerKind.NOTIFICATION_POSTED -> buildNotificationTrigger(draft, errors)
            RoutineTriggerKind.LOCATION -> buildLocationTrigger(draft, errors)
        }

    private fun buildTimeTrigger(
        draft: RoutineDraft,
        errors: MutableMap<RoutineDraftError, String>,
    ): RoutineTrigger? {
        val days = draft.daysOfWeek.filter { it in ISO_WEEKDAYS }.toSet()
        if (days.isEmpty()) {
            errors[RoutineDraftError.TIME_DAYS_REQUIRED] = "Pick at least one day"
        }
        if (draft.minuteOfDay !in VALID_MINUTES_OF_DAY) {
            errors[RoutineDraftError.TIME_INVALID] = "Pick a time of day"
        }
        if (errors.containsKey(RoutineDraftError.TIME_DAYS_REQUIRED) ||
            errors.containsKey(RoutineDraftError.TIME_INVALID)
        ) {
            return null
        }
        return RoutineTrigger.Time(minuteOfDay = draft.minuteOfDay, daysOfWeek = days)
    }

    private fun buildAppTrigger(
        draft: RoutineDraft,
        errors: MutableMap<RoutineDraftError, String>,
    ): RoutineTrigger? {
        val packageName = draft.packageName.trim()
        if (packageName.isEmpty()) {
            errors[RoutineDraftError.PACKAGE_REQUIRED] = "Package name is required"
            return null
        }
        return RoutineTrigger.AppOpened(packageName = packageName)
    }

    private fun buildNotificationTrigger(
        draft: RoutineDraft,
        errors: MutableMap<RoutineDraftError, String>,
    ): RoutineTrigger? {
        val packages = draft.parsedNotificationPackages()
        val keyword = draft.notificationKeyword.trim().takeIf { it.isNotEmpty() }
        if (keyword != null && keyword.length > MAX_KEYWORD_LENGTH) {
            errors[RoutineDraftError.NOTIFICATION_KEYWORD_TOO_LONG] =
                "Keyword must be $MAX_KEYWORD_LENGTH characters or fewer"
        }
        if (packages.isEmpty() && keyword == null) {
            errors[RoutineDraftError.NOTIFICATION_FILTER_REQUIRED] =
                "Enter a package or keyword to filter notifications"
        }
        val hasError =
            errors.containsKey(RoutineDraftError.NOTIFICATION_FILTER_REQUIRED) ||
                errors.containsKey(RoutineDraftError.NOTIFICATION_KEYWORD_TOO_LONG)
        if (hasError) return null
        return RoutineTrigger.NotificationPosted(packageNames = packages, keyword = keyword)
    }

    private fun buildLocationTrigger(
        draft: RoutineDraft,
        errors: MutableMap<RoutineDraftError, String>,
    ): RoutineTrigger? {
        val label = draft.placeLabel.trim()
        if (label.isEmpty()) {
            errors[RoutineDraftError.LOCATION_LABEL_REQUIRED] = "Place name is required"
        }
        val latitude = draft.latitude.trim().toDoubleOrNull()
        val longitude = draft.longitude.trim().toDoubleOrNull()
        val coordinatesValid = isValidCoordinate(latitude, longitude)
        if (!coordinatesValid) {
            errors[RoutineDraftError.LOCATION_COORDINATES_INVALID] =
                "Latitude must be -90..90 and longitude -180..180"
        }
        val radius = draft.radiusMeters.trim().toFloatOrNull()
        val radiusValid = isValidRadius(radius)
        if (!radiusValid) {
            errors[RoutineDraftError.LOCATION_RADIUS_INVALID] =
                "Radius must be between 1 and ${MAX_RADIUS_METERS.toInt()} meters"
        }
        if (errors.containsKey(RoutineDraftError.LOCATION_LABEL_REQUIRED) ||
            !coordinatesValid ||
            !radiusValid ||
            latitude == null ||
            longitude == null ||
            radius == null
        ) {
            return null
        }
        return RoutineTrigger.Location(
            place =
                RoutinePlace(
                    label = label,
                    latitude = latitude,
                    longitude = longitude,
                    radiusMeters = radius,
                ),
            enter = draft.locationEnter,
        )
    }

    private fun isValidCoordinate(
        latitude: Double?,
        longitude: Double?,
    ): Boolean =
        latitude != null &&
            longitude != null &&
            latitude in VALID_LATITUDE &&
            longitude in VALID_LONGITUDE

    private fun isValidRadius(radius: Float?): Boolean =
        radius != null && radius > 0f && radius <= MAX_RADIUS_METERS
}
