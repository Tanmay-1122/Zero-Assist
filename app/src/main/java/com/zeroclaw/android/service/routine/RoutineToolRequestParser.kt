/*
 * Copyright 2026 Zero-Assist Community
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 */

package com.zeroclaw.android.service.routine

import com.zeroclaw.android.routine.RoutineNotifyPolicy
import com.zeroclaw.android.routine.RoutineTrigger
import com.zeroclaw.android.routine.RoutineTriggerKind
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import kotlin.math.abs

/** `routine_manager` tool actions exposed to the model. */
enum class RoutineToolAction(val wireName: String) {
    LIST("list"),
    GET("get"),
    CREATE("create"),
    UPDATE("update"),
    DELETE("delete"),
    ENABLE("enable"),
    DISABLE("disable"),
    ;

    companion object {
        /** Resolves a wire action name, case-insensitively, or null. */
        fun fromWire(raw: String): RoutineToolAction? =
            entries.firstOrNull { it.wireName == raw.trim().lowercase() }
    }
}

/**
 * Parsed, type-checked `routine_manager` arguments.
 *
 * Nullable fields represent omitted values. Presence flags distinguish an
 * explicit JSON `null` (which clears optional fields on update, such as
 * `agent_id: null` resetting to master) from an omitted key.
 */
data class RoutineToolRequest(
    val action: RoutineToolAction,
    val routineId: String? = null,
    val name: String? = null,
    val enabled: Boolean? = null,
    val triggerType: RoutineTriggerKind? = null,
    val hasAgentId: Boolean = false,
    val agentId: String? = null,
    val hasAgentName: Boolean = false,
    val agentName: String? = null,
    val promptTemplate: String? = null,
    val notifyPolicy: RoutineNotifyPolicy? = null,
    val minuteOfDay: Int? = null,
    val daysOfWeek: Set<Int>? = null,
    val chargingOnConnect: Boolean? = null,
    val appPackage: String? = null,
    val notificationPackages: List<String>? = null,
    val hasNotificationPackages: Boolean = false,
    val hasNotificationKeyword: Boolean = false,
    val notificationKeyword: String? = null,
    val placeLabel: String? = null,
    val latitude: Double? = null,
    val longitude: Double? = null,
    val radiusMeters: Float? = null,
    val locationEnter: Boolean? = null,
    val activeDays: Set<Int>? = null,
    val hasActiveHoursStart: Boolean = false,
    val activeHoursStart: Int? = null,
    val hasActiveHoursEnd: Boolean = false,
    val activeHoursEnd: Int? = null,
    val minIntervalMinutes: Int? = null,
    val maxRunsPerDay: Int? = null,
    val requireCharging: Boolean? = null,
    val requireNetwork: Boolean? = null,
)

/** Outcome of parsing `routine_manager` tool arguments. */
sealed interface RoutineToolParseResult {
    /** Arguments parsed and passed basic type/range checks. */
    data class Success(val request: RoutineToolRequest) : RoutineToolParseResult

    /** Arguments were malformed or had field errors. */
    data class Error(
        val error: String,
        val fieldErrors: Map<String, String> = emptyMap(),
    ) : RoutineToolParseResult
}

/**
 * Pure JSON parser for `routine_manager` tool arguments.
 *
 * Converts flat model-supplied JSON into typed [RoutineToolRequest] values and
 * reports readable field-level errors instead of throwing.
 */
object RoutineToolRequestParser {
    private val CLOCK_REGEX = Regex("^(\\d{1,2})(?::(\\d{2}))?\\s*(am|pm)?$")
    private val LIST_SEPARATOR = Regex("[,;\\s]+")

