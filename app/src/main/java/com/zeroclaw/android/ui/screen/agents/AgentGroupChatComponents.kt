/*
 * Copyright 2026 Zero-Assist Community
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 */

package com.zeroclaw.android.ui.screen.agents

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.zeroclaw.android.model.Agent
import com.zeroclaw.android.model.AgentChatMessage
import com.zeroclaw.android.model.AgentLiveState
import com.zeroclaw.android.model.AgentMessageType
import com.zeroclaw.android.model.AgentRole
import com.zeroclaw.android.model.AgentStatus
import com.zeroclaw.android.model.ApprovalState
import com.zeroclaw.android.routine.RoutineProposal
import com.zeroclaw.android.ui.component.LinkifiedText
import com.zeroclaw.android.ui.component.RoutineProposalCard
import com.zeroclaw.android.ui.screen.terminal.StreamingPhase
import com.zeroclaw.android.ui.screen.terminal.StreamingState
import com.zeroclaw.android.ui.screen.terminal.ThinkingCard
import com.zeroclaw.android.util.LocalPowerSaveMode
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Main group chat message list.
 */
@Composable
fun AgentGroupChatMessageList(
    messages: List<AgentChatMessage>,
    typingAgentIds: Set<String>,
    agentNameForId: (String?) -> String,
    onApproveMessage: (String) -> Unit,
    onRejectMessage: (String) -> Unit,
    liveStates: Map<String, AgentLiveState> = emptyMap(),
    onCancelAgent: (String) -> Unit = {},
    masterAgentId: String? = null,
    masterStreamingState: StreamingState,
    proposals: List<RoutineProposal> = emptyList(),
    proactiveRoutinesEnabled: Boolean = true,
    proposalAgents: List<Agent> = emptyList(),
    processingProposalIds: Set<String> = emptySet(),
    onConfirmProposal: (String) -> Unit = {},
    onEditProposal: (String) -> Unit = {},
    onDismissProposal: (String) -> Unit = {},
    modifier: Modifier = Modifier,
) {
    val listState = rememberLazyListState()
    val isPowerSave = LocalPowerSaveMode.current
    val typingAgents =
        remember(typingAgentIds, agentNameForId) {
            typingAgentIds
                .map { agentId -> agentId to agentNameForId(agentId) }
                .sortedBy { (_, agentName) -> agentName }
        }
    val timeline = remember(messages, proposals) { buildChatTimeline(messages, proposals) }
    val lastMessage = messages.lastOrNull()
    val lastMessageContentLength = lastMessage?.content?.length ?: 0
    val lastMessageStreaming = lastMessage?.isStreaming == true
    val lastProposalUpdatedAt = proposals.maxOfOrNull { it.updatedAtEpochMs } ?: 0L

    // New messages, proposals, or typing pills: bring the newest item into view.
    LaunchedEffect(timeline.size, typingAgents.size, lastProposalUpdatedAt) {
        val lastIndex = timeline.lastIndex + typingAgents.size
        if (lastIndex >= 0) {
            if (isPowerSave) {
                listState.scrollToItem(lastIndex)
            } else {
                listState.animateScrollToItem(lastIndex)
            }
        }
    }

    // Growing streaming text: keep the bottom pinned without launching a new
    // scroll animation for every token. Only auto-follow when already near the
    // end so the user can freely read earlier messages.
    LaunchedEffect(lastMessageContentLength, lastMessageStreaming) {
        if (!lastMessageStreaming) return@LaunchedEffect
        val lastIndex = timeline.lastIndex + typingAgents.size
        if (lastIndex < 0) return@LaunchedEffect
        if (listState.firstVisibleItemIndex >= lastIndex - 2) {
            listState.scrollToItem(lastIndex)
        }
    }

    LazyColumn(
        state = listState,
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(8.dp),
        contentPadding = PaddingValues(top = 16.dp, bottom = 16.dp),
    ) {
        items(
            items = timeline,
            key = { item ->
                when (item) {
                    is ChatTimelineItem.Message ->
                        "msg:${agentChatMessageRenderKey(item.message, item.index)}"
                    is ChatTimelineItem.Proposal -> "routine-proposal:${item.proposal.id}"
                }
            },
            contentType = { item ->
                when (item) {
                    is ChatTimelineItem.Message -> "message"
                    is ChatTimelineItem.Proposal -> "routine-proposal"
                }
            },
        ) { item ->
            when (item) {
                is ChatTimelineItem.Message -> {
                    // Remember callbacks per message id so unchanged bubbles
                    // stay skippable while a sibling message streams tokens.
                    val messageId = item.message.id
                    val onApprove =
                        remember(messageId, onApproveMessage) { { onApproveMessage(messageId) } }
                    val onReject =
                        remember(messageId, onRejectMessage) { { onRejectMessage(messageId) } }
                    AgentMessageBubble(
                        message = item.message,
                        agentNameForId = agentNameForId,
                        onApprove = onApprove,
                        onReject = onReject,
                    )
                }
                is ChatTimelineItem.Proposal -> {
                    val proposalId = item.proposal.id
                    val onConfirm =
                        remember(proposalId, onConfirmProposal) { { onConfirmProposal(proposalId) } }
                    val onEdit =
                        remember(proposalId, onEditProposal) { { onEditProposal(proposalId) } }
                    val onDismiss =
                        remember(proposalId, onDismissProposal) { { onDismissProposal(proposalId) } }
                    RoutineProposalCard(
                        proposal = item.proposal,
                        masterSwitchEnabled = proactiveRoutinesEnabled,
                        agents = proposalAgents,
                        isProcessing = proposalId in processingProposalIds,
                        onConfirm = onConfirm,
                        onEdit = onEdit,
                        onDismiss = onDismiss,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 2.dp),
                    )
                }
            }
        }

        items(typingAgents, key = { (agentId, _) -> "thinking-$agentId" }) { (agentId, agentName) ->
            val liveState = liveStates[agentId]
            val isMaster = agentId == masterAgentId

            if (isMaster) {
                // Full ThinkingCard for the default/master agent (same as terminal)
                val phase = if (masterStreamingState.phase != StreamingPhase.IDLE && masterStreamingState.phase != StreamingPhase.COMPLETE) {
                    masterStreamingState.phase
                } else {
                    liveState?.let { agentStatusToStreamingPhase(it.status) } ?: StreamingPhase.THINKING
                }
                val onCancel =
                    remember(agentId, onCancelAgent) { { onCancelAgent(agentId) } }

                ThinkingCard(
                    thinkingText = masterStreamingState.thinkingText.ifEmpty { liveState?.currentTask ?: "" },
                    visible = true,
                    onCancel = onCancel,
                    activeTools = masterStreamingState.activeTools,
                    toolResults = masterStreamingState.toolResults,
                    phase = phase,
                    providerRound = masterStreamingState.providerRound,
                    toolCallCount = masterStreamingState.toolCallCount,
                    llmDurationSecs = masterStreamingState.llmDurationSecs,
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp),
                )
            } else {
                // Compact typing pill for sub-agents
                AgentTypingPill(
                    agentName = agentName,
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 2.dp),
                )
            }
        }
    }
}

