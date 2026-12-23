/*
 * Copyright 2026 Zero-Assist Community
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 */

@file:Suppress("TooManyFunctions")

package com.zeroclaw.android.ui.screen.terminal

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.animateColorAsState
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.togetherWith
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.exclude
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.isImeVisible
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyItemScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.outlined.AttachFile
import androidx.compose.material.icons.outlined.Mic
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.zeroclaw.android.ui.component.ProcessedImageThumbnail
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.zeroclaw.android.ZeroClawApplication
import com.zeroclaw.android.model.Agent
import com.zeroclaw.android.model.BackgroundProcessState
import com.zeroclaw.android.model.ProcessedImage
import com.zeroclaw.android.model.ServiceState
import com.zeroclaw.android.routine.RoutineProposal
import com.zeroclaw.android.service.ChatSurface
import com.zeroclaw.android.service.askuser.AskUserCoordinator
import com.zeroclaw.android.service.askuser.PendingUserQuestion
import com.zeroclaw.android.ui.component.AnsweringBanner
import com.zeroclaw.android.ui.component.CameraPreviewSheet
import com.zeroclaw.android.ui.component.CustomAnswerMode
import com.zeroclaw.android.ui.component.CustomAnswerModeController
import com.zeroclaw.android.ui.component.LoadingIndicator
import com.zeroclaw.android.ui.component.MarkdownText
import com.zeroclaw.android.ui.component.RoutineProposalCard
import com.zeroclaw.android.ui.component.UserQuestionCard
import com.zeroclaw.android.service.VoicePromptState
import com.zeroclaw.android.service.termux.TermuxApprovalRequest
import com.zeroclaw.android.service.termux.TermuxCommandRisk
import com.zeroclaw.android.ui.history.ConversationHistoryDrawerHost
import com.zeroclaw.android.ui.screen.agents.ActiveAgentsBar
import com.zeroclaw.android.ui.screen.agents.AgentGroupChatMessageList
import com.zeroclaw.android.ui.screen.agents.AgentGroupChatState
import com.zeroclaw.android.ui.screen.agents.AgentGroupChatViewModel
import com.zeroclaw.android.ui.screen.agents.ChatInputBar
import com.zeroclaw.android.ui.screen.agents.PendingImagesStrip as GroupChatPendingImagesStrip
import com.zeroclaw.android.ui.screen.terminal.orb.OrbSize
import com.zeroclaw.android.ui.screen.terminal.orb.OrbState
import com.zeroclaw.android.ui.screen.terminal.orb.OrbTheme
import com.zeroclaw.android.ui.screen.terminal.orb.ThinkingOrb
import com.zeroclaw.android.ui.screen.terminal.quickstart.TerminalQuickStartPanel
import com.zeroclaw.android.ui.theme.TerminalTypography
import com.zeroclaw.android.ui.theme.ZeroAssistSpacing
import com.zeroclaw.android.util.LocalPowerSaveMode
import kotlinx.coroutines.launch

/** Horizontal padding inside the input bar. */
private const val INPUT_BAR_PADDING_DP = 0

/** Spacing between items in the scrollback. */
private const val BLOCK_SPACING_DP = 4

/** Avoid expensive smooth scrolls once the terminal has a real scrollback. */
private const val ANIMATED_AUTOSCROLL_MAX_BLOCKS = 80

/** Maximum images per picker invocation. */
private const val MAX_PICKER_IMAGES = 5

/** Autocomplete item vertical padding. */
private const val AUTOCOMPLETE_ITEM_V_PAD_DP = 10

/** Autocomplete item horizontal padding. */
private const val AUTOCOMPLETE_ITEM_H_PAD_DP = 12

/** Small spacing used between elements. */
private const val SMALL_SPACING_DP = 4

/** Pending image strip item horizontal padding. */
private const val STRIP_ITEM_H_PAD_DP = 8

/** Size of the thumbnail preview shown inside a pending image chip. */
private const val PENDING_IMAGE_THUMB_DP = 28

/** Pending image strip item vertical padding. */
private const val STRIP_ITEM_V_PAD_DP = 4

/** Pending image strip corner radius. */
private const val STRIP_ITEM_CORNER_DP = 4

/** Dismiss badge size for pending images. */
private const val DISMISS_BADGE_DP = 16

/** Dismiss icon size. */
private const val DISMISS_ICON_DP = 10

/** Loading indicator size in the pending strip. */
private const val PROCESSING_INDICATOR_DP = 14

/** Maximum agent shortcuts shown in the empty terminal quick-start panel. */
private const val MAX_QUICK_START_AGENTS = 4

/** Commands surfaced in the empty terminal quick-start panel. */
private val quickStartCommandLabels = listOf("/status", "/health", "/doctor", "/agents", "/tools")

/** Placeholder shown in the terminal prompt when it is not in answer mode. */
private const val TERMINAL_INPUT_PLACEHOLDER = "Ask anything or / for commands..."

private enum class TerminalPane {
    TERMINAL,
    GROUP_CHAT,
}

private fun terminalStatusLabel(serviceState: ServiceState): String =
    when (serviceState) {
        ServiceState.STOPPED -> "Daemon offline"
        ServiceState.STARTING -> "Starting..."
        ServiceState.RUNNING -> "Running"
        ServiceState.STOPPING -> "Stopping..."
        ServiceState.ERROR -> "Daemon error"
    }

/**
 * Terminal REPL screen for interacting with the Zero-Assist daemon.
 *
 * Thin stateful wrapper that collects [TerminalViewModel] flows and
 * delegates rendering to [TerminalContent]. Provides the photo picker
 * launcher for image attachments.
 *
 * @param edgeMargin Horizontal padding based on window width size class.
 * @param terminalViewModel The [TerminalViewModel] for terminal state.
 * @param modifier Modifier applied to the root layout.
 */
@Composable
fun TerminalScreen(
    edgeMargin: Dp,
    terminalViewModel: TerminalViewModel = viewModel(),
    groupChatViewModel: AgentGroupChatViewModel = viewModel(),
    initialInput: String? = null,
    onOpenSettings: () -> Unit = {},
    onOpenProposalEditor: (String) -> Unit = {},
    modifier: Modifier = Modifier,
) {
    val app = LocalContext.current.applicationContext as ZeroClawApplication
    val visibilityOwner = remember { Any() }
    val conversationId by terminalViewModel.conversationId.collectAsStateWithLifecycle()
    val pendingOpenConversationId by
        app.chatConversationCoordinator.pendingOpenConversationId.collectAsStateWithLifecycle()
    val pendingOpenSurface by
        app.chatConversationCoordinator.pendingOpenSurface.collectAsStateWithLifecycle()
    // Only one-shot capture requests are collected at the screen shell level.
    // Terminal/group-chat state is collected inside [TerminalScreenBody] so
    // per-token updates never recompose the drawer host or this wrapper.
    val cameraCaptureRequest by terminalViewModel.cameraCaptureRequest.collectAsStateWithLifecycle()
    val screenCaptureRequest by terminalViewModel.screenCaptureRequest.collectAsStateWithLifecycle()
    val groupCameraCaptureRequest by groupChatViewModel.cameraCaptureRequest.collectAsStateWithLifecycle()
    val groupScreenCaptureRequest by groupChatViewModel.screenCaptureRequest.collectAsStateWithLifecycle()
    val coroutineScope = rememberCoroutineScope()
    val switchConversation: (String) -> Unit =
        remember(app, terminalViewModel, groupChatViewModel, coroutineScope, visibilityOwner) {
            { requestedConversationId ->
                coroutineScope.launch {
                    val resolved =
                        app.conversationSessionManager.switchToConversation(requestedConversationId)
                    terminalViewModel.bindConversation(resolved)
                    groupChatViewModel.bindConversation(resolved)
                    app.chatConversationCoordinator.setVisibleConversation(resolved, visibilityOwner)
                    app.chatConversationCoordinator.consumeOpenRequest(resolved)
                }
            }
        }
    val startNewChat: () -> Unit =
        remember(app, terminalViewModel, groupChatViewModel, coroutineScope, visibilityOwner) {
            {
                coroutineScope.launch {
                    AskUserCoordinator.cancelPending()
                    terminalViewModel.customAnswerMode.clear()
                    groupChatViewModel.customAnswerMode.clear()
                    val currentConversationId = terminalViewModel.conversationId.value
                    val nextConversationId =
                        app.conversationSessionManager.startNewSession(currentConversationId)
                    terminalViewModel.bindConversation(nextConversationId)
                    groupChatViewModel.bindConversation(nextConversationId)
                    app.chatConversationCoordinator.setVisibleConversation(
                        nextConversationId,
                        visibilityOwner,
                    )
                }
            }
        }
    val screenCaptureLauncher =
        rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            terminalViewModel.onScreenCapturePermissionResult(result.resultCode, result.data)
        }
    val groupScreenCaptureLauncher =
        rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            groupChatViewModel.onScreenCapturePermissionResult(result.resultCode, result.data)
        }

    LaunchedEffect(conversationId, visibilityOwner) {
        val currentConversationId = conversationId?.takeIf { it.isNotBlank() } ?: return@LaunchedEffect
        groupChatViewModel.bindConversation(currentConversationId)
        app.chatConversationCoordinator.setVisibleConversation(
            currentConversationId,
            visibilityOwner,
        )
    }

    LaunchedEffect(pendingOpenConversationId, pendingOpenSurface) {
        if (pendingOpenSurface != ChatSurface.TERMINAL) return@LaunchedEffect
        val targetConversationId =
            pendingOpenConversationId?.takeIf { it.isNotBlank() } ?: return@LaunchedEffect
        if (targetConversationId == conversationId) {
            app.chatConversationCoordinator.consumeOpenRequest(targetConversationId)
        } else {
            switchConversation(targetConversationId)
        }
    }

    DisposableEffect(conversationId, app, visibilityOwner) {
        val currentConversationId = conversationId
        if (!currentConversationId.isNullOrBlank()) {
            app.chatConversationCoordinator.setVisibleConversation(
                currentConversationId,
                visibilityOwner,
            )
        }
        onDispose {
            app.chatConversationCoordinator.clearVisibleConversation(
                currentConversationId,
                visibilityOwner,
            )
        }
    }

    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner, terminalViewModel) {
        val observer =
            LifecycleEventObserver { _, event ->
                if (event == Lifecycle.Event.ON_STOP) {
                    terminalViewModel.abortVoicePrompt()
                }
            }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            terminalViewModel.abortVoicePrompt()
        }
    }

    LaunchedEffect(screenCaptureRequest?.requestId) {
        if (screenCaptureRequest != null) {
            app.screenCaptureBridge.requestPermission(screenCaptureLauncher)
            terminalViewModel.consumeScreenCaptureRequest()
        }
    }

    LaunchedEffect(groupScreenCaptureRequest?.requestId) {
        if (groupScreenCaptureRequest != null) {
            app.screenCaptureBridge.requestPermission(groupScreenCaptureLauncher)
            groupChatViewModel.consumeScreenCaptureRequest()
        }
    }

    ConversationHistoryDrawerHost(
        onNewChat = startNewChat,
        onOpenConversation = switchConversation,
        onOpenSettings = onOpenSettings,
        modifier = modifier,
    ) { openDrawer ->
        TerminalScreenBody(
            terminalViewModel = terminalViewModel,
            groupChatViewModel = groupChatViewModel,
            openDrawer = openDrawer,
            edgeMargin = edgeMargin,
            initialInput = initialInput,
            onOpenProposalEditor = onOpenProposalEditor,
            onStartNewChat = startNewChat,
        )
    }

    cameraCaptureRequest?.let {
        CameraPreviewSheet(
            onDismiss = terminalViewModel::dismissCameraCaptureRequest,
            onImageCaptured = terminalViewModel::onCameraImageCaptured,
        )
    }

    groupCameraCaptureRequest?.let {
        CameraPreviewSheet(
            onDismiss = groupChatViewModel::dismissCameraCaptureRequest,
            onImageCaptured = groupChatViewModel::onCameraImageCaptured,
        )
    }
}

