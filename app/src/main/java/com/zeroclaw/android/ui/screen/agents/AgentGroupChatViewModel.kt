/*
 * Copyright 2026 Zero-Assist Community
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 */

package com.zeroclaw.android.ui.screen.agents

import android.app.Application
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.util.Base64
import android.util.Log
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.zeroclaw.android.ZeroClawApplication
import com.zeroclaw.android.data.repository.AgentRepository
import com.zeroclaw.android.model.Agent
import com.zeroclaw.android.model.AgentChatMessage
import com.zeroclaw.android.model.AgentLiveState
import com.zeroclaw.android.model.OnDeviceCaptureRequest
import com.zeroclaw.android.model.OnDeviceTool
import com.zeroclaw.android.model.AgentMessageType
import com.zeroclaw.android.model.AgentRole
import com.zeroclaw.android.model.AgentStatus
import com.zeroclaw.android.model.ApprovalState
import com.zeroclaw.android.model.ProcessedImage
import com.zeroclaw.android.model.ThinkingLevel
import com.zeroclaw.android.model.content.ContentBlock
import com.zeroclaw.android.routine.RoutineProposal
import com.zeroclaw.android.service.AgentConversationEngine
import com.zeroclaw.android.service.AgentConversationEngineFactory
import com.zeroclaw.android.service.AgentGroupChatSink
import com.zeroclaw.android.service.AgentStatusRepository
import com.zeroclaw.android.service.ChatSurface
import com.zeroclaw.android.service.ConversationSessionListener
import com.zeroclaw.android.service.DaemonServiceBridge
import com.zeroclaw.android.service.ConversationSessionManager
import com.zeroclaw.android.service.ThinkingLevelManager
import com.zeroclaw.android.service.askuser.AskUserCoordinator
import com.zeroclaw.android.service.askuser.AskUserScope
import com.zeroclaw.android.service.askuser.AskUserSurface
import com.zeroclaw.android.service.askuser.PendingUserQuestion
import com.zeroclaw.android.service.routine.RoutineChatScope
import com.zeroclaw.android.ui.component.CustomAnswerModeController
import com.zeroclaw.android.util.ChatImageStore
import com.zeroclaw.android.util.ErrorSanitizer
import com.zeroclaw.android.util.ImageProcessor
import com.zeroclaw.android.ui.screen.terminal.StreamingPhase
import com.zeroclaw.android.ui.screen.terminal.StreamingState
import com.zeroclaw.android.ui.screen.terminal.ToolProgress
import com.zeroclaw.android.ui.screen.terminal.ToolResultEntry
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.ConcurrentHashMap

private const val ACTIVE_FAMILY_SENTINEL = "Active"
private const val DEFAULT_LOCAL_IMAGE_PROMPT = "Describe this image."
private const val LOCAL_DEVICE_SENDER_ID = "local-device"

/** How often in-memory streaming text is flushed to Room. */
private const val STREAMING_PERSIST_INTERVAL_MS = 250L

/**
 * State for the agent group chat screen.
 */
data class AgentGroupChatState(
    val messages: List<AgentChatMessage> = emptyList(),
    val typingAgentIds: Set<String> = emptySet(),
    val isMasterPresent: Boolean = false,
    val agents: Map<String, Agent> = emptyMap(),
    val activeAgents: List<Agent> = emptyList(),
    val liveStates: Map<String, AgentLiveState> = emptyMap(),
    val masterStreamingState: StreamingState = StreamingState.idle(),
) {
    val masterAgent: Agent?
        get() = activeAgents.find { it.isMaster || it.role == AgentRole.MASTER }

    val subAgents: List<Agent>
        get() = activeAgents.filterNot { it.isMaster || it.role == AgentRole.MASTER }

    val pendingApprovals: List<AgentChatMessage>
        get() = messages.filter { it.requiresApproval && it.approvalState == ApprovalState.PENDING }

    val hasPendingApprovals: Boolean
        get() = messages.any { it.requiresApproval && it.approvalState == ApprovalState.PENDING }

    fun liveStateFor(agentId: String): AgentLiveState? = liveStates[agentId]
}

/**
 * ViewModel for the agent group chat screen and daemon chat-event sink.
 */
