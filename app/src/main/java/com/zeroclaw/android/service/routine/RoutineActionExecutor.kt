/*
 * Copyright 2026 Zero-Assist Community
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 */

package com.zeroclaw.android.service.routine

import com.zeroclaw.android.model.Agent
import com.zeroclaw.android.routine.Routine
import com.zeroclaw.android.routine.RoutineAction
import com.zeroclaw.android.routine.RoutineAgentResolver
import com.zeroclaw.android.routine.RoutineTemplateRenderer
import com.zeroclaw.android.routine.RoutineTriggerSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeout

/**
 * Input passed to a [RoutineActionExecutor].
 *
 * @property routine Routine being executed.
 * @property source Trigger source that requested the run.
 * @property payload Trigger metadata available to prompt templates.
 */
data class RoutineActionContext(
    val routine: Routine,
    val source: RoutineTriggerSource,
    val payload: Map<String, String> = emptyMap(),
)

/** Outcome of executing a routine action. */
sealed interface RoutineActionResult {
    /** Action completed and produced [output]. */
    data class Success(val output: String) : RoutineActionResult

    /** Action failed with a user-readable [message]. */
    data class Failure(val message: String) : RoutineActionResult
}

/** Executes the configured action of a routine. */
fun interface RoutineActionExecutor {
    /**
     * Executes [context] and returns a success or failure result.
     */
    suspend fun execute(context: RoutineActionContext): RoutineActionResult
}

/** Raised for expected routine agent/prompt failures with user-readable messages. */
class RoutineActionException(
    message: String,
    cause: Throwable? = null,
) : Exception(message, cause)

/** Invokes an agent prompt and returns the final response text. */
fun interface RoutinePromptInvoker {
    /**
     * Sends [prompt] to [agent] and returns its final response.
     *
     * @param timeoutMs Maximum time to wait for a response.
     */
    suspend fun invoke(
        agent: com.zeroclaw.android.model.Agent,
        prompt: String,
        timeoutMs: Long,
    ): String
}

/**
 * Default [RoutinePromptInvoker] backed by an isolated [AgentConversationEngine].
 *
 * A fresh engine is requested for each invocation and its history is cleared
 * before and after use so routine prompts never pollute user chat history.
 * The application constructs the engine through
 * [com.zeroclaw.android.service.AgentConversationEngineFactory].
 *
 * @param engineProvider Creates the isolated engine for one invocation.
 * @param defaultTimeoutMs Fallback timeout when callers do not override.
 */
class AgentConversationPromptInvoker(
    private val engineProvider: () -> com.zeroclaw.android.service.AgentConversationEngine,
    private val defaultTimeoutMs: Long = DEFAULT_TIMEOUT_MS,
) : RoutinePromptInvoker {
    override suspend fun invoke(
        agent: com.zeroclaw.android.model.Agent,
        prompt: String,
        timeoutMs: Long,
    ): String {
        val engine = engineProvider()
        engine.clearHistory(agent.id)
        try {
            val outcome = CompletableDeferred<String>()
            try {
                withTimeout((if (timeoutMs > 0) timeoutMs else defaultTimeoutMs).coerceAtLeast(1L)) {
                    RoutineChatScope.withScope(RoutineChatScope.BACKGROUND_SCOPE) {
                        engine.sendMessage(
                            agent = agent,
                            userMessage = prompt,
                            onChunk = {},
                            onComplete = { text -> outcome.complete(text) },
                            onError = { message ->
                                outcome.completeExceptionally(RoutineActionException(message))
                            },
                        )
                    }
                    if (!outcome.isCompleted) {
                        outcome.completeExceptionally(
                            RoutineActionException("Agent returned no response."),
                        )
                    }
                }
            } catch (error: TimeoutCancellationException) {
                val seconds = (timeoutMs.coerceAtLeast(1L)) / MILLIS_PER_SECOND
                throw RoutineActionException(
                    "Agent timed out after ${seconds}s",
                    error,
                )
            }
            return outcome.await()
        } finally {
            engine.clearHistory(agent.id)
        }
    }

    companion object {
        /** Default maximum wait for a routine agent response. */
        const val DEFAULT_TIMEOUT_MS = 120_000L

        private const val MILLIS_PER_SECOND = 1_000L
    }
}

