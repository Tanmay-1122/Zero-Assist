/*
 * Copyright 2026 Zero-Assist Community
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 */

package com.zeroclaw.android.ui.screen.agents

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.exclude
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import android.net.Uri
import com.zeroclaw.android.ZeroClawApplication
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.zeroclaw.android.model.Agent
import com.zeroclaw.android.model.AgentChatMessage
import com.zeroclaw.android.model.AgentLiveState
import com.zeroclaw.android.model.AgentStatus
import com.zeroclaw.android.model.AgentRole
import com.zeroclaw.android.ui.component.CameraPreviewSheet
import com.zeroclaw.android.ui.component.CustomAnswerMode
import com.zeroclaw.android.ui.component.CustomAnswerModeController
import com.zeroclaw.android.ui.component.UserQuestionCard
import com.zeroclaw.android.service.ChatSurface
import com.zeroclaw.android.service.askuser.AskUserCoordinator
import com.zeroclaw.android.service.askuser.PendingUserQuestion
import com.zeroclaw.android.ui.history.ConversationHistoryDrawerHost
import com.zeroclaw.android.ui.screen.terminal.StreamingState
import com.zeroclaw.android.util.LocalPowerSaveMode
import kotlinx.coroutines.launch

/**
 * Group chat screen for the multi-agent conversation view.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AgentGroupChatScreen(
    familyId: String = "Active",
    highlightedAgentId: String? = null,
    initialInput: String? = null,
    viewModel: AgentGroupChatViewModel = viewModel(),
    onNavigateBack: () -> Unit,
    onNavigateToSettings: () -> Unit = {},
    onOpenProposalEditor: (String) -> Unit = {},
    modifier: Modifier = Modifier,
) {
    // Collect only the state this shell renders. Streaming messages and agent
    // live states are collected by the leaf sections below so a token update
    // never recomposes the composer, top bar, or the whole screen.
    val pendingQuestion by viewModel.pendingQuestion.collectAsStateWithLifecycle()
    val cameraCaptureRequest by viewModel.cameraCaptureRequest.collectAsStateWithLifecycle()
    val screenCaptureRequest by viewModel.screenCaptureRequest.collectAsStateWithLifecycle()
    val agentsById by viewModel.agentsById.collectAsStateWithLifecycle()
    val boundFamilyId by viewModel.familyId.collectAsStateWithLifecycle()
    val app = LocalContext.current.applicationContext as ZeroClawApplication
    val coordinator = app.chatConversationCoordinator
    val visibilityOwner = remember { Any() }
    val coroutineScope = rememberCoroutineScope()
    val switchConversation: (String) -> Unit =
        remember(app, viewModel, coordinator, coroutineScope, visibilityOwner) {
            { requestedConversationId ->
                coroutineScope.launch {
                    val resolved =
                        app.conversationSessionManager.switchToConversation(requestedConversationId)
                    viewModel.bindConversation(resolved)
                    coordinator.setVisibleConversation(resolved, visibilityOwner)
                    coordinator.consumeOpenRequest(resolved)
                }
            }
        }
    val startNewChat: () -> Unit =
        remember(app, viewModel, coordinator, coroutineScope, visibilityOwner) {
            {
                coroutineScope.launch {
                    AskUserCoordinator.cancelPending()
                    viewModel.customAnswerMode.clear()
                    val nextConversationId =
                        app.conversationSessionManager.startNewSession(viewModel.familyId.value)
                    viewModel.bindConversation(nextConversationId)
                    coordinator.setVisibleConversation(nextConversationId, visibilityOwner)
                }
            }
        }

    LaunchedEffect(familyId, coordinator, visibilityOwner) {
        val resolvedFamilyId =
            app.conversationSessionManager.switchToConversation(familyId)
        viewModel.bindConversation(resolvedFamilyId)
        coordinator.setVisibleConversation(resolvedFamilyId, visibilityOwner)
        coordinator.consumeOpenRequest(resolvedFamilyId)
    }

    LaunchedEffect(boundFamilyId, coordinator, visibilityOwner) {
        if (boundFamilyId.isNotBlank()) {
            coordinator.setVisibleConversation(boundFamilyId, visibilityOwner)
        }
    }

    val pendingOpenConversationId by
        coordinator.pendingOpenConversationId.collectAsStateWithLifecycle()
    val pendingOpenSurface by
        coordinator.pendingOpenSurface.collectAsStateWithLifecycle()
    LaunchedEffect(pendingOpenConversationId, pendingOpenSurface) {
        if (pendingOpenSurface != ChatSurface.GROUP_CHAT) return@LaunchedEffect
        val targetConversationId =
            pendingOpenConversationId?.takeIf { it.isNotBlank() } ?: return@LaunchedEffect
        if (targetConversationId == boundFamilyId) {
            coordinator.consumeOpenRequest(targetConversationId)
        } else {
            switchConversation(targetConversationId)
        }
    }

    DisposableEffect(boundFamilyId, coordinator, visibilityOwner) {
        val visibleId = boundFamilyId
        onDispose {
            coordinator.clearVisibleConversation(visibleId, visibilityOwner)
        }
    }
    val highlightedAgentName =
        remember(highlightedAgentId, agentsById) {
            highlightedAgentId?.let { agentsById[it]?.name }
        }
    var initialInputConsumed by rememberSaveable(initialInput, highlightedAgentId) { mutableStateOf(false) }
    val answerMode = viewModel.customAnswerMode
    val chatInputFocusRequester = remember { FocusRequester() }

    // Stable action references keep the composer and message list skippable.
    val onInputChange = remember(viewModel) { { text: String -> viewModel.updateUserInput(text) } }
    val onSendMessage =
        remember(viewModel, answerMode) {
            {
                val answering = answerMode.activeQuestion
                if (answering != null) {
                    val answer = viewModel.userInputText.value.trim()
                    if (answer.isNotEmpty()) {
                        viewModel.submitQuestionCustom(answering.id, answer)
                        viewModel.updateUserInput("")
                        answerMode.clear()
                    }
                } else {
                    viewModel.submitUserMessage(viewModel.userInputText.value)
                }
            }
        }
    val onMentionSelected = remember(viewModel) { { agent: Agent -> viewModel.selectMentionTarget(agent) } }
    val onClearMention = remember(viewModel) { { viewModel.selectMentionTarget(null) } }
    val onRemoveImage = remember(viewModel) { { index: Int -> viewModel.removeImage(index) } }
    val onCancelAnswerMode = remember(answerMode) { { answerMode.clear() } }

    // Hand the keyboard to the main composer when a card delegates its answer.
    LaunchedEffect(answerMode.activeQuestion?.id) {
        if (answerMode.activeQuestion != null) {
            chatInputFocusRequester.requestFocus()
        }
    }

    // Leave answer mode as soon as its question is answered, skipped, expired,
    // replaced, or the chat is reset.
    LaunchedEffect(pendingQuestion?.id) {
        val active = answerMode.activeQuestion ?: return@LaunchedEffect
        if (pendingQuestion?.id != active.id) {
            answerMode.clear()
        }
    }

    val photoPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickMultipleVisualMedia(5),
    ) { uris: List<Uri> ->
        if (uris.isNotEmpty()) {
            viewModel.attachImages(uris)
        }
    }
    val onAttachImages =
        remember(photoPickerLauncher) {
            {
                photoPickerLauncher.launch(
                    PickVisualMediaRequest(mediaType = ActivityResultContracts.PickVisualMedia.ImageOnly),
                )
            }
        }
    val screenCaptureLauncher =
        rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            viewModel.onScreenCapturePermissionResult(result.resultCode, result.data)
        }

    LaunchedEffect(initialInput, highlightedAgentId, agentsById, initialInputConsumed) {
        if (!initialInputConsumed && !initialInput.isNullOrBlank()) {
            viewModel.updateUserInput(initialInput)
            val highlightedAgent = highlightedAgentId?.let(agentsById::get)
            if (highlightedAgentId == null || highlightedAgent != null) {
                highlightedAgent?.let(viewModel::selectMentionTarget)
                initialInputConsumed = true
            }
        }
    }

    LaunchedEffect(screenCaptureRequest?.requestId) {
        if (screenCaptureRequest != null) {
            app.screenCaptureBridge.requestPermission(screenCaptureLauncher)
            viewModel.consumeScreenCaptureRequest()
        }
    }

    ConversationHistoryDrawerHost(
        onNewChat = startNewChat,
        onOpenConversation = switchConversation,
        onOpenSettings = onNavigateToSettings,
        modifier = modifier,
    ) { openDrawer ->
        Scaffold(
            modifier = Modifier.fillMaxSize(),
            contentWindowInsets = WindowInsets(0.dp),
            topBar = {
                AgentGroupChatTopBarSection(
                    viewModel = viewModel,
                    highlightedAgentName = highlightedAgentName,
                    onOpenDrawer = openDrawer,
                    onNavigateBack = onNavigateBack,
                )
            },
        ) { paddingValues ->
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .background(MaterialTheme.colorScheme.background)
                    .windowInsetsPadding(
                        WindowInsets.safeDrawing.exclude(WindowInsets.statusBars)
                    )
                    .padding(paddingValues),
            ) {
                AgentGroupChatActiveAgentsSection(
                    viewModel = viewModel,
                    highlightedAgentId = highlightedAgentId,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                )

                AgentGroupChatMessageSection(
                    viewModel = viewModel,
                    onOpenProposalEditor = onOpenProposalEditor,
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f),
                )

                AgentGroupChatComposerSection(
                    viewModel = viewModel,
                    pendingQuestion = pendingQuestion,
                    answerMode = answerMode,
                    chatInputFocusRequester = chatInputFocusRequester,
                    onInputChange = onInputChange,
                    onSendMessage = onSendMessage,
                    onAttachImages = onAttachImages,
                    onMentionSelected = onMentionSelected,
                    onClearMention = onClearMention,
                    onRemoveImage = onRemoveImage,
                    onCancelAnswerMode = onCancelAnswerMode,
                )
            }
        }
    }

    cameraCaptureRequest?.let {
        CameraPreviewSheet(
            onDismiss = viewModel::dismissCameraCaptureRequest,
            onImageCaptured = viewModel::onCameraImageCaptured,
        )
    }
}

/**
 * Top app bar wrapper that collects agent live states in isolation so status
 * ticks do not recompose the message list or composer.
 */
