/*
 * Copyright 2026 Zero-Assist Community
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 */

package com.zeroclaw.android.routine

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test

@DisplayName("RoutineEditorValidator")
class RoutineEditorValidatorTest {
    private val created = 1_700_000_000_000L
    private val now = created + 5_000L

    @Test
    @DisplayName("builds a routine from a valid time draft")
    fun `builds routine from valid time draft`() {
        val validation = validate(validDraft())

        assertTrue(validation.isValid)
        val routine = validation.routine ?: error("Expected valid routine")
        assertEquals("routine-1", routine.id)
        assertEquals("Morning Briefing", routine.name)
        assertTrue(routine.enabled)
        assertEquals(
            RoutineTrigger.Time(minuteOfDay = 7 * 60 + 30, daysOfWeek = RoutineTrigger.Time.ALL_DAYS),
            routine.trigger,
        )
        assertEquals(RoutineConstraints(), routine.constraints)
        assertEquals(
            RoutineAction.AgentPrompt(
                agentId = null,
                promptTemplate = "Summarize today",
                notifyPolicy = RoutineNotifyPolicy.SUMMARY,
            ),
            routine.action,
        )
        assertEquals(created, routine.createdAtEpochMs)
        assertEquals(now, routine.updatedAtEpochMs)
    }

    @Test
    @DisplayName("trims name and prompt and normalizes blank agent id")
    fun `trims text fields`() {
        val draft =
            validDraft().copy(
                name = "  Focus  ",
                promptTemplate = "  Do the thing  ",
                agentId = "   ",
            )

        val routine = validate(draft).routine!!

        assertEquals("Focus", routine.name)
        assertEquals("Do the thing", routine.action.let { (it as RoutineAction.AgentPrompt).promptTemplate })
        assertEquals(null, (routine.action as RoutineAction.AgentPrompt).agentId)
    }

    @Test
    @DisplayName("rejects missing and overlong name and prompt")
    fun `rejects invalid name and prompt`() {
        val blank = validate(RoutineDraft())
        assertFalse(blank.isValid)
        assertTrue(blank.errors.containsKey(RoutineDraftError.NAME_REQUIRED))
        assertTrue(blank.errors.containsKey(RoutineDraftError.PROMPT_REQUIRED))

        val tooLong =
            validate(
                validDraft().copy(
                    name = "n".repeat(RoutineEditorValidator.MAX_NAME_LENGTH + 1),
                    promptTemplate = "p".repeat(RoutineEditorValidator.MAX_PROMPT_LENGTH + 1),
                ),
            )
        assertTrue(tooLong.errors.containsKey(RoutineDraftError.NAME_TOO_LONG))
        assertTrue(tooLong.errors.containsKey(RoutineDraftError.PROMPT_TOO_LONG))
    }

    @Test
    @DisplayName("validates time trigger days and minute range")
    fun `validates time trigger`() {
        val noDays = validate(validDraft().copy(daysOfWeek = emptySet()))
        assertTrue(noDays.errors.containsKey(RoutineDraftError.TIME_DAYS_REQUIRED))

        val badMinute = validate(validDraft().copy(minuteOfDay = 24 * 60))
        assertTrue(badMinute.errors.containsKey(RoutineDraftError.TIME_INVALID))

        val negativeMinute = validate(validDraft().copy(minuteOfDay = -1))
        assertTrue(negativeMinute.errors.containsKey(RoutineDraftError.TIME_INVALID))
    }

    @Test
    @DisplayName("builds charging trigger preserving direction")
    fun `builds charging trigger`() {
        val draft =
            validDraft().copy(
                triggerKind = RoutineTriggerKind.CHARGING,
                chargingOnConnect = false,
            )

        val routine = validate(draft).routine!!

        assertEquals(RoutineTrigger.Charging(onConnect = false), routine.trigger)
    }

    @Test
    @DisplayName("validates and trims app-opened package name")
    fun `validates app opened trigger`() {
        val missing =
            validate(
                validDraft().copy(
                    triggerKind = RoutineTriggerKind.APP_OPENED,
                    packageName = "   ",
                ),
            )
        assertTrue(missing.errors.containsKey(RoutineDraftError.PACKAGE_REQUIRED))

        val valid =
            validate(
                validDraft().copy(
                    triggerKind = RoutineTriggerKind.APP_OPENED,
                    packageName = "  com.whatsapp  ",
                ),
            )
        assertEquals(
            RoutineTrigger.AppOpened(packageName = "com.whatsapp"),
            valid.routine!!.trigger,
        )
    }

