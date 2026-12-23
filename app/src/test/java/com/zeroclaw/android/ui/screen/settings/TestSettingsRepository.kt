/*
 * Copyright 2026 ZeroClaw Community
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 */

package com.zeroclaw.android.ui.screen.settings

import com.zeroclaw.android.data.repository.SettingsRepository
import com.zeroclaw.android.model.AppSettings
import com.zeroclaw.android.model.ThemeMode
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update

/**
 * In-memory [SettingsRepository] for unit tests.
 */
internal class TestSettingsRepository : SettingsRepository {
    private val _settings = MutableStateFlow(AppSettings())
    override val settings: Flow<AppSettings> = _settings

    override suspend fun setHost(host: String) = _settings.update { it.copy(host = host) }

    override suspend fun setPort(port: Int) = _settings.update { it.copy(port = port) }

    override suspend fun setAutoStartOnBoot(enabled: Boolean) = _settings.update { it.copy(autoStartOnBoot = enabled) }

    override suspend fun setDefaultProvider(provider: String) = _settings.update { it.copy(defaultProvider = provider) }

    override suspend fun setDefaultModel(model: String) = _settings.update { it.copy(defaultModel = model) }

    override suspend fun setDefaultTemperature(temperature: Float) = _settings.update { it.copy(defaultTemperature = temperature) }

    override suspend fun setCompactContext(enabled: Boolean) = _settings.update { it.copy(compactContext = enabled) }

    override suspend fun setMaxToolIterations(max: Int) = _settings.update { it.copy(maxToolIterations = max) }

    override suspend fun setCostEnabled(enabled: Boolean) = _settings.update { it.copy(costEnabled = enabled) }

    override suspend fun setDailyLimitUsd(limit: Float) = _settings.update { it.copy(dailyLimitUsd = limit) }

    override suspend fun setMonthlyLimitUsd(limit: Float) = _settings.update { it.copy(monthlyLimitUsd = limit) }

    override suspend fun setCostWarnAtPercent(percent: Int) = _settings.update { it.copy(costWarnAtPercent = percent) }

    override suspend fun setProviderRetries(retries: Int) = _settings.update { it.copy(providerRetries = retries) }

    override suspend fun setFallbackProviders(providers: String) = _settings.update { it.copy(fallbackProviders = providers) }

    override suspend fun setFallbackProviderConfigsJson(json: String) = _settings.update { it.copy(fallbackProviderConfigsJson = json) }

    override suspend fun setMemoryBackend(backend: String) = _settings.update { it.copy(memoryBackend = backend) }

    override suspend fun setMemoryAutoSave(enabled: Boolean) = _settings.update { it.copy(memoryAutoSave = enabled) }

    override suspend fun setOfflineModeMemoryEnabled(enabled: Boolean) =
        _settings.update { it.copy(offlineModeMemoryEnabled = enabled) }

    override suspend fun setIdentityJson(json: String) = _settings.update { it.copy(identityJson = json) }

    override suspend fun setAutonomyLevel(level: String) = _settings.update { it.copy(autonomyLevel = level) }

    override suspend fun setWorkspaceOnly(enabled: Boolean) = _settings.update { it.copy(workspaceOnly = enabled) }

    override suspend fun setAllowedCommands(commands: String) = _settings.update { it.copy(allowedCommands = commands) }

    override suspend fun setForbiddenPaths(paths: String) = _settings.update { it.copy(forbiddenPaths = paths) }

    override suspend fun setMaxActionsPerHour(max: Int) = _settings.update { it.copy(maxActionsPerHour = max) }

    override suspend fun setMaxCostPerDayCents(cents: Int) = _settings.update { it.copy(maxCostPerDayCents = cents) }

    override suspend fun setRequireApprovalMediumRisk(required: Boolean) = _settings.update { it.copy(requireApprovalMediumRisk = required) }

    override suspend fun setBlockHighRiskCommands(blocked: Boolean) = _settings.update { it.copy(blockHighRiskCommands = blocked) }

    override suspend fun setTunnelProvider(provider: String) = _settings.update { it.copy(tunnelProvider = provider) }

    override suspend fun setTunnelCloudflareToken(token: String) = _settings.update { it.copy(tunnelCloudflareToken = token) }