/**
 * Collects terminal and embedded group-chat state and renders [TerminalContent].
 *
 * Kept separate from [TerminalScreen] so per-token streaming updates only
 * invalidate this subtree instead of the drawer host and capture launchers.
 */
@Composable
private fun TerminalScreenBody(
    terminalViewModel: TerminalViewModel,
    groupChatViewModel: AgentGroupChatViewModel,
    openDrawer: () -> Unit,
    edgeMargin: Dp,
    initialInput: String?,
    onOpenProposalEditor: (String) -> Unit,
    onStartNewChat: () -> Unit,
) {
    val state by terminalViewModel.state.collectAsStateWithLifecycle()
    // Hot flows (per-token streaming, per-chunk group chat, per-keystroke
    // composers, per-frame voice levels) stay as State objects so this body
    // never recomposes when only their leaf consumers need to.
    val streamingState = terminalViewModel.streamingState.collectAsStateWithLifecycle()
    val pendingQuestion by terminalViewModel.pendingQuestion.collectAsStateWithLifecycle()
    val voicePromptState = terminalViewModel.voicePromptState.collectAsStateWithLifecycle()
    val isSessionReady by terminalViewModel.isSessionReady.collectAsStateWithLifecycle()
    val proposals by terminalViewModel.proposals.collectAsStateWithLifecycle()
    val proactiveRoutinesEnabled by terminalViewModel.proactiveRoutinesEnabled.collectAsStateWithLifecycle()
    val proposalAgents by terminalViewModel.allAgents.collectAsStateWithLifecycle()
    val processingProposalIds by terminalViewModel.processingProposalIds.collectAsStateWithLifecycle()
    val groupChatState = groupChatViewModel.chatState.collectAsStateWithLifecycle()
    val groupChatPendingQuestion = groupChatViewModel.pendingQuestion.collectAsStateWithLifecycle()
    val groupChatInput = groupChatViewModel.userInputText.collectAsStateWithLifecycle()
    val groupChatPendingImages = groupChatViewModel.pendingImages.collectAsStateWithLifecycle()
    val isProcessingGroupChatImages = groupChatViewModel.isProcessingImages.collectAsStateWithLifecycle()
    val selectedMentionTarget = groupChatViewModel.selectedMentionTarget.collectAsStateWithLifecycle()
    val groupChatProposals = groupChatViewModel.proposals.collectAsStateWithLifecycle()
    val groupChatProcessingProposalIds = groupChatViewModel.processingProposalIds.collectAsStateWithLifecycle()
    val app = LocalContext.current.applicationContext as ZeroClawApplication
    val serviceState by app.daemonBridge.serviceState.collectAsStateWithLifecycle()
    val currentOpenDrawer by rememberUpdatedState(openDrawer)
    val terminalActions =
        remember(terminalViewModel, onStartNewChat) {
            TerminalActions(
                onSubmit = terminalViewModel::submitInput,
                onAttachImages = terminalViewModel::attachImages,
                onRemoveImage = terminalViewModel::removeImage,
                onCancelAgent = terminalViewModel::cancelAgentTurn,
                onApproveTermuxCommand = terminalViewModel::approveTermuxCommand,
                onTrySaferTermuxCommand = terminalViewModel::rejectTermuxCommand,
                onResetSession = onStartNewChat,
                onOpenDrawer = { currentOpenDrawer() },
                onStartVoiceInput = terminalViewModel::startVoicePrompt,
                onFinishVoiceInput = terminalViewModel::finishVoicePrompt,
                onCancelVoiceInput = terminalViewModel::cancelVoicePrompt,
                onVoiceCompletionConsumed = terminalViewModel::consumeVoicePromptCompletion,
                onVoiceErrorDismissed = terminalViewModel::dismissVoicePromptError,
                onSelectQuestionOption = terminalViewModel::submitQuestionOption,
                onSubmitQuestionCustom = terminalViewModel::submitQuestionCustom,
                onSkipQuestion = terminalViewModel::skipQuestion,
            )
        }
    val groupChatActions =
        remember(groupChatViewModel) {
            GroupChatActions(
                onInputChange = groupChatViewModel::updateUserInput,
                // Read the ViewModel's live value at click time instead of
                // subscribing this scope to every composer keystroke.
                onSendMessage = { groupChatViewModel.submitUserMessage(groupChatViewModel.userInputText.value) },
                onApproveMessage = groupChatViewModel::approveMessage,
                onRejectMessage = groupChatViewModel::rejectMessage,
                onMentionSelected = groupChatViewModel::selectMentionTarget,
                onClearMention = { groupChatViewModel.selectMentionTarget(null) },
                onAttachImages = groupChatViewModel::attachImages,
                onRemoveImage = groupChatViewModel::removeImage,
                onSelectQuestionOption = groupChatViewModel::submitQuestionOption,
                onSubmitQuestionCustom = groupChatViewModel::submitQuestionCustom,
                onSkipQuestion = groupChatViewModel::skipQuestion,
            )
        }
    val canvasPanelOpen by terminalViewModel.canvasPanelOpen.collectAsStateWithLifecycle()
    val activeCanvasId by terminalViewModel.activeCanvasId.collectAsStateWithLifecycle()
    val onToggleCanvasPanel = remember(terminalViewModel) { { terminalViewModel.toggleCanvasPanel() } }
    val onConfirmProposal = remember(terminalViewModel) { { id: String -> terminalViewModel.confirmProposal(id) } }
    val onDismissProposal = remember(terminalViewModel) { { id: String -> terminalViewModel.dismissProposal(id) } }
    val onConfirmGroupChatProposal =
        remember(groupChatViewModel) { { id: String -> groupChatViewModel.confirmProposal(id) } }
    val onDismissGroupChatProposal =
        remember(groupChatViewModel) { { id: String -> groupChatViewModel.dismissProposal(id) } }

    TerminalContentImpl(
        state = state,
        streamingState = streamingState,
        pendingQuestion = pendingQuestion,
        terminalAnswerMode = terminalViewModel.customAnswerMode,
        groupChatAnswerMode = groupChatViewModel.customAnswerMode,
        isSessionReady = isSessionReady,
        serviceState = serviceState,
        groupChatState = groupChatState,
        groupChatPendingQuestion = groupChatPendingQuestion,
        groupChatInput = groupChatInput,
        groupChatPendingImages = groupChatPendingImages,
        isProcessingGroupChatImages = isProcessingGroupChatImages,
        selectedMentionTarget = selectedMentionTarget,
        terminalActions = terminalActions,
        voicePromptState = voicePromptState,
        groupChatActions = groupChatActions,
        edgeMargin = edgeMargin,
        initialInput = initialInput,
        canvasPanelOpen = canvasPanelOpen,
        onToggleCanvasPanel = onToggleCanvasPanel,
        onDismissCanvas = onToggleCanvasPanel,
        activeCanvasId = activeCanvasId,
        proposals = proposals,
        proactiveRoutinesEnabled = proactiveRoutinesEnabled,
        proposalAgents = proposalAgents,
        processingProposalIds = processingProposalIds,
        onConfirmProposal = onConfirmProposal,
        onEditProposal = onOpenProposalEditor,
        onDismissProposal = onDismissProposal,
        groupChatProposals = groupChatProposals,
        groupChatProcessingProposalIds = groupChatProcessingProposalIds,
        onConfirmGroupChatProposal = onConfirmGroupChatProposal,
        onDismissGroupChatProposal = onDismissGroupChatProposal,
        modifier = Modifier,
    )
}

/**
 * Stateless terminal content composable for testing.
 *
 * Renders the terminal scrollback buffer, input bar, pending image
 * strip, autocomplete overlay, and live agent streaming card. All
 * state is passed in as parameters for deterministic previews and
 * unit tests.
 *
 * @param state Aggregated terminal state snapshot.
 * @param streamingState Live agent session streaming state.
 * @param serviceState Current daemon service lifecycle state.
 * @param onSubmit Callback to submit user input text.
 * @param onAttachImages Callback to attach images from URIs.
 * @param onRemoveImage Callback to remove a pending image by index.
 * @param onCancelAgent Callback to cancel the active agent turn.
 * @param edgeMargin Horizontal padding based on window width size class.
 * @param modifier Modifier applied to the root layout.
 */
internal data class GroupChatActions(
    val onInputChange: (String) -> Unit = {},
    val onSendMessage: () -> Unit = {},
    val onApproveMessage: (String) -> Unit = {},
    val onRejectMessage: (String) -> Unit = {},
    val onMentionSelected: (Agent) -> Unit = {},
    val onClearMention: () -> Unit = {},
    val onAttachImages: (List<Uri>) -> Unit = {},
    val onRemoveImage: (Int) -> Unit = {},
    val onSelectQuestionOption: (String, Int) -> Unit = { _, _ -> },
    val onSubmitQuestionCustom: (String, String) -> Unit = { _, _ -> },
    val onSkipQuestion: (String) -> Unit = {},
)

internal data class BackgroundProcessActions(
    val onClose: () -> Unit = {},
    val onToggleExpand: () -> Unit = {},
    val onShow: () -> Unit = {},
)

internal data class TerminalActions(
    val onSubmit: (String) -> Unit,
    val onAttachImages: (List<Uri>) -> Unit,
    val onRemoveImage: (Int) -> Unit,
    val onCancelAgent: () -> Unit,
    val onApproveTermuxCommand: (String) -> Unit = {},
    val onTrySaferTermuxCommand: (String) -> Unit = {},
    val onResetSession: () -> Unit = {},
    val onOpenDrawer: () -> Unit = {},
    val onStartVoiceInput: (String) -> Unit = {},
    val onFinishVoiceInput: () -> Unit = {},
    val onCancelVoiceInput: () -> Unit = {},
    val onVoiceCompletionConsumed: (Long) -> Unit = {},
    val onVoiceErrorDismissed: () -> Unit = {},
    val onSelectQuestionOption: (String, Int) -> Unit = { _, _ -> },
    val onSubmitQuestionCustom: (String, String) -> Unit = { _, _ -> },
    val onSkipQuestion: (String) -> Unit = {},
)