/**
 * Single message bubble in the group chat.
 */
@Composable
fun AgentMessageBubble(
    message: AgentChatMessage,
    agentNameForId: (String?) -> String,
    onApprove: () -> Unit,
    onReject: () -> Unit,
    modifier: Modifier = Modifier,
) {
    if (message.messageType == AgentMessageType.APPROVAL_REQUEST) {
        ApprovalMessageBubble(
            message = message,
            agentNameForId = agentNameForId,
            onApprove = onApprove,
            onReject = onReject,
            modifier = modifier,
        )
        return
    }

    if (message.senderId == "system" || message.messageType == AgentMessageType.SYSTEM_EVENT) {
        SystemEventMessage(message = message, modifier = modifier)
        return
    }

    if (message.messageType == AgentMessageType.ON_DEVICE_RESULT) {
        OnDeviceResultMessage(message = message, modifier = modifier)
        return
    }

    val isUserMessage = message.senderId == "user"
    val isMasterMessage = message.senderRole == AgentRole.MASTER
    val bubbleWidth = if (isUserMessage) 0.82f else 0.88f
    val borderColor =
        when {
            isUserMessage -> Color.Transparent
            isMasterMessage -> MaterialTheme.colorScheme.primary
            else -> Color(message.senderColor)
        }
    val containerColor = bubbleContainerColor(message = message, isMasterMessage = isMasterMessage)
    val contentColor = bubbleContentColor(message = message, isMasterMessage = isMasterMessage)
    val effectiveBlocks = remember(message.id, message.content, message.blocks) { message.effectiveBlocks }
    val timeText = remember(message.timestamp) { formatMessageTime(message.timestamp) }

    Column(
        modifier = modifier.fillMaxWidth(),
        horizontalAlignment = if (isUserMessage) Alignment.End else Alignment.Start,
    ) {
        if (!isUserMessage) {
            SenderTag(
                message = message,
                modifier = Modifier
                    .fillMaxWidth(bubbleWidth)
                    .padding(horizontal = 12.dp, vertical = 2.dp),
            )
        }

        Surface(
            shape = RoundedCornerShape(18.dp),
            color = containerColor,
            border =
                if (borderColor == Color.Transparent) {
                    null
                } else {
                    BorderStroke(1.5.dp, borderColor)
                },
            modifier = Modifier
                .fillMaxWidth(bubbleWidth)
                .padding(horizontal = 12.dp),
        ) {
            Column(
                modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
            ) {
                if (message.targetAgentId != null && !isUserMessage) {
                    Text(
                        text = "To ${agentNameForId(message.targetAgentId)}",
                        style = MaterialTheme.typography.labelSmall,
                        color = contentColor.copy(alpha = 0.72f),
                        modifier = Modifier.padding(bottom = 6.dp),
                    )
                }

                effectiveBlocks.forEach { block ->
                    androidx.compose.runtime.key(block.blockId) {
                        RenderContentBlock(
                            block = block,
                            textColor = contentColor,
                            isStreaming = message.isStreaming,
                        )
                    }
                }

                Text(
                    text = timeText,
                    style = MaterialTheme.typography.labelSmall,
                    color = contentColor.copy(alpha = 0.62f),
                    modifier = Modifier
                        .align(if (isUserMessage) Alignment.End else Alignment.Start)
                        .padding(top = 8.dp),
                )
            }
        }
    }
}