    /**
     * Parses [paramsJson] into a [RoutineToolRequest].
     */
    fun parse(paramsJson: String): RoutineToolParseResult {
        val json =
            try {
                JSONObject(paramsJson)
            } catch (error: JSONException) {
                return RoutineToolParseResult.Error(
                    "Invalid routine tool arguments: ${error.message ?: "malformed JSON"}",
                )
            }
        val reader = Reader(json)

        val action = parseAction(reader)
        val explicitTriggerType = parseTriggerType(reader)
        val request =
            RoutineToolRequest(
                action = action ?: RoutineToolAction.LIST,
                routineId = reader.optionalString("routine_id"),
                name = reader.optionalString("name"),
                enabled = reader.optionalBoolean("enabled"),
                triggerType = explicitTriggerType,
                hasAgentId = reader.hasKey("agent_id"),
                agentId = reader.optionalString("agent_id"),
                hasAgentName = reader.hasKey("agent_name"),
                agentName = reader.optionalString("agent_name"),
                promptTemplate = reader.optionalString("prompt_template"),
                notifyPolicy = parseNotifyPolicy(reader),
                minuteOfDay = parseMinuteOfDay(reader),
                daysOfWeek = reader.optionalDaySet("days_of_week"),
                chargingOnConnect = reader.optionalBoolean("charging_on_connect"),
                appPackage = reader.optionalString("app_package"),
                notificationPackages = reader.optionalStringList("notification_packages"),
                hasNotificationPackages = reader.hasKey("notification_packages"),
                hasNotificationKeyword = reader.hasKey("notification_keyword"),
                notificationKeyword = reader.optionalString("notification_keyword"),
                placeLabel = reader.optionalString("place_label"),
                latitude = reader.optionalNumber("latitude", "latitude"),
                longitude = reader.optionalNumber("longitude", "longitude"),
                radiusMeters = reader.optionalNumber("radius_meters", "radius_meters")?.toFloat(),
                locationEnter = reader.optionalBoolean("location_enter"),
                activeDays = reader.optionalDaySet("active_days"),
                hasActiveHoursStart = reader.hasKey("active_hours_start"),
                activeHoursStart = reader.optionalInt("active_hours_start", 0..23, "active_hours_start"),
                hasActiveHoursEnd = reader.hasKey("active_hours_end"),
                activeHoursEnd = reader.optionalInt("active_hours_end", 0..23, "active_hours_end"),
                minIntervalMinutes = reader.optionalInt("min_interval_minutes", null, "min_interval_minutes"),
                maxRunsPerDay = reader.optionalInt("max_runs_per_day", null, "max_runs_per_day"),
                requireCharging = reader.optionalBoolean("require_charging"),
                requireNetwork = reader.optionalBoolean("require_network"),
            )

        // Validate type of this field even though the validator derives it.
        reader.optionalBoolean("requires_notification_access")

        if (request.minIntervalMinutes != null && request.minIntervalMinutes < 0) {
            reader.error("min_interval_minutes", "min_interval_minutes must be 0 or more")
        }
        if (request.maxRunsPerDay != null && request.maxRunsPerDay < 1) {
            reader.error("max_runs_per_day", "max_runs_per_day must be at least 1")
        }
        if (request.latitude != null && !request.latitude.isFinite()) {
            reader.error("latitude", "latitude must be a finite number")
        }
        if (request.longitude != null && !request.longitude.isFinite()) {
            reader.error("longitude", "longitude must be a finite number")
        }
        if (request.radiusMeters != null && !request.radiusMeters.isFinite()) {
            reader.error("radius_meters", "radius_meters must be a finite number")
        }

        val resolvedTriggerType =
            resolveTriggerType(reader, request, explicitTriggerType)

        if (reader.hasErrors) {
            return RoutineToolParseResult.Error(
                error = "Invalid routine tool arguments",
                fieldErrors = reader.errors,
            )
        }
        if (action == null) {
            return RoutineToolParseResult.Error(
                error = "Invalid routine tool arguments",
                fieldErrors = mapOf("action" to "action is required"),
            )
        }
        return RoutineToolParseResult.Success(request.copy(triggerType = resolvedTriggerType))
    }

    /**
     * Parses a human-friendly clock string such as `"11pm"`, `"8:30am"`, or
     * `"23:00"` into minutes since midnight, or null when invalid.
     */
    fun parseClockTime(raw: String): Int? {
        val match = CLOCK_REGEX.matchEntire(raw.trim().lowercase()) ?: return null
        val hour = match.groupValues[1].toIntOrNull() ?: return null
        val minuteText = match.groupValues[2]
        val minute = if (minuteText.isEmpty()) 0 else minuteText.toIntOrNull() ?: return null
        if (minute !in 0..59) return null
        val meridiem = match.groupValues[3]
        val hour24 =
            when (meridiem) {
                "am" -> {
                    if (hour !in 1..12) return null
                    if (hour == 12) 0 else hour
                }
                "pm" -> {
                    if (hour !in 1..12) return null
                    if (hour == 12) 12 else hour + 12
                }
                else -> {
                    if (hour !in 0..23) return null
                    hour
                }
            }
        return hour24 * 60 + minute
    }