@Suppress("OutdatedDocumentation")
@Composable
internal fun TerminalContent(
    state: TerminalState,
    streamingState: StreamingState,
    isSessionReady: Boolean = true,
    serviceState: ServiceState,
    pendingQuestion: PendingUserQuestion? = null,
    terminalAnswerMode: CustomAnswerModeController = remember { CustomAnswerModeController() },
    groupChatAnswerMode: CustomAnswerModeController = remember { CustomAnswerModeController() },
    groupChatState: AgentGroupChatState = AgentGroupChatState(),
    groupChatPendingQuestion: PendingUserQuestion? = null,
    groupChatInput: String = "",
    groupChatPendingImages: List<ProcessedImage> = emptyList(),
    isProcessingGroupChatImages: Boolean = false,
    selectedMentionTarget: Agent? = null,
    terminalActions: TerminalActions,
    voicePromptState: VoicePromptState = VoicePromptState(),
    groupChatActions: GroupChatActions = GroupChatActions(),
    backgroundProcessState: BackgroundProcessState = BackgroundProcessState(),
    backgroundProcessActions: BackgroundProcessActions = BackgroundProcessActions(),
    edgeMargin: Dp,
    initialInput: String? = null,
    canvasPanelOpen: Boolean = false,
    onToggleCanvasPanel: () -> Unit = {},
    onDismissCanvas: () -> Unit = {},
    activeCanvasId: String = "default",
    proposals: List<RoutineProposal> = emptyList(),
    proactiveRoutinesEnabled: Boolean = true,
    proposalAgents: List<Agent> = emptyList(),
    processingProposalIds: Set<String> = emptySet(),
    onConfirmProposal: (String) -> Unit = {},
    onEditProposal: (String) -> Unit = {},
    onDismissProposal: (String) -> Unit = {},
    groupChatProposals: List<RoutineProposal> = emptyList(),
    groupChatProcessingProposalIds: Set<String> = emptySet(),
    onConfirmGroupChatProposal: (String) -> Unit = {},
    onDismissGroupChatProposal: (String) -> Unit = {},
    modifier: Modifier = Modifier,
) {
    TerminalContentImpl(
        state = state,
        streamingState = rememberUpdatedState(streamingState),
        isSessionReady = isSessionReady,
        serviceState = serviceState,
        pendingQuestion = pendingQuestion,
        terminalAnswerMode = terminalAnswerMode,
        groupChatAnswerMode = groupChatAnswerMode,
        groupChatState = rememberUpdatedState(groupChatState),
        groupChatPendingQuestion = rememberUpdatedState(groupChatPendingQuestion),
        groupChatInput = rememberUpdatedState(groupChatInput),
        groupChatPendingImages = rememberUpdatedState(groupChatPendingImages),
        isProcessingGroupChatImages = rememberUpdatedState(isProcessingGroupChatImages),
        selectedMentionTarget = rememberUpdatedState(selectedMentionTarget),
        terminalActions = terminalActions,
        voicePromptState = rememberUpdatedState(voicePromptState),
        groupChatActions = groupChatActions,
        edgeMargin = edgeMargin,
        initialInput = initialInput,
        canvasPanelOpen = canvasPanelOpen,
        onToggleCanvasPanel = onToggleCanvasPanel,
        onDismissCanvas = onDismissCanvas,
        activeCanvasId = activeCanvasId,
        proposals = proposals,
        proactiveRoutinesEnabled = proactiveRoutinesEnabled,
        proposalAgents = proposalAgents,
        processingProposalIds = processingProposalIds,
        onConfirmProposal = onConfirmProposal,
        onEditProposal = onEditProposal,
        onDismissProposal = onDismissProposal,
        groupChatProposals = rememberUpdatedState(groupChatProposals),
        groupChatProcessingProposalIds = rememberUpdatedState(groupChatProcessingProposalIds),
        onConfirmGroupChatProposal = onConfirmGroupChatProposal,
        onDismissGroupChatProposal = onDismissGroupChatProposal,
        modifier = modifier,
    )
}

/**
 * State-scoped terminal layout.
 *
 * Per-token streams (terminal + group chat), per-keystroke composers and
 * per-frame voice levels are received as [State] objects and only read inside
 * the leaf composables that display them, so a token update never re-executes
 * the terminal's root layout or unrelated panes.
 */
@Suppress("OutdatedDocumentation", "LongParameterList")
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
private fun TerminalContentImpl(
    state: TerminalState,
    streamingState: State<StreamingState>,
    isSessionReady: Boolean,
    serviceState: ServiceState,
    pendingQuestion: PendingUserQuestion?,
    terminalAnswerMode: CustomAnswerModeController,
    groupChatAnswerMode: CustomAnswerModeController,
    groupChatState: State<AgentGroupChatState>,
    groupChatPendingQuestion: State<PendingUserQuestion?>,
    groupChatInput: State<String>,
    groupChatPendingImages: State<List<ProcessedImage>>,
    isProcessingGroupChatImages: State<Boolean>,
    selectedMentionTarget: State<Agent?>,
    terminalActions: TerminalActions,
    voicePromptState: State<VoicePromptState>,
    groupChatActions: GroupChatActions,
    edgeMargin: Dp,
    initialInput: String?,
    canvasPanelOpen: Boolean,
    onToggleCanvasPanel: () -> Unit,
    onDismissCanvas: () -> Unit,
    activeCanvasId: String,
    proposals: List<RoutineProposal>,
    proactiveRoutinesEnabled: Boolean,
    proposalAgents: List<Agent>,
    processingProposalIds: Set<String>,
    onConfirmProposal: (String) -> Unit,
    onEditProposal: (String) -> Unit,
    onDismissProposal: (String) -> Unit,
    groupChatProposals: State<List<RoutineProposal>>,
    groupChatProcessingProposalIds: State<Set<String>>,
    onConfirmGroupChatProposal: (String) -> Unit,
    onDismissGroupChatProposal: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val listState = rememberLazyListState()
    val snackbarHostState = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val focusManager = LocalFocusManager.current
    val keyboardController = LocalSoftwareKeyboardController.current
    var inputText by remember { mutableStateOf("") }
    var initialInputConsumed by rememberSaveable(initialInput) { mutableStateOf(false) }
    val isPowerSave = LocalPowerSaveMode.current
    val terminalInputFocusRequester = remember { FocusRequester() }
    val groupChatInputFocusRequester = remember { FocusRequester() }
    var pendingFocusPane by remember { mutableStateOf<TerminalPane?>(null) }
    val isKeyboardVisible = WindowInsets.isImeVisible
    val terminalStatusDescription = terminalStatusLabel(serviceState).lowercase()

    val photoPickerLauncher =
        rememberLauncherForActivityResult(
            contract = ActivityResultContracts.PickMultipleVisualMedia(MAX_PICKER_IMAGES),
        ) { uris: List<Uri> ->
            if (uris.isNotEmpty()) {
                terminalActions.onAttachImages(uris)
            }
        }
    val groupChatPhotoPickerLauncher =
        rememberLauncherForActivityResult(
            contract = ActivityResultContracts.PickMultipleVisualMedia(MAX_PICKER_IMAGES),
        ) { uris: List<Uri> ->
            if (uris.isNotEmpty()) {
                groupChatActions.onAttachImages(uris)
            }
        }

    var pendingVoiceDraft by remember { mutableStateOf<String?>(null) }
    val voicePermissionLauncher =
        rememberLauncherForActivityResult(
            contract = ActivityResultContracts.RequestPermission(),
        ) { granted ->
            val draft = pendingVoiceDraft.orEmpty()
            pendingVoiceDraft = null
            if (granted) {
                terminalActions.onStartVoiceInput(draft)
            } else {
                scope.launch {
                    snackbarHostState.showSnackbar(
                        "Microphone permission is needed for voice input.",
                    )
                }
            }
        }
    val requestVoiceInput: () -> Unit = {
        val draft = inputText
        keyboardController?.hide()
        focusManager.clearFocus(force = true)
        if (
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.RECORD_AUDIO,
            ) == PackageManager.PERMISSION_GRANTED
        ) {
            terminalActions.onStartVoiceInput(draft)
        } else {
            pendingVoiceDraft = draft
            voicePermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
        }
    }

    // Derived booleans only invalidate the root when the active/idle boundary
    // actually flips, not on every streamed token or group-chat chunk.
    val isAgentActive by
        remember(streamingState) {
            derivedStateOf { streamingState.value.phase.isActive }
        }
    val isInputDisabled = state.isLoading || isAgentActive
    val hasGroupChat by
        remember(groupChatState) {
            derivedStateOf {
                val chat = groupChatState.value
                chat.activeAgents.isNotEmpty() ||
                    chat.messages.isNotEmpty() ||
                    chat.typingAgentIds.isNotEmpty()
            }
        }
    val hasPendingApprovals by
        remember(groupChatState) {
            derivedStateOf { groupChatState.value.hasPendingApprovals }
        }
    val pendingGroupQuestion = groupChatPendingQuestion.value
    var selectedPane by rememberSaveable(hasGroupChat) {
        mutableStateOf(TerminalPane.TERMINAL)
    }

    val currentTerminalActions by rememberUpdatedState(terminalActions)
    val stableOnRemove: (Int) -> Unit = remember { { index -> currentTerminalActions.onRemoveImage(index) } }
    val currentInputText by rememberUpdatedState(inputText)
    val onInputChange: (String) -> Unit = remember { { value -> inputText = value } }
    val onTerminalSubmit: () -> Unit =
        remember(terminalAnswerMode, terminalActions, keyboardController, focusManager) {
            {
                keyboardController?.hide()
                focusManager.clearFocus(force = true)
                val answering = terminalAnswerMode.activeQuestion
                if (answering != null) {
                    val answer = currentInputText.trim()
                    if (answer.isNotEmpty()) {
                        terminalActions.onSubmitQuestionCustom(answering.id, answer)
                        inputText = ""
                        terminalAnswerMode.clear()
                    }
                } else {
                    terminalActions.onSubmit(currentInputText)
                    inputText = ""
                }
            }
        }
    val onAttachFromPicker: () -> Unit =
        remember(photoPickerLauncher) {
            {
                photoPickerLauncher.launch(
                    PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly),
                )
            }
        }
    val onGroupChatAttachFromPicker: () -> Unit =
        remember(groupChatPhotoPickerLauncher) {
            {
                groupChatPhotoPickerLauncher.launch(
                    PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly),
                )
            }
        }
    val onSelectQuestionOption: (String, Int) -> Unit =
        remember(terminalAnswerMode, terminalActions, keyboardController, focusManager) {
            { questionId, index ->
                keyboardController?.hide()
                focusManager.clearFocus(force = true)
                terminalAnswerMode.clearIfMatches(questionId)
                terminalActions.onSelectQuestionOption(questionId, index)
            }
        }
    val onSkipQuestion: (String) -> Unit =
        remember(terminalAnswerMode, terminalActions) {
            { questionId ->
                terminalAnswerMode.clearIfMatches(questionId)
                terminalActions.onSkipQuestion(questionId)
            }
        }
    val quickStartAgents by
        remember(groupChatState) {
            derivedStateOf {
                val chat = groupChatState.value
                (chat.activeAgents + chat.agents.values)
                    .distinctBy { it.id }
                    .take(MAX_QUICK_START_AGENTS)
            }
        }

    val lastProposalUpdatedAt = proposals.maxOfOrNull { it.updatedAtEpochMs } ?: 0L
    LaunchedEffect(state.blocks.size, proposals.size, lastProposalUpdatedAt, isAgentActive) {
        if (state.blocks.isNotEmpty() || proposals.isNotEmpty() || isAgentActive) {
            if (isPowerSave || state.blocks.size > ANIMATED_AUTOSCROLL_MAX_BLOCKS) {
                listState.scrollToItem(0)
            } else {
                listState.animateScrollToItem(0)
            }
        }
    }

    LaunchedEffect(hasGroupChat) {
        if (!hasGroupChat && selectedPane == TerminalPane.GROUP_CHAT) {
            selectedPane = TerminalPane.TERMINAL
        }
    }

    // Bring the group chat pane forward when an agent there asks a question so
    // the pending question card is always visible where it was asked.
    LaunchedEffect(pendingGroupQuestion?.id, hasGroupChat) {
        if (pendingGroupQuestion != null && hasGroupChat) {
            selectedPane = TerminalPane.GROUP_CHAT
        }
    }

    LaunchedEffect(initialInput, initialInputConsumed) {
        if (!initialInputConsumed && !initialInput.isNullOrBlank()) {
            inputText = initialInput
            initialInputConsumed = true
        }
    }

    // Voice completion/error are one-shot events; collect them in a leaf effect
    // so continuous dictation levels never recompose the terminal layout.
    TerminalVoiceEventEffects(
        voicePromptState = voicePromptState,
        onSetInput = { inputText = it },
        terminalActions = terminalActions,
        snackbarHostState = snackbarHostState,
    )

    // Leave delegated answer mode as soon as its question is resolved, skipped,
    // expired, replaced, or the surface is reset.
    LaunchedEffect(pendingQuestion?.id) {
        val active = terminalAnswerMode.activeQuestion ?: return@LaunchedEffect
        if (pendingQuestion?.id != active.id) terminalAnswerMode.clear()
    }

    LaunchedEffect(pendingGroupQuestion?.id) {
        val active = groupChatAnswerMode.activeQuestion ?: return@LaunchedEffect
        if (pendingGroupQuestion?.id != active.id) groupChatAnswerMode.clear()
    }

    LaunchedEffect(selectedPane, pendingFocusPane, hasGroupChat) {
        when (pendingFocusPane) {
            TerminalPane.TERMINAL ->
                if (selectedPane == TerminalPane.TERMINAL) {
                    terminalInputFocusRequester.requestFocus()
                    pendingFocusPane = null
                }
            TerminalPane.GROUP_CHAT ->
                if (selectedPane == TerminalPane.GROUP_CHAT && hasGroupChat) {
                    groupChatInputFocusRequester.requestFocus()
                    pendingFocusPane = null
                }
            null -> Unit
        }
    }

    val updateTerminalInputFromQuickStart: (String) -> Unit =
        remember {
            { text ->
                inputText = text
                selectedPane = TerminalPane.TERMINAL
                pendingFocusPane = TerminalPane.TERMINAL
            }
        }
    val onQuickStartAction: (String) -> Unit =
        remember { { action -> updateTerminalInputFromQuickStart(quickStartPromptFor(action)) } }
    val onQuickStartCommand: (String) -> Unit =
        remember { { command -> updateTerminalInputFromQuickStart("$command ") } }
    val onQuickStartAgent: (Agent) -> Unit =
        remember { { agent -> updateTerminalInputFromQuickStart("/delegate ${agent.id} ") } }
    val onPaneSelected: (TerminalPane) -> Unit = remember { { selectedPane = it } }

    TerminalPaneSelector(
        hasGroupChat = hasGroupChat,
        selectedPane = selectedPane,
        hasPendingApprovals = hasPendingApprovals,
        edgeMargin = edgeMargin,
        onPaneSelected = onPaneSelected,
    )

    Box(modifier = modifier.fillMaxSize()) {
        Column(
            modifier =
                Modifier
                    .fillMaxSize()
                    .background(MaterialTheme.colorScheme.background)
                    .semantics {
                        contentDescription = "Terminal controls, status: $terminalStatusDescription"
                    }
                    .windowInsetsPadding(
                        WindowInsets.safeDrawing
                            .exclude(WindowInsets.statusBars)
                            .exclude(WindowInsets.navigationBars)
                    ),
        ) {
            TerminalHeaderSection(
                isKeyboardVisible = isKeyboardVisible,
                edgeMargin = edgeMargin,
                serviceState = serviceState,
                isSessionReady = isSessionReady,
                terminalActions = terminalActions,
                canvasPanelOpen = canvasPanelOpen,
                onToggleCanvasPanel = onToggleCanvasPanel,
            )

            if (selectedPane == TerminalPane.GROUP_CHAT && hasGroupChat) {
                EmbeddedGroupChatPane(
                    groupChatState = groupChatState,
                    userInput = groupChatInput,
                    selectedMentionTarget = selectedMentionTarget,
                    onInputChange = groupChatActions.onInputChange,
                    onSendMessage = groupChatActions.onSendMessage,
                    onAttachImages = onGroupChatAttachFromPicker,
                    onApproveMessage = groupChatActions.onApproveMessage,
                    onRejectMessage = groupChatActions.onRejectMessage,
                    onMentionSelected = groupChatActions.onMentionSelected,
                    onClearMention = groupChatActions.onClearMention,
                    pendingImages = groupChatPendingImages,
                    isProcessingImages = isProcessingGroupChatImages,
                    onRemoveImage = groupChatActions.onRemoveImage,
                    inputFocusRequester = groupChatInputFocusRequester,
                    edgeMargin = edgeMargin,
                    proposals = groupChatProposals,
                    proactiveRoutinesEnabled = proactiveRoutinesEnabled,
                    proposalAgents = proposalAgents,
                    processingProposalIds = groupChatProcessingProposalIds,
                    onConfirmProposal = onConfirmGroupChatProposal,
                    onEditProposal = onEditProposal,
                    onDismissProposal = onDismissGroupChatProposal,
                    pendingQuestion = groupChatPendingQuestion,
                    onSelectQuestionOption = groupChatActions.onSelectQuestionOption,
                    onSubmitQuestionCustom = groupChatActions.onSubmitQuestionCustom,
                    onSkipQuestion = groupChatActions.onSkipQuestion,
                    answerMode = groupChatAnswerMode,
                    modifier = Modifier.weight(1f),
                )
            } else {
                TerminalScrollbackPane(
                    state = state,
                    streamingState = streamingState,
                    isAgentActive = isAgentActive,
                    listState = listState,
                    edgeMargin = edgeMargin,
                    quickStartAgents = quickStartAgents,
                    showQuickStart =
                        state.blocks.isEmpty() &&
                            proposals.isEmpty() &&
                            !state.isLoading &&
                            !isAgentActive,
                    onQuickStartAction = onQuickStartAction,
                    onQuickStartCommand = onQuickStartCommand,
                    onQuickStartAgent = onQuickStartAgent,
                    terminalActions = terminalActions,
                    context = context,
                    snackbarHostState = snackbarHostState,
                    scope = scope,
                    proposals = proposals,
                    proactiveRoutinesEnabled = proactiveRoutinesEnabled,
                    proposalAgents = proposalAgents,
                    processingProposalIds = processingProposalIds,
                    onConfirmProposal = onConfirmProposal,
                    onEditProposal = onEditProposal,
                    onDismissProposal = onDismissProposal,
                    modifier = Modifier.weight(1f),
                )
            }

            if (selectedPane == TerminalPane.TERMINAL || !hasGroupChat) {
                TerminalBottomControls(
                    state = state,
                    inputText = inputText,
                    onInputChange = onInputChange,
                    onSubmit = onTerminalSubmit,
                    onAttach = onAttachFromPicker,
                    isInputDisabled = isInputDisabled,
                    stableOnRemove = stableOnRemove,
                    terminalActions = terminalActions,
                    terminalInputFocusRequester = terminalInputFocusRequester,
                    edgeMargin = edgeMargin,
                    voicePromptState = voicePromptState,
                    onStartVoiceInput = requestVoiceInput,
                    onFinishVoiceInput = terminalActions.onFinishVoiceInput,
                    onCancelVoiceInput = terminalActions.onCancelVoiceInput,
                    pendingQuestion = pendingQuestion,
                    onSelectQuestionOption = onSelectQuestionOption,
                    onSubmitQuestionCustom = terminalActions.onSubmitQuestionCustom,
                    onSkipQuestion = onSkipQuestion,
                    answerMode = terminalAnswerMode,
                )
            }
        }

    SnackbarHost(
        hostState = snackbarHostState,
        modifier = Modifier.align(Alignment.BottomCenter),
    )

    if (canvasPanelOpen) {
        Surface(
            modifier = Modifier
                .fillMaxHeight()
                .fillMaxWidth(0.75f)
                .align(Alignment.CenterEnd)
                .shadow(8.dp),
            color = MaterialTheme.colorScheme.surface,
        ) {
            CanvasScreen(
                canvasId = activeCanvasId,
                onDismiss = onDismissCanvas,
            )
        }
    }
}
}

