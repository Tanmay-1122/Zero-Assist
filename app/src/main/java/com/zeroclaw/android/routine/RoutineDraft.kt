/*
 * Copyright 2026 Zero-Assist Community
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 */

package com.zeroclaw.android.routine

/** Trigger categories shown in the routine editor. */
enum class RoutineTriggerKind {
    TIME,
    CHARGING,
    APP_OPENED,
    NOTIFICATION_POSTED,
    LOCATION,
}

/**
 * Editable string/primitive snapshot of a [Routine] used by the editor UI.
 *
 * Numeric fields that the user types are kept as [String] so invalid input can
 * be surfaced rather than silently coerced. [RoutineEditorValidator] turns a
 * valid draft back into a [Routine].
 *
 * @property name User-facing routine name.
 * @property enabled Whether the routine is armed.
 * @property triggerKind Selected trigger category.
 * @property minuteOfDay Time-trigger minute of day (0..1439).
 * @property daysOfWeek Time-trigger active ISO weekdays.
 * @property packageName App-opened trigger package name.
 * @property chargingOnConnect Charging trigger fires on connect when true.
 * @property notificationPackages Comma/space separated package filter.
 * @property notificationKeyword Optional notification text keyword filter.
 * @property placeLabel Location trigger place label.
 * @property latitude Location trigger latitude text.
 * @property longitude Location trigger longitude text.
 * @property radiusMeters Location trigger radius text.
 * @property locationEnter Location trigger fires on enter when true.
 * @property agentId Target agent id, or null for the master agent.
 * @property promptTemplate Agent prompt template.
 * @property notifyPolicy Notification surfacing policy.
 * @property activeDays Constraint active ISO weekdays.
 * @property activeHoursEnabled Whether active-hour gating is enabled.
 * @property activeHoursStart Inclusive start hour (0..23).
 * @property activeHoursEnd Inclusive end hour (0..23).
 * @property minIntervalMinutes Cooldown text.
 * @property maxRunsPerDay Daily run cap text.
 * @property requireCharging Whether execution requires charging.
 * @property requireNetwork Whether execution requires network.
 */
data class RoutineDraft(
    val name: String = "",
    val enabled: Boolean = true,
    val triggerKind: RoutineTriggerKind = RoutineTriggerKind.TIME,
    val minuteOfDay: Int = DEFAULT_MINUTE_OF_DAY,
    val daysOfWeek: Set<Int> = RoutineTrigger.Time.ALL_DAYS,
    val packageName: String = "",
    val chargingOnConnect: Boolean = true,
    val notificationPackages: String = "",
    val notificationKeyword: String = "",
    val placeLabel: String = "",
    val latitude: String = "",
    val longitude: String = "",
    val radiusMeters: String = DEFAULT_RADIUS_METERS.toString(),
    val locationEnter: Boolean = true,
    val agentId: String? = null,
    val promptTemplate: String = "",
    val notifyPolicy: RoutineNotifyPolicy = RoutineNotifyPolicy.SUMMARY,
    val activeDays: Set<Int> = RoutineTrigger.Time.ALL_DAYS,
    val activeHoursEnabled: Boolean = false,
    val activeHoursStart: Int = DEFAULT_ACTIVE_HOURS_START,
    val activeHoursEnd: Int = DEFAULT_ACTIVE_HOURS_END,
    val minIntervalMinutes: String =
        RoutineConstraints.DEFAULT_MIN_INTERVAL_MINUTES.toString(),
    val maxRunsPerDay: String = RoutineConstraints.DEFAULT_MAX_RUNS_PER_DAY.toString(),
    val requireCharging: Boolean = false,
    val requireNetwork: Boolean = true,
) {
    /**
     * Parses [notificationPackages] into a normalized package set.
     *
     * Splits on commas, semicolons, whitespace, and newlines, trimming and
     * dropping blanks.
     */
    fun parsedNotificationPackages(): Set<String> =
        notificationPackages
            .split(PACKAGE_SEPARATOR_REGEX)
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .toSet()

    companion object {
        /** Default time-trigger minute of day (08:00). */
        const val DEFAULT_MINUTE_OF_DAY = 8 * 60

        /** Default active window start hour for new routines. */
        const val DEFAULT_ACTIVE_HOURS_START = 8

        /** Default active window end hour for new routines. */
        const val DEFAULT_ACTIVE_HOURS_END = 22

        /** Default location radius shown in the editor. */
        val DEFAULT_RADIUS_METERS: Int = RoutinePlace.DEFAULT_RADIUS_METERS.toInt()

        private val PACKAGE_SEPARATOR_REGEX = Regex("[,;\\s]+")
    }
}

