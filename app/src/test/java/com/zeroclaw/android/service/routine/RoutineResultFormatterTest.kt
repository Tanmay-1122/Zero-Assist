/*
 * Copyright 2026 Zero-Assist Community
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 */

package com.zeroclaw.android.service.routine

import com.zeroclaw.android.routine.RoutineNotifyPolicy
import com.zeroclaw.android.routine.RoutineRunStatus
import com.zeroclaw.android.routine.RoutineTriggerSource
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test

@DisplayName("RoutineResultFormatting and work data")
class RoutineResultFormatterTest {
    @Test
    @DisplayName("truncates long text with ellipsis and collapses whitespace")
    fun `truncate adds ellipsis`() {
        assertEquals("hello world", RoutineResultFormatter.truncate("  hello \n world  ", 50))
        val truncated = RoutineResultFormatter.truncate("abcdefghij", 8)
        assertEquals("abcde...", truncated)
        assertEquals(8, truncated.length)
        assertEquals("", RoutineResultFormatter.truncate("abc", 0))
    }

    @Test
    @DisplayName("summary and full notification content respect policy")
    fun `notification content policies`() {
        val longText = "line ".repeat(100).trim()
        val summary =
            RoutineResultFormatter.buildNotification(
                routineName = "Morning Briefing",
                status = RoutineRunStatus.SUCCESS,
                resultSummary = longText,
                errorMessage = null,
                policy = RoutineNotifyPolicy.SUMMARY,
            )
        val full =
            RoutineResultFormatter.buildNotification(
                routineName = "Morning Briefing",
                status = RoutineRunStatus.SUCCESS,
                resultSummary = longText,
                errorMessage = null,
                policy = RoutineNotifyPolicy.FULL,
            )
        val silent =
            RoutineResultFormatter.buildNotification(
                routineName = "Morning Briefing",
                status = RoutineRunStatus.SUCCESS,
                resultSummary = longText,
                errorMessage = null,
                policy = RoutineNotifyPolicy.SILENT,
            )

        assertNotNull(summary)
        assertTrue(summary!!.text.length <= RoutineResultFormatter.MAX_SUMMARY_CHARS)
        assertNull(summary.expandedText)
        assertNotNull(full)
        assertTrue(full!!.expandedText!!.length <= RoutineResultFormatter.MAX_FULL_CHARS)
        assertTrue(full.expandedText!!.length > full.text.length)
        assertNull(silent)
    }

    @Test
    @DisplayName("failure notification uses readable error and skipped produces none")
    fun `failure and skipped notifications`() {
        val failure =
            RoutineResultFormatter.buildNotification(
                routineName = "Morning Briefing",
                status = RoutineRunStatus.FAILED,
                resultSummary = null,
                errorMessage = "No API key configured",
                policy = RoutineNotifyPolicy.SUMMARY,
            )
        val skipped =
            RoutineResultFormatter.buildNotification(
                routineName = "Morning Briefing",
                status = RoutineRunStatus.SKIPPED,
                resultSummary = null,
                errorMessage = "Skipped",
                policy = RoutineNotifyPolicy.SUMMARY,
            )

        assertEquals("Morning Briefing failed", failure?.title)
        assertEquals("No API key configured", failure?.text)
        assertNull(skipped)
    }

    @Test
    @DisplayName("redacts sensitive payload keys when writing run metadata")
    fun `payload redactor`() {
        assertEquals(
            "manual",
            RoutinePayloadRedactor.summary(RoutineTriggerSource.MANUAL, emptyMap()),
        )
        assertEquals(
            "onConnect=true; package=com.app; text=[redacted]",
            RoutinePayloadRedactor.summary(
                RoutineTriggerSource.CHARGING,
                mapOf("onConnect" to "true", "package" to "com.app", "text" to "secret"),
            ),
        )
    }

    @Test
    @DisplayName("request codec round-trips payload and rejects malformed input")
    fun `request codec round trip`() {
        val request =
            RoutineExecutionRequest(
                routineId = "routine-1",
                runId = "run-1",
                source = RoutineTriggerSource.NOTIFICATION,
                payload = mapOf("package" to "com.whatsapp"),
            )

        val encoded = RoutineExecutionRequestCodec.encode(request)

        assertEquals(request, RoutineExecutionRequestCodec.decode(encoded))
        assertNull(RoutineExecutionRequestCodec.decode(mapOf("routine_id" to "routine-1")))
        assertNull(RoutineExecutionRequestCodec.decode(encoded + ("source" to "BOGUS")))
    }

    @Test
    @DisplayName("notification ids are stable and non-negative")
    fun `notification id stable`() {
        val first = RoutineNotificationManager.notificationIdFor("routine-1")
        val second = RoutineNotificationManager.notificationIdFor("routine-1")
        assertEquals(first, second)
        assertTrue(first >= 0)
    }

    @Test
    @DisplayName("charging trigger matcher requires enabled matching direction")
    fun `charging trigger matcher`() {
        val connectRoutine =
            com.zeroclaw.android.routine.Routine(
                id = "r1",
                name = "Connect",
                enabled = true,
                trigger = com.zeroclaw.android.routine.RoutineTrigger.Charging(onConnect = true),
                action = com.zeroclaw.android.routine.RoutineAction.AgentPrompt(promptTemplate = "Hi"),
                createdAtEpochMs = 1L,
                updatedAtEpochMs = 2L,
            )
        val disabled = connectRoutine.copy(id = "r2", enabled = false)
        val timeRoutine =
            connectRoutine.copy(
                id = "r3",
                trigger = com.zeroclaw.android.routine.RoutineTrigger.Time(minuteOfDay = 60),
            )

        assertTrue(RoutineTriggerMatcher.matchesCharging(connectRoutine, onConnect = true))
        assertEquals(false, RoutineTriggerMatcher.matchesCharging(connectRoutine, onConnect = false))
        assertEquals(false, RoutineTriggerMatcher.matchesCharging(disabled, onConnect = true))
        assertEquals(false, RoutineTriggerMatcher.matchesCharging(timeRoutine, onConnect = true))
    }

    @Test
    @DisplayName("reschedule receiver handles boot, timezone, and time changes")
    fun `reschedule receiver actions`() {
        assertTrue(android.content.Intent.ACTION_BOOT_COMPLETED in RoutineRescheduleReceiver.HANDLED_ACTIONS)
        assertTrue(android.content.Intent.ACTION_TIMEZONE_CHANGED in RoutineRescheduleReceiver.HANDLED_ACTIONS)
        assertTrue(android.content.Intent.ACTION_TIME_CHANGED in RoutineRescheduleReceiver.HANDLED_ACTIONS)
        assertEquals(3, RoutineRescheduleReceiver.HANDLED_ACTIONS.size)
    }
}
