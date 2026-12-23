/*
 * Copyright 2026 Zero-Assist Community
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 */

package com.zeroclaw.android.service.routine

import com.zeroclaw.android.routine.RoutineNotifyPolicy
import com.zeroclaw.android.routine.RoutineTrigger
import com.zeroclaw.android.routine.RoutineTriggerKind
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test

@DisplayName("RoutineToolRequestParser")
class RoutineToolRequestParserTest {
    @Test
    @DisplayName("natural-language 11pm time maps to minute 1380 and infers time trigger")
    fun `parses 11pm time and infers time trigger`() {
        val request = parseOk("""{"action":"create","time_of_day":"11pm"}""")

        assertEquals(RoutineToolAction.CREATE, request.action)
        assertEquals(RoutineTriggerKind.TIME, request.triggerType)
        assertEquals(1380, request.minuteOfDay)
        assertNull(request.daysOfWeek)
    }

    @Test
    @DisplayName("weekday preset and explicit day arrays parse")
    fun `parses weekday preset and explicit day arrays`() {
        val weekdays =
            parseOk(
                """{"action":"create","time_of_day":"8:00am","days_of_week":"weekdays"}""",
            )
        assertEquals(480, weekdays.minuteOfDay)
        assertEquals(setOf(1, 2, 3, 4, 5), weekdays.daysOfWeek)
        assertEquals(RoutineTriggerKind.TIME, weekdays.triggerType)

        val weekend =
            parseOk(
                """{"action":"create","minute_of_day":540,"days_of_week":[6,7]}""",
            )
        assertEquals(540, weekend.minuteOfDay)
        assertEquals(setOf(6, 7), weekend.daysOfWeek)
        assertEquals(RoutineTriggerKind.TIME, weekend.triggerType)

        val daily = parseOk("""{"action":"create","days_of_week":"daily"}""")
        assertEquals(RoutineTrigger.Time.ALL_DAYS, daily.daysOfWeek)
    }

    @Test
    @DisplayName("charging fields infer charging trigger and support disconnect")
    fun `parses charging trigger fields`() {
        val inferred = parseOk("""{"action":"create","charging_on_connect":false}""")
        assertEquals(RoutineTriggerKind.CHARGING, inferred.triggerType)
        assertEquals(false, inferred.chargingOnConnect)

        val explicit = parseOk("""{"action":"create","trigger_type":"charging"}""")
        assertEquals(RoutineTriggerKind.CHARGING, explicit.triggerType)
        assertNull(explicit.chargingOnConnect)
    }

    @Test
    @DisplayName("app, notification, and location trigger fields parse")
    fun `parses app notification and location fields`() {
        val app = parseOk("""{"action":"create","app_package":"com.example.app"}""")
        assertEquals(RoutineTriggerKind.APP_OPENED, app.triggerType)
        assertEquals("com.example.app", app.appPackage)

        val notification =
            parseOk(
                """{"action":"create","notification_packages":["com.example.chat","com.example.mail"],"notification_keyword":"urgent"}""",
            )
        assertEquals(RoutineTriggerKind.NOTIFICATION_POSTED, notification.triggerType)
        assertEquals(listOf("com.example.chat", "com.example.mail"), notification.notificationPackages)
        assertEquals("urgent", notification.notificationKeyword)
        assertTrue(notification.hasNotificationPackages)
        assertTrue(notification.hasNotificationKeyword)

        val location =
            parseOk(
                """{"action":"create","place_label":"Home","latitude":37.77,"longitude":-122.42,"radius_meters":150,"location_enter":false,"trigger_type":"location"}""",
            )
        assertEquals(RoutineTriggerKind.LOCATION, location.triggerType)
        assertEquals("Home", location.placeLabel)
        assertEquals(37.77, location.latitude)
        assertEquals(-122.42, location.longitude)
        assertEquals(150f, location.radiusMeters)
        assertEquals(false, location.locationEnter)
    }

