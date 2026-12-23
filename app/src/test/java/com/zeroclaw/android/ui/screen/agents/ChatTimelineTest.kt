/*
 * Copyright 2026 Zero-Assist Community
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 */

package com.zeroclaw.android.ui.screen.agents

import com.zeroclaw.android.model.AgentChatMessage
import com.zeroclaw.android.model.AgentRole
import com.zeroclaw.android.routine.Routine
import com.zeroclaw.android.routine.RoutineAction
import com.zeroclaw.android.routine.RoutineProposal
import com.zeroclaw.android.routine.RoutineProposalAction
import com.zeroclaw.android.routine.RoutineProposalPayload
import com.zeroclaw.android.routine.RoutineProposalStatus
import com.zeroclaw.android.routine.RoutineTrigger
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test

@DisplayName("Chat timeline")
class ChatTimelineTest {
    @Test
    @DisplayName("messages and proposals are merged by ascending timestamp")
    fun `merges by timestamp`() {
        val first = message(id = "m1", timestamp = 100L)
        val proposal = proposal(id = "p1", createdAt = 200L)
        val last = message(id = "m2", timestamp = 300L)

        val timeline = buildChatTimeline(listOf(first, last), listOf(proposal))

        assertEquals(3, timeline.size)
        assertEquals("m1", (timeline[0] as ChatTimelineItem.Message).message.id)
        assertEquals("p1", (timeline[1] as ChatTimelineItem.Proposal).proposal.id)
        assertEquals("m2", (timeline[2] as ChatTimelineItem.Message).message.id)
        assertEquals(0, (timeline[0] as ChatTimelineItem.Message).index)
        assertEquals(1, (timeline[2] as ChatTimelineItem.Message).index)
    }

    @Test
    @DisplayName("messages sort before proposals on equal timestamps")
    fun `tie break messages first`() {
        val first = message(id = "m1", timestamp = 500L)
        val second = message(id = "m2", timestamp = 500L)
        val proposal = proposal(id = "p1", createdAt = 500L)

        val timeline = buildChatTimeline(listOf(first, second), listOf(proposal))

        assertTrue(timeline[0] is ChatTimelineItem.Message)
        assertEquals("m1", (timeline[0] as ChatTimelineItem.Message).message.id)
        assertEquals("m2", (timeline[1] as ChatTimelineItem.Message).message.id)
        assertTrue(timeline[2] is ChatTimelineItem.Proposal)
        assertEquals("p1", (timeline[2] as ChatTimelineItem.Proposal).proposal.id)
    }

    @Test
    @DisplayName("messages are sorted by timestamp even without proposals")
    fun `empty proposals still sort messages by timestamp`() {
        val first = message(id = "m1", timestamp = 50L)
        val second = message(id = "m2", timestamp = 10L)

        val timeline = buildChatTimeline(listOf(first, second), emptyList())

        assertEquals(
            listOf("m2", "m1"),
            timeline.map { (it as ChatTimelineItem.Message).message.id },
        )
        assertEquals(1, (timeline[0] as ChatTimelineItem.Message).index)
        assertEquals(0, (timeline[1] as ChatTimelineItem.Message).index)
    }

    private fun message(
        id: String,
        timestamp: Long,
    ): AgentChatMessage =
        AgentChatMessage.summary(
            senderId = "master",
            senderName = "Master",
            senderAvatar = "M",
            senderColor = 0xFF00C8B4L,
            senderRole = AgentRole.GENERAL,
            content = "Message $id",
        ).copy(id = id, timestamp = timestamp)

    private fun proposal(
        id: String,
        createdAt: Long,
    ): RoutineProposal =
        RoutineProposal(
            id = id,
            scopeId = "agent:family-1",
            action = RoutineProposalAction.CREATE,
            status = RoutineProposalStatus.PENDING,
            payload =
                RoutineProposalPayload(
                    proposedRoutine =
                        Routine(
                            id = "routine-$id",
                            name = "Drink water",
                            trigger = RoutineTrigger.Time(minuteOfDay = 23 * 60),
                            action = RoutineAction.AgentPrompt(promptTemplate = "Remind me"),
                            createdAtEpochMs = createdAt,
                            updatedAtEpochMs = createdAt,
                        ),
                ),
            createdAtEpochMs = createdAt,
            updatedAtEpochMs = createdAt,
        )
}
