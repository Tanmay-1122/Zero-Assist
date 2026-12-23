/*
 * Copyright 2026 Zero-Assist Community
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 */

package com.zeroclaw.android.routine

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test

@DisplayName("RoutineTemplateRenderer")
class RoutineTemplateRendererTest {
    @Test
    @DisplayName("substitutes known variables and tolerates whitespace")
    fun `substitutes variables`() {
        val template = "At {{time}} on {{ date }}, open {{trigger.package}}."
        val rendered =
            RoutineTemplateRenderer.render(
                template,
                mapOf("time" to "08:00", "date" to "Monday", "trigger.package" to "com.whatsapp"),
            )
        assertEquals("At 08:00 on Monday, open com.whatsapp.", rendered)
    }

    @Test
    @DisplayName("leaves unknown variables untouched")
    fun `leaves unknown untouched`() {
        val rendered =
            RoutineTemplateRenderer.render(
                "Summarize {{notifications}} for {{missing}}",
                mapOf("notifications" to "3 messages"),
            )
        assertEquals("Summarize 3 messages for {{missing}}", rendered)
    }

    @Test
    @DisplayName("lists variables used")
    fun `lists variables used`() {
        assertEquals(
            setOf("time", "trigger.type"),
            RoutineTemplateRenderer.variablesUsed("{{time}} {{ trigger.type }} {{time}}"),
        )
    }
}