    @Test
    @DisplayName("update tracks explicit nulls for clearable fields")
    fun `tracks explicit null presence on update`() {
        val request =
            parseOk(
                """{"action":"update","routine_id":"r1","agent_id":null,"notification_keyword":null,"notification_packages":null,"active_hours_start":null}""",
            )

        assertEquals(RoutineToolAction.UPDATE, request.action)
        assertEquals("r1", request.routineId)
        assertTrue(request.hasAgentId)
        assertNull(request.agentId)
        assertTrue(request.hasNotificationKeyword)
        assertNull(request.notificationKeyword)
        assertTrue(request.hasNotificationPackages)
        assertNull(request.notificationPackages)
        assertTrue(request.hasActiveHoursStart)
        assertNull(request.activeHoursStart)
        assertFalse(request.hasActiveHoursEnd)
        assertNull(request.name)
        assertNull(request.triggerType)
    }

    @Test
    @DisplayName("omitted fields are distinguishable from explicit nulls")
    fun `omitted fields are null without presence flags`() {
        val request = parseOk("""{"action":"list"}""")

        assertFalse(request.hasAgentId)
        assertFalse(request.hasAgentName)
        assertFalse(request.hasNotificationKeyword)
        assertFalse(request.hasNotificationPackages)
        assertFalse(request.hasActiveHoursStart)
        assertFalse(request.hasActiveHoursEnd)
        assertNull(request.routineId)
        assertNull(request.triggerType)
    }

    @Test
    @DisplayName("constraints and action fields parse with validation ranges")
    fun `parses constraints and action fields`() {
        val request =
            parseOk(
                """
                {
                  "action": "create",
                  "trigger_type": "charging",
                  "name": "Morning brief",
                  "enabled": false,
                  "agent_id": "agent-2",
                  "prompt_template": "Summarize my day",
                  "notify_policy": "FULL",
                  "active_hours_start": 22,
                  "active_hours_end": 6,
                  "active_days": "weekdays",
                  "min_interval_minutes": 0,
                  "max_runs_per_day": 5,
                  "require_charging": true,
                  "require_network": false,
                  "requires_notification_access": false
                }
                """.trimIndent(),
            )

        assertEquals("Morning brief", request.name)
        assertEquals(false, request.enabled)
        assertTrue(request.hasAgentId)
        assertEquals("agent-2", request.agentId)
        assertEquals("Summarize my day", request.promptTemplate)
        assertEquals(RoutineNotifyPolicy.FULL, request.notifyPolicy)
        assertEquals(22, request.activeHoursStart)
        assertEquals(6, request.activeHoursEnd)
        assertEquals(setOf(1, 2, 3, 4, 5), request.activeDays)
        assertEquals(0, request.minIntervalMinutes)
        assertEquals(5, request.maxRunsPerDay)
        assertEquals(true, request.requireCharging)
        assertEquals(false, request.requireNetwork)
    }

    @Test
    @DisplayName("every management action wire name parses")
    fun `parses every management action`() {
        val expected =
            mapOf(
                "list" to RoutineToolAction.LIST,
                "get" to RoutineToolAction.GET,
                "create" to RoutineToolAction.CREATE,
                "update" to RoutineToolAction.UPDATE,
                "delete" to RoutineToolAction.DELETE,
                "enable" to RoutineToolAction.ENABLE,
                "disable" to RoutineToolAction.DISABLE,
            )
        for ((wire, action) in expected) {
            val request = parseOk("""{"action":"$wire","routine_id":"r1"}""")
            assertEquals(action, request.action)
            assertEquals("r1", request.routineId)
        }
        assertEquals(RoutineToolAction.CREATE, parseOk("""{"action":" CREATE "}""").action)
    }

    @Test
    @DisplayName("malformed JSON and missing or unknown action return structured errors")
    fun `rejects malformed json and missing or unknown action`() {
        val malformed = RoutineToolRequestParser.parse("{not json")
        assertTrue(malformed is RoutineToolParseResult.Error)

        val missingAction = parseError("""{"name":"x"}""")
        assertTrue(missingAction.fieldErrors["action"].orEmpty().contains("required"))

        val unknown = parseError("""{"action":"explode"}""")
        assertTrue(unknown.fieldErrors["action"].orEmpty().contains("Unsupported action"))

        val unknownTrigger = parseError("""{"action":"list","trigger_type":"weird"}""")
        assertTrue(unknownTrigger.fieldErrors["trigger_type"].orEmpty().contains("Unsupported"))

        val unknownPolicy = parseError("""{"action":"list","notify_policy":"loud"}""")
        assertTrue(unknownPolicy.fieldErrors["notify_policy"].orEmpty().contains("Unsupported"))
    }

