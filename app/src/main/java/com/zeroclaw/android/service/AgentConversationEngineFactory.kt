/*
 * Copyright 2026 Zero-Assist Community
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 */

package com.zeroclaw.android.service

import com.zeroclaw.android.ZeroClawApplication
import com.zeroclaw.android.data.repository.ApiKeyRepository

/**
 * Factory for [AgentConversationEngine] instances.
 *
 * Chat screens keep one long-lived engine instance so conversation history
 * persists for the user. Background routines build a fresh, isolated engine
 * per execution so routine prompts never leak into the user's chat history.
 */
object AgentConversationEngineFactory {
    /**
     * Creates an engine wired to the application's repositories and bridges.
     *
     * @param app Application instance owning the shared dependencies.
     */
    fun create(app: ZeroClawApplication): AgentConversationEngine =
        create(
            apiKeyRepository = app.apiKeyRepository,
            toolCatalogBridge = app.toolsBridge,
            channelStatusBridge = RepositoryChannelStatusBridge(app.channelConfigRepository),
            onDeviceEngine = app.liteRtInferenceEngine,
            offlineMemoryContextProvider =
                SettingsBackedOfflineMemoryContextProvider(
                    settingsRepository = app.settingsRepository,
                    memoryBridge = app.memoryBridge,
                ),
        )

    /**
     * Creates an engine from explicit dependencies.
     *
     * @param apiKeyRepository Repository used to resolve provider credentials.
     * @param toolCatalogBridge Tool catalog bridge exposed to sessions.
     * @param channelStatusBridge Channel status bridge exposed to sessions.
     * @param onDeviceEngine Optional on-device inference engine.
     * @param offlineMemoryContextProvider Provider of offline memory context.
     */
    fun create(
        apiKeyRepository: ApiKeyRepository,
        toolCatalogBridge: ToolCatalogBridge = ToolsBridge(),
        channelStatusBridge: ChannelStatusBridge = EmptyChannelStatusBridge,
        onDeviceEngine: LocalInferenceEngine? = null,
        offlineMemoryContextProvider: OfflineMemoryContextProvider =
            OfflineMemoryContextProvider { null },
    ): AgentConversationEngine =
        AgentConversationEngine(
            apiKeyRepository = apiKeyRepository,
            toolCatalogBridge = toolCatalogBridge,
            channelStatusBridge = channelStatusBridge,
            onDeviceEngine = onDeviceEngine,
            offlineMemoryContextProvider = offlineMemoryContextProvider,
        )
}