@Composable
private fun TerminalPaneSelector(
    hasGroupChat: Boolean,
    selectedPane: TerminalPane,
    hasPendingApprovals: Boolean,
    edgeMargin: Dp,
    onPaneSelected: (TerminalPane) -> Unit,
) {
    if (hasGroupChat) {
        Surface(
            color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f),
            shape = RoundedCornerShape(10.dp),
            border = BorderStroke(
                width = 1.dp,
                color = MaterialTheme.colorScheme.outline.copy(alpha = 0.15f),
            ),
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = edgeMargin, vertical = 4.dp),
        ) {
            Row(
                modifier = Modifier.padding(3.dp),
                horizontalArrangement = Arrangement.spacedBy(0.dp),
            ) {
                Surface(
                    color =
                        if (selectedPane == TerminalPane.TERMINAL) {
                            MaterialTheme.colorScheme.primary.copy(alpha = 0.14f)
                        } else {
                            Color.Transparent
                        },
                    shape = RoundedCornerShape(8.dp),
                    modifier = Modifier.weight(1f).clickable { onPaneSelected(TerminalPane.TERMINAL) },
                ) {
                    Text(
                        text = "Terminal",
                        style = MaterialTheme.typography.labelLarge,
                        color =
                            if (selectedPane == TerminalPane.TERMINAL) {
                                MaterialTheme.colorScheme.primary
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            },
                        fontWeight = if (selectedPane == TerminalPane.TERMINAL) FontWeight.SemiBold else FontWeight.Normal,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp).fillMaxWidth(),
                        textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                    )
                }
                Surface(
                    color =
                        if (selectedPane == TerminalPane.GROUP_CHAT) {
                            MaterialTheme.colorScheme.primary.copy(alpha = 0.14f)
                        } else {
                            Color.Transparent
                        },
                    shape = RoundedCornerShape(8.dp),
                    modifier = Modifier.weight(1f).clickable { onPaneSelected(TerminalPane.GROUP_CHAT) },
                ) {
                    Text(
                        text = if (hasPendingApprovals) "Agents pending" else "Agents",
                        style = MaterialTheme.typography.labelLarge,
                        color =
                            if (selectedPane == TerminalPane.GROUP_CHAT) {
                                MaterialTheme.colorScheme.primary
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            },
                        fontWeight =
                            if (selectedPane == TerminalPane.GROUP_CHAT) {
                                FontWeight.SemiBold
                            } else {
                                FontWeight.Normal
                            },
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp).fillMaxWidth(),
                        textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                    )
                }
            }
        }
    }
}

@Composable
private fun TerminalHeaderSection(
    isKeyboardVisible: Boolean,
    edgeMargin: Dp,
    serviceState: ServiceState,
    isSessionReady: Boolean,
    terminalActions: TerminalActions,
    canvasPanelOpen: Boolean = false,
    onToggleCanvasPanel: () -> Unit = {},
) {
    val isPowerSave = LocalPowerSaveMode.current
    AnimatedVisibility(
        visible = !isKeyboardVisible,
        enter =
            if (isPowerSave) {
                EnterTransition.None
            } else {
                fadeIn(tween(200, easing = FastOutSlowInEasing))
            },
        exit =
            if (isPowerSave) {
                ExitTransition.None
            } else {
                fadeOut(tween(150, easing = LinearOutSlowInEasing))
            },
    ) {
        Column(
            modifier = Modifier.padding(vertical = 2.dp),
        ) {
            TerminalHeader(
                serviceState = serviceState,
                sessionReady = isSessionReady,
                terminalActions = terminalActions,
                canvasPanelOpen = canvasPanelOpen,
                onToggleCanvasPanel = onToggleCanvasPanel,
                modifier = Modifier.padding(horizontal = edgeMargin),
            )
        }
    }
}