/**
 * Converts this persisted routine into an editable [RoutineDraft].
 */
fun Routine.toDraft(): RoutineDraft {
    val timeTrigger = trigger as? RoutineTrigger.Time
    val appTrigger = trigger as? RoutineTrigger.AppOpened
    val notificationTrigger = trigger as? RoutineTrigger.NotificationPosted
    val chargingTrigger = trigger as? RoutineTrigger.Charging
    val locationTrigger = trigger as? RoutineTrigger.Location
    val promptAction = action as? RoutineAction.AgentPrompt

    val triggerKind =
        when (trigger) {
            is RoutineTrigger.Time -> RoutineTriggerKind.TIME
            is RoutineTrigger.Charging -> RoutineTriggerKind.CHARGING
            is RoutineTrigger.AppOpened -> RoutineTriggerKind.APP_OPENED
            is RoutineTrigger.NotificationPosted -> RoutineTriggerKind.NOTIFICATION_POSTED
            is RoutineTrigger.Location -> RoutineTriggerKind.LOCATION
        }

    return RoutineDraft(
        name = name,
        enabled = enabled,
        triggerKind = triggerKind,
        minuteOfDay = timeTrigger?.minuteOfDay ?: RoutineDraft.DEFAULT_MINUTE_OF_DAY,
        daysOfWeek = timeTrigger?.daysOfWeek ?: RoutineTrigger.Time.ALL_DAYS,
        packageName = appTrigger?.packageName.orEmpty(),
        chargingOnConnect = chargingTrigger?.onConnect ?: true,
        notificationPackages =
            notificationTrigger?.packageNames?.sorted()?.joinToString(", ").orEmpty(),
        notificationKeyword = notificationTrigger?.keyword.orEmpty(),
        placeLabel = locationTrigger?.place?.label.orEmpty(),
        latitude = locationTrigger?.place?.latitude?.toString().orEmpty(),
        longitude = locationTrigger?.place?.longitude?.toString().orEmpty(),
        radiusMeters =
            locationTrigger?.place?.radiusMeters?.let(::formatRadius)
                ?: RoutineDraft.DEFAULT_RADIUS_METERS.toString(),
        locationEnter = locationTrigger?.enter ?: true,
        agentId = promptAction?.agentId,
        promptTemplate = promptAction?.promptTemplate.orEmpty(),
        notifyPolicy = promptAction?.notifyPolicy ?: RoutineNotifyPolicy.SUMMARY,
        activeDays = constraints.activeDays,
        activeHoursEnabled =
            constraints.activeHoursStart != null && constraints.activeHoursEnd != null,
        activeHoursStart =
            constraints.activeHoursStart ?: RoutineDraft.DEFAULT_ACTIVE_HOURS_START,
        activeHoursEnd = constraints.activeHoursEnd ?: RoutineDraft.DEFAULT_ACTIVE_HOURS_END,
        minIntervalMinutes = constraints.minIntervalMinutes.toString(),
        maxRunsPerDay = constraints.maxRunsPerDay.toString(),
        requireCharging = constraints.requireCharging,
        requireNetwork = constraints.requireNetwork,
    )
}

private fun formatRadius(radius: Float): String =
    if (radius % 1f == 0f) radius.toInt().toString() else radius.toString()