    override suspend fun setTunnelTailscaleFunnel(enabled: Boolean) = _settings.update { it.copy(tunnelTailscaleFunnel = enabled) }

    override suspend fun setTunnelTailscaleHostname(hostname: String) = _settings.update { it.copy(tunnelTailscaleHostname = hostname) }

    override suspend fun setTunnelNgrokAuthToken(token: String) = _settings.update { it.copy(tunnelNgrokAuthToken = token) }

    override suspend fun setTunnelNgrokDomain(domain: String) = _settings.update { it.copy(tunnelNgrokDomain = domain) }

    override suspend fun setTunnelCustomCommand(command: String) = _settings.update { it.copy(tunnelCustomCommand = command) }

    override suspend fun setTunnelCustomHealthUrl(url: String) = _settings.update { it.copy(tunnelCustomHealthUrl = url) }

    override suspend fun setTunnelCustomUrlPattern(pattern: String) = _settings.update { it.copy(tunnelCustomUrlPattern = pattern) }

    override suspend fun setGatewayRequirePairing(required: Boolean) = _settings.update { it.copy(gatewayRequirePairing = required) }

    override suspend fun setGatewayAllowPublicBind(allowed: Boolean) = _settings.update { it.copy(gatewayAllowPublicBind = allowed) }

    override suspend fun setGatewayPairedTokens(tokens: String) = _settings.update { it.copy(gatewayPairedTokens = tokens) }

    override suspend fun setGatewayPairRateLimit(limit: Int) = _settings.update { it.copy(gatewayPairRateLimit = limit) }

    override suspend fun setGatewayWebhookRateLimit(limit: Int) = _settings.update { it.copy(gatewayWebhookRateLimit = limit) }

    override suspend fun setGatewayIdempotencyTtl(seconds: Int) = _settings.update { it.copy(gatewayIdempotencyTtl = seconds) }

    override suspend fun setHeartbeatEnabled(enabled: Boolean) = _settings.update { it.copy(heartbeatEnabled = enabled) }

    override suspend fun setHeartbeatIntervalMinutes(minutes: Int) = _settings.update { it.copy(heartbeatIntervalMinutes = minutes) }

    override suspend fun setObservabilityBackend(backend: String) = _settings.update { it.copy(observabilityBackend = backend) }

    override suspend fun setObservabilityOtelEndpoint(endpoint: String) = _settings.update { it.copy(observabilityOtelEndpoint = endpoint) }

    override suspend fun setObservabilityOtelServiceName(name: String) = _settings.update { it.copy(observabilityOtelServiceName = name) }

    override suspend fun setModelRoutesJson(json: String) = _settings.update { it.copy(modelRoutesJson = json) }

    override suspend fun setMemoryHygieneEnabled(enabled: Boolean) = _settings.update { it.copy(memoryHygieneEnabled = enabled) }

    override suspend fun setMemoryArchiveAfterDays(days: Int) = _settings.update { it.copy(memoryArchiveAfterDays = days) }

    override suspend fun setMemoryPurgeAfterDays(days: Int) = _settings.update { it.copy(memoryPurgeAfterDays = days) }

    override suspend fun setMemoryEmbeddingProvider(provider: String) = _settings.update { it.copy(memoryEmbeddingProvider = provider) }

    override suspend fun setMemoryEmbeddingModel(model: String) = _settings.update { it.copy(memoryEmbeddingModel = model) }

    override suspend fun setMemoryVectorWeight(weight: Float) = _settings.update { it.copy(memoryVectorWeight = weight) }

    override suspend fun setMemoryKeywordWeight(weight: Float) = _settings.update { it.copy(memoryKeywordWeight = weight) }

    override suspend fun setComposioEnabled(enabled: Boolean) = _settings.update { it.copy(composioEnabled = enabled) }

    override suspend fun setComposioAccountConnected(connected: Boolean) =
        _settings.update { it.copy(composioEnabled = connected, composioAccountSelected = connected) }

    override suspend fun setComposioApiKey(key: String) = _settings.update { it.copy(composioApiKey = key) }