    private fun parseAction(reader: Reader): RoutineToolAction? {
        if (!reader.hasKey("action")) {
            reader.error("action", "action is required")
            return null
        }
        val raw = reader.optionalString("action") ?: return null
        val action = RoutineToolAction.fromWire(raw)
        if (action == null) {
            reader.error(
                "action",
                "Unsupported action \"$raw\". Use list, get, create, update, delete, enable, or disable.",
            )
        }
        return action
    }

    private fun parseTriggerType(reader: Reader): RoutineTriggerKind? {
        val raw = reader.optionalString("trigger_type") ?: return null
        val kind = triggerKindFromWire(raw)
        if (kind == null) {
            reader.error(
                "trigger_type",
                "Unsupported trigger_type \"$raw\". Use time, charging, app_opened, notification_posted, or location.",
            )
        }
        return kind
    }

    private fun triggerKindFromWire(raw: String): RoutineTriggerKind? =
        when (raw.trim().lowercase()) {
            "time" -> RoutineTriggerKind.TIME
            "charging", "charger" -> RoutineTriggerKind.CHARGING
            "app_opened", "app-opened", "app" -> RoutineTriggerKind.APP_OPENED
            "notification_posted", "notification", "notification-posted" ->
                RoutineTriggerKind.NOTIFICATION_POSTED
            "location", "geofence" -> RoutineTriggerKind.LOCATION
            else -> null
        }

    private fun parseNotifyPolicy(reader: Reader): RoutineNotifyPolicy? {
        val raw = reader.optionalString("notify_policy") ?: return null
        return when (raw.trim().lowercase()) {
            "summary" -> RoutineNotifyPolicy.SUMMARY
            "full" -> RoutineNotifyPolicy.FULL
            "silent" -> RoutineNotifyPolicy.SILENT
            else -> {
                reader.error(
                    "notify_policy",
                    "Unsupported notify_policy \"$raw\". Use summary, full, or silent.",
                )
                null
            }
        }
    }

    private fun parseMinuteOfDay(reader: Reader): Int? {
        val minuteField = reader.optionalInt("minute_of_day", 0..1439, "minute_of_day")
        val timeRaw = reader.optionalString("time_of_day") ?: reader.optionalString("time")
        val parsedTime =
            timeRaw?.let { raw ->
                parseClockTime(raw)
                    ?: run {
                        reader.error("time_of_day", "Invalid time \"$raw\". Use e.g. \"11pm\" or \"23:00\".")
                        null
                    }
            }
        if (minuteField != null && parsedTime != null && minuteField != parsedTime) {
            reader.error(
                "minute_of_day",
                "minute_of_day and time_of_day refer to different times",
            )
        }
        return minuteField ?: parsedTime
    }

    private fun resolveTriggerType(
        reader: Reader,
        request: RoutineToolRequest,
        explicit: RoutineTriggerKind?,
    ): RoutineTriggerKind? {
        val kinds = linkedSetOf<RoutineTriggerKind>()
        if (request.minuteOfDay != null || request.daysOfWeek != null) {
            kinds += RoutineTriggerKind.TIME
        }
        if (request.chargingOnConnect != null) kinds += RoutineTriggerKind.CHARGING
        if (request.appPackage != null) kinds += RoutineTriggerKind.APP_OPENED
        if (
            request.notificationPackages != null ||
            request.notificationKeyword != null
        ) {
            kinds += RoutineTriggerKind.NOTIFICATION_POSTED
        }
        if (
            request.placeLabel != null ||
            request.latitude != null ||
            request.longitude != null ||
            request.radiusMeters != null ||
            request.locationEnter != null
        ) {
            kinds += RoutineTriggerKind.LOCATION
        }
        if (explicit == null) {
            if (kinds.size > 1) {
                reader.error(
                    "trigger_type",
                    "Specify trigger_type when combining fields from different trigger types",
                )
                return null
            }
            return kinds.firstOrNull()
        }
        if (kinds.any { it != explicit }) {
            reader.error(
                "trigger_type",
                "Fields do not match trigger_type \"${explicit.name.lowercase()}\"",
            )
        }
        return explicit
    }

    private class Reader(private val json: JSONObject) {
        val errors = linkedMapOf<String, String>()

        val hasErrors: Boolean get() = errors.isNotEmpty()

        fun error(key: String, message: String) {
            if (key !in errors) errors[key] = message
        }