@Composable
private fun OnDeviceResultMessage(
    message: AgentChatMessage,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp),
        horizontalAlignment = Alignment.Start,
    ) {
        Surface(
            shape = RoundedCornerShape(12.dp),
            color = MaterialTheme.colorScheme.primary.copy(alpha = 0.12f),
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.45f)),
        ) {
            Text(
                text = message.senderName,
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.primary,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
            )
        }

        Surface(
            shape = RoundedCornerShape(16.dp),
            color = MaterialTheme.colorScheme.surfaceVariant,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.32f)),
            modifier = Modifier
                .fillMaxWidth(0.9f)
                .padding(top = 6.dp),
        ) {
            Column(
                modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                val effectiveBlocks = remember(message.id, message.content, message.blocks) { message.effectiveBlocks }
                val timeText = remember(message.timestamp) { formatMessageTime(message.timestamp) }
                effectiveBlocks.forEach { block ->
                    androidx.compose.runtime.key(block.blockId) {
                        RenderContentBlock(
                            block = block,
                            textColor = MaterialTheme.colorScheme.onSurface,
                            isStreaming = message.isStreaming,
                        )
                    }
                }
                Text(
                    text = timeText,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun SenderTag(
    message: AgentChatMessage,
    modifier: Modifier = Modifier,
) {
    val isMasterMessage = message.senderRole == AgentRole.MASTER
    val accentColor = if (isMasterMessage) MaterialTheme.colorScheme.primary else Color(message.senderColor)
    val backgroundColor = accentColor.copy(alpha = 0.14f)
    val label = if (isMasterMessage) "Master" else message.senderName

    Row(
        modifier = modifier,
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Surface(
            shape = RoundedCornerShape(999.dp),
            color = backgroundColor,
            border = BorderStroke(1.dp, accentColor.copy(alpha = 0.55f)),
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text(
                    text = message.senderRole.icon,
                    style = MaterialTheme.typography.labelLarge,
                )
                Text(
                    text = label,
                    style = MaterialTheme.typography.labelMedium,
                    color = accentColor,
                    fontWeight = FontWeight.SemiBold,
                )
            }
        }
        Text(
            text = remember(message.timestamp) { formatMessageTime(message.timestamp) },
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun SystemEventMessage(
    message: AgentChatMessage,
    modifier: Modifier = Modifier,
) {
    LinkifiedText(
        text = message.content,
        style =
            MaterialTheme.typography.labelMedium.copy(
                fontStyle = FontStyle.Italic,
                textAlign = TextAlign.Center,
            ),
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 24.dp, vertical = 4.dp),
    )
}

@Composable
private fun ApprovalMessageBubble(
    message: AgentChatMessage,
    agentNameForId: (String?) -> String,
    onApprove: () -> Unit,
    onReject: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp),
        horizontalAlignment = Alignment.Start,
    ) {
        SenderTag(
            message = message,
            modifier = Modifier
                .fillMaxWidth(0.9f)
                .padding(bottom = 4.dp),
        )

        Surface(
            shape = RoundedCornerShape(20.dp),
            color = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.42f),
            border = BorderStroke(1.5.dp, MaterialTheme.colorScheme.error.copy(alpha = 0.5f)),
            modifier = Modifier.fillMaxWidth(0.9f),
        ) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text(
                    text = "Approval Required",
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.error,
                    fontWeight = FontWeight.Bold,
                )
                Text(
                    text = "${message.senderName} -> ${agentNameForId(message.targetAgentId)}",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                LinkifiedText(
                    text = message.content,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                when (message.approvalState) {
                    ApprovalState.PENDING -> ApprovalControl(
                        onApprove = onApprove,
                        onReject = onReject,
                        modifier = Modifier.fillMaxWidth(),
                    )

                    ApprovalState.APPROVED, ApprovalState.REJECTED -> ApprovalStateIndicator(
                        state = message.approvalState,
                        modifier = Modifier.fillMaxWidth(),
                    )

                    else -> Unit
                }
            }
        }
    }
}

@Composable
private fun ApprovalControl(
    onApprove: () -> Unit,
    onReject: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Button(
            onClick = onApprove,
            modifier = Modifier
                .weight(1f)
                .height(42.dp),
        ) {
            Text("\u2713 Approve")
        }
        OutlinedButton(
            onClick = onReject,
            modifier = Modifier
                .weight(1f)
                .height(42.dp),
        ) {
            Text("\u2717 Reject")
        }
    }
}

