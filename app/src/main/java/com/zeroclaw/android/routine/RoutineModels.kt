/*
 * Copyright 2026 Zero-Assist Community
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 */

package com.zeroclaw.android.routine

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * A user-configured proactive routine.
 *
 * A routine consists of a [trigger] that starts execution, optional
 * [constraints] that gate execution, an [action] to perform, and metadata
 * used for display and ordering. Routines are persisted by serializing the
 * trigger, constraints and action as JSON columns (see [RoutineJson]).
 *
 * @property id Stable unique identifier (UUID).
 * @property name User-facing routine name.
 * @property enabled Whether the routine is armed.
 * @property trigger What starts the routine.
 * @property constraints Time/interval/device gating rules.
 * @property action What to execute when triggered.
 * @property createdAtEpochMs Creation timestamp in epoch milliseconds.
 * @property updatedAtEpochMs Last edit timestamp in epoch milliseconds.
 */
@Serializable
data class Routine(
    val id: String,
    val name: String,
    val enabled: Boolean = true,
    val trigger: RoutineTrigger,
    val constraints: RoutineConstraints = RoutineConstraints(),
    val action: RoutineAction,
    val createdAtEpochMs: Long,
    val updatedAtEpochMs: Long,
) {
    /** Returns a copy stamped with [nowEpochMs] as the update time. */
    fun updated(nowEpochMs: Long): Routine = copy(updatedAtEpochMs = nowEpochMs)
}

/**
 * Android-backed event that can start a [Routine].
 */
@Serializable
sealed interface RoutineTrigger {
    /** Fires at [minuteOfDay] local time on selected ISO weekdays (1=Monday..7=Sunday). */
    @Serializable
    @SerialName("time")
    data class Time(
        val minuteOfDay: Int,
        val daysOfWeek: Set<Int> = ALL_DAYS,
    ) : RoutineTrigger {
        companion object {
            /** All ISO weekdays, Monday through Sunday. */
            val ALL_DAYS: Set<Int> = (1..7).toSet()
        }
    }

    /** Fires when [packageName] moves to the foreground. */
    @Serializable
    @SerialName("app_opened")
    data class AppOpened(val packageName: String) : RoutineTrigger

    /** Fires when a notification is posted by an allowed package and optional keyword. */
    @Serializable
    @SerialName("notification_posted")
    data class NotificationPosted(
        val packageNames: Set<String> = emptySet(),
        val keyword: String? = null,
    ) : RoutineTrigger

    /** Fires when the charger connects ([onConnect] = true) or disconnects. */
    @Serializable
    @SerialName("charging")
    data class Charging(val onConnect: Boolean = true) : RoutineTrigger

    /** Fires on entering or exiting a circular geofence around [place]. */
    @Serializable
    @SerialName("location")
    data class Location(
        val place: RoutinePlace,
        val enter: Boolean = true,
    ) : RoutineTrigger
}

/**
 * A named circular geographic region used by [RoutineTrigger.Location].
 *
 * @property label Human-readable place name such as "Home".
 * @property latitude Latitude in degrees.
 * @property longitude Longitude in degrees.
 * @property radiusMeters Geofence radius in meters.
 */
@Serializable
data class RoutinePlace(
    val label: String,
    val latitude: Double,
    val longitude: Double,
    val radiusMeters: Float = DEFAULT_RADIUS_METERS,
) {
    companion object {
        /** Default geofence radius in meters. */
        const val DEFAULT_RADIUS_METERS = 150f
    }
}

/**
 * Execution guards evaluated in the dispatcher and again in the worker.
 *
 * @property activeDays ISO weekdays (1..7) on which the routine may run.
 * @property activeHoursStart Inclusive local start hour (0..23), or null for unrestricted.
 * @property activeHoursEnd Inclusive local end hour (0..23), or null for unrestricted.
 *   When [activeHoursStart] is greater than [activeHoursEnd] the window wraps past midnight.
 * @property minIntervalMinutes Minimum cooldown between triggered runs.
 * @property maxRunsPerDay Maximum triggered runs per local calendar day.
 * @property requireCharging Whether the device must be charging while executing.
 * @property requireNetwork Whether a network connection is required while executing.
 * @property requiresNotificationAccess Whether notification-listener access must be granted.
 */