    override suspend fun setComposioEntityId(entityId: String) = _settings.update { it.copy(composioEntityId = entityId) }

    override suspend fun setBrowserEnabled(enabled: Boolean) = _settings.update { it.copy(browserEnabled = enabled) }

    override suspend fun setBrowserAllowedDomains(domains: String) = _settings.update { it.copy(browserAllowedDomains = domains) }

    override suspend fun setHttpRequestEnabled(enabled: Boolean) = _settings.update { it.copy(httpRequestEnabled = enabled) }

    override suspend fun setHttpRequestAllowedDomains(domains: String) = _settings.update { it.copy(httpRequestAllowedDomains = domains) }

    override suspend fun setWebFetchEnabled(enabled: Boolean) = _settings.update { it.copy(webFetchEnabled = enabled) }

    override suspend fun setWebFetchAllowedDomains(domains: String) = _settings.update { it.copy(webFetchAllowedDomains = domains) }

    override suspend fun setWebFetchBlockedDomains(domains: String) = _settings.update { it.copy(webFetchBlockedDomains = domains) }

    override suspend fun setWebFetchMaxResponseSize(size: Int) = _settings.update { it.copy(webFetchMaxResponseSize = size) }

    override suspend fun setWebFetchTimeoutSecs(secs: Int) = _settings.update { it.copy(webFetchTimeoutSecs = secs) }

    override suspend fun setWebSearchEnabled(enabled: Boolean) = _settings.update { it.copy(webSearchEnabled = enabled) }

    override suspend fun setWebSearchProvider(provider: String) = _settings.update { it.copy(webSearchProvider = provider) }

    override suspend fun setWebSearchBraveApiKey(key: String) = _settings.update { it.copy(webSearchBraveApiKey = key) }

    override suspend fun setWebSearchMaxResults(max: Int) = _settings.update { it.copy(webSearchMaxResults = max) }

    override suspend fun setWebSearchTimeoutSecs(secs: Int) = _settings.update { it.copy(webSearchTimeoutSecs = secs) }

    override suspend fun setSecuritySandboxEnabled(enabled: Boolean?) = _settings.update { it.copy(securitySandboxEnabled = enabled) }

    override suspend fun setSecuritySandboxBackend(backend: String) = _settings.update { it.copy(securitySandboxBackend = backend) }

    override suspend fun setSecuritySandboxFirejailArgs(args: String) = _settings.update { it.copy(securitySandboxFirejailArgs = args) }

    override suspend fun setSecurityResourcesMaxMemoryMb(mb: Int) = _settings.update { it.copy(securityResourcesMaxMemoryMb = mb) }

    override suspend fun setSecurityResourcesMaxCpuTimeSecs(secs: Int) = _settings.update { it.copy(securityResourcesMaxCpuTimeSecs = secs) }

    override suspend fun setSecurityResourcesMaxSubprocesses(max: Int) = _settings.update { it.copy(securityResourcesMaxSubprocesses = max) }

    override suspend fun setSecurityResourcesMemoryMonitoring(enabled: Boolean) = _settings.update { it.copy(securityResourcesMemoryMonitoring = enabled) }

    override suspend fun setSecurityAuditEnabled(enabled: Boolean) = _settings.update { it.copy(securityAuditEnabled = enabled) }

    override suspend fun setSecurityOtpEnabled(enabled: Boolean) = _settings.update { it.copy(securityOtpEnabled = enabled) }

    override suspend fun setSecurityOtpMethod(method: String) = _settings.update { it.copy(securityOtpMethod = method) }

    override suspend fun setSecurityOtpTokenTtlSecs(secs: Int) = _settings.update { it.copy(securityOtpTokenTtlSecs = secs) }

    override suspend fun setSecurityOtpCacheValidSecs(secs: Int) = _settings.update { it.copy(securityOtpCacheValidSecs = secs) }

    override suspend fun setSecurityOtpGatedActions(actions: String) = _settings.update { it.copy(securityOtpGatedActions = actions) }

    override suspend fun setSecurityOtpGatedDomains(domains: String) = _settings.update { it.copy(securityOtpGatedDomains = domains) }

    override suspend fun setSecurityOtpGatedDomainCategories(categories: String) = _settings.update { it.copy(securityOtpGatedDomainCategories = categories) }

