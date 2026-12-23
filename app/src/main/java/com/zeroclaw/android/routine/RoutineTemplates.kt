/*
 * Copyright 2026 Zero-Assist Community
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 */

package com.zeroclaw.android.routine

/**
 * A starter routine shown in the empty state of the Routines screen.
 *
 * Templates stick to time and charging triggers so every starter routine can
 * be armed without additional permissions.
 *
 * @property id Stable template identifier.
 * @property title Suggested routine name.
 * @property description One-line explanation shown in the UI.
 * @property trigger Preconfigured trigger.
 * @property promptTemplate Prompt sent to the master agent.
 * @property notifyPolicy How the result notification is surfaced.
 */
data class RoutineTemplate(
    val id: String,
    val title: String,
    val description: String,
    val trigger: RoutineTrigger,
    val promptTemplate: String,
    val notifyPolicy: RoutineNotifyPolicy = RoutineNotifyPolicy.SUMMARY,
)

/**
 * Built-in starter routine templates.
 */
object RoutineTemplates {
    /** All available templates in display order. */
    val all: List<RoutineTemplate> =
        listOf(
            RoutineTemplate(
                id = "morning_briefing",
                title = "Morning Briefing",
                description = "Daily at 07:30 — plan the day ahead",
                trigger = RoutineTrigger.Time(minuteOfDay = 7 * 60 + 30),
                promptTemplate =
                    "Give me a concise morning briefing for {{date}}. " +
                        "Highlight the top priorities I should focus on today.",
            ),
            RoutineTemplate(
                id = "evening_review",
                title = "Evening Review",
                description = "Daily at 21:00 — reflect and prepare for tomorrow",
                trigger = RoutineTrigger.Time(minuteOfDay = 21 * 60),
                promptTemplate =
                    "Review my day so far and suggest one improvement for tomorrow. " +
                        "Keep it under 5 sentences.",
            ),
            RoutineTemplate(
                id = "weekday_focus",
                title = "Weekday Focus",
                description = "Weekdays at 08:00 — pick a single focus",
                trigger =
                    RoutineTrigger.Time(
                        minuteOfDay = 8 * 60,
                        daysOfWeek = setOf(1, 2, 3, 4, 5),
                    ),
                promptTemplate =
                    "Suggest one focused task for my workday today ({{date}}). " +
                        "Explain in two sentences why it matters.",
            ),
            RoutineTemplate(
                id = "weekly_planning",
                title = "Weekly Planning",
                description = "Sundays at 18:00 — map out the coming week",
                trigger =
                    RoutineTrigger.Time(
                        minuteOfDay = 18 * 60,
                        daysOfWeek = setOf(7),
                    ),
                promptTemplate =
                    "Help me plan the week ahead starting {{date}}. " +
                        "List three priorities and a simple day-by-day outline.",
            ),
            RoutineTemplate(
                id = "charging_catchup",
                title = "Charging Catch-Up",
                description = "When charger connects — summarize pending items",
                trigger = RoutineTrigger.Charging(onConnect = true),
                promptTemplate =
                    "While I'm charging, summarize any pending tasks or reminders " +
                        "I should address next.",
            ),
        )

    /**
     * Creates a persisted-ready [Routine] from a [template].
     *
     * @param template Template to instantiate.
     * @param id Unique identifier for the new routine.
     * @param nowEpochMs Creation timestamp in epoch milliseconds.
     */
    fun createRoutine(
        template: RoutineTemplate,
        id: String,
        nowEpochMs: Long,
    ): Routine =
        Routine(
            id = id,
            name = template.title,
            enabled = true,
            trigger = template.trigger,
            constraints = RoutineConstraints(),
            action =
                RoutineAction.AgentPrompt(
                    agentId = null,
                    promptTemplate = template.promptTemplate,
                    notifyPolicy = template.notifyPolicy,
                ),
            createdAtEpochMs = nowEpochMs,
            updatedAtEpochMs = nowEpochMs,
        )
}