    @Test
    @DisplayName("validates notification filters and requires access flag")
    fun `validates notification trigger`() {
        val empty =
            validate(
                validDraft().copy(
                    triggerKind = RoutineTriggerKind.NOTIFICATION_POSTED,
                ),
            )
        assertTrue(empty.errors.containsKey(RoutineDraftError.NOTIFICATION_FILTER_REQUIRED))

        val longKeyword =
            validate(
                validDraft().copy(
                    triggerKind = RoutineTriggerKind.NOTIFICATION_POSTED,
                    notificationPackages = "com.whatsapp",
                    notificationKeyword = "k".repeat(RoutineEditorValidator.MAX_KEYWORD_LENGTH + 1),
                ),
            )
        assertTrue(
            longKeyword.errors.containsKey(RoutineDraftError.NOTIFICATION_KEYWORD_TOO_LONG),
        )

        val valid =
            validate(
                validDraft().copy(
                    triggerKind = RoutineTriggerKind.NOTIFICATION_POSTED,
                    notificationPackages = "com.whatsapp, org.telegram.messenger; com.whatsapp",
                    notificationKeyword = "  urgent  ",
                ),
            )
        val routine = valid.routine!!
        assertEquals(
            RoutineTrigger.NotificationPosted(
                packageNames = setOf("com.whatsapp", "org.telegram.messenger"),
                keyword = "urgent",
            ),
            routine.trigger,
        )
        assertTrue(routine.constraints.requiresNotificationAccess)

        val keywordOnly =
            validate(
                validDraft().copy(
                    triggerKind = RoutineTriggerKind.NOTIFICATION_POSTED,
                    notificationKeyword = "otp",
                ),
            )
        assertTrue(keywordOnly.isValid)
    }

    @Test
    @DisplayName("validates location label, coordinates, and radius")
    fun `validates location trigger`() {
        val missingLabel =
            validate(
                validDraft().copy(
                    triggerKind = RoutineTriggerKind.LOCATION,
                    latitude = "18.52",
                    longitude = "73.85",
                ),
            )
        assertTrue(missingLabel.errors.containsKey(RoutineDraftError.LOCATION_LABEL_REQUIRED))

        val badCoordinates =
            validate(
                locationDraft(latitude = "91", longitude = "181"),
            )
        assertTrue(
            badCoordinates.errors.containsKey(RoutineDraftError.LOCATION_COORDINATES_INVALID),
        )

        val badRadius = validate(locationDraft(radius = "10001"))
        assertTrue(badRadius.errors.containsKey(RoutineDraftError.LOCATION_RADIUS_INVALID))

        val zeroRadius = validate(locationDraft(radius = "0"))
        assertTrue(zeroRadius.errors.containsKey(RoutineDraftError.LOCATION_RADIUS_INVALID))

        val valid = validate(locationDraft(enter = false))
        val routine = valid.routine!!
        assertEquals(
            RoutineTrigger.Location(
                place = RoutinePlace(
                    label = "Home",
                    latitude = 18.52,
                    longitude = 73.85,
                    radiusMeters = 150f,
                ),
                enter = false,
            ),
            routine.trigger,
        )
        assertFalse(routine.constraints.requiresNotificationAccess)
    }

    @Test
    @DisplayName("validates constraint active days, hours, interval, and max runs")
    fun `validates constraints`() {
        val noDays = validate(validDraft().copy(activeDays = emptySet()))
        assertTrue(noDays.errors.containsKey(RoutineDraftError.ACTIVE_DAYS_REQUIRED))

        val invalidDays = validate(validDraft().copy(activeDays = setOf(0, 8)))
        assertTrue(invalidDays.errors.containsKey(RoutineDraftError.ACTIVE_DAYS_REQUIRED))

        val equalHours =
            validate(
                validDraft().copy(
                    activeHoursEnabled = true,
                    activeHoursStart = 8,
                    activeHoursEnd = 8,
                ),
            )
        assertTrue(equalHours.errors.containsKey(RoutineDraftError.ACTIVE_HOURS_INVALID))

        val outOfRangeHours =
            validate(
                validDraft().copy(
                    activeHoursEnabled = true,
                    activeHoursStart = 24,
                    activeHoursEnd = 8,
                ),
            )
        assertTrue(outOfRangeHours.errors.containsKey(RoutineDraftError.ACTIVE_HOURS_INVALID))

        val disabledHours =
            validate(
                validDraft().copy(
                    activeHoursEnabled = false,
                    activeHoursStart = 99,
                    activeHoursEnd = 99,
                ),
            )
        assertTrue(disabledHours.isValid)
        assertEquals(null, disabledHours.routine!!.constraints.activeHoursStart)

        val overnight =
            validate(
                validDraft().copy(
                    activeHoursEnabled = true,
                    activeHoursStart = 22,
                    activeHoursEnd = 6,
                ),
            )
        assertEquals(22, overnight.routine!!.constraints.activeHoursStart)
        assertEquals(6, overnight.routine.constraints.activeHoursEnd)

        val badInterval = validate(validDraft().copy(minIntervalMinutes = "-1"))
        assertTrue(badInterval.errors.containsKey(RoutineDraftError.MIN_INTERVAL_INVALID))

        val nonNumericInterval = validate(validDraft().copy(minIntervalMinutes = "abc"))
        assertTrue(nonNumericInterval.errors.containsKey(RoutineDraftError.MIN_INTERVAL_INVALID))

        val zeroInterval = validate(validDraft().copy(minIntervalMinutes = "0"))
        assertEquals(0, zeroInterval.routine!!.constraints.minIntervalMinutes)

        val badMaxRuns = validate(validDraft().copy(maxRunsPerDay = "0"))
        assertTrue(badMaxRuns.errors.containsKey(RoutineDraftError.MAX_RUNS_INVALID))

        val nonNumericMax = validate(validDraft().copy(maxRunsPerDay = "many"))
        assertTrue(nonNumericMax.errors.containsKey(RoutineDraftError.MAX_RUNS_INVALID))

        val validOne = validate(validDraft().copy(maxRunsPerDay = "1"))
        assertEquals(1, validOne.routine!!.constraints.maxRunsPerDay)
    }

