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
 * Room entity for a persisted proactive routine.
 *
 * Trigger, constraints, and action are stored as JSON columns encoded via
 * [com.zeroclaw.android.routine.RoutineJson] so the domain model can evolve
 * without widening the table.
 *
 * @property id Stable unique identifier (UUID).
 * @property name User-facing routine name.
 * @property enabled Whether the routine is armed.
 * @property triggerJson Serialized [com.zeroclaw.android.routine.RoutineTrigger].
 * @property constraintsJson Serialized [com.zeroclaw.android.routine.RoutineConstraints].
 * @property actionJson Serialized [com.zeroclaw.android.routine.RoutineAction].
 * @property createdAtEpochMs Creation timestamp in epoch milliseconds.
 * @property updatedAtEpochMs Last edit timestamp in epoch milliseconds.
 * @property nextRunAtEpochMs Next scheduled run timestamp for time triggers, if armed.
 * @property lastRunAtEpochMs Start timestamp of the most recent run, if any.
 */
@Entity(
    tableName = "routines",
    indices = [
        Index(value = ["enabled"]),
        Index(value = ["nextRunAtEpochMs"]),
    ],
)
data class RoutineEntity(
    @PrimaryKey
    val id: String,
    val name: String,
    val enabled: Boolean,
    val triggerJson: String,
    val constraintsJson: String,
    val actionJson: String,
    val createdAtEpochMs: Long,
    val updatedAtEpochMs: Long,
    val nextRunAtEpochMs: Long? = null,
    val lastRunAtEpochMs: Long? = null,
)
