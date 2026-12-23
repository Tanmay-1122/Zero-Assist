/*
 * Copyright 2026 Zero-Assist Community
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 */

package com.zeroclaw.android.data.local.entity

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * Room entity for a single routine run record.
 *
 * Trigger payloads must be redacted before persisting; raw notification text
 * is never stored in this table.
 *
 * @property id Unique run identifier (UUID).
 * @property routineId Owning routine id.
 * @property triggerType Trigger source name (e.g. `TIME`, `CHARGING`, `MANUAL`).
 * @property status Run lifecycle status name (see [com.zeroclaw.android.routine.RoutineRunStatus]).
 * @property startedAtEpochMs Start timestamp in epoch milliseconds.
 * @property finishedAtEpochMs Finish timestamp in epoch milliseconds, if finished.
 * @property durationMs Wall-clock duration in milliseconds, if finished.
 * @property resultSummary Truncated result text, if any.
 * @property errorMessage User-readable failure reason, if any.
 * @property triggerPayloadRedacted Redacted trigger metadata, never raw notification text.
 */
@Entity(
    tableName = "routine_runs",
    indices = [
        Index(value = ["routineId", "startedAtEpochMs"]),
    ],
)
data class RoutineRunEntity(
    @PrimaryKey
    val id: String,
    val routineId: String,
    val triggerType: String,
    val status: String,
    val startedAtEpochMs: Long,
    val finishedAtEpochMs: Long? = null,
    val durationMs: Long? = null,
    val resultSummary: String? = null,
    val errorMessage: String? = null,
    val triggerPayloadRedacted: String? = null,
)