@Composable
private fun ApprovalStateIndicator(
    state: ApprovalState,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier,
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        when (state) {
            ApprovalState.APPROVED -> {
                Icon(
                    imageVector = Icons.Default.Check,
                    contentDescription = "Approved",
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(16.dp),
                )
                Text(
                    text = "Approved",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.primary,
                )
            }

            ApprovalState.REJECTED -> {
                Icon(
                    imageVector = Icons.Default.Close,
                    contentDescription = "Rejected",
                    tint = MaterialTheme.colorScheme.error,
                    modifier = Modifier.size(16.dp),
                )
                Text(
                    text = "Rejected",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.error,
                )
            }

            else -> Unit
        }
    }
}

/**
 * Compact "agent is thinking" pill shown for non-master (sub) agents.
 */
@Composable
private fun AgentTypingPill(
    agentName: String,
    modifier: Modifier = Modifier,
) {
    val dotCount =
        if (LocalPowerSaveMode.current) {
            3
        } else {
            val transition = rememberInfiniteTransition(label = "typing-dots")
            val dotProgress = transition.animateFloat(
                initialValue = 0f,
                targetValue = 3f,
                animationSpec = infiniteRepeatable(
                    animation = tween(durationMillis = 900, easing = FastOutSlowInEasing),
                    repeatMode = RepeatMode.Restart,
                ),
                label = "dot-progress",
            )
            dotProgress.value.toInt().coerceIn(1, 3)
        }
    val dots = ".".repeat(dotCount)
    Text(
        text = "[$agentName$dots]",
        style = MaterialTheme.typography.labelMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        fontStyle = FontStyle.Italic,
        modifier = modifier.fillMaxWidth(),
    )
}

