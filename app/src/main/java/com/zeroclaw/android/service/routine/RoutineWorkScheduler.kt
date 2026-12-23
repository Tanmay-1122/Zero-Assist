/*
 * Copyright 2026 Zero-Assist Community
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 */

package com.zeroclaw.android.service.routine

import com.zeroclaw.android.routine.RoutineTriggerSource

/**
 * Execution request handed to WorkManager and later to [RoutineExecutionWorker].
 *
 * @property routineId Routine to execute.
 * @property runId Run record id created by [RoutineDispatcher].
 * @property source Trigger source that requested the execution.
 * @property payload Trigger metadata available to prompt templates.
 */
data class RoutineExecutionRequest(
    val routineId: String,
    val runId: String,
    val source: RoutineTriggerSource,
    val payload: Map<String, String> = emptyMap(),
)

/**
 * WorkManager constraints applied to a routine execution request.
 *
 * @property requireNetwork Whether work should wait for network connectivity.
 * @property requireCharging Whether work should wait for a charging device.
 */
data class RoutineExecutionConstraints(
    val requireNetwork: Boolean = true,
    val requireCharging: Boolean = false,
)

/**
 * Time-based trigger schedule request for one routine occurrence.
 *
 * @property routineId Routine to trigger.
 * @property runAtEpochMs Epoch milliseconds when the routine should fire.
 */
data class RoutineTimeWorkRequest(
    val routineId: String,
    val runAtEpochMs: Long,
)

/**
 * Abstraction over WorkManager so routine scheduling logic is unit-testable.
 */
interface RoutineWorkScheduler {
    /**
     * Enqueues unique execution work for [request].
     *
     * Uses [RoutineWorkNames.execution] with `KEEP` semantics so duplicate
     * triggers for an in-flight routine are collapsed.
     */
    fun enqueueExecution(
        request: RoutineExecutionRequest,
        constraints: RoutineExecutionConstraints,
    ): Boolean

    /** Cancels pending execution work for [routineId]. */
    fun cancelExecution(routineId: String)

    /**
     * Schedules or replaces unique time-trigger work for [request].
     *
     * Uses [RoutineWorkNames.time] with `REPLACE` semantics.
     */
    fun scheduleTime(request: RoutineTimeWorkRequest): Boolean

    /** Cancels pending time-trigger work for [routineId]. */
    fun cancelTime(routineId: String)
}

/** Stable unique work names and tags for routine WorkManager jobs. */
object RoutineWorkNames {
    /** Prefix for unique routine execution work. */
    const val EXECUTION_PREFIX = "routine_exec_"

    /** Prefix for unique time-trigger work. */
    const val TIME_PREFIX = "routine_time_"

    /** Tag applied to all routine execution work requests. */
    const val TAG_EXECUTION = "routine_execution"

    /** Tag applied to all time-trigger work requests. */
    const val TAG_TIME = "routine_time"

    /** Returns the unique execution work name for [routineId]. */
    fun execution(routineId: String): String = "$EXECUTION_PREFIX$routineId"

    /** Returns the unique time-trigger work name for [routineId]. */
    fun time(routineId: String): String = "$TIME_PREFIX$routineId"
}

/** Encodes and decodes [RoutineExecutionRequest] into WorkManager-friendly string data. */
object RoutineExecutionRequestCodec {
    private const val KEY_ROUTINE_ID = "routine_id"
    private const val KEY_RUN_ID = "run_id"
    private const val KEY_SOURCE = "source"
    private const val PAYLOAD_PREFIX = "payload."
    private const val MAX_VALUE_LENGTH = 512

    /**
     * Encodes [request] to a flat string map.
     */
    fun encode(request: RoutineExecutionRequest): Map<String, String> =
        buildMap {
            put(KEY_ROUTINE_ID, request.routineId)
            put(KEY_RUN_ID, request.runId)
            put(KEY_SOURCE, request.source.name)
            request.payload.forEach { (key, value) ->
                if (key.isNotBlank()) {
                    put(PAYLOAD_PREFIX + key, value.take(MAX_VALUE_LENGTH))
                }
            }
        }

    /**
     * Decodes a flat string map back into a request, or null when malformed.
     */
    fun decode(data: Map<String, String>): RoutineExecutionRequest? {
        val routineId = data[KEY_ROUTINE_ID]?.takeIf { it.isNotBlank() } ?: return null
        val runId = data[KEY_RUN_ID]?.takeIf { it.isNotBlank() } ?: return null
        val source =
            data[KEY_SOURCE]?.let { raw ->
                runCatching { RoutineTriggerSource.valueOf(raw) }.getOrNull()
            } ?: return null
        val payload =
            data
                .filterKeys { it.startsWith(PAYLOAD_PREFIX) }
                .mapKeys { (key, _) -> key.removePrefix(PAYLOAD_PREFIX) }
        return RoutineExecutionRequest(
            routineId = routineId,
            runId = runId,
            source = source,
            payload = payload,
        )
    }
}

/** Redacts trigger payloads before they are persisted to run history. */
object RoutinePayloadRedactor {
    private val SAFE_KEYS = setOf("package", "onConnect", "type", "source", "place")
    private const val MAX_SAFE_VALUE_LENGTH = 200

    /**
     * Returns a compact redacted summary for [payload].
     *
     * Sensitive keys such as notification title/text are replaced with
     * `[redacted]`. Empty payloads fall back to the lowercase [source] name.
     */
    fun summary(
        source: RoutineTriggerSource,
        payload: Map<String, String>,
    ): String {
        if (payload.isEmpty()) return source.name.lowercase()
        return payload.entries
            .sortedBy { it.key }
            .joinToString("; ") { (key, value) ->
                val rendered =
                    if (key in SAFE_KEYS) {
                        value.take(MAX_SAFE_VALUE_LENGTH)
                    } else {
                        REDACTED
                    }
                "$key=$rendered"
            }
    }

    private const val REDACTED = "[redacted]"
}