    @Test
    @DisplayName("round-trips every trigger kind through toDraft and validate")
    fun `round trips every trigger kind`() {
        val timeRoutine =
            routine(
                trigger = RoutineTrigger.Time(minuteOfDay = 10 * 60, daysOfWeek = setOf(1, 3, 5)),
                constraints =
                    RoutineConstraints(
                        activeDays = setOf(1, 2, 3, 4, 5),
                        activeHoursStart = 22,
                        activeHoursEnd = 6,
                        minIntervalMinutes = 30,
                        maxRunsPerDay = 4,
                        requireCharging = true,
                        requireNetwork = false,
                    ),
                action =
                    RoutineAction.AgentPrompt(
                        agentId = "agent-1",
                        promptTemplate = "Prompt",
                        notifyPolicy = RoutineNotifyPolicy.FULL,
                    ),
            )
        assertEquals(timeRoutine, roundTrip(timeRoutine))

        val charging =
            routine(trigger = RoutineTrigger.Charging(onConnect = false))
        assertEquals(charging, roundTrip(charging))

        val appOpened =
            routine(trigger = RoutineTrigger.AppOpened(packageName = "com.whatsapp"))
        assertEquals(appOpened, roundTrip(appOpened))

        val notification =
            routine(
                trigger =
                    RoutineTrigger.NotificationPosted(
                        packageNames = setOf("com.whatsapp", "com.telegram"),
                        keyword = "urgent",
                    ),
                constraints = RoutineConstraints(requiresNotificationAccess = true),
            )
        assertEquals(notification, roundTrip(notification))

        val location =
            routine(
                trigger =
                    RoutineTrigger.Location(
                        place = RoutinePlace("Home", 18.52, 73.85, 150f),
                        enter = false,
                    ),
            )
        assertEquals(location, roundTrip(location))
    }

    private fun validate(draft: RoutineDraft): RoutineDraftValidation =
        RoutineEditorValidator.validate(
            draft = draft,
            id = "routine-1",
            createdAtEpochMs = created,
            nowEpochMs = now,
        )

    private fun validDraft(): RoutineDraft =
        RoutineDraft(
            name = "Morning Briefing",
            triggerKind = RoutineTriggerKind.TIME,
            minuteOfDay = 7 * 60 + 30,
            daysOfWeek = RoutineTrigger.Time.ALL_DAYS,
            promptTemplate = "Summarize today",
        )

    private fun locationDraft(
        latitude: String = "18.52",
        longitude: String = "73.85",
        radius: String = "150",
        enter: Boolean = true,
    ): RoutineDraft =
        validDraft().copy(
            triggerKind = RoutineTriggerKind.LOCATION,
            placeLabel = "Home",
            latitude = latitude,
            longitude = longitude,
            radiusMeters = radius,
            locationEnter = enter,
        )

    private fun roundTrip(routine: Routine): Routine {
        val validation =
            RoutineEditorValidator.validate(
                draft = routine.toDraft(),
                id = routine.id,
                createdAtEpochMs = routine.createdAtEpochMs,
                nowEpochMs = routine.updatedAtEpochMs,
            )
        assertTrue(validation.isValid, validation.errors.toString())
        return validation.routine!!
    }

    private fun routine(
        trigger: RoutineTrigger,
        constraints: RoutineConstraints = RoutineConstraints(),
        action: RoutineAction = RoutineAction.AgentPrompt(promptTemplate = "Prompt"),
    ): Routine =
        Routine(
            id = "routine-1",
            name = "Test Routine",
            enabled = true,
            trigger = trigger,
            constraints = constraints,
            action = action,
            createdAtEpochMs = created,
            updatedAtEpochMs = now,
        )
}
