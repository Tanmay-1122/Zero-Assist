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

@DisplayName("RoutineTemplates")
class RoutineTemplatesTest {
    @Test
    @DisplayName("provides unique starter templates with supported triggers")
    fun `templates are well formed`() {
        assertTrue(RoutineTemplates.all.isNotEmpty())
        assertEquals(
            RoutineTemplates.all.size,
            RoutineTemplates.all.map { it.id }.toSet().size,
        )

        RoutineTemplates.all.forEach { template ->
            assertTrue(template.id.isNotBlank())
            assertTrue(template.title.isNotBlank())
            assertTrue(template.description.isNotBlank())
            assertTrue(template.promptTemplate.isNotBlank())
            assertTrue(
                template.trigger is RoutineTrigger.Time ||
                    template.trigger is RoutineTrigger.Charging,
                "Template ${template.id} should use a permission-free trigger",
            )
        }
    }

    @Test
    @DisplayName("creates enabled master-agent routine from template")
    fun `creates routine from template`() {
        val template = RoutineTemplates.all.first()
        val routine =
            RoutineTemplates.createRoutine(
                template = template,
                id = "routine-1",
                nowEpochMs = 1234L,
            )

        assertEquals("routine-1", routine.id)
        assertEquals(template.title, routine.name)
        assertTrue(routine.enabled)
        assertEquals(template.trigger, routine.trigger)
        assertEquals(RoutineConstraints(), routine.constraints)
        assertEquals(
            RoutineAction.AgentPrompt(
                agentId = null,
                promptTemplate = template.promptTemplate,
                notifyPolicy = template.notifyPolicy,
            ),
            routine.action,
        )
        assertEquals(1234L, routine.createdAtEpochMs)
        assertEquals(1234L, routine.updatedAtEpochMs)
    }

    @Test
    @DisplayName("templates cover daily, weekday, and charging schedules")
    fun `templates include time and charging presets`() {
        val triggers = RoutineTemplates.all.map { it.trigger }
        assertTrue(triggers.any { it is RoutineTrigger.Charging })
        assertTrue(triggers.filterIsInstance<RoutineTrigger.Time>().any { it.daysOfWeek == setOf(1, 2, 3, 4, 5) })
        assertTrue(triggers.filterIsInstance<RoutineTrigger.Time>().any { it.daysOfWeek == RoutineTrigger.Time.ALL_DAYS })
    }
}