    override suspend fun setSecurityEstopEnabled(enabled: Boolean) = _settings.update { it.copy(securityEstopEnabled = enabled) }

    override suspend fun setSecurityEstopRequireOtpToResume(required: Boolean) = _settings.update { it.copy(securityEstopRequireOtpToResume = required) }

    override suspend fun setSecurityWebauthnEnabled(enabled: Boolean) = _settings.update { it.copy(securityWebauthnEnabled = enabled) }

    override suspend fun setSecurityWebauthnRpId(rpId: String) = _settings.update { it.copy(securityWebauthnRpId = rpId) }

    override suspend fun setSecurityWebauthnRpOrigin(rpOrigin: String) = _settings.update { it.copy(securityWebauthnRpOrigin = rpOrigin) }

    override suspend fun setSecurityWebauthnRpName(rpName: String) = _settings.update { it.copy(securityWebauthnRpName = rpName) }

    override suspend fun setMemoryQdrantUrl(url: String) = _settings.update { it.copy(memoryQdrantUrl = url) }

    override suspend fun setMemoryQdrantCollection(collection: String) = _settings.update { it.copy(memoryQdrantCollection = collection) }

    override suspend fun setMemoryQdrantApiKey(key: String) = _settings.update { it.copy(memoryQdrantApiKey = key) }

    override suspend fun setEmbeddingRoutesJson(json: String) = _settings.update { it.copy(embeddingRoutesJson = json) }


    override suspend fun setSkillsOpenSkillsEnabled(enabled: Boolean) = _settings.update { it.copy(skillsOpenSkillsEnabled = enabled) }

    override suspend fun setSkillsOpenSkillsDir(dir: String) = _settings.update { it.copy(skillsOpenSkillsDir = dir) }

    override suspend fun setSkillsPromptInjectionMode(mode: String) = _settings.update { it.copy(skillsPromptInjectionMode = mode) }

    override suspend fun setHttpRequestMaxResponseSize(size: Int) = _settings.update { it.copy(httpRequestMaxResponseSize = size) }

    override suspend fun setHttpRequestTimeoutSecs(secs: Int) = _settings.update { it.copy(httpRequestTimeoutSecs = secs) }

    override suspend fun setProxyEnabled(enabled: Boolean) = _settings.update { it.copy(proxyEnabled = enabled) }

    override suspend fun setProxyHttpProxy(proxy: String) = _settings.update { it.copy(proxyHttpProxy = proxy) }

    override suspend fun setProxyHttpsProxy(proxy: String) = _settings.update { it.copy(proxyHttpsProxy = proxy) }

    override suspend fun setProxyAllProxy(proxy: String) = _settings.update { it.copy(proxyAllProxy = proxy) }

    override suspend fun setProxyNoProxy(noProxy: String) = _settings.update { it.copy(proxyNoProxy = noProxy) }

    override suspend fun setProxyScope(scope: String) = _settings.update { it.copy(proxyScope = scope) }

    override suspend fun setProxyServiceSelectors(selectors: String) = _settings.update { it.copy(proxyServiceSelectors = selectors) }

    override suspend fun setReliabilityBackoffMs(ms: Int) = _settings.update { it.copy(reliabilityBackoffMs = ms) }

    override suspend fun setReliabilityApiKeysJson(json: String) = _settings.update { it.copy(reliabilityApiKeysJson = json) }

    override suspend fun setLockEnabled(enabled: Boolean) = _settings.update { it.copy(lockEnabled = enabled) }

    override suspend fun setLockTimeoutMinutes(minutes: Int) = _settings.update { it.copy(lockTimeoutMinutes = minutes) }

    override suspend fun setPinHash(hash: String) = _settings.update { it.copy(pinHash = hash) }

    override suspend fun setPluginRegistryUrl(url: String) = _settings.update { it.copy(pluginRegistryUrl = url) }

    override suspend fun setPluginSyncEnabled(enabled: Boolean) = _settings.update { it.copy(pluginSyncEnabled = enabled) }

    override suspend fun setPluginSyncIntervalHours(hours: Int) = _settings.update { it.copy(pluginSyncIntervalHours = hours) }