/**
 * Executes `AgentPrompt` routines against the selected or master agent.
 *
 * Resolves the agent, verifies credentials, renders template placeholders,
 * appends the concise-notification guardrail, and invokes the model.
 *
 * @param agentRepository Repository used to resolve the target agent.
 * @param apiKeyRepository Repository used to verify provider credentials.
 * @param promptInvoker Invoker that performs the model call.
 * @param credentialChecker Readiness check for the resolved provider.
 * @param clock Wall-clock source for template variables.
 * @param zoneProvider Timezone for `{{date}}` and `{{time}}`.
 * @param timeoutMs Maximum time allowed for the agent response.
 */
@Suppress("TooManyFunctions")
class RoutineAgentExecutor(
    private val agentRepository: com.zeroclaw.android.data.repository.AgentRepository,
    private val apiKeyRepository: com.zeroclaw.android.data.repository.ApiKeyRepository,
    private val promptInvoker: RoutinePromptInvoker,
    private val clock: () -> Long = { System.currentTimeMillis() },
    private val zoneProvider: () -> java.time.ZoneId = { java.time.ZoneId.systemDefault() },
    private val timeoutMs: Long = AgentConversationPromptInvoker.DEFAULT_TIMEOUT_MS,
) : RoutineActionExecutor {
    @Suppress("TooGenericExceptionCaught")
    override suspend fun execute(context: RoutineActionContext): RoutineActionResult {
        val action =
            context.routine.action as? RoutineAction.AgentPrompt
                ?: return RoutineActionResult.Failure(UNSUPPORTED_ACTION_MESSAGE)
        val agent =
            when (val resolution = resolveAgent(action.agentId)) {
                is AgentResolution.Ready -> resolution.agent
                is AgentResolution.Failed -> return RoutineActionResult.Failure(resolution.message)
            }
        if (!RoutineCredentialChecker.check(apiKeyRepository, agent.provider)) {
            return RoutineActionResult.Failure(
                "No credentials configured for provider ${agent.provider} (agent ${agent.name}).",
            )
        }
        val prompt = buildPrompt(context, action.promptTemplate)
        return try {
            val output = promptInvoker.invoke(agent, prompt, timeoutMs).trim()
            if (output.isEmpty()) {
                RoutineActionResult.Failure("Agent returned an empty response.")
            } else {
                RoutineActionResult.Success(output)
            }
        } catch (error: CancellationException) {
            throw error
        } catch (error: RoutineActionException) {
            RoutineActionResult.Failure(error.message ?: "Routine agent failed")
        } catch (error: Exception) {
            RoutineActionResult.Failure(error.message ?: "Routine agent failed")
        }
    }

    private suspend fun resolveAgent(agentId: String?): AgentResolution {
        if (agentId == null) {
            val agents = agentRepository.agents.first()
            val resolved = RoutineAgentResolver.resolveDefaultAgent(agents)
            if (resolved != null) return AgentResolution.Ready(resolved)
            val master = agentRepository.masterAgent.first()
            if (master != null) {
                return AgentResolution.Failed("Master agent '${master.name}' is disabled and no other agent is available.")
            }
            return AgentResolution.Failed("No enabled agent is available.")
        }
        val agent =
            agentRepository.getById(agentId)
                ?: return AgentResolution.Failed("Selected agent no longer exists.")
        if (!agent.isEnabled) {
            return AgentResolution.Failed("Selected agent '${agent.name}' is disabled.")
        }
        return AgentResolution.Ready(agent)
    }

    private fun buildPrompt(
        context: RoutineActionContext,
        promptTemplate: String,
    ): String {
        val now = java.time.Instant.ofEpochMilli(clock()).atZone(zoneProvider())
        val values =
            buildMap {
                putAll(context.payload)
                put("date", java.time.format.DateTimeFormatter.ISO_LOCAL_DATE.format(now))
                put(
                    "time",
                    java.time.format.DateTimeFormatter
                        .ofPattern("HH:mm", java.util.Locale.US)
                        .format(now),
                )
                put("trigger.type", context.source.name)
                put("trigger.source", context.source.name)
                put("trigger.package", context.payload["package"].orEmpty())
                put("trigger.title", context.payload["title"].orEmpty())
                put("trigger.text", context.payload["text"].orEmpty())
                put("notifications", context.payload["notifications"].orEmpty())
                put("routine.name", context.routine.name)
            }
        val rendered = RoutineTemplateRenderer.render(promptTemplate, values).trim()
        return "$rendered\n\n$CONCISE_GUARDRAIL"
    }

    private sealed interface AgentResolution {
        data class Ready(val agent: com.zeroclaw.android.model.Agent) : AgentResolution

        data class Failed(val message: String) : AgentResolution
    }

    companion object {
        /** Guardrail appended to every routine prompt. */
        const val CONCISE_GUARDRAIL = "Be concise. Your response will be shown as a notification."

        private const val UNSUPPORTED_ACTION_MESSAGE = "Unsupported routine action"
    }
}