class AgentGroupChatViewModel(
    application: Application,
) : AndroidViewModel(application), AgentGroupChatSink {
    private val app = application as ZeroClawApplication
    private val agentRepository: AgentRepository = app.agentRepository
    private val daemonBridge: DaemonServiceBridge = app.daemonBridge
    private val agentStatusRepository: AgentStatusRepository = app.agentStatusRepository
    private val conversationSessionManager: ConversationSessionManager = app.conversationSessionManager
    private val conversationEngine: AgentConversationEngine =
        AgentConversationEngineFactory.create(app)
    private val chatConversationCoordinator = app.chatConversationCoordinator
    private val delegationGate =
        MasterDelegationGate(
            emitMessage = { message -> addMessage(message) },
            updateMessage = { messageId, update -> updateMessage(messageId, update) },
        )

    private var messageObservationJob: Job? = null
    private var lastRequestedFamilyId: String? = null
    private val bindRequestGeneration = java.util.concurrent.atomic.AtomicLong(0L)
    private val masterStreamingStates =
        ConcurrentHashMap<String, MutableStateFlow<StreamingState>>()

    private val _familyId = MutableStateFlow("")
    val familyId: StateFlow<String> = _familyId.asStateFlow()

    private val proposalRepository = app.routineProposalRepository
    private val proposalManager = app.routineProposalManager

    private val _processingProposalIds = MutableStateFlow<Set<String>>(emptySet())
    /** Routine proposal ids with an in-flight confirm or dismiss operation. */
    val processingProposalIds: StateFlow<Set<String>> = _processingProposalIds.asStateFlow()

    /** Tracks when this chat's composer is answering a delegated free-text question. */
    val customAnswerMode = CustomAnswerModeController()

    /** Interactive question from an agent awaiting an answer in this chat family. */
    @OptIn(ExperimentalCoroutinesApi::class)
    val pendingQuestion: StateFlow<PendingUserQuestion?> =
        combine(_familyId, AskUserCoordinator.pending) { familyId, pending ->
            val scopeId =
                familyId
                    .takeIf { it.isNotBlank() }
                    ?.let(AskUserScope::agentScope)
            pending?.takeIf {
                it.surface == AskUserSurface.GROUP_CHAT &&
                    (scopeId == null || it.scopeId == scopeId)
            }
        }.stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS),
            initialValue = null,
        )

    /** Persisted routine proposals belonging to the active group chat family. */
    @OptIn(ExperimentalCoroutinesApi::class)
    val proposals: StateFlow<List<RoutineProposal>> =
        _familyId
            .flatMapLatest { familyId ->
                if (familyId.isBlank()) {
                    flowOf(emptyList())
                } else {
                    proposalRepository.observeForScope(RoutineChatScope.agentScope(familyId))
                }
            }.stateIn(
                scope = viewModelScope,
                started = SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS),
                initialValue = emptyList(),
            )

    /** Current global proactive routines master switch state. */
    val proactiveRoutinesEnabled: StateFlow<Boolean> =
        app.settingsRepository.settings
            .map { it.proactiveRoutinesEnabled }
            .stateIn(
                scope = viewModelScope,
                started = SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS),
                initialValue = false,
            )

    /** All agents available for resolving routine proposal targets. */
    val allAgents: StateFlow<List<Agent>> =
        agentRepository.agents.stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS),
            initialValue = emptyList(),
        )

    /** Agent lookup map, recomputed only when the agent roster changes. */
    val agentsById: StateFlow<Map<String, Agent>> =
        agentRepository.agents
            .map { agents -> agents.associateBy { it.id } }
            .stateIn(
                scope = viewModelScope,
                started = SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS),
                initialValue = emptyMap(),
            )

    private val _messages = MutableStateFlow<List<AgentChatMessage>>(emptyList())
    val messages: StateFlow<List<AgentChatMessage>> = _messages.asStateFlow()

    /**
     * Latest streamed text per message id.
     *
     * Streaming updates are applied to [_messages] immediately for smooth UI
     * rendering, while Room persistence is coalesced to one write per
     * [STREAMING_PERSIST_INTERVAL_MS]. The overlay is merged back over Room
     * emissions so an in-flight flush can never roll the visible text back.
     */
    private val streamingOverlays = ConcurrentHashMap<String, String>()
    private val streamingPersistMutex = Mutex()
    private var streamingFlushJob: Job? = null

    private val _typingAgentIds = MutableStateFlow<Set<String>>(emptySet())
    val typingAgents: StateFlow<Set<String>> = _typingAgentIds.asStateFlow()

    // Backward-compatible alias for existing UI code.
    val typingAgentIds: StateFlow<Set<String>> = typingAgents

    private val _userInputText = MutableStateFlow("")
    val userInputText: StateFlow<String> = _userInputText.asStateFlow()

    private val _selectedMentionTarget = MutableStateFlow<Agent?>(null)
    val selectedMentionTarget: StateFlow<Agent?> = _selectedMentionTarget.asStateFlow()

    private val pendingImagesState = MutableStateFlow<List<ProcessedImage>>(emptyList())
    val pendingImages: StateFlow<List<ProcessedImage>> = pendingImagesState.asStateFlow()

    private val processingImagesState = MutableStateFlow(false)
    val isProcessingImages: StateFlow<Boolean> = processingImagesState.asStateFlow()
    private val _cameraCaptureRequest = MutableStateFlow<OnDeviceCaptureRequest?>(null)
    val cameraCaptureRequest: StateFlow<OnDeviceCaptureRequest?> = _cameraCaptureRequest.asStateFlow()
    private val _screenCaptureRequest = MutableStateFlow<OnDeviceCaptureRequest?>(null)
    val screenCaptureRequest: StateFlow<OnDeviceCaptureRequest?> = _screenCaptureRequest.asStateFlow()
    private var pendingCameraPrompt: String = ""
    private var pendingScreenPrompt: String = ""
    private var pendingCameraConversationId: String = ""
    private var pendingScreenConversationId: String = ""

    val activeAgents: StateFlow<List<Agent>> =
        agentRepository.activeAgentsByPriority.stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(stopTimeoutMillis = 5_000),
            initialValue = emptyList(),
        )

    val liveStates: StateFlow<Map<String, AgentLiveState>> = daemonBridge.agentLiveStates

    val pendingApproval: StateFlow<AgentChatMessage?> =
        messages
            .map { currentMessages ->
                currentMessages.lastOrNull { it.requiresApproval && it.approvalState == ApprovalState.PENDING }
            }.stateIn(
                scope = viewModelScope,
                started = SharingStarted.WhileSubscribed(stopTimeoutMillis = 5_000),
                initialValue = null,
            )

    /**
     * Live streaming state of the master agent for the currently bound family.
     *
     * State is stored per family so a background turn in one chat never paints
     * streaming progress into another chat the user has switched to.
     */
    @OptIn(ExperimentalCoroutinesApi::class)
    val masterStreamingState: StateFlow<StreamingState> =
        _familyId
            .flatMapLatest { familyId ->
                if (familyId.isBlank()) {
                    flowOf(StreamingState.idle())
                } else {
                    masterStreamingStateFlow(familyId)
                }
            }.stateIn(
                scope = viewModelScope,
                started = SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS),
                initialValue = StreamingState.idle(),
            )

    private fun masterStreamingStateFlow(familyId: String): MutableStateFlow<StreamingState> =
        masterStreamingStates.getOrPut(familyId) { MutableStateFlow(StreamingState.idle()) }

    private fun updateMasterStreamingState(
        familyId: String,
        transform: (StreamingState) -> StreamingState,
    ) {
        if (familyId.isBlank()) return
        masterStreamingStateFlow(familyId).update(transform)
    }

    private fun setMasterStreamingState(
        familyId: String,
        state: StreamingState,
    ) {
        if (familyId.isBlank()) return
        masterStreamingStateFlow(familyId).value = state
    }

    private val toolCallCounter = java.util.concurrent.atomic.AtomicLong(0L)

    val chatState: StateFlow<AgentGroupChatState> = combine(
        messages,
        typingAgents,
        agentsById,
        activeAgents,
        liveStates,
        masterStreamingState,
    ) { args ->
        @Suppress("UNCHECKED_CAST")
        val currentMessages = args[0] as List<AgentChatMessage>
        @Suppress("UNCHECKED_CAST")
        val currentTypingAgents = args[1] as Set<String>
        @Suppress("UNCHECKED_CAST")
        val currentAgentsById = args[2] as Map<String, Agent>
        @Suppress("UNCHECKED_CAST")
        val currentActiveAgents = args[3] as List<Agent>
        @Suppress("UNCHECKED_CAST")
        val currentLiveStates = args[4] as Map<String, AgentLiveState>
        val currentMasterState = args[5] as StreamingState

        AgentGroupChatState(
            messages = currentMessages,
            typingAgentIds = currentTypingAgents,
            isMasterPresent = currentActiveAgents.any { it.isMaster || it.role == AgentRole.MASTER },
            agents = currentAgentsById,
            activeAgents = currentActiveAgents,
            liveStates = currentLiveStates,
            masterStreamingState = currentMasterState,
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(stopTimeoutMillis = 5_000),
        initialValue = AgentGroupChatState(),
    )

    init {
        daemonBridge.agentGroupChatSink = this

        viewModelScope.launch {
            activeAgents.collect { agents ->
                agents.forEach { agent ->
                    conversationEngine.initAgent(agent, _familyId.value.ifBlank { "default" })
                }
                val persistedMessages = _messages.value
                val currentFamilyId = _familyId.value
                if (currentFamilyId.isNotBlank()) {
                    conversationSessionManager.rebuildConversationEngineHistories(
                        conversationEngine = conversationEngine,
                        agents = agents,
                        messages = persistedMessages,
                        familyId = currentFamilyId,
                    )
                }
            }
        }
    }

    /**
     * Resolves [familyId] (including the "Active" sentinel) and binds the chat to it.
     */
    fun setFamilyId(familyId: String) {
        if (lastRequestedFamilyId == familyId && _familyId.value.isNotBlank()) return
        lastRequestedFamilyId = familyId
        val requestGeneration = bindRequestGeneration.incrementAndGet()
        viewModelScope.launch {
            val resolvedFamilyId = conversationSessionManager.resolveRequestedFamilyId(familyId)
            if (bindRequestGeneration.get() == requestGeneration) {
                bindFamily(resolvedFamilyId, requestGeneration)
            }
        }
    }

    /**
     * Binds this view model to an already-resolved conversation without changing
     * the persisted active conversation marker.
     *
     * Used by the shared terminal shell so switching chats swaps both chat
     * surfaces in place while preserving old histories.
     */
    fun bindConversation(conversationId: String) {
        if (conversationId.isBlank()) return
        lastRequestedFamilyId = conversationId
        val requestGeneration = bindRequestGeneration.incrementAndGet()
        viewModelScope.launch {
            bindFamily(conversationId, requestGeneration)
        }
    }

    /**
     * Confirms a pending routine proposal, saving the routine and arming its trigger.
     *
     * @param proposalId Persisted proposal identifier.
     */
    fun confirmProposal(proposalId: String) {
        runProposalOperation(proposalId) {
            proposalManager.confirmProposal(proposalId)
        }
    }

    /**
     * Dismisses a pending routine proposal without changing any routine.
     *
     * @param proposalId Persisted proposal identifier.
     */
    fun dismissProposal(proposalId: String) {
        runProposalOperation(proposalId) {
            proposalManager.dismissProposal(proposalId)
        }
    }

    private fun runProposalOperation(
        proposalId: String,
        block: suspend () -> Unit,
    ) {
        if (proposalId in _processingProposalIds.value) return
        viewModelScope.launch {
            _processingProposalIds.value = _processingProposalIds.value + proposalId
            try {
                block()
            } catch (error: CancellationException) {
                throw error
            } catch (@Suppress("TooGenericExceptionCaught") error: Exception) {
                Log.w(TAG, "Routine proposal operation failed for $proposalId", error)
            } finally {
                _processingProposalIds.value = _processingProposalIds.value - proposalId
            }
        }
    }

    fun addMessage(message: AgentChatMessage) {
        val familyId = _familyId.value
        viewModelScope.launch {
            addMessageInternal(familyId, message)
        }
    }

    fun addMessages(messages: List<AgentChatMessage>) {
        val familyId = _familyId.value
        viewModelScope.launch {
            addMessagesInternal(familyId, messages)
        }
    }

    fun updateMessage(messageId: String, update: (AgentChatMessage) -> AgentChatMessage) {
        val familyId = _familyId.value
        viewModelScope.launch {
            updateMessageInternal(familyId, messageId, update)
        }
    }

    fun clearMessages() {
        val currentFamilyId = _familyId.value
        if (currentFamilyId.isBlank()) return
        viewModelScope.launch {
            conversationSessionManager.clearMessages(currentFamilyId)
        }
    }

    suspend fun saveCurrentSession(reason: String) {
        if (_familyId.value.isBlank()) return
        conversationSessionManager.finalizeActiveConversation(reason = reason)
    }

    fun updateUserInput(text: String) {
        _userInputText.value = text

        val selectedTarget = _selectedMentionTarget.value ?: return
        if (!matchesMentionToken(text, selectedTarget.name)) {
            _selectedMentionTarget.value =
                resolveMentionTarget(
                    text = text,
                    selectedTarget = null,
                    agents = activeAgents.value,
                ).agent
        }
    }

    fun selectMentionTarget(agent: Agent?) {
        _selectedMentionTarget.value = agent
    }

    /**
     * Attach images from camera/gallery for the next group chat message.
     *
     * @param uris List of image URIs from the photo picker.
     */
    fun attachImages(uris: List<Uri>) {
        if (uris.isEmpty()) return
        viewModelScope.launch {
            processingImagesState.value = true
            try {
                val contentResolver = app.contentResolver
                val processed = ImageProcessor.process(contentResolver, uris)
                val current = pendingImagesState.value
                pendingImagesState.value = (current + processed).take(5)
            } finally {
                processingImagesState.value = false
            }
        }
    }

    /**
     * Remove a pending image at the given index.
     *
     * @param index Zero-based index into the pending images list.
     */
    fun removeImage(index: Int) {
        val current = pendingImagesState.value
        if (index in current.indices) {
            pendingImagesState.value = current.toMutableList().apply { removeAt(index) }
        }
    }

    fun performOnDeviceTool(tool: OnDeviceTool) {
        val prompt = _userInputText.value.trim()
        val familyId = _familyId.value
        when (tool) {
            OnDeviceTool.CAMERA_CAPTURE -> {
                pendingCameraPrompt = prompt
                pendingCameraConversationId = familyId
                _cameraCaptureRequest.value = OnDeviceCaptureRequest(prompt = prompt)
            }

            OnDeviceTool.SCREEN_CAPTURE -> {
                pendingScreenPrompt = prompt
                pendingScreenConversationId = familyId
                _screenCaptureRequest.value = OnDeviceCaptureRequest(prompt = prompt)
            }

            else ->
                viewModelScope.launch {
                    executeOnDeviceTool(
                        familyId = familyId,
                        tool = tool,
                        prompt = prompt,
                        images = pendingImagesState.value,
                    )
                }
        }
    }

    fun dismissCameraCaptureRequest() {
        _cameraCaptureRequest.value = null
        pendingCameraPrompt = ""
        pendingCameraConversationId = ""
    }

    fun consumeScreenCaptureRequest() {
        _screenCaptureRequest.value = null
    }

    fun onCameraImageCaptured(image: ProcessedImage) {
        val familyId = pendingCameraConversationId.ifBlank { _familyId.value }
        _cameraCaptureRequest.value = null
        viewModelScope.launch {
            executeOnDeviceTool(
                familyId = familyId,
                tool = OnDeviceTool.DESCRIBE_IMAGE,
                prompt = pendingCameraPrompt,
                images = listOf(image),
            )
            pendingCameraPrompt = ""
            pendingCameraConversationId = ""
        }
    }

    fun onScreenCapturePermissionResult(
        resultCode: Int,
        data: Intent?,
    ) {
        val familyId = pendingScreenConversationId.ifBlank { _familyId.value }
        val prompt = pendingScreenPrompt
        app.screenCaptureBridge.handlePermissionResult(resultCode, data)
        viewModelScope.launch {
            val captureResult = app.screenCaptureBridge.captureScreen(app)
            captureResult.fold(
                onSuccess = { captured ->
                    executeOnDeviceTool(
                        familyId = familyId,
                        tool = OnDeviceTool.DESCRIBE_IMAGE,
                        prompt = prompt,
                        images = listOf(captured),
                    )
                },
                onFailure = { error ->
                    addMessageInternal(
                        familyId,
                        AgentChatMessage.systemEvent(
                            "Screen capture failed: ${error.message ?: "Unknown error"}",
                        ),
                    )
                },
            )
            pendingScreenPrompt = ""
            pendingScreenConversationId = ""
        }
    }

    fun sendUserMessage(text: String, mentionedAgentId: String? = null) {
        val parsedThinking = ThinkingLevelManager.parseDirective(text)
        val requestedThinkingLevel = parsedThinking.level
        val cleanedContent = parsedThinking.message.trim()
        val images = pendingImagesState.value
        if (cleanedContent.isBlank() && images.isEmpty()) return

        val explicitTarget = mentionedAgentId?.let(::findActiveAgentById)
        val resolvedMention =
            explicitTarget ?: resolveMentionTarget(
                text = cleanedContent,
                selectedTarget = _selectedMentionTarget.value,
                agents = activeAgents.value,
            ).agent
        val targetAgent = resolvedMention ?: masterAgent()
        val originFamilyId = _familyId.value
        val displayContent = cleanedContent.ifBlank { IMAGE_ONLY_PLACEHOLDER }

        _userInputText.value = ""
        _selectedMentionTarget.value = null
        pendingImagesState.value = emptyList()

        if (targetAgent == null) {
            viewModelScope.launch {
                addMessageInternal(
                    originFamilyId,
                    buildUserMessageWithImages(
                        message = AgentChatMessage.userMessage(
                            content = displayContent,
                            targetAgentId = null,
                        ),
                        text = cleanedContent,
                        images = images,
                    ),
                )
                addMessageInternal(
                    originFamilyId,
                    AgentChatMessage.systemEvent(
                        "No active Master agent is available yet. Create or enable one in Agents first.",
                    ),
                )
            }
            return
        }

        val routedPrompt =
            resolvedMention?.let { target ->
                removeMentionToken(cleanedContent, target.name).ifBlank { cleanedContent }
            } ?: cleanedContent
        val modelPrompt =
            routedPrompt.ifBlank {
                if (images.isNotEmpty()) DEFAULT_IMAGE_PROMPT else routedPrompt
            }

        viewModelScope.launch {
            if (_familyId.value == originFamilyId) {
                resetTransientSessionState()
            }
            addMessageInternal(
                originFamilyId,
                buildUserMessageWithImages(
                    message = AgentChatMessage.userMessage(
                        content = displayContent,
                        targetAgentId = targetAgent.id,
                    ),
                    text = cleanedContent,
                    images = images,
                ),
            )
            processAgentTurn(
                familyId = originFamilyId,
                agent = targetAgent,
                prompt = modelPrompt,
                originatingUserMessage = cleanedContent.ifBlank { displayContent },
                statusTask =
                    if (resolvedMention != null) {
                        "Replying to your direct message"
                    } else {
                        "Processing your request"
                    },
                allowDelegation = targetAgent.isMaster || targetAgent.role == AgentRole.MASTER,
                thinkingLevel = requestedThinkingLevel,
                images = images,
            )
        }
    }

    /**
     * Persists attached images as app-private files and embeds them as
     * native image blocks alongside the user's text block.
     */
    private suspend fun buildUserMessageWithImages(
        message: AgentChatMessage,
        text: String,
        images: List<ProcessedImage>,
    ): AgentChatMessage {
        if (images.isEmpty()) return message
        val savedImages = ChatImageStore.saveAll(app, images)
        if (savedImages.isEmpty()) return message
        val hasTextBlock = text.isNotBlank()
        val blocks =
            buildList {
                if (hasTextBlock) {
                    add(
                        ContentBlock.Markdown(
                            version = 1,
                            blockId = "${message.id}_text",
                            sequenceIndex = 0,
                            markdown = text,
                        ),
                    )
                }
                savedImages.forEachIndexed { index, image ->
                    add(
                        ContentBlock.Image(
                            version = 1,
                            blockId = "${message.id}_img_$index",
                            sequenceIndex = (if (hasTextBlock) 1 else 0) + index,
                            url = image.uri,
                            mimeType = image.mimeType,
                            altText = image.displayName,
                        ),
                    )
                }
            }
        return message.copy(blocks = blocks)
    }

    // Backward-compatible alias for the previous API.
    fun submitUserMessage(content: String) {
        sendUserMessage(content, _selectedMentionTarget.value?.id)
    }

    fun startNewChat() {
        viewModelScope.launch {
            val requestGeneration = bindRequestGeneration.incrementAndGet()
            AskUserCoordinator.cancelPending()
            customAnswerMode.clear()
            val nextFamilyId = conversationSessionManager.startNewSession(_familyId.value.ifBlank { null })
            if (bindRequestGeneration.get() != requestGeneration) return@launch
            lastRequestedFamilyId = nextFamilyId
            _messages.value = emptyList()
            resetTransientSessionState()
            resetConversationEngineHistories()
            bindFamily(nextFamilyId, requestGeneration)
            app.chatConversationCoordinator.setVisibleConversation(nextFamilyId)
        }
    }

    /** Answers the pending group-chat question by choosing one of its options. */
    fun submitQuestionOption(
        questionId: String,
        optionIndex: Int,
    ) {
        val question = AskUserCoordinator.pending.value ?: return
        val option = question.options.getOrNull(optionIndex) ?: return
        if (!AskUserCoordinator.submitOption(questionId, optionIndex)) return
        customAnswerMode.clearIfMatches(questionId)
        recordAnsweredQuestion(question, option.label)
    }

    /** Answers the pending group-chat question with free-form text. */
    fun submitQuestionCustom(
        questionId: String,
        text: String,
    ) {
        val question = AskUserCoordinator.pending.value ?: return
        val answer = text.trim()
        if (answer.isEmpty()) return
        if (!AskUserCoordinator.submitCustom(questionId, answer)) return
        customAnswerMode.clearIfMatches(questionId)
        recordAnsweredQuestion(question, answer)
    }

    /** Skips the pending group-chat question. */
    fun skipQuestion(questionId: String) {
        val question = AskUserCoordinator.pending.value ?: return
        if (!AskUserCoordinator.skip(questionId)) return
        customAnswerMode.clearIfMatches(questionId)
        addMessage(
            AgentChatMessage.systemEvent(
                "Assistant asked: ${question.question}\nSkipped \u2014 continuing with best judgment.",
            ),
        )
    }

    private fun recordAnsweredQuestion(
        question: PendingUserQuestion,
        answer: String,
    ) {
        addMessage(
            AgentChatMessage.systemEvent(
                "Assistant asked: ${question.question}\nAnswered: $answer",
            ),
        )
    }

    fun approveTask(messageId: String) {
        if (!delegationGate.resolveApproval(messageId, approved = true)) {
            updateMessage(messageId) { message ->
                message.copy(approvalState = ApprovalState.APPROVED)
            }
        }
    }

    fun approveMessage(messageId: String) {
        approveTask(messageId)
    }

    fun rejectTask(messageId: String) {
        if (!delegationGate.resolveApproval(messageId, approved = false)) {
            updateMessage(messageId) { message ->
                message.copy(approvalState = ApprovalState.REJECTED)
            }
        }
    }

    fun rejectMessage(messageId: String) {
        rejectTask(messageId)
    }

    suspend fun delegateTaskWithApproval(
        masterAgent: Agent,
        subAgent: Agent,
        task: String,
        rejectionResponse: String = "Delegation was rejected. I will re-plan instead.",
    ): Boolean =
        delegationGate.delegateTaskWithApproval(
            masterAgent = masterAgent,
            subAgent = subAgent,
            task = task,
            rejectionResponse = rejectionResponse,
        )

    override fun onAgentAssigning(fromAgent: Agent, toAgent: Agent, taskSummary: String) {
        val originFamilyId = _familyId.value
        viewModelScope.launch {
            if (fromAgent.isMaster || fromAgent.role == AgentRole.MASTER) {
                agentStatusRepository.updateStatus(
                    agentId = fromAgent.id,
                    status = AgentStatus.DELEGATING,
                    task = "Delegating to ${toAgent.name}",
                )
                processAgentTurn(
                    familyId = originFamilyId,
                    agent = toAgent,
                    prompt = taskSummary,
                    originatingUserMessage = taskSummary,
                    statusTask = taskSummary,
                    allowDelegation = false,
                )
            } else {
                addMessageInternal(
                    originFamilyId,
                    AgentChatMessage.taskAssignment(
                        senderId = fromAgent.id,
                        senderName = fromAgent.name,
                        senderAvatar = fromAgent.avatar,
                        senderColor = fromAgent.accentColor,
                        senderRole = fromAgent.role,
                        content = taskSummary,
                        targetAgentId = toAgent.id,
                    ),
                )
            }
        }
    }

    override fun onAgentStatusUpdate(agent: Agent, status: String) {
        val familyId = _familyId.value
        viewModelScope.launch {
            addMessageInternal(
                familyId,
                AgentChatMessage.statusUpdate(
                    senderId = agent.id,
                    senderName = agent.name,
                    senderAvatar = agent.avatar,
                    senderColor = agent.accentColor,
                    senderRole = agent.role,
                    content = status,
                ),
            )
        }
    }

    override fun onAgentResult(agent: Agent, summary: String) {
        val familyId = _familyId.value
        viewModelScope.launch {
            addMessageInternal(
                familyId,
                AgentChatMessage.summary(
                    senderId = agent.id,
                    senderName = agent.name,
                    senderAvatar = agent.avatar,
                    senderColor = agent.accentColor,
                    senderRole = agent.role,
                    content = summary,
                ),
            )
        }
    }

    override fun onAgentTypingStart(agentId: String) {
        _typingAgentIds.value = _typingAgentIds.value + agentId
    }

    override fun onAgentTypingStop(agentId: String) {
        _typingAgentIds.value = _typingAgentIds.value - agentId
    }

    override fun onAgentStreamingChunk(messageId: String, chunk: String) {
        appendStreamingChunk(_familyId.value, messageId, chunk)
    }

    private fun appendStreamingChunk(
        familyId: String,
        messageId: String,
        chunk: String,
    ) {
        if (familyId.isBlank() || chunk.isEmpty()) return
        val accumulated =
            streamingOverlays.compute(messageId) { _, current ->
                val base =
                    current
                        ?: _messages.value.firstOrNull { it.id == messageId }?.content
                        ?: ""
                base + chunk
            } ?: return

        if (_familyId.value == familyId) {
            _messages.update { messages ->
                var found = false
                val updated =
                    messages.map { message ->
                        if (message.id == messageId) {
                            found = true
                            if (message.content == accumulated && message.isStreaming) {
                                message
                            } else {
                                message.copy(content = accumulated, isStreaming = true)
                            }
                        } else {
                            message
                        }
                    }
                if (found) updated else messages
            }
        }
        scheduleStreamingFlush()
    }

    /**
     * Coalesces Room writes while tokens stream in. At most one flush job runs
     * at a time; chunks arriving during the delay are included in that flush.
     */
    private fun scheduleStreamingFlush() {
        if (streamingFlushJob?.isActive == true) return
        streamingFlushJob =
            viewModelScope.launch {
                delay(STREAMING_PERSIST_INTERVAL_MS)
                flushStreamingOverlays()
            }
    }

    private suspend fun flushStreamingOverlays() {
        streamingPersistMutex.withLock {
            if (streamingOverlays.isEmpty()) return
            val snapshot = streamingOverlays.toMap()
            try {
                conversationSessionManager.updateStreamingMessageContents(snapshot)
            } catch (error: CancellationException) {
                throw error
            } catch (@Suppress("TooGenericExceptionCaught") error: Exception) {
                Log.w(TAG, "Failed to persist streaming message text", error)
            }
        }
    }

    private suspend fun startStreamingMessage(
        familyId: String,
        senderId: String,
        senderName: String,
        senderAvatar: String,
        senderColor: Long,
        senderRole: AgentRole,
        messageType: AgentMessageType,
        targetAgentId: String? = null,
    ): String {
        val message =
            AgentChatMessage(
                senderId = senderId,
                senderName = senderName,
                senderAvatar = senderAvatar,
                senderColor = senderColor,
                senderRole = senderRole,
                content = "",
                messageType = messageType,
                targetAgentId = targetAgentId,
                isStreaming = true,
            )

        addMessageInternal(familyId, message)
        if (_familyId.value == familyId) {
            _messages.update { current ->
                if (current.any { it.id == message.id }) current else current + message
            }
        }
        onAgentTypingStop(senderId)
        return message.id
    }

    fun appendToStreamingMessage(messageId: String, text: String) {
        onAgentStreamingChunk(messageId, text)
    }

    private suspend fun completeStreamingMessage(
        familyId: String,
        messageId: String,
    ) {
        updateMessageInternal(familyId, messageId) { message ->
            message.copy(isStreaming = false)
        }
    }

    override fun onCleared() {
        AskUserCoordinator.cancelPending()
        messageObservationJob?.cancel()
        streamingFlushJob?.cancel()
        if (daemonBridge.agentGroupChatSink === this) {
            daemonBridge.agentGroupChatSink = null
        }
        delegationGate.cancelPendingApprovals()
        super.onCleared()
    }

    private fun findActiveAgentById(agentId: String): Agent? =
        activeAgents.value.firstOrNull { it.id == agentId }

    private fun masterAgent(): Agent? =
        activeAgents.value.firstOrNull { it.isMaster || it.role == AgentRole.MASTER }

    private suspend fun bindFamily(
        resolvedFamilyId: String,
        requestGeneration: Long,
    ) {
        if (_familyId.value == resolvedFamilyId && messageObservationJob != null) return
        if (bindRequestGeneration.get() != requestGeneration) return

        val persistedMessages = conversationSessionManager.getMessagesForFamily(resolvedFamilyId)
        if (bindRequestGeneration.get() != requestGeneration) return

        messageObservationJob?.cancel()
        _familyId.value = resolvedFamilyId
        lastRequestedFamilyId = resolvedFamilyId
        resetTransientSessionState()
        customAnswerMode.clear()

        _messages.value = mergeStreamingOverlays(persistedMessages)
        conversationSessionManager.rebuildConversationEngineHistories(
            conversationEngine = conversationEngine,
            agents = activeAgents.value,
            messages = persistedMessages,
            familyId = resolvedFamilyId,
        )

        messageObservationJob =
            viewModelScope.launch {
                conversationSessionManager.observeMessagesForFamily(resolvedFamilyId).collect { persisted ->
                    if (_familyId.value == resolvedFamilyId) {
                        _messages.value = mergeStreamingOverlays(persisted)
                    }
                }
            }
    }

    private fun mergeStreamingOverlays(messages: List<AgentChatMessage>): List<AgentChatMessage> {
        if (streamingOverlays.isEmpty()) return messages
        return messages.map { message ->
            val streamedContent = streamingOverlays[message.id]
            if (streamedContent != null &&
                (streamedContent != message.content || !message.isStreaming)
            ) {
                message.copy(content = streamedContent, isStreaming = true)
            } else {
                message
            }
        }
    }

    private suspend fun addMessageInternal(
        familyId: String,
        message: AgentChatMessage,
    ) {
        if (familyId.isBlank()) return
        conversationSessionManager.persistMessage(familyId, message)
    }

    private suspend fun addMessagesInternal(
        familyId: String,
        messages: List<AgentChatMessage>,
    ) {
        if (familyId.isBlank()) return
        conversationSessionManager.persistMessages(familyId, messages)
    }

    private suspend fun updateMessageInternal(
        familyId: String,
        messageId: String,
        update: (AgentChatMessage) -> AgentChatMessage,
    ) {
        if (familyId.isBlank()) return
        val optimisticOverlay = streamingOverlays[messageId]

        // Reflect the change in the visible list immediately; Room will confirm
        // the same value a moment later. Background families update only Room so
        // they cannot mutate the chat currently on screen.
        if (_familyId.value == familyId) {
            _messages.update { messages ->
                messages.map { message ->
                    if (message.id != messageId) {
                        message
                    } else {
                        val base =
                            if (optimisticOverlay != null) {
                                message.copy(content = optimisticOverlay, isStreaming = true)
                            } else {
                                message
                            }
                        update(base)
                    }
                }
            }
        }

        streamingPersistMutex.withLock {
            val overlayContent = streamingOverlays[messageId]
            conversationSessionManager.updateMessage(familyId, messageId) { persisted ->
                val base =
                    if (overlayContent != null) {
                        persisted.copy(content = overlayContent, isStreaming = true)
                    } else {
                        persisted
                    }
                update(base)
            }
            if (overlayContent != null) {
                streamingOverlays.remove(messageId, overlayContent)
            }
        }
    }

    private fun resetTransientSessionState() {
        _typingAgentIds.value = emptySet()
        _userInputText.value = ""
        _selectedMentionTarget.value = null
        pendingImagesState.value = emptyList()
        processingImagesState.value = false
    }

    private fun resetConversationEngineHistories() {
        activeAgents.value.forEach { agent ->
            conversationEngine.replaceHistory(agent, emptyList())
            agentStatusRepository.updateStatus(
                agentId = agent.id,
                status = AgentStatus.IDLE,
                task = "",
            )
        }
    }

    private suspend fun executeOnDeviceTool(
        familyId: String,
        tool: OnDeviceTool,
        prompt: String,
        images: List<ProcessedImage>,
    ) {
        when (tool) {
            OnDeviceTool.INFER,
            OnDeviceTool.SUMMARIZE,
            OnDeviceTool.PROOFREAD,
            OnDeviceTool.REWRITE,
            -> executeOnDeviceTextTool(familyId, tool, prompt)

            OnDeviceTool.DESCRIBE_IMAGE ->
                executeOnDeviceImageTool(
                    familyId = familyId,
                    prompt = prompt,
                    images = images,
                )

            OnDeviceTool.CAMERA_CAPTURE,
            OnDeviceTool.SCREEN_CAPTURE,
            -> Unit
        }
    }

    private suspend fun executeOnDeviceTextTool(
        familyId: String,
        tool: OnDeviceTool,
        prompt: String,
    ) {
        val trimmedPrompt = prompt.trim()
        if (trimmedPrompt.isBlank()) {
            addMessageInternal(
                familyId,
                AgentChatMessage.systemEvent("${tool.label} needs some text first."),
            )
            return
        }

        addMessageInternal(familyId, AgentChatMessage.userMessage(content = trimmedPrompt))
        if (_familyId.value == familyId) {
            resetLocalToolDraft()
        }

        val featureName = tool.label.lowercase()
        var usedFallback = false
        val resultText =
            runCatching {
                runCatching {
                    when (tool) {
                        OnDeviceTool.INFER ->
                            app.onDeviceInferenceBridge.generateText(trimmedPrompt).getOrThrow()

                        OnDeviceTool.SUMMARIZE -> collectStreamingText {
                            app.onDeviceSummarizerBridge.summarize(trimmedPrompt)
                        }

                        OnDeviceTool.PROOFREAD ->
                            app.onDeviceProofreaderBridge.proofread(trimmedPrompt).getOrThrow()

                        OnDeviceTool.REWRITE -> collectStreamingText {
                            app.onDeviceRewriterBridge.rewrite(
                                text = trimmedPrompt,
                                style = com.zeroclaw.android.ui.screen.terminal.RewriteStyle.REPHRASE,
                            )
                        }

                        else -> ""
                    }
                }.getOrElse { error ->
                    usedFallback = true
                    executeCloudTextFallback(familyId, tool, trimmedPrompt, featureName, error.message)
                }
            }.getOrElse { error ->
                addMessageInternal(
                    familyId,
                    AgentChatMessage.systemEvent(
                        error.message ?: "Unable to complete ${tool.label.lowercase()} request.",
                    ),
                )
                return
            }

        addMessageInternal(
            familyId,
            AgentChatMessage.onDeviceResult(
                content = resultText,
                senderName = if (usedFallback) "Cloud fallback" else "On-device",
            ),
        )
    }

    private suspend fun executeOnDeviceImageTool(
        familyId: String,
        prompt: String,
        images: List<ProcessedImage>,
    ) {
        if (images.isEmpty()) {
            addMessageInternal(
                familyId,
                AgentChatMessage.systemEvent(
                    "Attach an image, capture one from the camera, or use screen capture first.",
                ),
            )
            return
        }

        val effectivePrompt = prompt.trim().ifBlank { DEFAULT_LOCAL_IMAGE_PROMPT }
        addMessageInternal(
            familyId,
            buildUserMessageWithImages(
                message = AgentChatMessage.userMessage(content = effectivePrompt),
                text = effectivePrompt,
                images = images,
            ),
        )
        if (_familyId.value == familyId) {
            resetLocalToolDraft()
        }

        val firstImage = images.first()
        var usedFallback = false
        val resultText =
            runCatching {
                val bitmap = decodeProcessedImage(firstImage)
                if (bitmap == null) {
                    usedFallback = true
                    executeCloudImageFallback(
                        familyId = familyId,
                        prompt = effectivePrompt,
                        images = listOf(firstImage),
                        reason = "Unable to decode the selected image locally.",
                    )
                } else {
                    runCatching {
                        bitmap.useBitmap {
                            collectStreamingText {
                                app.onDeviceImageDescriberBridge.describe(it)
                            }
                        }
                    }.getOrElse { error ->
                        usedFallback = true
                        executeCloudImageFallback(
                            familyId = familyId,
                            prompt = effectivePrompt,
                            images = listOf(firstImage),
                            reason = error.message,
                        )
                    }
                }
            }.getOrElse { error ->
                addMessageInternal(
                    familyId,
                    AgentChatMessage.systemEvent(
                        error.message ?: "Unable to describe the selected image.",
                    ),
                )
                return
            }

        addMessageInternal(
            familyId,
            AgentChatMessage.onDeviceResult(
                content = resultText,
                senderName = if (usedFallback) "Cloud fallback" else "On-device",
            ),
        )
    }

    private suspend fun executeCloudTextFallback(
        familyId: String,
        tool: OnDeviceTool,
        prompt: String,
        featureName: String,
        reason: String?,
    ): String {
        addMessageInternal(
            familyId,
            AgentChatMessage.systemEvent(
                buildString {
                    append("Cloud fallback")
                    if (!reason.isNullOrBlank()) {
                        append(": ")
                        append(reason)
                    } else {
                        append(" for ")
                        append(featureName)
                    }
                },
            ),
        )
        return app.daemonBridge.send(
            when (tool) {
                OnDeviceTool.SUMMARIZE ->
                    "Summarize the following text concisely:\n\n$prompt"

                OnDeviceTool.PROOFREAD ->
                    "Proofread the following text. Return only the corrected version:\n\n$prompt"

                OnDeviceTool.REWRITE ->
                    "Rewrite the following text more clearly. Return only the rewritten text:\n\n$prompt"

                OnDeviceTool.INFER ->
                    prompt

                else -> prompt
            },
        )
    }

    private suspend fun executeCloudImageFallback(
        familyId: String,
        prompt: String,
        images: List<ProcessedImage>,
        reason: String?,
    ): String {
        addMessageInternal(
            familyId,
            AgentChatMessage.systemEvent(
                buildString {
                    append("Cloud fallback")
                    if (!reason.isNullOrBlank()) {
                        append(": ")
                        append(reason)
                    } else {
                        append(" for image description")
                    }
                },
            ),
        )
        return app.visionBridge.send(prompt, images)
    }

    private suspend fun collectStreamingText(
        flowProvider: () -> kotlinx.coroutines.flow.Flow<String>,
    ): String {
        val builder = StringBuilder()
        flowProvider().collect { chunk ->
            builder.append(chunk)
        }
        return builder.toString().trim().ifBlank { "No response generated." }
    }

    private fun resetLocalToolDraft() {
        _userInputText.value = ""
        _selectedMentionTarget.value = null
        pendingImagesState.value = emptyList()
    }

    private fun decodeProcessedImage(image: ProcessedImage): Bitmap? =
        runCatching {
            val bytes = Base64.decode(image.base64Data, Base64.DEFAULT)
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
        }.getOrNull()

    private inline fun <T> Bitmap.useBitmap(block: (Bitmap) -> T): T =
        try {
            block(this)
        } finally {
            recycle()
        }

    private suspend fun processAgentTurn(
        familyId: String,
        agent: Agent,
        prompt: String,
        originatingUserMessage: String,
        statusTask: String,
        allowDelegation: Boolean,
        thinkingLevel: ThinkingLevel? = null,
        images: List<ProcessedImage> = emptyList(),
    ) {
        val targetFamilyId = familyId.ifBlank { _familyId.value }
        val visibleTask = statusTask.trim().ifBlank { "Processing your request" }
        conversationEngine.initAgent(agent, targetFamilyId)
        onAgentTypingStart(agent.id)
        agentStatusRepository.updateStatus(
            agentId = agent.id,
            status = AgentStatus.THINKING,
            task = visibleTask,
        )

        var streamingMessageId: String? = null
        var finalResponse = ""
        var reportedError: String? = null
        val isMaster = agent.isMaster || agent.role == AgentRole.MASTER

        if (isMaster) {
            setMasterStreamingState(
                targetFamilyId,
                StreamingState(phase = StreamingPhase.THINKING),
            )
        }

        val routineScopeId = RoutineChatScope.agentScope(targetFamilyId.ifBlank { agent.id })
        try {
            RoutineChatScope.withScope(routineScopeId) {
                conversationEngine.sendMessage(
                    agent = agent,
                    userMessage = prompt,
                    images = images,
                    thinkingLevelOverride = thinkingLevel,
                    conversationId = targetFamilyId,
                    listener = if (isMaster) {
                        object : ConversationSessionListener {
                            override fun onThinking(text: String) {
                                updateMasterStreamingState(targetFamilyId) { current ->
                                    current.copy(
                                        phase = StreamingPhase.THINKING,
                                        thinkingText = current.thinkingText + text,
                                    )
                                }
                            }
                            override fun onResponseChunk(text: String) {
                                updateMasterStreamingState(targetFamilyId) { current ->
                                    current.copy(phase = StreamingPhase.RESPONDING)
                                }
                            }
                            override fun onToolStart(name: String, argumentsHint: String) {
                                val callId = toolCallCounter.getAndIncrement()
                                updateMasterStreamingState(targetFamilyId) { current ->
                                    current.copy(
                                        phase = StreamingPhase.TOOL_EXECUTING,
                                        activeTools =
                                            current.activeTools +
                                                ToolProgress(name, argumentsHint, callId),
                                    )
                                }
                            }
                            override fun onToolResult(name: String, success: Boolean, durationSecs: ULong) {
                                updateMasterStreamingState(targetFamilyId) { current ->
                                    val match = current.activeTools.firstOrNull { it.name == name }
                                    val toolHint = match?.hint ?: ""
                                    val matchCallId = match?.callId ?: 0L
                                    current.copy(
                                        activeTools = current.activeTools.filter { it.name != name },
                                        toolResults =
                                            current.toolResults +
                                                ToolResultEntry(
                                                    name,
                                                    success,
                                                    durationSecs.toLong(),
                                                    hint = toolHint,
                                                    callId = matchCallId,
                                                ),
                                    )
                                }
                            }
                            override fun onToolOutput(name: String, output: String) {
                                updateMasterStreamingState(targetFamilyId) { current ->
                                    current.copy(
                                        toolResults =
                                            current.toolResults.map { entry ->
                                                if (entry.name == name && entry.output.isEmpty()) {
                                                    entry.copy(output = output)
                                                } else {
                                                    entry
                                                }
                                            },
                                    )
                                }
                            }
                            override fun onProgress(message: String) {
                                // no-op for master streaming state here
                            }
                            override fun onCompaction(summary: String) {
                                updateMasterStreamingState(targetFamilyId) { current ->
                                    current.copy(phase = StreamingPhase.COMPACTING)
                                }
                            }
                            override fun onComplete(fullResponse: String) {
                                setMasterStreamingState(
                                    targetFamilyId,
                                    StreamingState(phase = StreamingPhase.COMPLETE),
                                )
                            }
                            override fun onError(error: String) {
                                setMasterStreamingState(
                                    targetFamilyId,
                                    StreamingState(
                                        phase = StreamingPhase.ERROR,
                                        errorMessage = error,
                                    ),
                                )
                            }
                            override fun onCancelled() {
                                setMasterStreamingState(
                                    targetFamilyId,
                                    StreamingState(phase = StreamingPhase.CANCELLED),
                                )
                            }
                        }
                    } else {
                        null
                    },
                    onChunk = { chunk ->
                        val messageId =
                            streamingMessageId ?: startStreamingMessage(
                                familyId = targetFamilyId,
                                senderId = agent.id,
                                senderName = agent.name,
                                senderAvatar = agent.avatar,
                                senderColor = agent.accentColor,
                                senderRole = agent.role,
                                messageType = AgentMessageType.SUMMARY,
                            ).also { createdMessageId ->
                                streamingMessageId = createdMessageId
                            }

                        appendStreamingChunk(targetFamilyId, messageId, chunk)
                    },
                    onComplete = { completedText ->
                        finalResponse = completedText.trim()
                        val messageId =
                            streamingMessageId ?: startStreamingMessage(
                                familyId = targetFamilyId,
                                senderId = agent.id,
                                senderName = agent.name,
                                senderAvatar = agent.avatar,
                                senderColor = agent.accentColor,
                                senderRole = agent.role,
                                messageType = AgentMessageType.SUMMARY,
                            ).also { createdMessageId ->
                                streamingMessageId = createdMessageId
                            }

                        val currentContent =
                            streamingOverlays[messageId]
                                ?: _messages.value.firstOrNull { it.id == messageId }?.content
                                    ?.takeIf { _familyId.value == targetFamilyId }
                        if (currentContent.isNullOrBlank() && finalResponse.isNotBlank()) {
                            appendStreamingChunk(targetFamilyId, messageId, finalResponse)
                        }
                        completeStreamingMessage(targetFamilyId, messageId)
                    },
                    onError = { error ->
                        val sanitized = ErrorSanitizer.sanitizeMessage(error)
                        reportedError = sanitized
                        val existingMessageId = streamingMessageId
                        if (existingMessageId == null) {
                            addMessageInternal(
                                targetFamilyId,
                                AgentChatMessage.systemEvent("${agent.name}: $sanitized"),
                            )
                        } else {
                            val previousContent =
                                streamingOverlays[existingMessageId]
                                    ?: _messages.value
                                        .firstOrNull { it.id == existingMessageId }
                                        ?.content
                                        ?.takeIf { _familyId.value == targetFamilyId }
                            updateMessageInternal(targetFamilyId, existingMessageId) { message ->
                                if (message.content.isBlank()) {
                                    message.copy(content = sanitized, isStreaming = false)
                                } else {
                                    message.copy(isStreaming = false)
                                }
                            }
                            if (previousContent?.trim() != sanitized) {
                                addMessageInternal(
                                    targetFamilyId,
                                    AgentChatMessage.systemEvent("${agent.name}: $sanitized"),
                                )
                            }
                        }
                        agentStatusRepository.updateStatus(
                            agentId = agent.id,
                            status = AgentStatus.ERROR,
                            task = sanitized,
                        )
                    },
                )
            }
        } finally {
            onAgentTypingStop(agent.id)
        }

        if (reportedError != null) {
            notifyTurnFinished(targetFamilyId, reportedError)
            return
        }

        agentStatusRepository.updateStatus(
            agentId = agent.id,
            status = AgentStatus.DONE,
            task = "",
        )

        val delegated =
            if (allowDelegation && finalResponse.isNotBlank()) {
                maybeHandleMasterDelegation(
                    familyId = targetFamilyId,
                    masterAgent = agent,
                    masterResponse = finalResponse,
                    originatingUserMessage = originatingUserMessage,
                )
            } else {
                false
            }
        if (!delegated) {
            notifyTurnFinished(targetFamilyId, finalResponse)
        }
    }

    private suspend fun notifyTurnFinished(
        familyId: String,
        output: String,
    ) {
        if (familyId.isBlank() || output.isBlank()) return
        val title =
            runCatching {
                conversationSessionManager.getConversationDisplayTitle(familyId)
            }.getOrNull()
        chatConversationCoordinator.notifyTurnCompleted(
            conversationId = familyId,
            title = title,
            output = output,
            surface = ChatSurface.GROUP_CHAT,
        )
    }

    private suspend fun maybeHandleMasterDelegation(
        familyId: String,
        masterAgent: Agent,
        masterResponse: String,
        originatingUserMessage: String,
    ): Boolean {
        val delegationCandidate =
            detectDelegationCandidate(
                masterAgent = masterAgent,
                masterResponse = masterResponse,
                originatingUserMessage = originatingUserMessage,
            ) ?: return false

        agentStatusRepository.updateStatus(
            agentId = masterAgent.id,
            status = AgentStatus.DELEGATING,
            task = "Delegating to ${delegationCandidate.subAgent.name}",
        )

        processAgentTurn(
            familyId = familyId,
            agent = delegationCandidate.subAgent,
            prompt = delegationCandidate.taskPrompt,
            originatingUserMessage = originatingUserMessage,
            statusTask = delegationCandidate.taskSummary,
            allowDelegation = false,
        )
        return true
    }

    private fun detectDelegationCandidate(
        masterAgent: Agent,
        masterResponse: String,
        originatingUserMessage: String,
    ): DelegationCandidate? {
        val subAgents =
            activeAgents.value.filterNot { candidate ->
                candidate.id == masterAgent.id || candidate.isMaster || candidate.role == AgentRole.MASTER
            }
        if (subAgents.isEmpty()) return null

        val normalizedResponse = normalizeWhitespace(masterResponse)
        val responseSentences = splitSentences(normalizedResponse)

        for (subAgent in subAgents.sortedByDescending { it.name.length }) {
            val patterns =
                listOf(
                    Regex("(?i)\\bI(?:'ll| will) ask\\s+@?${Regex.escape(subAgent.name)}\\b"),
                    Regex("(?i)\\bDelegating to\\s+@?${Regex.escape(subAgent.name)}\\b"),
                    Regex("(?i)\\bAssigning to\\s+@?${Regex.escape(subAgent.name)}\\b"),
                    Regex("(?i)(^|\\s)@${Regex.escape(subAgent.name)}(?=\\s|$|[.,!?])"),
                )

            val matchingSentenceIndex =
                responseSentences.indexOfFirst { sentence ->
                    patterns.any { pattern -> pattern.containsMatchIn(sentence) }
                }
            if (matchingSentenceIndex < 0) continue

            val candidateText =
                buildString {
                    append(responseSentences[matchingSentenceIndex])
                    val nextSentence = responseSentences.getOrNull(matchingSentenceIndex + 1)
                    if (!nextSentence.isNullOrBlank()) {
                        append(' ')
                        append(nextSentence)
                    }
                }

            val taskSummary =
                extractTaskSummary(
                    candidateText = candidateText,
                    subAgent = subAgent,
                    fallback = originatingUserMessage,
                )

            return DelegationCandidate(
                subAgent = subAgent,
                taskSummary = taskSummary,
                taskPrompt =
                    buildDelegationPrompt(
                        masterAgent = masterAgent,
                        subAgent = subAgent,
                        taskSummary = taskSummary,
                        originatingUserMessage = originatingUserMessage,
                    ),
            )
        }

        return null
    }

    private fun extractTaskSummary(
        candidateText: String,
        subAgent: Agent,
        fallback: String,
    ): String {
        val cleaned =
            normalizeWhitespace(
                candidateText
                    .replace(
                        Regex(
                            "(?i)\\b(?:I(?:'ll| will) ask|Delegating to|Assigning to)\\s+@?${Regex.escape(subAgent.name)}\\b[:,-]*",
                        ),
                        "",
                    ).replace(Regex("(?i)^to\\s+"), "")
                    .trim(),
            )

        val summarySource = cleaned.ifBlank { fallback.trim() }
        return limitSentences(summarySource, maxSentences = 2)
    }

    private fun buildDelegationPrompt(
        masterAgent: Agent,
        subAgent: Agent,
        taskSummary: String,
        originatingUserMessage: String,
    ): String =
        buildString {
            appendLine("You are ${subAgent.name}, working in a multi-agent group chat.")
            appendLine("${masterAgent.name} delegated this task to you.")
            appendLine("Task: $taskSummary")
            if (originatingUserMessage.isNotBlank()) {
                appendLine("Original user request: $originatingUserMessage")
            }
            append("Respond directly to the user with your work, findings, or next steps.")
        }

    private fun buildRejectionPrompt(
        subAgent: Agent,
        taskSummary: String,
        originatingUserMessage: String,
    ): String =
        buildString {
            appendLine("The user rejected delegating work to ${subAgent.name}.")
            appendLine("Rejected task: $taskSummary")
            if (originatingUserMessage.isNotBlank()) {
                appendLine("Original user request: $originatingUserMessage")
            }
            append("Re-plan and respond directly to the user. If delegation is still needed, explain it clearly.")
        }

    private fun splitSentences(text: String): List<String> =
        normalizeWhitespace(text)
            .split(Regex("(?<=[.!?])\\s+"))
            .map(String::trim)
            .filter(String::isNotEmpty)

    private fun limitSentences(
        text: String,
        maxSentences: Int,
    ): String {
        val sentences = splitSentences(text)
        return when {
            sentences.isEmpty() -> normalizeWhitespace(text)
            sentences.size <= maxSentences -> sentences.joinToString(" ")
            else -> sentences.take(maxSentences).joinToString(" ")
        }
    }

    private fun normalizeWhitespace(text: String): String = text.replace(Regex("\\s+"), " ").trim()

    private data class DelegationCandidate(
        val subAgent: Agent,
        val taskSummary: String,
        val taskPrompt: String,
    )

    private companion object {
        private const val TAG = "AgentGroupChatVM"
        private const val STOP_TIMEOUT_MS = 5_000L
        private const val IMAGE_ONLY_PLACEHOLDER = "📷 Image"
        private const val DEFAULT_IMAGE_PROMPT = "Describe the attached image."
    }
}