/**
 * Maps [AgentStatus] to a [StreamingPhase] so the shared [ThinkingCard]
 * can display the correct header label for each agent.
 */
private fun agentStatusToStreamingPhase(status: AgentStatus): StreamingPhase =
    when (status) {
        AgentStatus.THINKING   -> StreamingPhase.THINKING
        AgentStatus.EXECUTING  -> StreamingPhase.TOOL_EXECUTING
        AgentStatus.DELEGATING -> StreamingPhase.CALLING_PROVIDER
        AgentStatus.WAITING    -> StreamingPhase.THINKING
        AgentStatus.ERROR      -> StreamingPhase.ERROR
        AgentStatus.DONE       -> StreamingPhase.COMPLETE
        AgentStatus.IDLE       -> StreamingPhase.IDLE
    }

@Composable
private fun bubbleContainerColor(
    message: AgentChatMessage,
    isMasterMessage: Boolean,
): Color {
    return when {
        message.senderId == "user" -> MaterialTheme.colorScheme.primaryContainer
        isMasterMessage -> MaterialTheme.colorScheme.primaryContainer
        message.messageType == AgentMessageType.TASK_ASSIGNMENT ->
            Color(message.senderColor).copy(alpha = 0.12f)
        else -> MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f)
    }
}

@Composable
private fun bubbleContentColor(
    message: AgentChatMessage,
    isMasterMessage: Boolean,
): Color {
    return when {
        message.senderId == "user" -> MaterialTheme.colorScheme.onPrimaryContainer
        isMasterMessage -> MaterialTheme.colorScheme.onPrimaryContainer
        else -> MaterialTheme.colorScheme.onSurface
    }
}

private val messageTimeFormat =
    ThreadLocal.withInitial { SimpleDateFormat("HH:mm", Locale.getDefault()) }

private fun formatMessageTime(timestamp: Long): String =
    messageTimeFormat.get()?.format(Date(timestamp)).orEmpty()

internal fun agentChatMessageRenderKey(
    message: AgentChatMessage,
    index: Int,
): String = "agent-chat:${message.id}:${message.timestamp}:${message.messageType}:$index"

/** Chronologically ordered entry in the merged group-chat message + proposal timeline. */
internal sealed interface ChatTimelineItem {
    /** Sort timestamp in epoch milliseconds. */
    val timestamp: Long

    /** Persisted chat message with its original list index. */
    data class Message(
        val message: AgentChatMessage,
        val index: Int,
    ) : ChatTimelineItem {
        override val timestamp: Long get() = message.timestamp
    }

    /** Persisted routine proposal card entry. */
    data class Proposal(
        val proposal: RoutineProposal,
    ) : ChatTimelineItem {
        override val timestamp: Long get() = proposal.createdAtEpochMs
    }
}

/**
 * Merges [messages] and [proposals] into one stable chronological timeline.
 *
 * Ties keep messages before proposals and preserve original relative order.
 */
internal fun buildChatTimeline(
    messages: List<AgentChatMessage>,
    proposals: List<RoutineProposal>,
): List<ChatTimelineItem> {
    // Streaming chunks update message content on every token while the
    // structure stays identical. Skip the allocation + sort in the common
    // append-only, proposal-free case.
    if (proposals.isEmpty()) {
        var sorted = true
        for (index in 1 until messages.size) {
            if (messages[index].timestamp < messages[index - 1].timestamp) {
                sorted = false
                break
            }
        }
        if (sorted) {
            return messages.mapIndexed { index, message ->
                ChatTimelineItem.Message(message = message, index = index)
            }
        }
    }
    val items =
        buildList<ChatTimelineItem> {
            messages.forEachIndexed { index, message ->
                add(ChatTimelineItem.Message(message = message, index = index))
            }
            proposals.forEach { proposal -> add(ChatTimelineItem.Proposal(proposal = proposal)) }
        }
    return items.sortedWith(
        compareBy<ChatTimelineItem> { it.timestamp }
            .thenBy { if (it is ChatTimelineItem.Message) 0 else 1 }
            .thenBy { if (it is ChatTimelineItem.Message) it.index else 0 },
    )
}