@Composable
private fun AgentGroupChatTopBarSection(
    viewModel: AgentGroupChatViewModel,
    highlightedAgentName: String?,
    onOpenDrawer: () -> Unit,
    onNavigateBack: () -> Unit,
) {
    val liveStates by viewModel.liveStates.collectAsStateWithLifecycle()
    val activeAgents by viewModel.activeAgents.collectAsStateWithLifecycle()
    val pendingApproval by viewModel.pendingApproval.collectAsStateWithLifecycle()
    GroupChatTopBar(
        agentCount = activeAgents.size,
        hasPendingApprovals = pendingApproval != null,
        liveStates = liveStates,
        highlightedAgentName = highlightedAgentName,
        onOpenDrawer = onOpenDrawer,
        onNavigateBack = onNavigateBack,
        onAddAgent = {},
    )
}

/**
 * Composer section that owns its own flow collection so keystrokes and image
 * attachment updates only invalidate the input area, never the message list
 * or the whole screen.
 */
@Composable
private fun AgentGroupChatComposerSection(
    viewModel: AgentGroupChatViewModel,
    pendingQuestion: PendingUserQuestion?,
    answerMode: CustomAnswerModeController,
    chatInputFocusRequester: FocusRequester,
    onInputChange: (String) -> Unit,
    onSendMessage: () -> Unit,
    onAttachImages: () -> Unit,
    onMentionSelected: (Agent) -> Unit,
    onClearMention: () -> Unit,
    onRemoveImage: (Int) -> Unit,
    onCancelAnswerMode: () -> Unit,
) {
    val userInput by viewModel.userInputText.collectAsStateWithLifecycle()
    val selectedMention by viewModel.selectedMentionTarget.collectAsStateWithLifecycle()
    val pendingImages by viewModel.pendingImages.collectAsStateWithLifecycle()
    val isProcessingImages by viewModel.isProcessingImages.collectAsStateWithLifecycle()
    val activeAgents by viewModel.activeAgents.collectAsStateWithLifecycle()

    pendingQuestion?.let { question ->
        val onSelectOption =
            remember(question.id, answerMode) {
                { index: Int ->
                    answerMode.clearIfMatches(question.id)
                    viewModel.submitQuestionOption(question.id, index)
                }
            }
        val onSubmitCustom =
            remember(question.id, answerMode) {
                { answer: String ->
                    answerMode.clearIfMatches(question.id)
                    viewModel.submitQuestionCustom(question.id, answer)
                }
            }
        val onSkip =
            remember(question.id, answerMode) {
                {
                    answerMode.clearIfMatches(question.id)
                    viewModel.skipQuestion(question.id)
                }
            }
        val onRequestCustomAnswerMode = remember(answerMode) { answerMode::activate }
        UserQuestionCard(
            question = question,
            onSelectOption = onSelectOption,
            onSubmitCustom = onSubmitCustom,
            onSkip = onSkip,
            modifier =
                Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
            customAnswerMode = CustomAnswerMode.Delegated,
            onRequestCustomAnswerMode = onRequestCustomAnswerMode,
            isBeingAnsweredElsewhere = answerMode.activeQuestion?.id == question.id,
        )
    }

    if (pendingImages.isNotEmpty() || isProcessingImages) {
        PendingImagesStrip(
            images = pendingImages,
            isProcessing = isProcessingImages,
            onRemoveImage = onRemoveImage,
            modifier = Modifier.fillMaxWidth(),
        )
    }

    val activeAnswer = answerMode.activeQuestion
    ChatInputBar(
        userInput = userInput,
        onInputChange = onInputChange,
        onSendMessage = onSendMessage,
        onAttachImages = onAttachImages,
        activeAgents = if (activeAnswer != null) emptyList() else activeAgents,
        selectedMentionTarget = if (activeAnswer != null) null else selectedMention,
        onMentionSelected = onMentionSelected,
        onClearMention = onClearMention,
        hasImages = pendingImages.isNotEmpty(),
        modifier = Modifier.fillMaxWidth(),
        focusRequester = chatInputFocusRequester,
        placeholder =
            if (activeAnswer != null) {
                "Type your own answer…"
            } else {
                "Type @ to mention an agent"
            },
        answerModeQuestion = activeAnswer?.question,
        onCancelAnswerMode = onCancelAnswerMode,
    )
}

