/*
 * Copyright 2026 Zero-Assist Community
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 */

package com.zeroclaw.android.routine

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test

@DisplayName("RoutineJson")
class RoutineJsonTest {
    @Test
    @DisplayName("round-trips time trigger with defaults")
    fun `round trips time trigger`() {
        val trigger = RoutineTrigger.Time(minuteOfDay = 8 * 60, daysOfWeek = setOf(1, 2, 3, 4, 5))
        val decoded = RoutineJson.decodeTrigger(RoutineJson.encodeTrigger(trigger))
        assertEquals(trigger, decoded)
    }

    @Test
    @DisplayName("round-trips app opened trigger")
    fun `round trips app opened trigger`() {
        val trigger = RoutineTrigger.AppOpened(packageName = "com.whatsapp")
        assertEquals(trigger, RoutineJson.decodeTrigger(RoutineJson.encodeTrigger(trigger)))
    }

    @Test
    @DisplayName("round-trips notification posted trigger")
    fun `round trips notification trigger`() {
        val trigger =
            RoutineTrigger.NotificationPosted(
                packageNames = setOf("com.whatsapp", "org.telegram.messenger"),
                keyword = "urgent",
            )
        assertEquals(trigger, RoutineJson.decodeTrigger(RoutineJson.encodeTrigger(trigger)))
    }

    @Test
    @DisplayName("round-trips charging trigger")
    fun `round trips charging trigger`() {
        val trigger = RoutineTrigger.Charging(onConnect = false)
        assertEquals(trigger, RoutineJson.decodeTrigger(RoutineJson.encodeTrigger(trigger)))
    }

    @Test
    @DisplayName("round-trips location trigger")
    fun `round trips location trigger`() {
        val trigger =
            RoutineTrigger.Location(
                place = RoutinePlace(label = "Home", latitude = 18.52, longitude = 73.85, radiusMeters = 120f),
                enter = true,
            )
        assertEquals(trigger, RoutineJson.decodeTrigger(RoutineJson.encodeTrigger(trigger)))
    }

    @Test
    @DisplayName("round-trips constraints with defaults preserved")
    fun `round trips constraints`() {
        val constraints =
            RoutineConstraints(
                activeDays = setOf(1, 3, 5),
                activeHoursStart = 22,
                activeHoursEnd = 6,
                minIntervalMinutes = 30,
                maxRunsPerDay = 4,
                requireCharging = true,
                requireNetwork = false,
                requiresNotificationAccess = true,
            )
        assertEquals(
            constraints,
            RoutineJson.decodeConstraints(RoutineJson.encodeConstraints(constraints)),
        )
    }

    @Test
    @DisplayName("round-trips agent prompt action")
    fun `round trips action`() {
        val action =
            RoutineAction.AgentPrompt(
                agentId = "agent-1",
                promptTemplate = "Summarize unread messages",
                notifyPolicy = RoutineNotifyPolicy.FULL,
            )
        assertEquals(action, RoutineJson.decodeAction(RoutineJson.encodeAction(action)))
    }

    @Test
    @DisplayName("uses readable type discriminator in JSON")
    fun `uses type discriminator`() {
        val raw = RoutineJson.encodeTrigger(RoutineTrigger.Charging(onConnect = true))
        assertTrue(raw.contains("\"type\":\"charging\""), "Unexpected JSON: $raw")
    }
}