    override suspend fun setLastPluginSyncTimestamp(timestamp: Long) = _settings.update { it.copy(lastPluginSyncTimestamp = timestamp) }

    override suspend fun setStripThinkingTags(enabled: Boolean) = _settings.update { it.copy(stripThinkingTags = enabled) }

    override suspend fun setTerminalAutoDelegateEnabled(enabled: Boolean) =
        _settings.update { it.copy(terminalAutoDelegateEnabled = enabled) }

    override suspend fun setVoiceWakeupRequested(enabled: Boolean) =
        _settings.update { it.copy(voiceWakeupRequested = enabled) }

    override suspend fun setTheme(theme: ThemeMode) = _settings.update { it.copy(theme = theme) }

    override suspend fun setSharedFolderEnabled(enabled: Boolean) = _settings.update { it.copy(sharedFolderEnabled = enabled) }

    override suspend fun setSharedFolderUri(uri: String) = _settings.update { it.copy(sharedFolderUri = uri) }

    override suspend fun setWorkflowFolderEnabled(enabled: Boolean) =
        _settings.update { it.copy(workflowFolderEnabled = enabled) }

    override suspend fun setWorkflowFolderUri(uri: String) =
        _settings.update { it.copy(workflowFolderUri = uri) }


    override val migrationNoticePending: Flow<Boolean> = MutableStateFlow(false)

    override suspend fun clearMigrationNotice() { /* no-op */ }

    override suspend fun setLinuxSandboxEnabled(enabled: Boolean) =
        _settings.update { it.copy(linuxSandboxEnabled = enabled) }

    override suspend fun setLinuxSandboxTimeoutSecs(secs: Int) =
        _settings.update { it.copy(linuxSandboxTimeoutSecs = secs) }

    override suspend fun setGoogleWorkspaceEnabled(enabled: Boolean) =
        _settings.update { it.copy(googleWorkspaceEnabled = enabled) }

    override suspend fun setGoogleWorkspaceAllowedServices(services: String) =
        _settings.update { it.copy(googleWorkspaceAllowedServices = services) }

    override suspend fun setGoogleWorkspaceAuditLog(enabled: Boolean) =
        _settings.update { it.copy(googleWorkspaceAuditLog = enabled) }

    override suspend fun setTermuxEnabled(enabled: Boolean) =
        _settings.update { it.copy(termuxEnabled = enabled) }

    override suspend fun setTermuxPermissionTier(tier: String) =
        _settings.update { it.copy(termuxPermissionTier = tier) }

    override suspend fun setTermuxShowTerminalLog(show: Boolean) =
        _settings.update { it.copy(termuxShowTerminalLog = show) }

    override suspend fun setTermuxPreApprovedPatterns(patterns: String) =
        _settings.update { it.copy(termuxPreApprovedPatterns = patterns) }

    override suspend fun setProotBrowserEnabled(enabled: Boolean) =
        _settings.update { it.copy(prootBrowserEnabled = enabled) }

    override suspend fun setAccountSandboxEnabled(enabled: Boolean) =
        _settings.update { it.copy(accountSandboxEnabled = enabled) }

    override suspend fun setAccountSandboxAllowedDomains(domains: String) =
        _settings.update { it.copy(accountSandboxAllowedDomains = domains) }

    override suspend fun setAccountSandboxMaxActionsPerHour(max: Int) =
        _settings.update { it.copy(accountSandboxMaxActionsPerHour = max) }

    override suspend fun setLinuxDesktopEnabled(enabled: Boolean) =
        _settings.update { it.copy(linuxDesktopEnabled = enabled) }

    override suspend fun setMcpEnabled(enabled: Boolean) =
        _settings.update { it.copy(mcpEnabled = enabled) }

    override suspend fun setMcpDeferredLoading(enabled: Boolean) =
        _settings.update { it.copy(mcpDeferredLoading = enabled) }

    override suspend fun setMcpServersJson(json: String) =
        _settings.update { it.copy(mcpServersJson = json) }

    override suspend fun setProactiveRoutinesEnabled(enabled: Boolean) =
        _settings.update { it.copy(proactiveRoutinesEnabled = enabled) }
}