/**
 * Builds the LazyColumn item animation modifier for terminal chat items.
 *
 * Newly inserted blocks fade in, displaced items settle with a soft spring,
 * and removed items fade out. Power-save mode disables item animation.
 */
@OptIn(ExperimentalFoundationApi::class)
private fun LazyItemScope.chatItemAnimation(isPowerSave: Boolean): Modifier =
    if (isPowerSave) {
        Modifier
    } else {
        Modifier.animateItem(
            fadeInSpec = tween(durationMillis = 260, easing = FastOutSlowInEasing),
            placementSpec = spring(dampingRatio = 0.82f, stiffness = Spring.StiffnessMediumLow),
            fadeOutSpec = tween(durationMillis = 160, easing = LinearOutSlowInEasing),
        )
    }

/**
 * Drops consecutive identical system messages (for example repeated welcome
 * banners persisted across reconnects) so the scrollback stays quiet.
 */
private fun collapseDuplicateSystemBlocks(blocks: List<TerminalBlock>): List<TerminalBlock> {
    if (blocks.size < 2) return blocks
    val deduped = ArrayList<TerminalBlock>(blocks.size)
    for (block in blocks) {
        val previous = deduped.lastOrNull()
        if (
            block is TerminalBlock.System &&
            previous is TerminalBlock.System &&
            previous.text == block.text
        ) {
            continue
        }
        deduped.add(block)
    }
    return deduped
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun TerminalScrollbackPane(
    state: TerminalState,
    streamingState: State<StreamingState>,
    isAgentActive: Boolean,
    listState: androidx.compose.foundation.lazy.LazyListState,
    edgeMargin: Dp,
    quickStartAgents: List<Agent>,
    showQuickStart: Boolean,
    onQuickStartAction: (String) -> Unit,
    onQuickStartCommand: (String) -> Unit,
    onQuickStartAgent: (Agent) -> Unit,
    terminalActions: TerminalActions,
    context: Context,
    snackbarHostState: SnackbarHostState,
    scope: kotlinx.coroutines.CoroutineScope,
    proposals: List<RoutineProposal> = emptyList(),
    proactiveRoutinesEnabled: Boolean = true,
    proposalAgents: List<Agent> = emptyList(),
    processingProposalIds: Set<String> = emptySet(),
    onConfirmProposal: (String) -> Unit = {},
    onEditProposal: (String) -> Unit = {},
    onDismissProposal: (String) -> Unit = {},
    modifier: Modifier = Modifier,
) {
    val timeline = remember(state.blocks, proposals) {
        buildTerminalTimeline(
            blocks = collapseDuplicateSystemBlocks(state.blocks),
            proposals = proposals,
        )
    }

    val dismissedErrorIds = remember { mutableSetOf<Long>() }
    val isPowerSave = LocalPowerSaveMode.current
    // Only flip the list structure when the streaming bubble appears or
    // disappears; the bubble/thinking card read their own fields below.
    val hasStreamingResponse by
        remember(streamingState) {
            derivedStateOf { streamingState.value.responseText.isNotEmpty() }
        }

    LazyColumn(
        state = listState,
        reverseLayout = true,
        modifier = Modifier
            .then(modifier)
            .padding(horizontal = edgeMargin),
        verticalArrangement = Arrangement.spacedBy(BLOCK_SPACING_DP.dp),
    ) {
        if (showQuickStart) {
            item(key = "terminal-quick-start", contentType = "quick-start") {
                Box(
                    modifier =
                        chatItemAnimation(isPowerSave).padding(
                            horizontal = AUTOCOMPLETE_ITEM_H_PAD_DP.dp,
                            vertical = ZeroAssistSpacing.Small,
                        ),
                ) {
                    TerminalEmptyQuickStart(
                        slashCommands = quickStartCommandLabels,
                        recentAgents = quickStartAgents,
                        onActionSelected = onQuickStartAction,
                        onCommandSelected = onQuickStartCommand,
                        onRecentAgentSelected = onQuickStartAgent,
                    )
                }
            }
        }

        if (isAgentActive) {
            if (hasStreamingResponse) {
                item(key = "streaming-response", contentType = "streaming") {
                    Box(
                        modifier =
                            chatItemAnimation(isPowerSave).padding(
                                horizontal = AUTOCOMPLETE_ITEM_H_PAD_DP.dp,
                                vertical = SMALL_SPACING_DP.dp,
                            ),
                    ) {
                        StreamingResponseItem(streamingState = streamingState)
                    }
                }
            }

            item(key = "thinking-card", contentType = "thinking") {
                Box(
                    modifier =
                        chatItemAnimation(isPowerSave).padding(
                            horizontal = AUTOCOMPLETE_ITEM_H_PAD_DP.dp,
                            vertical = SMALL_SPACING_DP.dp,
                        ),
                ) {
                    ThinkingCardItem(
                        streamingState = streamingState,
                        onCancel = terminalActions.onCancelAgent,
                    )
                }
            }
        } else if (state.isLoading) {
            item(key = "spinner", contentType = "spinner") {
                Box(
                    modifier =
                        chatItemAnimation(isPowerSave).padding(
                            horizontal = AUTOCOMPLETE_ITEM_H_PAD_DP.dp,
                            vertical = SMALL_SPACING_DP.dp,
                        ),
                ) {
                    BrailleSpinner(
                        label = "Thinking\u2026",
                    )
                }
            }
        }

        items(
            items = timeline,
            key = { item -> item.renderKey },
            contentType = { item ->
                when (item) {
                    is TerminalTimelineItem.Block -> item.block::class.simpleName
                    is TerminalTimelineItem.Proposal -> "routine-proposal"
                }
            },
        ) { item ->
            when (item) {
                is TerminalTimelineItem.Block -> {
                    val block = item.block
                    val onCopy: (String) -> Unit = remember(block.id) {
                        { text ->
                            copyToClipboard(context, text)
                            scope.launch { snackbarHostState.showSnackbar("Copied to clipboard") }
                            Unit
                        }
                    }
                    TerminalBlockItem(
                        block = block,
                        onCopy = onCopy,
                        dismissedErrorIds = dismissedErrorIds,
                        modifier = chatItemAnimation(isPowerSave),
                    )
                }
                is TerminalTimelineItem.Proposal -> {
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
                        modifier =
                            Modifier
                                .padding(vertical = SMALL_SPACING_DP.dp)
                                .then(chatItemAnimation(isPowerSave)),
                    )
                }
            }
        }
    }
}

@Composable
private fun TerminalBottomControls(
    state: TerminalState,
    inputText: String,
    onInputChange: (String) -> Unit,
    onSubmit: () -> Unit,
    onAttach: () -> Unit,
    isInputDisabled: Boolean,
    stableOnRemove: (Int) -> Unit,
    terminalActions: TerminalActions,
    terminalInputFocusRequester: FocusRequester,
    edgeMargin: Dp,
    voicePromptState: State<VoicePromptState>,
    onStartVoiceInput: () -> Unit = {},
    onFinishVoiceInput: () -> Unit = {},
    onCancelVoiceInput: () -> Unit = {},
    pendingQuestion: PendingUserQuestion? = null,
    onSelectQuestionOption: (String, Int) -> Unit = { _, _ -> },
    onSubmitQuestionCustom: (String, String) -> Unit = { _, _ -> },
    onSkipQuestion: (String) -> Unit = {},
    answerMode: CustomAnswerModeController = remember { CustomAnswerModeController() },
) {
    // Slash-command autocomplete is derived here (not in TerminalContent) so
    // typing only recomposes the composer subtree, never the scrollback.
    val autocompleteSuggestions =
        remember(inputText) {
            val prefix = if (inputText.startsWith("/")) inputText.removePrefix("/") else null
            if (prefix != null) CommandRegistry.matches(prefix) else emptyList()
        }
    val isVoiceActive by
        remember(voicePromptState) {
            derivedStateOf { voicePromptState.value.isActive }
        }

    if (state.pendingImages.isNotEmpty() || state.isProcessingImages) {
        PendingImagesStrip(
            images = state.pendingImages,
            isProcessing = state.isProcessingImages,
            onRemove = stableOnRemove,
            modifier = Modifier.padding(horizontal = edgeMargin),
        )
    }

    if (!isVoiceActive && autocompleteSuggestions.isNotEmpty()) {
        AutocompletePopup(
            suggestions = autocompleteSuggestions,
            onSelect = { command -> onInputChange("/${command.name} ") },
            modifier = Modifier.padding(horizontal = edgeMargin),
        )
    }

    pendingQuestion?.let { question ->
        val onSelectOption =
            remember(question.id, answerMode, onSelectQuestionOption) {
                { index: Int ->
                    answerMode.clearIfMatches(question.id)
                    onSelectQuestionOption(question.id, index)
                }
            }
        val onSubmitCustom =
            remember(question.id, answerMode, onSubmitQuestionCustom) {
                { answer: String ->
                    answerMode.clearIfMatches(question.id)
                    onSubmitQuestionCustom(question.id, answer)
                }
            }
        val onSkip =
            remember(question.id, answerMode, onSkipQuestion) {
                {
                    answerMode.clearIfMatches(question.id)
                    onSkipQuestion(question.id)
                }
            }
        val onRequestCustomAnswerMode =
            remember(answerMode, terminalInputFocusRequester) {
                { q: PendingUserQuestion ->
                    answerMode.activate(q)
                    terminalInputFocusRequester.requestFocus()
                }
            }
        UserQuestionCard(
            question = question,
            onSelectOption = onSelectOption,
            onSubmitCustom = onSubmitCustom,
            onSkip = onSkip,
            modifier = Modifier.padding(
                horizontal = edgeMargin,
                vertical = SMALL_SPACING_DP.dp,
            ),
            customAnswerMode = CustomAnswerMode.Delegated,
            onRequestCustomAnswerMode = onRequestCustomAnswerMode,
            isBeingAnsweredElsewhere = answerMode.activeQuestion?.id == question.id,
        )
    }

    state.pendingTermuxApproval?.let { approval ->
        TermuxApprovalCard(
            request = approval,
            onAllowOnce = { terminalActions.onApproveTermuxCommand(approval.id) },
            onTrySaferWay = { terminalActions.onTrySaferTermuxCommand(approval.id) },
            modifier = Modifier.padding(
                horizontal = edgeMargin,
                vertical = SMALL_SPACING_DP.dp,
            ),
        )
    }

    val activeAnswer = answerMode.activeQuestion
    AnimatedVisibility(visible = activeAnswer != null) {
        if (activeAnswer != null) {
            AnsweringBanner(
                questionText = activeAnswer.question,
                onCancel = answerMode::clear,
                modifier =
                    Modifier.padding(
                        start = edgeMargin,
                        top = SMALL_SPACING_DP.dp,
                        end = edgeMargin,
                    ),
            )
        }
    }

    TerminalInputBar(
        value = inputText,
        onValueChange = onInputChange,
        onSubmit = onSubmit,
        onAttach = onAttach,
        isLoading = isInputDisabled && activeAnswer == null,
        hasImages = state.pendingImages.isNotEmpty(),
        focusRequester = terminalInputFocusRequester,
        voicePromptState = voicePromptState,
        onVoiceInput = onStartVoiceInput,
        onFinishVoiceInput = onFinishVoiceInput,
        onCancelVoiceInput = onCancelVoiceInput,
        placeholder =
            if (activeAnswer != null) {
                "Type your own answer…"
            } else {
                TERMINAL_INPUT_PLACEHOLDER
            },
        modifier = Modifier.padding(
            horizontal = edgeMargin,
            vertical = INPUT_BAR_PADDING_DP.dp,
        ),
    )
}