        fun hasKey(key: String): Boolean = json.has(key)

        fun optionalString(key: String): String? {
            if (!json.has(key) || json.isNull(key)) return null
            val value = json.opt(key)
            if (value is String) return value
            error(key, "$key must be a string")
            return null
        }

        fun optionalBoolean(key: String): Boolean? {
            if (!json.has(key) || json.isNull(key)) return null
            val value = json.opt(key)
            if (value is Boolean) return value
            error(key, "$key must be a boolean")
            return null
        }

        fun optionalInt(
            key: String,
            range: IntRange?,
            displayName: String,
        ): Int? {
            if (!json.has(key) || json.isNull(key)) return null
            val parsed = intFromJson(json.opt(key))
            if (parsed == null) {
                error(key, "$displayName must be an integer")
                return null
            }
            if (range != null && parsed !in range) {
                error(key, "$displayName must be between ${range.first} and ${range.last}")
                return null
            }
            return parsed
        }

        fun optionalNumber(
            key: String,
            displayName: String,
        ): Double? {
            if (!json.has(key) || json.isNull(key)) return null
            val value = json.opt(key)
            if (value is Number) return value.toDouble()
            error(key, "$displayName must be a number")
            return null
        }

        fun optionalStringList(key: String): List<String>? {
            if (!json.has(key) || json.isNull(key)) return null
            val value = json.opt(key)
            return when (value) {
                is JSONArray -> {
                    val result = mutableListOf<String>()
                    for (index in 0 until value.length()) {
                        val item = value.opt(index)
                        if (item is String) {
                            result += item
                        } else {
                            error(key, "$key must be an array of strings")
                            return null
                        }
                    }
                    result
                }
                is String -> value.split(LIST_SEPARATOR).map { it.trim() }.filter { it.isNotEmpty() }
                else -> {
                    error(key, "$key must be an array of strings")
                    null
                }
            }
        }

        fun optionalDaySet(key: String): Set<Int>? {
            if (!json.has(key) || json.isNull(key)) return null
            val value = json.opt(key)
            val parsed =
                when (value) {
                    is JSONArray -> {
                        val result = linkedSetOf<Int>()
                        for (index in 0 until value.length()) {
                            val day = intFromJson(value.opt(index))
                            if (day == null || day !in 1..7) {
                                error(key, "$key must contain ISO weekdays 1 (Mon) through 7 (Sun)")
                                return null
                            }
                            result += day
                        }
                        result
                    }
                    is String -> parseDayPreset(value)
                    else -> {
                        error(key, "$key must be an array of ISO weekdays 1 through 7")
                        return null
                    }
                }
            if (parsed == null || parsed.isEmpty()) {
                error(key, "$key must contain ISO weekdays 1 (Mon) through 7 (Sun)")
                return null
            }
            return parsed
        }

        private fun parseDayPreset(raw: String): Set<Int>? {
            val normalized = raw.trim().lowercase()
            if (normalized.isEmpty()) return null
            when (normalized) {
                "daily", "everyday", "every day", "all", "all days" -> return RoutineTrigger.Time.ALL_DAYS
                "weekdays", "weekday" -> return setOf(1, 2, 3, 4, 5)
                "weekends", "weekend" -> return setOf(6, 7)
            }
            val result = linkedSetOf<Int>()
            for (token in normalized.split(LIST_SEPARATOR).filter { it.isNotEmpty() }) {
                val numeric = token.toIntOrNull()
                val day =
                    if (numeric != null) {
                        numeric
                    } else {
                        when (token.take(3)) {
                            "mon" -> 1
                            "tue" -> 2
                            "wed" -> 3
                            "thu" -> 4
                            "fri" -> 5
                            "sat" -> 6
                            "sun" -> 7
                            else -> null
                        }
                    }
                if (day == null || day !in 1..7) return null
                result += day
            }
            return result.takeIf { it.isNotEmpty() }
        }

        private fun intFromJson(value: Any?): Int? {
            val number =
                when (value) {
                    is Int -> return value
                    is Long -> return value.takeIf { it in Int.MIN_VALUE..Int.MAX_VALUE }?.toInt()
                    is Number -> value.toDouble()
                    else -> return null
                }
            if (!number.isFinite()) return null
            if (abs(number) > Int.MAX_VALUE.toDouble()) return null
            if (number % 1.0 != 0.0) return null
            return number.toInt()
        }
    }
}
