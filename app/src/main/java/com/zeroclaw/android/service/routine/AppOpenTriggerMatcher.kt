/*
 * Copyright 2026 Zero-Assist Community
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 */

package com.zeroclaw.android.service.routine

import com.zeroclaw.android.routine.Routine
import com.zeroclaw.android.routine.RoutineTrigger

/** Pure matching helpers for app-open routine triggers. */
object AppOpenTriggerMatcher {
    /**
     * Returns true when [routine] is enabled and triggers when [packageName]
     * moves to the foreground.
     */
    fun matches(
        routine: Routine,
        packageName: String,
    ): Boolean {
        if (!routine.enabled || packageName.isBlank()) return false
        val trigger = routine.trigger as? RoutineTrigger.AppOpened ?: return false
        return trigger.packageName == packageName
    }

    /**
     * Groups enabled app-open routines by target package for fast lookup.
     *
     * Disabled routines, non-app triggers, and blank package names are omitted.
     */
    fun groupByPackage(routines: List<Routine>): Map<String, List<Routine>> =
        routines
            .mapNotNull { routine ->
                if (!routine.enabled) return@mapNotNull null
                val trigger = routine.trigger as? RoutineTrigger.AppOpened ?: return@mapNotNull null
                val packageName = trigger.packageName.trim()
                if (packageName.isEmpty()) null else packageName to routine
            }
            .groupBy(keySelector = { it.first }, valueTransform = { it.second })
}

/**
 * Debounces repeated app-open events for the same package.
 *
 * Events arriving less than [debounceMs] after the last accepted event for the
 * same package are suppressed. Different packages are tracked independently.
 *
 * @param debounceMs Minimum interval between accepted events per package.
 * @param clock Time source in milliseconds.
 */
class AppOpenTriggerDeduplicator(
    private val debounceMs: Long = DEFAULT_DEBOUNCE_MS,
    private val clock: () -> Long = { System.currentTimeMillis() },
) {
    private val lastAcceptedAt = mutableMapOf<String, Long>()

    /**
     * Returns true when [packageName] should trigger now.
     *
     * Accepted events record the current timestamp for [packageName].
     */
    @Synchronized
    fun shouldTrigger(packageName: String): Boolean {
        if (packageName.isBlank()) return false
        val now = clock()
        val last = lastAcceptedAt[packageName]
        if (last != null) {
            val elapsed = now - last
            if (elapsed >= 0L && elapsed < debounceMs) return false
        }
        lastAcceptedAt[packageName] = now
        return true
    }

    /** Drops debounce state for packages not present in [activePackages]. */
    @Synchronized
    fun retainPackages(activePackages: Set<String>) {
        lastAcceptedAt.keys.retainAll(activePackages)
    }

    companion object {
        /** Default debounce window for repeated foreground transitions. */
        const val DEFAULT_DEBOUNCE_MS = 5_000L
    }
}