/**
 * Observes voice dictation one-shot events without subscribing the terminal
 * layout to per-frame sound-level updates.
 */
@Composable
private fun TerminalVoiceEventEffects(
    voicePromptState: State<VoicePromptState>,
    onSetInput: (String) -> Unit,
    terminalActions: TerminalActions,
    snackbarHostState: SnackbarHostState,
) {
    val currentOnSetInput by rememberUpdatedState(onSetInput)
    val currentActions by rememberUpdatedState(terminalActions)
    val completion by
        remember(voicePromptState) {
            derivedStateOf { voicePromptState.value.completion }
        }
    val errorMessage by
        remember(voicePromptState) {
            derivedStateOf { voicePromptState.value.errorMessage }
        }
    LaunchedEffect(completion?.id) {
        val event = completion ?: return@LaunchedEffect
        if (event.autoSubmitted) {
            currentOnSetInput("")
        } else if (!event.cancelled) {
            currentOnSetInput(event.text)
        }
        currentActions.onVoiceCompletionConsumed(event.id)
    }
    LaunchedEffect(errorMessage) {
        val message = errorMessage ?: return@LaunchedEffect
        currentActions.onVoiceErrorDismissed()
        snackbarHostState.showSnackbar(message)
    }
}

/**
 * Subscribes only the waveform canvas to live microphone levels.
 */
@Composable
private fun VoiceWaveformSection(
    voicePromptState: State<VoicePromptState>,
    listening: Boolean,
    modifier: Modifier = Modifier,
) {
    val level by
        remember(voicePromptState) {
            derivedStateOf { voicePromptState.value.soundLevel }
        }
    VoiceWaveform(
        level = level,
        listening = listening,
        accent = MaterialTheme.colorScheme.primary,
        secondary = MaterialTheme.colorScheme.primary,
        modifier = modifier,
    )
}

/** Lazy item that subscribes only to streamed response text. */
@Composable
private fun StreamingResponseItem(streamingState: State<StreamingState>) {
    val responseText by
        remember(streamingState) {
            derivedStateOf { streamingState.value.responseText }
        }
    StreamingResponseBlock(text = responseText)
}

/** Lazy item that recomposes only when a field the card renders changes. */
@Composable
private fun ThinkingCardItem(
    streamingState: State<StreamingState>,
    onCancel: () -> Unit,
) {
    val thinkingText by
        remember(streamingState) {
            derivedStateOf { streamingState.value.thinkingText }
        }
    val activeTools by
        remember(streamingState) {
            derivedStateOf { streamingState.value.activeTools }
        }
    val toolResults by
        remember(streamingState) {
            derivedStateOf { streamingState.value.toolResults }
        }
    val phase by
        remember(streamingState) {
            derivedStateOf { streamingState.value.phase }
        }
    val providerRound by
        remember(streamingState) {
            derivedStateOf { streamingState.value.providerRound }
        }
    val toolCallCount by
        remember(streamingState) {
            derivedStateOf { streamingState.value.toolCallCount }
        }
    val llmDurationSecs by
        remember(streamingState) {
            derivedStateOf { streamingState.value.llmDurationSecs }
        }
    ThinkingCard(
        thinkingText = thinkingText,
        visible = true,
        onCancel = onCancel,
        activeTools = activeTools,
        toolResults = toolResults,
        phase = phase,
        providerRound = providerRound,
        toolCallCount = toolCallCount,
        llmDurationSecs = llmDurationSecs,
    )
}

@Composable
private fun TerminalEmptyQuickStart(
    slashCommands: List<String>,
    recentAgents: List<Agent>,
    onActionSelected: (String) -> Unit,
    onCommandSelected: (String) -> Unit,
    onRecentAgentSelected: (Agent) -> Unit,
    modifier: Modifier = Modifier,
) {
    val isPowerSave = LocalPowerSaveMode.current
    val primary = MaterialTheme.colorScheme.primary
    val shape = RoundedCornerShape(10.dp)
    val orbShape = RoundedCornerShape(10.dp)

    Surface(
        color = MaterialTheme.colorScheme.surfaceVariant,
        contentColor = MaterialTheme.colorScheme.onSurface,
        shape = shape,
        border = BorderStroke(
            width = 1.dp,
            color = MaterialTheme.colorScheme.outline.copy(alpha = 0.15f),
        ),
        modifier = modifier.fillMaxWidth(),
    ) {
        Column(
            verticalArrangement = Arrangement.spacedBy(ZeroAssistSpacing.Large),
            modifier = Modifier.padding(ZeroAssistSpacing.Large),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(ZeroAssistSpacing.Medium),
            ) {
                Box(
                    modifier =
                        Modifier
                            .size(48.dp)
                            .clip(orbShape)
                            .background(primary.copy(alpha = 0.10f))
                            .border(1.dp, primary.copy(alpha = 0.20f), orbShape),
                    contentAlignment = Alignment.Center,
                ) {
                    ThinkingOrb(
                        state = OrbState.SHAPING,
                        orbSize = OrbSize.SMALL,
                        theme = OrbTheme.AUTO,
                        paused = isPowerSave,
                        contentDescription = "ZeroClaw assistant",
                        modifier = Modifier.size(34.dp),
                    )
                }
                Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    Text(
                        text = "Start a terminal task",
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Text(
                        text = "Ask in plain language, pick a slash command, or attach an image.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            TerminalQuickStartPanel(
                slashCommands = slashCommands,
                recentAgents = recentAgents,
                onActionSelected = onActionSelected,
                onCommandSelected = onCommandSelected,
                onRecentAgentSelected = onRecentAgentSelected,
            )
        }
    }
}

private fun quickStartPromptFor(action: String): String =
    when (action) {
        "Write" -> "Draft "
        "Learn" -> "Explain "
        "Code" -> "Help me implement "
        "Automate" -> "Automate this workflow: "
        else -> ""
    }

@Suppress("LongParameterList")
@Composable
private fun EmbeddedGroupChatPane(
    groupChatState: State<AgentGroupChatState>,
    userInput: State<String>,
    selectedMentionTarget: State<Agent?>,
    onInputChange: (String) -> Unit,
    onSendMessage: () -> Unit,
    onAttachImages: () -> Unit,
    onApproveMessage: (String) -> Unit,
    onRejectMessage: (String) -> Unit,
    onMentionSelected: (Agent) -> Unit,
    onClearMention: () -> Unit,
    inputFocusRequester: FocusRequester,
    edgeMargin: Dp,
    pendingImages: State<List<ProcessedImage>>,
    isProcessingImages: State<Boolean>,
    onRemoveImage: (Int) -> Unit = {},
    proposals: State<List<RoutineProposal>>,
    proactiveRoutinesEnabled: Boolean = true,
    proposalAgents: List<Agent> = emptyList(),
    processingProposalIds: State<Set<String>>,
    onConfirmProposal: (String) -> Unit = {},
    onEditProposal: (String) -> Unit = {},
    onDismissProposal: (String) -> Unit = {},
    pendingQuestion: State<PendingUserQuestion?>,
    onSelectQuestionOption: (String, Int) -> Unit = { _, _ -> },
    onSubmitQuestionCustom: (String, String) -> Unit = { _, _ -> },
    onSkipQuestion: (String) -> Unit = {},
    answerMode: CustomAnswerModeController = remember { CustomAnswerModeController() },
    modifier: Modifier = Modifier,
) {
    val state = groupChatState.value
    val currentUserInput = userInput.value
    val currentMention = selectedMentionTarget.value
    val currentPendingImages = pendingImages.value
    val currentIsProcessingImages = isProcessingImages.value
    val currentProposals = proposals.value
    val currentProcessingProposalIds = processingProposalIds.value
    val currentPendingQuestion = pendingQuestion.value

    val isPowerSave = LocalPowerSaveMode.current
    val agentNameForId =
        remember(state.agents) {
            { id: String? -> id?.let { state.agents[it]?.name } ?: "Agent" }
        }
    val masterAgentId =
        remember(state.activeAgents) {
            state.activeAgents.firstOrNull { it.isMaster || it.role == com.zeroclaw.android.model.AgentRole.MASTER }?.id
        }

    Column(
        modifier = modifier.fillMaxWidth(),
    ) {
        Text(
            text =
                buildString {
                    append("Agent group chat")
                    if (state.activeAgents.isNotEmpty()) {
                        append(" | ${state.activeAgents.size} active")
                    }
                    if (state.hasPendingApprovals) {
                        append(" | pending approvals")
                    }
                },
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = edgeMargin, vertical = SMALL_SPACING_DP.dp),
        )

        if (state.activeAgents.isNotEmpty()) {
            ActiveAgentsBar(
                agents = state.activeAgents,
                liveStates = state.liveStates,
                modifier = Modifier.padding(horizontal = edgeMargin, vertical = SMALL_SPACING_DP.dp),
            )
        }

        AgentGroupChatMessageList(
            messages = state.messages,
            typingAgentIds = state.typingAgentIds,
            agentNameForId = agentNameForId,
            onApproveMessage = onApproveMessage,
            onRejectMessage = onRejectMessage,
            liveStates = state.liveStates,
            masterAgentId = masterAgentId,
            masterStreamingState = state.masterStreamingState,
            proposals = currentProposals,
            proactiveRoutinesEnabled = proactiveRoutinesEnabled,
            proposalAgents = proposalAgents,
            processingProposalIds = currentProcessingProposalIds,
            onConfirmProposal = onConfirmProposal,
            onEditProposal = onEditProposal,
            onDismissProposal = onDismissProposal,
            modifier =
                Modifier
                    .weight(1f)
                    .padding(horizontal = edgeMargin),
        )

        currentPendingQuestion?.let { question ->
            val onSelectOption =
                remember(question.id, answerMode, onSelectQuestionOption) {
                    { index: Int ->
                        answerMode.clearIfMatches(question.id)
                        onSelectQuestionOption(question.id, index)
                    }
                }
            val onSubmitCustom =
                remember(question.id, answerMode, onSubmitQuestionCustom) {
                    { answer: String ->
                        answerMode.clearIfMatches(question.id)
                        onSubmitQuestionCustom(question.id, answer)
                    }
                }
            val onSkip =
                remember(question.id, answerMode, onSkipQuestion) {
                    {
                        answerMode.clearIfMatches(question.id)
                        onSkipQuestion(question.id)
                    }
                }
            val onRequestCustomAnswerMode =
                remember(answerMode, inputFocusRequester) {
                    { q: PendingUserQuestion ->
                        answerMode.activate(q)
                        inputFocusRequester.requestFocus()
                    }
                }
            UserQuestionCard(
                question = question,
                onSelectOption = onSelectOption,
                onSubmitCustom = onSubmitCustom,
                onSkip = onSkip,
                modifier = Modifier.padding(
                    horizontal = edgeMargin,
                    vertical = SMALL_SPACING_DP.dp,
                ),
                customAnswerMode = CustomAnswerMode.Delegated,
                onRequestCustomAnswerMode = onRequestCustomAnswerMode,
                isBeingAnsweredElsewhere = answerMode.activeQuestion?.id == question.id,
            )
        }

        if (currentPendingImages.isNotEmpty() || currentIsProcessingImages) {
            GroupChatPendingImagesStrip(
                images = currentPendingImages,
                isProcessing = currentIsProcessingImages,
                onRemoveImage = onRemoveImage,
                modifier =
                    Modifier.padding(
                        horizontal = edgeMargin,
                        vertical = SMALL_SPACING_DP.dp,
                    ),
            )
        }

        val activeAnswer = answerMode.activeQuestion
        val latestUserInput by rememberUpdatedState(currentUserInput)
        val onSend =
            remember(answerMode, onSubmitQuestionCustom, onInputChange, onSendMessage) {
                {
                    val answering = answerMode.activeQuestion
                    if (answering != null) {
                        val answer = latestUserInput.trim()
                        if (answer.isNotEmpty()) {
                            onSubmitQuestionCustom(answering.id, answer)
                            onInputChange("")
                            answerMode.clear()
                        }
                    } else {
                        onSendMessage()
                    }
                }
            }
        val onCancelAnswerMode = remember(answerMode) { { answerMode.clear() } }
        ChatInputBar(
            userInput = currentUserInput,
            onInputChange = onInputChange,
            onSendMessage = onSend,
            onAttachImages = onAttachImages,
            activeAgents = if (activeAnswer != null) emptyList() else state.activeAgents,
            selectedMentionTarget = if (activeAnswer != null) null else currentMention,
            onMentionSelected = onMentionSelected,
            onClearMention = onClearMention,
            hasImages = currentPendingImages.isNotEmpty(),
            focusRequester = inputFocusRequester,
            placeholder =
                if (activeAnswer != null) {
                    "Type your own answer…"
                } else {
                    "Type @ to mention an agent"
                },
            answerModeQuestion = activeAnswer?.question,
            onCancelAnswerMode = onCancelAnswerMode,
            modifier =
                Modifier.padding(
                    horizontal = edgeMargin,
                    vertical = INPUT_BAR_PADDING_DP.dp,
                ),
        )
    }
}