    @Test
    @DisplayName("invalid field values report field errors")
    fun `rejects invalid field values`() {
        assertNotNull(parseError("""{"action":"create","time_of_day":"25pm"}""").fieldErrors["time_of_day"])
        assertNotNull(parseError("""{"action":"create","minute_of_day":2000}""").fieldErrors["minute_of_day"])
        assertNotNull(
            parseError("""{"action":"create","minute_of_day":600,"time_of_day":"11pm"}""")
                .fieldErrors["minute_of_day"],
        )
        assertNotNull(parseError("""{"action":"create","days_of_week":[0,8]}""").fieldErrors["days_of_week"])
        assertNotNull(
            parseError("""{"action":"create","days_of_week":"funday"}""")
                .fieldErrors["days_of_week"],
        )
        assertNotNull(
            parseError("""{"action":"create","charging_on_connect":"yes"}""")
                .fieldErrors["charging_on_connect"],
        )
        assertNotNull(
            parseError("""{"action":"create","trigger_type":"charging","active_hours_start":24}""")
                .fieldErrors["active_hours_start"],
        )
        assertNotNull(
            parseError("""{"action":"create","min_interval_minutes":-1}""")
                .fieldErrors["min_interval_minutes"],
        )
        assertNotNull(
            parseError("""{"action":"create","max_runs_per_day":0}""")
                .fieldErrors["max_runs_per_day"],
        )
        assertNotNull(
            parseError("""{"action":"create","latitude":"north"}""")
                .fieldErrors["latitude"],
        )
    }

    @Test
    @DisplayName("mixed trigger fields require trigger_type and mismatches are rejected")
    fun `rejects mixed or mismatched trigger fields`() {
        val mixed =
            parseError("""{"action":"create","time_of_day":"8am","charging_on_connect":true}""")
        assertTrue(mixed.fieldErrors["trigger_type"].orEmpty().contains("Specify trigger_type"))

        val mismatch =
            parseError("""{"action":"create","trigger_type":"time","charging_on_connect":true}""")
        assertTrue(mismatch.fieldErrors["trigger_type"].orEmpty().contains("do not match"))

        val explicitNullsIgnored =
            parseOk(
                """{"action":"create","trigger_type":"time","time_of_day":"8am","charging_on_connect":null,"app_package":null,"notification_packages":null,"notification_keyword":null,"place_label":null}""",
            )
        assertEquals(RoutineTriggerKind.TIME, explicitNullsIgnored.triggerType)
        assertEquals(480, explicitNullsIgnored.minuteOfDay)
    }

    @Test
    @DisplayName("clock parser handles 12-hour and 24-hour formats")
    fun `parses friendly clock times`() {
        assertEquals(1380, RoutineToolRequestParser.parseClockTime("11pm"))
        assertEquals(0, RoutineToolRequestParser.parseClockTime("12am"))
        assertEquals(720, RoutineToolRequestParser.parseClockTime("12pm"))
        assertEquals(510, RoutineToolRequestParser.parseClockTime("8:30am"))
        assertEquals(1380, RoutineToolRequestParser.parseClockTime("23:00"))
        assertEquals(0, RoutineToolRequestParser.parseClockTime("0:00"))
        assertEquals(420, RoutineToolRequestParser.parseClockTime("7"))
        assertEquals(1439, RoutineToolRequestParser.parseClockTime("23:59"))
        assertNull(RoutineToolRequestParser.parseClockTime("24:00"))
        assertNull(RoutineToolRequestParser.parseClockTime("13pm"))
        assertNull(RoutineToolRequestParser.parseClockTime("8:60"))
        assertNull(RoutineToolRequestParser.parseClockTime("11pm tomorrow"))
    }

    private fun parseOk(json: String): RoutineToolRequest {
        val result = RoutineToolRequestParser.parse(json)
        return (result as RoutineToolParseResult.Success).request
    }

    private fun parseError(json: String): RoutineToolParseResult.Error =
        RoutineToolRequestParser.parse(json) as RoutineToolParseResult.Error
}
