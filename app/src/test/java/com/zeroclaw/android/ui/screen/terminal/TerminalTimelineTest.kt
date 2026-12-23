/*
 * Copyright 2026 Zero-Assist Community
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 */

package com.zeroclaw.android.ui.screen.terminal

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

@DisplayName("Terminal timeline")
class TerminalTimelineTest {
    @Test
    @DisplayName("blocks and proposals are returned newest-first for reverse layout")
    fun `newest-first ordering`() {
        val first = block(id = 1, timestamp = 100L, content = "first")
        val proposal = proposal(id = "p1", createdAt = 200L)
        val last = block(id = 2, timestamp = 300L, content = "last")

        val timeline = buildTerminalTimeline(listOf(first, last), listOf(proposal))

        assertEquals(3, timeline.size)
        assertTrue(timeline[0] is TerminalTimelineItem.Block)
        assertEquals(2L, (timeline[0] as TerminalTimelineItem.Block).block.id)
        assertTrue(timeline[1] is TerminalTimelineItem.Proposal)
        assertEquals("p1", (timeline[1] as TerminalTimelineItem.Proposal).proposal.id)
        assertTrue(timeline[2] is TerminalTimelineItem.Block)
        assertEquals(1L, (timeline[2] as TerminalTimelineItem.Block).block.id)
    }

    @Test
    @DisplayName("equal timestamps keep blocks chronologically before proposals")
    fun `tie break blocks before proposals`() {
        val first = block(id = 1, timestamp = 500L, content = "first")
        val second = block(id = 2, timestamp = 500L, content = "second")
        val proposal = proposal(id = "p1", createdAt = 500L)

        val timeline = buildTerminalTimeline(listOf(first, second), listOf(proposal))

        assertEquals(3, timeline.size)
        assertTrue(timeline[0] is TerminalTimelineItem.Proposal)
        assertEquals(2L, (timeline[1] as TerminalTimelineItem.Block).block.id)
        assertEquals(1L, (timeline[2] as TerminalTimelineItem.Block).block.id)
    }

    @Test
    @DisplayName("blocks use their original ascending index in stable render keys")
    fun `render keys use original block index`() {
        val first = TerminalBlock.Response(id = 7, timestamp = 400L, content = "same")
        val second = TerminalBlock.Response(id = 7, timestamp = 400L, content = "same")
        val proposal = proposal(id = "p1", createdAt = 200L)

        val timeline = buildTerminalTimeline(listOf(first, second), listOf(proposal))

        val chronological = timeline.asReversed()
        val keys = chronological.map { it.renderKey }
        assertEquals(3, keys.toSet().size)
        assertTrue(keys.contains("routine-proposal:p1"))
        assertTrue(chronological[0] is TerminalTimelineItem.Proposal)
        assertEquals(
            "terminal-block:${terminalBlockRenderKey(first, 0)}",
            (chronological[1] as TerminalTimelineItem.Block).renderKey,
        )
        assertEquals(
            "terminal-block:${terminalBlockRenderKey(second, 1)}",
            (chronological[2] as TerminalTimelineItem.Block).renderKey,
        )
        assertTrue(chronological[1].renderKey != chronological[2].renderKey)
    }

    private fun block(
        id: Long,
        timestamp: Long,
        content: String,
    ): TerminalBlock.Response =
        TerminalBlock.Response(id = id, timestamp = timestamp, content = content)

    private fun proposal(
        id: String,
        createdAt: Long,
    ): RoutineProposal =
        RoutineProposal(
            id = id,
            scopeId = "terminal",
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