@Composable
private fun TermuxApprovalCard(
    request: TermuxApprovalRequest,
    onAllowOnce: () -> Unit,
    onTrySaferWay: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val displayRisk =
        if (request.risk == TermuxCommandRisk.BLOCKED) {
            TermuxCommandRisk.HIGH
        } else {
            request.risk
        }
    val accent =
        when (displayRisk) {
            TermuxCommandRisk.LOW -> MaterialTheme.colorScheme.primary
            TermuxCommandRisk.MEDIUM -> MaterialTheme.colorScheme.tertiary
            TermuxCommandRisk.HIGH,
            TermuxCommandRisk.BLOCKED,
            -> MaterialTheme.colorScheme.error
        }
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(10.dp),
        color = MaterialTheme.colorScheme.surfaceVariant,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.15f)),
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = "Approve Termux command?",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Text(
                    text = "Risk: ${displayRisk.name.lowercase().replaceFirstChar { it.uppercase() }}",
                    style = MaterialTheme.typography.labelMedium,
                    color = accent,
                    fontWeight = FontWeight.SemiBold,
                )
            }
            Text(
                text = request.commandPreview,
                style = TerminalTypography.bodySmall,
                color = MaterialTheme.colorScheme.onSurface,
            )
            Text(
                text = request.reason,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                text = "cwd: ${request.workingDirectory}",
                style = TerminalTypography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                TextButton(onClick = onTrySaferWay) {
                    Text("Try safer way")
                }
                Button(onClick = onAllowOnce) {
                    Text("Allow once")
                }
            }
        }
    }
}

/**
 * Compact utility row for terminal-specific actions without duplicating
 * the app-shell title/status chrome.
 */
@Composable
private fun TerminalHeader(
    serviceState: ServiceState,
    sessionReady: Boolean,
    terminalActions: TerminalActions,
    canvasPanelOpen: Boolean = false,
    onToggleCanvasPanel: () -> Unit = {},
    modifier: Modifier = Modifier,
) {
    val statusLabel = terminalStatusLabel(serviceState)
    val statusDotColor =
        when (serviceState) {
            ServiceState.RUNNING -> MaterialTheme.colorScheme.primary
            ServiceState.STARTING,
            ServiceState.STOPPING,
            -> MaterialTheme.colorScheme.tertiary
            ServiceState.STOPPED,
            ServiceState.ERROR,
            -> MaterialTheme.colorScheme.error
        }

    Surface(
        color = Color.Transparent,
        contentColor = MaterialTheme.colorScheme.onSurface,
        modifier =
            modifier
                .fillMaxWidth()
                .semantics(mergeDescendants = true) {
                    contentDescription = "Terminal controls, status: ${statusLabel.lowercase()}"
                    liveRegion = LiveRegionMode.Polite
                },
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            modifier = Modifier.padding(vertical = 2.dp),
        ) {
            IconButton(
                onClick = terminalActions.onOpenDrawer,
                modifier =
                    Modifier
                        .size(40.dp)
                        .semantics { contentDescription = "Open history drawer" },
            ) {
                Icon(
                    imageVector = Icons.Default.Menu,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            if (serviceState != ServiceState.RUNNING) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier.padding(start = 4.dp),
                ) {
                    Box(
                        modifier =
                            Modifier
                                .size(6.dp)
                                .clip(CircleShape)
                                .background(statusDotColor),
                    )
                    Text(
                        text = statusLabel,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            Spacer(modifier = Modifier.weight(1f))

            if (sessionReady) {
                TextButton(
                    onClick = terminalActions.onResetSession,
                ) {
                    Text(
                        text = "New chat",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.primary,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
            }
        }
    }
}

/**
 * Input bar with a prompt prefix, text field, attach button, and send button.
 *
 * Uses monospace typography for the terminal aesthetic. The `>` prompt
 * prefix is rendered as leading text within the outlined text field.
 *
 * @param value Current input text.
 * @param onValueChange Callback when text changes.
 * @param onSubmit Callback when the send button is tapped.
 * @param onAttach Callback when the attach button is tapped.
 * @param isLoading Whether a response is in progress (disables send).
 * @param hasImages Whether images are currently attached.
 * @param focusRequester Requester attached to the text field for programmatic focus.
 * @param voicePromptState Current voice-input state shown in the bar.
 * @param onVoiceInput Starts voice input.
 * @param onFinishVoiceInput Stops voice input and submits the transcript.
 * @param onCancelVoiceInput Cancels voice input.
 * @param placeholder Text shown when the field is empty.
 * @param modifier Modifier applied to the input bar.
 */
@Composable
private fun TerminalInputBar(
    value: String,
    onValueChange: (String) -> Unit,
    onSubmit: () -> Unit,
    onAttach: () -> Unit,
    isLoading: Boolean,
    hasImages: Boolean,
    focusRequester: FocusRequester,
    voicePromptState: State<VoicePromptState>,
    onVoiceInput: () -> Unit = {},
    onFinishVoiceInput: () -> Unit = {},
    onCancelVoiceInput: () -> Unit = {},
    placeholder: String = TERMINAL_INPUT_PLACEHOLDER,
    modifier: Modifier = Modifier,
) {
    val isPowerSave = LocalPowerSaveMode.current
    // Phase-derived booleans stay stable while soundLevel ticks per frame.
    val isVoiceActive by
        remember(voicePromptState) {
            derivedStateOf { voicePromptState.value.isActive }
        }
    val isListening by
        remember(voicePromptState) {
            derivedStateOf { voicePromptState.value.isListening }
        }
    val isFinishing by
        remember(voicePromptState) {
            derivedStateOf { voicePromptState.value.isFinishing }
        }
    val canSend = (value.isNotBlank() || hasImages) && !isLoading && !isVoiceActive
    val colorAnimation =
        if (isPowerSave) {
            tween<Color>(durationMillis = 0)
        } else {
            tween<Color>(durationMillis = 220, easing = FastOutSlowInEasing)
        }
    val borderColor by
        animateColorAsState(
            targetValue =
                if (isVoiceActive) {
                    MaterialTheme.colorScheme.primary.copy(alpha = 0.55f)
                } else {
                    MaterialTheme.colorScheme.outline.copy(alpha = 0.22f)
                },
            animationSpec = colorAnimation,
            label = "voice-input-border",
        )
    val fieldColor by
        animateColorAsState(
            targetValue =
                if (isVoiceActive) {
                    MaterialTheme.colorScheme.primary.copy(alpha = 0.08f)
                } else {
                    MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.70f)
                },
            animationSpec = colorAnimation,
            label = "voice-input-field",
        )
    val micColor by
        animateColorAsState(
            targetValue =
                if (isVoiceActive) {
                    MaterialTheme.colorScheme.primary
                } else {
                    MaterialTheme.colorScheme.surfaceVariant
                },
            animationSpec = colorAnimation,
            label = "voice-mic-surface",
        )
    val iconTransitionSpec: androidx.compose.animation.AnimatedContentTransitionScope<Boolean>.() -> androidx.compose.animation.ContentTransform =
        if (isPowerSave) {
            { EnterTransition.None togetherWith ExitTransition.None }
        } else {
            {
                fadeIn(tween(durationMillis = 180, easing = FastOutSlowInEasing)).togetherWith(
                    fadeOut(tween(durationMillis = 120, easing = LinearOutSlowInEasing)),
                )
            }
        }

    Surface(
        color = MaterialTheme.colorScheme.surface,
        shape = RoundedCornerShape(14.dp),
        border = BorderStroke(width = 1.dp, color = borderColor),
        modifier = modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Box(
                modifier =
                    Modifier
                        .size(44.dp)
                        .semantics {
                            contentDescription =
                                if (isVoiceActive) "Cancel voice input" else "Attach images"
                        },
            ) {
                IconButton(
                    onClick = if (isVoiceActive) onCancelVoiceInput else onAttach,
                    enabled = isVoiceActive || !isLoading,
                    modifier = Modifier.size(44.dp),
                ) {
                    AnimatedContent(
                        targetState = isVoiceActive,
                        transitionSpec = iconTransitionSpec,
                        label = "voice-leading-icon",
                    ) { active ->
                        if (active) {
                            Icon(
                                Icons.Filled.Close,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(20.dp),
                            )
                        } else {
                            Icon(
                                Icons.Outlined.AttachFile,
                                contentDescription = null,
                                tint =
                                    if (!isLoading) {
                                        MaterialTheme.colorScheme.onSurfaceVariant
                                    } else {
                                        MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f)
                                    },
                                modifier = Modifier.size(20.dp),
                            )
                        }
                    }
                }
            }
            Surface(
                color = fieldColor,
                shape = RoundedCornerShape(10.dp),
                modifier = Modifier.weight(1f).height(56.dp),
            ) {
                AnimatedContent(
                    targetState = isVoiceActive,
                    transitionSpec = {
                        if (isPowerSave) {
                            (EnterTransition.None togetherWith ExitTransition.None).using(
                                SizeTransform(clip = false, sizeAnimationSpec = { _, _ -> tween(0) }),
                            )
                        } else {
                            (fadeIn(
                                animationSpec = tween(durationMillis = 200, easing = FastOutSlowInEasing),
                            ) +
                                scaleIn(
                                    initialScale = 0.88f,
                                    animationSpec =
                                        spring(
                                            dampingRatio = 0.82f,
                                            stiffness = Spring.StiffnessMediumLow,
                                        ),
                                )).togetherWith(
                                fadeOut(
                                    animationSpec = tween(durationMillis = 130, easing = LinearOutSlowInEasing),
                                ) +
                                    scaleOut(
                                        targetScale = 0.88f,
                                        animationSpec = tween(durationMillis = 130),
                                    ),
                            ).using(SizeTransform(clip = false))
                        }
                    },
                    label = "voice-field-content",
                    modifier = Modifier.fillMaxSize(),
                ) { active ->
                    if (active) {
                        Box(
                            modifier =
                                Modifier
                                    .fillMaxSize()
                                    .padding(horizontal = 10.dp, vertical = 7.dp)
                                    .semantics {
                                        contentDescription =
                                            if (isFinishing) {
                                                "Finishing voice input"
                                            } else {
                                                "Listening for voice input"
                                            }
                                        liveRegion = LiveRegionMode.Polite
                                    },
                            contentAlignment = Alignment.Center,
                        ) {
                            VoiceWaveformSection(
                                voicePromptState = voicePromptState,
                                listening = isListening,
                                modifier = Modifier.fillMaxSize(),
                            )
                        }
                    } else {
                        OutlinedTextField(
                            value = value,
                            onValueChange = onValueChange,
                            textStyle =
                                MaterialTheme.typography.bodyLarge.copy(
                                    color = MaterialTheme.colorScheme.onSurface,
                                ),
                            placeholder = {
                                Text(
                                    text = placeholder,
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            },
                            singleLine = true,
                            shape = RoundedCornerShape(10.dp),
                            colors =
                                OutlinedTextFieldDefaults.colors(
                                    focusedBorderColor = Color.Transparent,
                                    unfocusedBorderColor = Color.Transparent,
                                    disabledBorderColor = Color.Transparent,
                                    focusedContainerColor = Color.Transparent,
                                    unfocusedContainerColor = Color.Transparent,
                                    disabledContainerColor = Color.Transparent,
                                    cursorColor = MaterialTheme.colorScheme.primary,
                                    focusedTextColor = MaterialTheme.colorScheme.onSurface,
                                    unfocusedTextColor = MaterialTheme.colorScheme.onSurface,
                                ),
                            modifier =
                                Modifier
                                    .fillMaxSize()
                                    .focusRequester(focusRequester),
                        )
                    }
                }
            }
            Surface(
                color = micColor,
                shape = CircleShape,
                border =
                    BorderStroke(
                        width = 1.dp,
                        color =
                            if (isVoiceActive) {
                                MaterialTheme.colorScheme.primary
                            } else {
                                MaterialTheme.colorScheme.outline.copy(alpha = 0.20f)
                            },
                    ),
                modifier = Modifier.size(44.dp),
            ) {
                IconButton(
                    onClick = if (isVoiceActive) onFinishVoiceInput else onVoiceInput,
                    enabled = if (isVoiceActive) isListening else !isLoading,
                    modifier =
                        Modifier
                            .fillMaxSize()
                            .semantics {
                                contentDescription =
                                    when {
                                        isFinishing -> "Finishing voice input"
                                        isVoiceActive -> "Finish voice input"
                                        else -> "Speak prompt"
                                    }
                            },
                ) {
                    if (isFinishing) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(18.dp),
                            strokeWidth = 2.dp,
                            color = MaterialTheme.colorScheme.onPrimary,
                        )
                    } else {
                        AnimatedContent(
                            targetState = isVoiceActive,
                            transitionSpec = iconTransitionSpec,
                            label = "voice-mic-icon",
                        ) { active ->
                            if (active) {
                                Icon(
                                    Icons.Filled.Stop,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.onPrimary,
                                    modifier = Modifier.size(20.dp),
                                )
                            } else {
                                Icon(
                                    Icons.Outlined.Mic,
                                    contentDescription = null,
                                    tint =
                                        if (!isLoading) {
                                            MaterialTheme.colorScheme.primary
                                        } else {
                                            MaterialTheme.colorScheme.onSurfaceVariant
                                        },
                                    modifier = Modifier.size(21.dp),
                                )
                            }
                        }
                    }
                }
            }
            Surface(
                color =
                    if (canSend) {
                        MaterialTheme.colorScheme.primary
                    } else {
                        MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f)
                    },
                shape = CircleShape,
                border =
                    if (canSend) {
                        null
                    } else {
                        BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.15f))
                    },
                modifier = Modifier.size(44.dp),
            ) {
                IconButton(
                    onClick = onSubmit,
                    enabled = canSend,
                    modifier =
                        Modifier
                            .semantics {
                                contentDescription = "Send"
                            },
                ) {
                    Icon(
                        Icons.AutoMirrored.Filled.Send,
                        contentDescription = null,
                        tint =
                            if (canSend) {
                                MaterialTheme.colorScheme.onPrimary
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            },
                        modifier = Modifier.size(20.dp),
                    )
                }
            }
        }
    }
}

