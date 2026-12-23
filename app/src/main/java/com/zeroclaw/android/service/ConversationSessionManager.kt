/*
 * Copyright 2026 Zero-Assist Community
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 */

package com.zeroclaw.android.service

import android.util.Log
import androidx.room.withTransaction
import com.zeroclaw.android.data.local.ZeroClawDatabase
import com.zeroclaw.android.data.local.entity.AgentChatMessageEntity
import com.zeroclaw.android.data.local.entity.AgentFamilyEntity
import com.zeroclaw.android.data.local.entity.ConversationEntity
import com.zeroclaw.android.data.local.mapper.toModel
import com.zeroclaw.android.data.local.mapper.toModels
import com.zeroclaw.android.data.local.mapper.toEntity
import com.zeroclaw.android.data.repository.ActiveConversationSessionRepository
import com.zeroclaw.android.data.repository.AgentRepository
import com.zeroclaw.android.data.repository.WorkspaceRepository
import com.zeroclaw.android.data.repository.buildConversationPreview
import com.zeroclaw.android.model.Agent
import com.zeroclaw.android.model.AgentChatMessage
import com.zeroclaw.android.model.AgentMessageType
import com.zeroclaw.android.model.AgentRole
import com.zeroclaw.ffi.FfiException
import java.util.Collections
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

private const val ACTIVE_FAMILY_SENTINEL = "Active"
private const val DEFAULT_WORKSPACE_NAME = "Default Workspace"
private const val DEFAULT_CONVERSATION_NAME = "Agent Group Chat"
private const val DEFAULT_AGENT_NAME = "Master"
private const val TITLE_MESSAGE_LIMIT = 3
private const val TITLE_SOURCE_MAX_CHARS = 160
private const val TITLE_MAX_CHARS = 48
private const val TITLE_PROMPT =
    "Summarize this conversation in 4 words or less. Reply with only the title text."

/**
 * Owns persisted agent-chat sessions, metadata finalization, and title generation.
 */