@Serializable
data class RoutineConstraints(
    val activeDays: Set<Int> = (1..7).toSet(),
    val activeHoursStart: Int? = null,
    val activeHoursEnd: Int? = null,
    val minIntervalMinutes: Int = DEFAULT_MIN_INTERVAL_MINUTES,
    val maxRunsPerDay: Int = DEFAULT_MAX_RUNS_PER_DAY,
    val requireCharging: Boolean = false,
    val requireNetwork: Boolean = true,
    val requiresNotificationAccess: Boolean = false,
) {
    companion object {
        /** Default cooldown between triggered runs. */
        const val DEFAULT_MIN_INTERVAL_MINUTES = 5

        /** Default daily run cap. */
        const val DEFAULT_MAX_RUNS_PER_DAY = 20
    }
}

/**
 * Work performed when a routine fires.
 */
@Serializable
sealed interface RoutineAction {
    /**
     * Sends [promptTemplate] to an agent and notifies with the response.
     *
     * @property agentId Target agent id, or null to use the master agent.
     * @property promptTemplate Prompt text supporting `{{variable}}` placeholders.
     * @property notifyPolicy How much of the response to show in the result notification.
     */
    @Serializable
    @SerialName("agent_prompt")
    data class AgentPrompt(
        val agentId: String? = null,
        val promptTemplate: String,
        val notifyPolicy: RoutineNotifyPolicy = RoutineNotifyPolicy.SUMMARY,
    ) : RoutineAction
}

/** Controls how a routine result is surfaced as a notification. */
@Serializable
enum class RoutineNotifyPolicy {
    /** Show a truncated preview of the result. */
    SUMMARY,

    /** Show the full result (still capped to a safe length). */
    FULL,

    /** Do not post a notification; only record the run. */
    SILENT,
}

/** Lifecycle status of a single routine run. */
enum class RoutineRunStatus {
    QUEUED,
    RUNNING,
    SUCCESS,
    FAILED,
    SKIPPED,
}

/** Identifies which source requested a routine run. */
enum class RoutineTriggerSource {
    MANUAL,
    TIME,
    CHARGING,
    APP_OPEN,
    NOTIFICATION,
    LOCATION,
}

/**
 * Persisted record of one routine execution attempt.
 *
 * @property id Unique run identifier (UUID).
 * @property routineId Owning routine id.
 * @property triggerType Human-readable trigger source (e.g. `TIME`, `MANUAL`).
 * @property status Current run status.
 * @property startedAtEpochMs Start timestamp in epoch milliseconds.
 * @property finishedAtEpochMs Finish timestamp in epoch milliseconds, if finished.
 * @property durationMs Wall-clock duration in milliseconds, if finished.
 * @property resultSummary Truncated result text, if any.
 * @property errorMessage User-readable failure reason, if any.
 * @property triggerPayloadRedacted Redacted trigger metadata, never raw notification text.
 */
data class RoutineRun(
    val id: String,
    val routineId: String,
    val triggerType: String,
    val status: RoutineRunStatus,
    val startedAtEpochMs: Long,
    val finishedAtEpochMs: Long? = null,
    val durationMs: Long? = null,
    val resultSummary: String? = null,
    val errorMessage: String? = null,
    val triggerPayloadRedacted: String? = null,
)

/**
 * JSON codec for routines and their polymorphic components.
 *
 * Uses an explicit `type` discriminator so stored JSON stays readable and
 * resilient to class renames. Unknown keys are ignored for forward compatibility.
 */
object RoutineJson {
    /** Shared configured JSON instance. */
    val json: Json =
        Json {
            classDiscriminator = "type"
            ignoreUnknownKeys = true
            encodeDefaults = true
        }

    fun encodeTrigger(trigger: RoutineTrigger): String =
        json.encodeToString(RoutineTrigger.serializer(), trigger)

    fun decodeTrigger(raw: String): RoutineTrigger =
        json.decodeFromString(RoutineTrigger.serializer(), raw)

    fun encodeConstraints(constraints: RoutineConstraints): String =
        json.encodeToString(RoutineConstraints.serializer(), constraints)

    fun decodeConstraints(raw: String): RoutineConstraints =
        json.decodeFromString(RoutineConstraints.serializer(), raw)

    fun encodeAction(action: RoutineAction): String =
        json.encodeToString(RoutineAction.serializer(), action)

    fun decodeAction(raw: String): RoutineAction =
        json.decodeFromString(RoutineAction.serializer(), raw)
}