/**
 * Autocomplete popup showing matching slash commands above the input bar.
 *
 * Each suggestion displays the command name and its description. Tapping
 * a suggestion inserts the command text into the input field.
 *
 * @param suggestions Filtered list of matching commands.
 * @param onSelect Callback when a suggestion is tapped.
 * @param modifier Modifier applied to the popup container.
 */
@Composable
private fun AutocompletePopup(
    suggestions: List<SlashCommand>,
    onSelect: (SlashCommand) -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        color = MaterialTheme.colorScheme.surface,
        shape = RoundedCornerShape(10.dp),
        shadowElevation = 2.dp,
        border =
            BorderStroke(
                1.dp,
                MaterialTheme.colorScheme.outline.copy(alpha = 0.20f),
            ),
        modifier = modifier.fillMaxWidth(),
    ) {
        Column {
            for (command in suggestions) {
                Row(
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .clickable { onSelect(command) }
                            .padding(
                                horizontal = AUTOCOMPLETE_ITEM_H_PAD_DP.dp,
                                vertical = AUTOCOMPLETE_ITEM_V_PAD_DP.dp,
                            ).semantics {
                                contentDescription =
                                    "/${command.name}: ${command.description}"
                            },
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "/${command.name}",
                        style = TerminalTypography.bodyMedium,
                        color = MaterialTheme.colorScheme.primary,
                    )
                    Spacer(modifier = Modifier.width(INPUT_BAR_PADDING_DP.dp))
                    Text(
                        text = command.description,
                        style = TerminalTypography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}

/**
 * Horizontal strip of pending image indicators in terminal aesthetic.
 *
 * Each image is shown as a text label `[filename size]` with a dismiss
 * button, matching the terminal look instead of graphical thumbnails.
 * A processing indicator appears when images are being downscaled.
 *
 * @param images Currently staged images.
 * @param isProcessing Whether images are still being processed.
 * @param onRemove Callback to remove an image by index.
 * @param modifier Modifier applied to the strip.
 */
@Composable
private fun PendingImagesStrip(
    images: List<ProcessedImage>,
    isProcessing: Boolean,
    onRemove: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(SMALL_SPACING_DP.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (isProcessing) {
            LoadingIndicator(modifier = Modifier.size(PROCESSING_INDICATOR_DP.dp))
        }
        for ((index, image) in images.withIndex()) {
            val stableOnRemove = remember(index) { { onRemove(index) } }
            PendingImageChip(
                image = image,
                onRemove = stableOnRemove,
            )
        }
    }
}

/**
 * Terminal-styled chip showing an image filename with a dismiss button.
 *
 * @param image The processed image to display.
 * @param onRemove Callback when the dismiss button is tapped.
 */
@Composable
private fun PendingImageChip(
    image: ProcessedImage,
    onRemove: () -> Unit,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier =
            Modifier
                .clip(RoundedCornerShape(8.dp))
                .background(MaterialTheme.colorScheme.surfaceVariant)
                .border(
                    width = 1.dp,
                    color = MaterialTheme.colorScheme.outline.copy(alpha = 0.15f),
                    shape = RoundedCornerShape(8.dp),
                ).padding(
                    horizontal = STRIP_ITEM_H_PAD_DP.dp,
                    vertical = STRIP_ITEM_V_PAD_DP.dp,
                ),
    ) {
        ProcessedImageThumbnail(
            image = image,
            modifier = Modifier
                .size(PENDING_IMAGE_THUMB_DP.dp)
                .clip(RoundedCornerShape(STRIP_ITEM_CORNER_DP.dp)),
        )
        Spacer(modifier = Modifier.width(SMALL_SPACING_DP.dp))
        Text(
            text = "[${image.displayName}]",
            style = TerminalTypography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(modifier = Modifier.width(SMALL_SPACING_DP.dp))
        Box(
            modifier =
                Modifier
                    .size(DISMISS_BADGE_DP.dp)
                    .background(MaterialTheme.colorScheme.error, CircleShape)
                    .clickable(onClick = onRemove)
                    .semantics {
                        contentDescription = "Remove ${image.displayName}"
                    },
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = Icons.Filled.Close,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onError,
                modifier = Modifier.size(DISMISS_ICON_DP.dp),
            )
        }
    }
}

/** Width of the accent bar on streaming responses. */
private const val STREAMING_ACCENT_WIDTH_DP = 3

/**
 * Streaming response block that renders progressively growing text.
 *
 * Styled to match persisted [TerminalBlock.Response] bubbles: the assistant
 * avatar sits beside a gradient surface with a dual-accent border and a
 * leading accent bar that carries an animated sweep while tokens arrive
 * (frozen in power-save mode). When the turn completes, this block disappears
 * and a persisted [TerminalBlock.Response] replaces it in the scrollback.
 *
 * @param text Accumulated response tokens so far.
 * @param modifier Modifier applied to the outer row.
 */
@Composable
private fun StreamingResponseBlock(
    text: String,
    modifier: Modifier = Modifier,
) {
    val primary = MaterialTheme.colorScheme.primary
    val shape = RoundedCornerShape(topStart = 4.dp, topEnd = 12.dp, bottomStart = 12.dp, bottomEnd = 12.dp)

    Row(
        modifier =
            modifier
                .fillMaxWidth()
                .semantics {
                    contentDescription = "Streaming response"
                    liveRegion = LiveRegionMode.Polite
                },
        horizontalArrangement = Arrangement.Start,
        verticalAlignment = Alignment.Top,
    ) {
        AssistantAvatarBadge(
            modifier = Modifier.padding(top = 2.dp).size(24.dp),
        )
        Spacer(modifier = Modifier.width(8.dp))
        Surface(
            color = MaterialTheme.colorScheme.surfaceVariant,
            contentColor = MaterialTheme.colorScheme.onSurface,
            shape = shape,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.15f)),
            modifier = Modifier.weight(1f),
        ) {
            Box(
                modifier =
                    Modifier
                        .clip(shape)
                        .drawBehind {
                            val accentWidth = STREAMING_ACCENT_WIDTH_DP.dp.toPx()
                            drawRect(
                                color = primary.copy(alpha = 0.60f),
                                topLeft = Offset.Zero,
                                size = Size(accentWidth, size.height),
                            )
                        }.padding(start = 16.dp, end = 14.dp, top = 12.dp, bottom = 12.dp),
            ) {
                MarkdownText(
                    markdown = text,
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onSurface,
                    showStreamingCursor = true,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }
    }
}

/**
 * Copies the given text to the system clipboard.
 *
 * @param context Android context for system service access.
 * @param text The text to copy.
 */
private fun copyToClipboard(
    context: Context,
    text: String,
) {
    val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
    val clip = ClipData.newPlainText("Terminal output", text)
    clip.description.extras =
        android.os.PersistableBundle().apply {
            putBoolean("android.content.extra.IS_SENSITIVE", true)
        }
    clipboard.setPrimaryClip(clip)
}