class ConversationSessionManager(
    private val database: ZeroClawDatabase,
    private val workspaceRepository: WorkspaceRepository,
    private val agentRepository: AgentRepository,
    private val activeConversationSessionRepository: ActiveConversationSessionRepository,
    private val daemonBridge: DaemonServiceBridge,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) {
    private val messageDao = database.agentChatMessageDao()
    private val familyDao = database.agentFamilyDao()
    private val conversationDao = database.conversationDao()
    private val titleJobs = Collections.synchronizedSet(mutableSetOf<String>())
    private val sessionMutex = Mutex()

    /** Runs metadata finalization for chats the user just left without blocking the switch. */
    private val finalizationScope = CoroutineScope(SupervisorJob() + ioDispatcher)

    /**
     * Resolves the requested family ID into a concrete conversation and marks it active.
     */
    suspend fun resolveRequestedFamilyId(requestedFamilyId: String): String =
        sessionMutex.withLock {
            resolveRequestedFamilyIdLocked(requestedFamilyId)
        }

    /**
     * Resolves the persisted active conversation, or creates one when none exists.
     */
    suspend fun ensureActiveConversation(): String = resolveRequestedFamilyId(ACTIVE_FAMILY_SENTINEL)

    /**
     * Ensures [requestedFamilyId] exists and marks it as the active conversation.
     */
    suspend fun switchToConversation(requestedFamilyId: String): String {
        if (requestedFamilyId.isBlank() || requestedFamilyId == ACTIVE_FAMILY_SENTINEL) {
            return ensureActiveConversation()
        }
        return resolveRequestedFamilyId(requestedFamilyId)
    }

    private suspend fun resolveRequestedFamilyIdLocked(requestedFamilyId: String): String {
        if (requestedFamilyId == ACTIVE_FAMILY_SENTINEL) {
            val activeFamilyId = activeConversationSessionRepository.activeFamilyId.first()
            if (!activeFamilyId.isNullOrBlank()) {
                ensureConversationSessionLocked(activeFamilyId, markActive = false)
                return activeFamilyId
            }
            return createNewSessionLocked()
        }

        ensureConversationSessionLocked(requestedFamilyId, markActive = false)
        activeConversationSessionRepository.setActiveFamilyId(requestedFamilyId)
        return requestedFamilyId
    }

    /**
     * Creates and activates a brand-new persisted session.
     */
    suspend fun createNewSession(): String = sessionMutex.withLock { createNewSessionLocked() }

    private suspend fun createNewSessionLocked(): String {
        val familyId = UUID.randomUUID().toString()
        seedConversationSession(familyId)
        activeConversationSessionRepository.setActiveFamilyId(familyId)
        return familyId
    }

    /**
     * Creates and activates a fresh session, then finalizes the previous chat in the background.
     *
     * The new session is activated before finalization so the New Chat action
     * returns immediately even when the previous chat is still mid-turn or its
     * title generation requires a model call.
     */
    suspend fun startNewSession(currentFamilyId: String?): String {
        val nextFamilyId = createNewSession()
        if (!currentFamilyId.isNullOrBlank() && currentFamilyId != nextFamilyId) {
            finalizationScope.launch {
                try {
                    finalizeConversation(
                        familyId = currentFamilyId,
                        reason = "new_chat",
                        clearActiveMarker = false,
                    )
                } catch (error: CancellationException) {
                    throw error
                } catch (@Suppress("TooGenericExceptionCaught") error: Exception) {
                    Log.w(TAG, "Failed to finalize conversation $currentFamilyId", error)
                }
            }
        }
        return nextFamilyId
    }

    /**
     * Finalizes the currently active conversation without changing the active marker by default.
     */
    suspend fun finalizeActiveConversation(
        reason: String,
        clearActiveMarker: Boolean = false,
    ) {
        val activeFamilyId = activeConversationSessionRepository.activeFamilyId.first() ?: return
        finalizeConversation(
            familyId = activeFamilyId,
            reason = reason,
            clearActiveMarker = clearActiveMarker,
        )
    }

    /**
     * Archives any stale active session that survived a previous process death.
     */
    suspend fun archiveRecoveredSessionIfNeeded() {
        val recoveredFamilyId = activeConversationSessionRepository.activeFamilyId.first() ?: return
        finalizeConversation(
            familyId = recoveredFamilyId,
            reason = "cold_launch_recovery",
            clearActiveMarker = true,
        )
    }

    /**
     * Observe all persisted messages for one family.
     */
    fun observeMessagesForFamily(familyId: String): Flow<List<AgentChatMessage>> =
        messageDao.observeMessagesForFamily(familyId).map { entities -> entities.toModels() }

    /**
     * Get the current message snapshot for one family.
     */
    suspend fun getMessagesForFamily(familyId: String): List<AgentChatMessage> =
        withContext(ioDispatcher) {
            messageDao.getMessagesForFamily(familyId).toModels()
        }

    /**
     * Get one persisted chat message by identifier, or null when it does not exist.
     */
    suspend fun getMessageById(messageId: String): AgentChatMessage? =
        withContext(ioDispatcher) {
            messageDao.getMessageById(messageId)?.toModel()
        }

    /**
     * Returns the best available display label for a conversation: its generated
     * title when present, otherwise its preview text.
     */
    suspend fun getConversationDisplayTitle(familyId: String): String? =
        withContext(ioDispatcher) {
            conversationDao.getConversation(familyId)?.let { conversation ->
                conversation.title?.takeIf { it.isNotBlank() }
                    ?: conversation.preview.takeIf { it.isNotBlank() }
            }
        }

    /**
     * Persist one message and refresh the conversation metadata.
     */
    suspend fun persistMessage(
        familyId: String,
        message: AgentChatMessage,
    ) {
        ensureConversationSession(familyId, markActive = false)
        withContext(ioDispatcher) {
            database.withTransaction {
                messageDao.insert(message.toEntity(familyId))
                syncConversationMetadataLocked(familyId)
            }
        }
    }

    /**
     * Persist multiple messages and refresh the conversation metadata once.
     */
    suspend fun persistMessages(
        familyId: String,
        messages: List<AgentChatMessage>,
    ) {
        if (messages.isEmpty()) return
        ensureConversationSession(familyId, markActive = false)
        withContext(ioDispatcher) {
            database.withTransaction {
                messageDao.insertAll(messages.map { message -> message.toEntity(familyId) })
                syncConversationMetadataLocked(familyId)
            }
        }
    }

    /**
     * Update one message via the persisted copy in Room.
     */
    suspend fun updateMessage(
        familyId: String,
        messageId: String,
        update: (AgentChatMessage) -> AgentChatMessage,
    ) {
        ensureConversationSession(familyId, markActive = false)
        withContext(ioDispatcher) {
            val existingEntity = messageDao.getMessageById(messageId) ?: return@withContext
            database.withTransaction {
                messageDao.insert(update(existingEntity.toModel()).toEntity(familyId))
                syncConversationMetadataLocked(familyId)
            }
        }
    }

    /**
     * Fast-path persistence for streaming message text.
     *
     * Writes only the content column in one transaction, so streaming tokens do
     * not trigger a full conversation read plus metadata upsert on every chunk.
     * Metadata is synced once when the stream completes through [updateMessage].
     *
     * @param updates Message id to latest accumulated content.
     */
    suspend fun updateStreamingMessageContents(updates: Map<String, String>) {
        if (updates.isEmpty()) return
        withContext(ioDispatcher) {
            database.withTransaction {
                for ((messageId, content) in updates) {
                    messageDao.updateStreamingContent(
                        messageId = messageId,
                        content = content,
                    )
                }
            }
        }
    }

    /**
     * Ensures a conversation metadata row exists for a terminal chat and
     * refreshes its preview and last-activity timestamp.
     *
     * The active family marker is left untouched unless [markActive] is true so
     * background terminal turns cannot hijack the conversation the user is viewing.
     */
    suspend fun syncTerminalConversationActivity(
        conversationId: String,
        previewText: String,
        lastMessageAt: Long = System.currentTimeMillis(),
        markActive: Boolean = false,
    ) {
        sessionMutex.withLock {
            val existing = withContext(ioDispatcher) { conversationDao.getConversation(conversationId) }
            if (existing == null) {
                seedConversationSession(conversationId)
            }
        }
        withContext(ioDispatcher) {
            database.withTransaction {
                val current = conversationDao.getConversation(conversationId) ?: return@withTransaction
                val cleanPreview = previewText.trim()
                val preview =
                    when {
                        current.preview.isNotBlank() -> current.preview
                        cleanPreview.isNotBlank() -> buildConversationPreview(cleanPreview)
                        else -> current.preview
                    }
                conversationDao.upsert(
                    current.copy(
                        preview = preview,
                        lastMessageAt = maxOf(current.lastMessageAt, lastMessageAt),
                    ),
                )
            }
        }
        if (markActive) {
            activeConversationSessionRepository.setActiveFamilyId(conversationId)
        }
    }

    /**
     * Delete all messages for one family.
     */
    suspend fun clearMessages(familyId: String) {
        withContext(ioDispatcher) {
            database.withTransaction {
                messageDao.deleteAllForFamily(familyId)
                syncConversationMetadataLocked(familyId)
            }
        }
    }

    /**
     * Rebuilds the conversation engine's per-agent histories from persisted chat messages.
     *
     * This is an approximation because only visible chat messages are stored.
     */
    fun rebuildConversationEngineHistories(
        conversationEngine: AgentConversationEngine,
        agents: List<Agent>,
        messages: List<AgentChatMessage>,
        familyId: String? = null,
    ) {
        val historiesByAgent = linkedMapOf<String, MutableList<ConversationMessage>>()
        val agentsById = agents.associateBy { agent -> agent.id }

        agents.forEach { agent ->
            historiesByAgent[agent.id] = mutableListOf()
        }

        for (message in messages) {
            when {
                message.messageType == AgentMessageType.SYSTEM_EVENT ||
                    message.messageType == AgentMessageType.ON_DEVICE_RESULT -> Unit
                message.senderId == USER_ID -> {
                    val targetAgentId = message.targetAgentId ?: continue
                    historiesByAgent.getOrPut(targetAgentId) { mutableListOf() }
                        .add(ConversationMessage(role = "user", content = message.content))
                }

                message.messageType == AgentMessageType.TASK_ASSIGNMENT && message.targetAgentId != null -> {
                    historiesByAgent.getOrPut(message.targetAgentId) { mutableListOf() }
                        .add(ConversationMessage(role = "user", content = message.content))
                }

                message.senderId != SYSTEM_ID -> {
                    historiesByAgent.getOrPut(message.senderId) { mutableListOf() }
                        .add(ConversationMessage(role = "assistant", content = message.content))
                }
            }
        }

        agents.forEach { agent ->
            if (familyId == null) {
                conversationEngine.replaceHistory(
                    agent = agent,
                    messages = historiesByAgent[agent.id].orEmpty(),
                )
            } else {
                conversationEngine.replaceHistory(
                    agent = agent,
                    messages = historiesByAgent[agent.id].orEmpty(),
                    conversationId = familyId,
                )
            }
        }
        historiesByAgent.keys
            .filter { agentId -> agentId !in agentsById }
            .forEach { agentId ->
                if (familyId == null) {
                    conversationEngine.clearHistory(agentId)
                } else {
                    conversationEngine.clearHistory(agentId, conversationId = familyId)
                }
            }
    }

    private suspend fun finalizeConversation(
        familyId: String,
        reason: String,
        clearActiveMarker: Boolean,
    ) {
        val metadata =
            sessionMutex.withLock {
                ensureConversationSessionLocked(familyId, markActive = false)
                val synced =
                    withContext(ioDispatcher) {
                        database.withTransaction {
                            syncConversationMetadataLocked(familyId)
                        }
                        conversationDao.getConversation(familyId)
                    }
                if (clearActiveMarker) {
                    val activeFamilyId = activeConversationSessionRepository.activeFamilyId.first()
                    if (activeFamilyId == familyId) {
                        activeConversationSessionRepository.clearActiveFamilyId()
                    }
                }
                synced
            } ?: return

        maybeGenerateTitle(metadata, reason)
    }

    private suspend fun ensureConversationSession(
        familyId: String,
        markActive: Boolean = true,
    ) {
        sessionMutex.withLock {
            ensureConversationSessionLocked(familyId, markActive)
        }
    }

    private suspend fun ensureConversationSessionLocked(
        familyId: String,
        markActive: Boolean,
    ) {
        val existingConversation = withContext(ioDispatcher) {
            conversationDao.getConversation(familyId)
        }
        if (existingConversation != null) {
            if (markActive) {
                activeConversationSessionRepository.setActiveFamilyId(familyId)
            }
            return
        }
        seedConversationSession(familyId)
        if (markActive) {
            activeConversationSessionRepository.setActiveFamilyId(familyId)
        }
    }

    private suspend fun seedConversationSession(familyId: String) {
        val now = System.currentTimeMillis()
        val workspaceName = workspaceRepository.activeWorkspace.first()?.name ?: DEFAULT_WORKSPACE_NAME
        val activeAgents = agentRepository.activeAgentsByPriority.first()
        val familyEntity =
            AgentFamilyEntity(
                id = familyId,
                name = DEFAULT_CONVERSATION_NAME,
                agentIdsJson = Json.encodeToString(activeAgents.map(Agent::id)),
                createdAt = now,
                lastMessageTime = now,
            )
        val conversationEntity =
            ConversationEntity(
                id = familyId,
                workspaceName = workspaceName,
                primaryAgentName = derivePrimaryAgentName(activeAgents),
                preview = "",
                title = null,
                isTitlePending = true,
                createdAt = now,
                lastMessageAt = now,
            )

        withContext(ioDispatcher) {
            database.withTransaction {
                familyDao.insert(familyEntity)
                conversationDao.upsert(conversationEntity)
            }
        }
    }

    private suspend fun syncConversationMetadataLocked(familyId: String): ConversationEntity {
        val existingConversation = conversationDao.getConversation(familyId)
        val messages = messageDao.getMessagesForFamily(familyId)
        val now = System.currentTimeMillis()
        val resolvedWorkspaceName =
            existingConversation?.workspaceName
                ?: workspaceRepository.activeWorkspace.first()?.name
                ?: DEFAULT_WORKSPACE_NAME
        val preview = derivePreview(existingConversation?.preview.orEmpty(), messages)
        val primaryAgentName = derivePrimaryAgentName(existingConversation, messages)
        val lastMessageAt = messages.lastOrNull()?.timestamp ?: existingConversation?.lastMessageAt ?: now
        val createdAt = existingConversation?.createdAt ?: messages.firstOrNull()?.timestamp ?: now
        val conversationEntity =
            ConversationEntity(
                id = familyId,
                workspaceName = resolvedWorkspaceName,
                primaryAgentName = primaryAgentName,
                preview = preview,
                title = existingConversation?.title,
                isTitlePending = existingConversation?.isTitlePending ?: true,
                createdAt = createdAt,
                lastMessageAt = lastMessageAt,
            )
        conversationDao.upsert(conversationEntity)
        familyDao.insert(
            AgentFamilyEntity(
                id = familyId,
                name = DEFAULT_CONVERSATION_NAME,
                agentIdsJson = existingFamilyAgentIdsJson(messages),
                createdAt = createdAt,
                lastMessageTime = lastMessageAt,
            ),
        )
        return conversationEntity
    }

    private fun derivePreview(
        existingPreview: String,
        messages: List<AgentChatMessageEntity>,
    ): String {
        val firstVisibleMessage =
            messages.firstOrNull { message ->
                message.messageTypeEnum != AgentMessageType.SYSTEM_EVENT.name &&
                    message.content.isNotBlank()
            }?.content

        return when {
            !firstVisibleMessage.isNullOrBlank() -> buildConversationPreview(firstVisibleMessage)
            existingPreview.isNotBlank() -> existingPreview
            else -> ""
        }
    }

    private fun derivePrimaryAgentName(
        existingConversation: ConversationEntity?,
        messages: List<AgentChatMessageEntity>,
    ): String =
        messages.firstOrNull { message ->
            message.senderId != USER_ID &&
                message.senderId != SYSTEM_ID &&
                message.messageTypeEnum != AgentMessageType.ON_DEVICE_RESULT.name
        }?.senderName
            ?: existingConversation?.primaryAgentName
            ?: DEFAULT_AGENT_NAME

    private fun derivePrimaryAgentName(activeAgents: List<Agent>): String =
        activeAgents.firstOrNull { agent -> agent.isMaster || agent.role == AgentRole.MASTER }?.name
            ?: activeAgents.firstOrNull()?.name
            ?: DEFAULT_AGENT_NAME

    private fun existingFamilyAgentIdsJson(messages: List<AgentChatMessageEntity>): String =
        Json.encodeToString(
            messages
                .asSequence()
                .filter { message ->
                    message.senderId != USER_ID &&
                        message.senderId != SYSTEM_ID &&
                        message.messageTypeEnum != AgentMessageType.ON_DEVICE_RESULT.name
                }
                .map(AgentChatMessageEntity::senderId)
                .distinct()
                .toList(),
        )

    private suspend fun maybeGenerateTitle(
        conversation: ConversationEntity,
        reason: String,
    ) {
        if (!conversation.isTitlePending || !conversation.title.isNullOrBlank()) {
            return
        }
        if (!titleJobs.add(conversation.id)) {
            return
        }

        try {
            val sourceMessages =
                withContext(ioDispatcher) {
                    messageDao
                        .getMessagesForFamily(conversation.id)
                        .filter { entity ->
                            entity.messageTypeEnum != AgentMessageType.SYSTEM_EVENT.name &&
                                entity.content.isNotBlank()
                        }.take(TITLE_MESSAGE_LIMIT)
                }
            val fallbackTitle = fallbackTitleFor(conversation.preview)
            if (sourceMessages.isEmpty() && conversation.preview.isBlank()) {
                return
            }
            val resolvedTitle =
                runCatching {
                    if (sourceMessages.isEmpty()) {
                        fallbackTitle
                    } else {
                        requestGeneratedTitle(sourceMessages)
                    }
                }.getOrElse { error ->
                    if (error !is FfiException) {
                        error
                    }
                    fallbackTitle
                }.ifBlank { fallbackTitle }

            withContext(ioDispatcher) {
                val latestConversation = conversationDao.getConversation(conversation.id) ?: return@withContext
                conversationDao.upsert(
                    latestConversation.copy(
                        title = resolvedTitle,
                        isTitlePending = false,
                    ),
                )
            }
        } finally {
            titleJobs.remove(conversation.id)
        }
    }

    private suspend fun requestGeneratedTitle(messages: List<AgentChatMessageEntity>): String {
        val prompt =
            buildString {
                appendLine(TITLE_PROMPT)
                appendLine()
                messages.forEach { message ->
                    val speaker =
                        when (message.senderId) {
                            USER_ID -> "User"
                            SYSTEM_ID -> "System"
                            else -> message.senderName
                        }
                    appendLine("$speaker: ${message.content.take(TITLE_SOURCE_MAX_CHARS)}")
                }
            }
        return sanitizeTitle(daemonBridge.send(prompt))
    }

    private fun sanitizeTitle(rawTitle: String): String {
        val singleLine = rawTitle.lineSequence().firstOrNull().orEmpty().trim()
        val withoutQuotes = singleLine.trim('"', '\'', '`')
        val collapsed = withoutQuotes.replace(Regex("\\s+"), " ").trim()
        if (collapsed.length <= TITLE_MAX_CHARS) {
            return collapsed
        }
        return collapsed.take(TITLE_MAX_CHARS).trimEnd()
    }

    private fun fallbackTitleFor(preview: String): String {
        val cleanPreview = preview.trim()
        if (cleanPreview.isBlank()) {
            return DEFAULT_CONVERSATION_NAME
        }
        if (cleanPreview.length <= TITLE_MAX_CHARS) {
            return cleanPreview
        }
        return cleanPreview.take(TITLE_MAX_CHARS).trimEnd() + "..."
    }

    private companion object {
        private const val TAG = "ConversationSessionManager"
        private const val USER_ID = "user"
        private const val SYSTEM_ID = "system"
    }
}
