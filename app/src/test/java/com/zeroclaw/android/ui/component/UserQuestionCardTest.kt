/*
 * Copyright 2026 Zero-Assist Community
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 */

package com.zeroclaw.android.ui.component

import com.zeroclaw.android.service.askuser.AskUserSurface
import com.zeroclaw.android.service.askuser.PendingUserQuestion
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test

@DisplayName("Ask-user question card formatting and delegated answer mode")
class UserQuestionCardTest {
    @Test
    @DisplayName("countdown formats minutes with zero-padded seconds and clamps negatives")
    fun `countdown formats minutes and zero padded seconds`() {
        assertEquals("0:00 left", formatCountdown(0L))
        assertEquals("0:00 left", formatCountdown(-500L))
        assertEquals("0:05 left", formatCountdown(5_000L))
        assertEquals("1:05 left", formatCountdown(65_000L))
        assertEquals("12:00 left", formatCountdown(720_000L))
    }

    @Test
    @DisplayName("composer banner collapses whitespace and truncates at forty characters")
    fun `banner label collapses whitespace and truncates to forty characters`() {
        assertEquals("Answering: Which plan?", answerBannerLabel("  Which\n plan?  "))

        val longQuestion = "A".repeat(60)
        assertEquals(
            "Answering: " + "A".repeat(39) + "\u2026",
            answerBannerLabel(longQuestion),
        )

        val exactFit = "B".repeat(40)
        assertEquals("Answering: $exactFit", answerBannerLabel(exactFit))
    }

    @Test
    @DisplayName("controller overwrites on re-activation and clears only its own question")
    fun `controller activates, overwrites, and clears only matching question ids`() {
        val controller = CustomAnswerModeController()
        val first = question(id = "q1")
        val second = question(id = "q2")

        controller.activate(first)
        assertSame(first, controller.activeQuestion)

        controller.activate(second)
        assertSame(second, controller.activeQuestion)

        controller.clearIfMatches("q1")
        assertSame(second, controller.activeQuestion)

        controller.clearIfMatches("q2")
        assertNull(controller.activeQuestion)

        controller.activate(first)
        controller.clear()
        assertNull(controller.activeQuestion)
    }

    private fun question(id: String) =
        PendingUserQuestion(
            id = id,
            surface = AskUserSurface.TERMINAL,
            scopeId = "terminal",
            question = "Pick one?",
            options = emptyList(),
            askedAtMillis = 1_000L,
            expiresAtMillis = 10_000L,
        )
}
