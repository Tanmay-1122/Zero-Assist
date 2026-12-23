/*
 * Copyright 2026 Zero-Assist Community
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 */

package com.zeroclaw.android.ui.screen.terminal

import com.zeroclaw.android.routine.RoutineProposal

/**
 * One entry in the merged terminal scrollback timeline.
 *
 * Items are ordered newest-first for a `reverseLayout = true` LazyColumn.
 */
internal sealed interface TerminalTimelineItem {
    /** Sort timestamp in epoch milliseconds. */
    val timestamp: Long

    /** Stable LazyColumn key for this entry. */
    val renderKey: String

    /**
     * Persisted terminal output block.
     *
     * @property block Block to render.
     * @property timestamp Block creation timestamp.
     * @property index Original index in the ascending block list.
     */
    data class Block(
        val block: TerminalBlock,
        override val timestamp: Long,
        val index: Int,
    ) : TerminalTimelineItem {
        override val renderKey: String
            get() = "terminal-block:${terminalBlockRenderKey(block, index)}"
    }

    /**
     * Persisted routine proposal card.
     *
     * @property proposal Proposal to render.
     */
    data class Proposal(
        val proposal: RoutineProposal,
    ) : TerminalTimelineItem {
        override val timestamp: Long get() = proposal.createdAtEpochMs
        override val renderKey: String get() = "routine-proposal:${proposal.id}"
    }
}

/**
 * Merges persisted terminal [blocks] and routine [proposals] newest-first for
 * the reverse-layout terminal scrollback list.
 *
 * Equal timestamps keep blocks before proposals in ascending chronological
 * (top-to-bottom) order, matching [com.zeroclaw.android.ui.screen.agents.buildChatTimeline].
 *
 * @param blocks Terminal blocks in oldest-first persisted order.
 * @param proposals Routine proposals in oldest-first persisted order.
 */
internal fun buildTerminalTimeline(
    blocks: List<TerminalBlock>,
    proposals: List<RoutineProposal>,
): List<TerminalTimelineItem> {
    val ascending =
        buildList<TerminalTimelineItem> {
            blocks.forEachIndexed { index, block ->
                add(
                    TerminalTimelineItem.Block(
                        block = block,
                        timestamp = block.timestamp,
                        index = index,
                    ),
                )
            }
            proposals.forEach { proposal ->
                add(TerminalTimelineItem.Proposal(proposal = proposal))
            }
        }.sortedWith(
            compareBy<TerminalTimelineItem> { it.timestamp }
                .thenBy { if (it is TerminalTimelineItem.Block) 0 else 1 }
                .thenBy { if (it is TerminalTimelineItem.Block) it.index else 0 },
        )
    return ascending.asReversed()
}