/** Checks whether a provider has the credentials required to run a routine. */
object RoutineCredentialChecker {
    /**
     * Returns true when [provider] is configured in [apiKeyRepository].
     */
    suspend fun check(
        apiKeyRepository: com.zeroclaw.android.data.repository.ApiKeyRepository,
        provider: String,
    ): Boolean {
        val info =
            com.zeroclaw.android.data.ProviderRegistry.findById(provider) ?: return false
        val key = apiKeyRepository.getByProvider(provider)
        return isConfigured(info.authType, key, info.defaultBaseUrl)
    }

    /**
     * Returns true when [provider] has a matching credential in [keys].
     *
     * Matches provider aliases the same way repositories do so UI preflight
     * checks stay consistent with runtime resolution.
     */
    fun isConfigured(
        provider: String,
        keys: List<com.zeroclaw.android.model.ApiKey>,
    ): Boolean {
        val info =
            com.zeroclaw.android.data.ProviderRegistry.findById(provider) ?: return false
        return isConfigured(info.authType, findMatchingKey(provider, keys), info.defaultBaseUrl)
    }

    private fun findMatchingKey(
        provider: String,
        keys: List<com.zeroclaw.android.model.ApiKey>,
    ): com.zeroclaw.android.model.ApiKey? {
        val resolved = com.zeroclaw.android.data.ProviderRegistry.findById(provider)
        val targetId = resolved?.id ?: provider.lowercase()
        val targetAliases =
            resolved?.aliases.orEmpty().map { it.lowercase() }.toSet() + targetId
        return keys.firstOrNull { key ->
            val keyResolved = com.zeroclaw.android.data.ProviderRegistry.findById(key.provider)
            val keyId = keyResolved?.id ?: key.provider.lowercase()
            keyId in targetAliases
        }
    }

    /**
     * Pure credential readiness check based on provider auth type and key record.
     */
    fun isConfigured(
        authType: com.zeroclaw.android.model.ProviderAuthType,
        key: com.zeroclaw.android.model.ApiKey?,
        defaultBaseUrl: String = "",
    ): Boolean =
        when (authType) {
            com.zeroclaw.android.model.ProviderAuthType.API_KEY_ONLY,
            com.zeroclaw.android.model.ProviderAuthType.API_KEY_OR_OAUTH,
            -> !key?.key.isNullOrBlank()

            com.zeroclaw.android.model.ProviderAuthType.URL_ONLY,
            com.zeroclaw.android.model.ProviderAuthType.URL_AND_OPTIONAL_KEY,
            -> !key?.baseUrl.isNullOrBlank() || defaultBaseUrl.isNotBlank()

            com.zeroclaw.android.model.ProviderAuthType.NONE,
            com.zeroclaw.android.model.ProviderAuthType.ON_DEVICE,
            -> true
        }
}