/**
 * Horizontal agent roster wrapper; isolates live-state updates from the rest of
 * the screen.
 */
@Composable
private fun AgentGroupChatActiveAgentsSection(
    viewModel: AgentGroupChatViewModel,
    highlightedAgentId: String?,
    modifier: Modifier = Modifier,
) {
    val activeAgents by viewModel.activeAgents.collectAsStateWithLifecycle()
    val liveStates by viewModel.liveStates.collectAsStateWithLifecycle()
    ActiveAgentsBar(
        agents = activeAgents,
        liveStates = liveStates,
        highlightedAgentId = highlightedAgentId,
        modifier = modifier,
    )
}

/**
 * Message timeline wrapper that owns the per-token [AgentGroupChatViewModel.messages]
 * collection so streaming chunks only invalidate the timeline, not the composer.
 */
@Composable
private fun AgentGroupChatMessageSection(
    viewModel: AgentGroupChatViewModel,
    onOpenProposalEditor: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val messages by viewModel.messages.collectAsStateWithLifecycle()
    val typingAgentIds by viewModel.typingAgentIds.collectAsStateWithLifecycle()
    val agentsById by viewModel.agentsById.collectAsStateWithLifecycle()
    val activeAgents by viewModel.activeAgents.collectAsStateWithLifecycle()
    val liveStates by viewModel.liveStates.collectAsStateWithLifecycle()
    val masterStreamingState by viewModel.masterStreamingState.collectAsStateWithLifecycle()
    val proposals by viewModel.proposals.collectAsStateWithLifecycle()
    val proactiveRoutinesEnabled by viewModel.proactiveRoutinesEnabled.collectAsStateWithLifecycle()
    val allAgents by viewModel.allAgents.collectAsStateWithLifecycle()
    val processingProposalIds by viewModel.processingProposalIds.collectAsStateWithLifecycle()

    val agentNameForId =
        remember(agentsById) {
            { id: String? -> id?.let { agentsById[it]?.name } ?: "Agent" }
        }
    val masterAgentId =
        remember(activeAgents) {
            activeAgents.firstOrNull { it.isMaster || it.role == AgentRole.MASTER }?.id
        }
    val onApproveMessage = remember(viewModel) { { id: String -> viewModel.approveMessage(id) } }
    val onRejectMessage = remember(viewModel) { { id: String -> viewModel.rejectMessage(id) } }
    val onConfirmProposal = remember(viewModel) { { id: String -> viewModel.confirmProposal(id) } }
    val onDismissProposal = remember(viewModel) { { id: String -> viewModel.dismissProposal(id) } }

    AgentGroupChatMessageList(
        messages = messages,
        typingAgentIds = typingAgentIds,
        agentNameForId = agentNameForId,
        onApproveMessage = onApproveMessage,
        onRejectMessage = onRejectMessage,
        liveStates = liveStates,
        masterAgentId = masterAgentId,
        masterStreamingState = masterStreamingState,
        proposals = proposals,
        proactiveRoutinesEnabled = proactiveRoutinesEnabled,
        proposalAgents = allAgents,
        processingProposalIds = processingProposalIds,
        onConfirmProposal = onConfirmProposal,
        onEditProposal = onOpenProposalEditor,
        onDismissProposal = onDismissProposal,
        modifier = modifier,
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun GroupChatTopBar(
    agentCount: Int,
    hasPendingApprovals: Boolean,
    liveStates: Map<String, AgentLiveState>,
    highlightedAgentName: String?,
    onOpenDrawer: () -> Unit,
    onNavigateBack: () -> Unit,
    onAddAgent: () -> Unit,
    modifier: Modifier = Modifier,
) {
    // Memoize expensive calculations
    val workingAgents = remember(liveStates) {
        liveStates.values.count { it.status !in setOf(AgentStatus.IDLE, AgentStatus.DONE) }
    }
    
    val headlineStatus = remember(liveStates) {
        liveStates.values
            .sortedByDescending { it.lastUpdated }
            .firstOrNull { it.status != AgentStatus.IDLE }
    }
    
    val statusLineText = remember(agentCount, workingAgents, hasPendingApprovals) {
        buildString {
            append("Agent Group Chat")
            append(" | ")
            append("$agentCount active")
            if (workingAgents > 0) {
                append(" | $workingAgents busy")
            }
            if (hasPendingApprovals) {
                append(" | Pending approvals")
            }
        }
    }
    
    val taskStatusText = remember(headlineStatus) {
        headlineStatus?.let { status ->
            buildString {
                append(agentStatusLabel(status.status))
                if (status.currentTask.isNotBlank()) {
                    append(": ")
                    // Truncate to prevent massive text
                    append(status.currentTask.take(40))
                }
            }
        }
    }

    TopAppBar(
        title = {
            Column {
                Text(
                    text = "ZeroClaw Agents",
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.Bold,
                )
                Text(
                    text = statusLineText,
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (headlineStatus != null && taskStatusText != null) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    )
                    {
                        AgentStatusDot(status = headlineStatus.status)
                        Text(
                            text = taskStatusText,
                            style = MaterialTheme.typography.labelSmall,
                            color = agentStatusColor(headlineStatus.status),
                            maxLines = 1,
                        )
                    }
                }
                if (!highlightedAgentName.isNullOrBlank()) {
                    Text(
                        text = "Focused agent: $highlightedAgentName",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
            }
        },
        navigationIcon = {
            IconButton(onClick = onOpenDrawer) {
                Icon(
                    imageVector = Icons.Default.Menu,
                    contentDescription = "Open history drawer",
                )
            }
        },
        actions = {
            IconButton(onClick = onAddAgent) {
                Icon(
                    imageVector = Icons.Default.Add,
                    contentDescription = "Add agent to group",
                )
            }
            IconButton(onClick = onNavigateBack) {
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                    contentDescription = "Back to agents",
                )
            }
        },
        colors = TopAppBarDefaults.topAppBarColors(
            containerColor = MaterialTheme.colorScheme.surface,
            scrolledContainerColor = MaterialTheme.colorScheme.surface.copy(alpha = 0.95f),
        ),
        modifier = modifier.fillMaxWidth(),
    )
}

@Composable
fun ActiveAgentsBar(
    agents: List<Agent>,
    liveStates: Map<String, AgentLiveState>,
    highlightedAgentId: String? = null,
    modifier: Modifier = Modifier,
) {
    if (agents.isEmpty()) return
    val listState = rememberLazyListState()
    val isPowerSave by rememberUpdatedState(LocalPowerSaveMode.current)

    LaunchedEffect(agents, highlightedAgentId) {
        val targetIndex = agents.indexOfFirst { it.id == highlightedAgentId }
        if (targetIndex >= 0) {
            if (isPowerSave) {
                listState.scrollToItem(targetIndex)
            } else {
                listState.animateScrollToItem(targetIndex)
            }
        }
    }

    LazyRow(
        state = listState,
        modifier = modifier
            .fillMaxWidth()
            .height(40.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        items(agents, key = { it.id }) { agent ->
            AgentChip(
                agent = agent,
                liveState = liveStates[agent.id],
                isHighlighted = agent.id == highlightedAgentId,
                modifier = Modifier.height(40.dp),
            )
        }
    }
}

@Composable
fun AgentChip(
    agent: Agent,
    liveState: AgentLiveState?,
    isHighlighted: Boolean = false,
    modifier: Modifier = Modifier,
) {
    val status = liveState?.status ?: AgentStatus.IDLE

    Surface(
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.primary,
        tonalElevation = if (isHighlighted) 2.dp else 0.dp,
        shadowElevation = if (isHighlighted) 2.dp else 0.dp,
        modifier = modifier,
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            AgentStatusDot(status = status)
            Text(
                text = agent.role.icon,
                style = MaterialTheme.typography.titleSmall,
            )
            Text(
                text = agent.name,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onPrimary,
                fontWeight = FontWeight.Medium,
            )
        }
    }
}

@Composable
fun AgentGroupChatScreenPreview() {
    val masterAgent =
        Agent(
            id = "master-1",
            name = "Master",
            avatar = "\uD83D\uDC51",
            role = AgentRole.MASTER,
            provider = "openai",
            modelName = "gpt-4",
            isMaster = true,
            accentColor = 0xFFB88918,
        )

    val coderAgent =
        Agent(
            id = "coder-1",
            name = "Coder",
            avatar = "\uD83D\uDCBB",
            role = AgentRole.CODER,
            provider = "openai",
            modelName = "gpt-4",
            accentColor = 0xFF0074D9,
        )

    val researcherAgent =
        Agent(
            id = "researcher-1",
            name = "Researcher",
            avatar = "\uD83D\uDD0D",
            role = AgentRole.RESEARCHER,
            provider = "openai",
            modelName = "gpt-4",
            accentColor = 0xFF2ECC40,
        )

    val sampleMessages =
        listOf(
            AgentChatMessage.systemEvent("Group chat started with 3 agents"),
            AgentChatMessage.taskAssignment(
                senderId = masterAgent.id,
                senderName = masterAgent.name,
                senderAvatar = masterAgent.avatar,
                senderColor = masterAgent.accentColor,
                senderRole = masterAgent.role,
                content = "Research the latest AI trends and provide a summary.",
                targetAgentId = researcherAgent.id,
            ),
            AgentChatMessage.statusUpdate(
                senderId = researcherAgent.id,
                senderName = researcherAgent.name,
                senderAvatar = researcherAgent.avatar,
                senderColor = researcherAgent.accentColor,
                senderRole = researcherAgent.role,
                content = "Reviewing current sources and pulling together the signal.",
            ),
            AgentChatMessage.userMessage(
                content = "@Coder Can you build the demo next?",
                targetAgentId = coderAgent.id,
            ),
            AgentChatMessage.approvalRequest(
                senderId = masterAgent.id,
                senderName = masterAgent.name,
                senderAvatar = masterAgent.avatar,
                senderColor = masterAgent.accentColor,
                senderRole = masterAgent.role,
                content = "Deploy the demo to the production environment?",
                targetAgentId = coderAgent.id,
            ),
        )

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background),
    ) {
        AgentGroupChatMessageList(
            messages = sampleMessages,
            typingAgentIds = setOf(coderAgent.id),
            agentNameForId = { agentId ->
                when (agentId) {
                    masterAgent.id -> masterAgent.name
                    coderAgent.id -> coderAgent.name
                    researcherAgent.id -> researcherAgent.name
                    else -> "Agent"
                }
            },
            onApproveMessage = {},
            onRejectMessage = {},
            masterStreamingState = StreamingState.idle(),
        )
    }
}
