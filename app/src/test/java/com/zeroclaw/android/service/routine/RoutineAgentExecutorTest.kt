/*
 * Copyright 2026 Zero-Assist Community
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 */

package com.zeroclaw.android.service.routine

import com.zeroclaw.android.data.repository.InMemoryApiKeyRepository
import com.zeroclaw.android.model.Agent
import com.zeroclaw.android.model.AgentRole
import com.zeroclaw.android.model.ApiKey
import com.zeroclaw.android.model.ProviderAuthType
import com.zeroclaw.android.routine.Routine
import com.zeroclaw.android.routine.RoutineAction
import com.zeroclaw.android.routine.RoutineConstraints
import com.zeroclaw.android.routine.RoutineTrigger
import com.zeroclaw.android.routine.RoutineTriggerSource
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import java.time.Instant
import java.time.ZoneOffset

@DisplayName("RoutineAgentExecutor")
class RoutineAgentExecutorTest {
    private val now = Instant.parse("2026-01-05T09:07:00Z").toEpochMilli()

    @Test
    @DisplayName("renders template variables and appends concise guardrail")
    fun `renders template and invokes explicit agent`() = runTest {
        val invoker = RecordingInvoker { "Summary" }
        val executor = executor(
            agents = listOf(agent("agent-1"), masterAgent()),
            keys = listOf(ApiKey(id = "key-1", provider = "openai", key = "sk-test")),
            invoker = invoker,
        )
        val routine =
            routine(
                action =
                    RoutineAction.AgentPrompt(
                        agentId = "agent-1",
                        promptTemplate =
                            "At {{date}} {{time}}, {{routine.name}} on {{trigger.type}} " +
                                "for {{trigger.package}} from {{trigger.title}}: {{trigger.text}}",
                    ),
            )

        val result =
            executor.execute(
                RoutineActionContext(
                    routine = routine,
                    source = RoutineTriggerSource.NOTIFICATION,
                    payload = mapOf("package" to "com.whatsapp", "title" to "Alex", "text" to "hi"),
                ),
            )

        assertTrue(result is RoutineActionResult.Success)
        assertEquals("Summary", (result as RoutineActionResult.Success).output)
        assertEquals("agent-1", invoker.agent?.id)
        val prompt = invoker.prompt.orEmpty()
        assertTrue(prompt.contains("At 2026-01-05 09:07, Morning Briefing on NOTIFICATION"))
        assertTrue(prompt.contains("for com.whatsapp from Alex: hi"))
        assertTrue(prompt.contains(RoutineAgentExecutor.CONCISE_GUARDRAIL))
        assertEquals(AgentConversationPromptInvoker.DEFAULT_TIMEOUT_MS, invoker.timeoutMs)
    }

    @Test
    @DisplayName("falls back to master agent when agent id is null")
    fun `uses master agent fallback`() = runTest {
        val invoker = RecordingInvoker { "ok" }
        val executor = executor(
            agents = listOf(agent("agent-1"), masterAgent()),
            keys = listOf(ApiKey(id = "key-1", provider = "openai", key = "sk-test")),
            invoker = invoker,
        )

        val result = executor.execute(
            RoutineActionContext(
                routine = routine(action = RoutineAction.AgentPrompt(promptTemplate = "Hello")),
                source = RoutineTriggerSource.MANUAL,
            ),
        )

        assertTrue(result is RoutineActionResult.Success)
        assertEquals("master", invoker.agent?.id)
    }

    @Test
    @DisplayName("falls back to the best available agent when no master agent exists")
    fun `uses available agent fallback without master`() = runTest {
        val invoker = RecordingInvoker { "ok" }
        val second = agent("agent-2").copy(name = "Zed")
        val executor = executor(
            agents = listOf(agent("agent-1"), second),
            keys = listOf(ApiKey(id = "key-1", provider = "openai", key = "sk-test")),
            invoker = invoker,
        )

        val result = executor.execute(
            RoutineActionContext(
                routine = routine(action = RoutineAction.AgentPrompt(promptTemplate = "Hello")),
                source = RoutineTriggerSource.MANUAL,
            ),
        )

        assertTrue(result is RoutineActionResult.Success)
        assertEquals("agent-1", invoker.agent?.id)
    }

    @Test
    @DisplayName("disabled master falls back to the highest-priority enabled agent")
    fun `disabled master falls back to available agent`() = runTest {
        val invoker = RecordingInvoker { "ok" }
        val disabledMaster = masterAgent().copy(isEnabled = false)
        val priority = agent("agent-2").copy(name = "Priority", priority = 5)
        val executor = executor(
            agents = listOf(agent("agent-1"), priority, disabledMaster),
            keys = listOf(ApiKey(id = "key-1", provider = "openai", key = "sk-test")),
            invoker = invoker,
        )

        val result = executor.execute(
            RoutineActionContext(
                routine = routine(action = RoutineAction.AgentPrompt(promptTemplate = "Hello")),
                source = RoutineTriggerSource.MANUAL,
            ),
        )

        assertTrue(result is RoutineActionResult.Success)
        assertEquals("agent-2", invoker.agent?.id)
    }

    @Test
    @DisplayName("fails readably when no enabled agent is available")
    fun `all agents unavailable fails`() = runTest {
        val invoker = RecordingInvoker { "ok" }
        val disabledMaster = masterAgent().copy(isEnabled = false)
        val executor = executor(
            agents = listOf(agent("agent-1", isEnabled = false), disabledMaster),
            keys = listOf(ApiKey(id = "key-1", provider = "openai", key = "sk-test")),
            invoker = invoker,
        )

        val result = executor.execute(
            RoutineActionContext(
                routine = routine(action = RoutineAction.AgentPrompt(promptTemplate = "Hello")),
                source = RoutineTriggerSource.MANUAL,
            ),
        )

        assertEquals(
            "Master agent 'Master' is disabled and no other agent is available.",
            (result as RoutineActionResult.Failure).message,
        )
        assertEquals(null, invoker.agent)
    }

    @Test
    @DisplayName("fails readably when explicit agent is missing or disabled")
    fun `missing or disabled selected agent fails`() = runTest {
        val invoker = RecordingInvoker { "ok" }
        val keys = listOf(ApiKey(id = "key-1", provider = "openai", key = "sk-test"))
        val missingExecutor = executor(agents = listOf(masterAgent()), keys = keys, invoker = invoker)
        val disabledExecutor = executor(
            agents = listOf(agent("disabled", isEnabled = false).copy(name = "Disabled"), masterAgent()),
            keys = keys,
            invoker = invoker,
        )

        val missing = missingExecutor.execute(
            RoutineActionContext(
                routine = routine(action = RoutineAction.AgentPrompt(agentId = "missing", promptTemplate = "Hi")),
                source = RoutineTriggerSource.MANUAL,
            ),
        )
        val disabled = disabledExecutor.execute(
            RoutineActionContext(
                routine = routine(action = RoutineAction.AgentPrompt(agentId = "disabled", promptTemplate = "Hi")),
                source = RoutineTriggerSource.MANUAL,
            ),
        )

        assertEquals("Selected agent no longer exists.", (missing as RoutineActionResult.Failure).message)
        assertEquals("Selected agent 'Disabled' is disabled.", (disabled as RoutineActionResult.Failure).message)
        assertEquals(null, invoker.agent)
    }

    @Test
    @DisplayName("fails readably when provider credentials are missing")
    fun `missing credentials fails`() = runTest {
        val invoker = RecordingInvoker { "ok" }
        val executor = executor(agents = listOf(agent("agent-1"), masterAgent()), keys = emptyList(), invoker = invoker)

        val result = executor.execute(
            RoutineActionContext(
                routine =
                    routine(
                        action =
                            RoutineAction.AgentPrompt(
                                agentId = "agent-1",
                                promptTemplate = "Hi",
                            ),
                    ),
                source = RoutineTriggerSource.MANUAL,
            ),
        )

        val failure = result as RoutineActionResult.Failure
        assertTrue(failure.message.contains("No credentials configured"))
        assertEquals(null, invoker.agent)
    }

    @Test
    @DisplayName("on-device provider needs no credentials")
    fun `on-device provider passes credential check`() = runTest {
        val invoker = RecordingInvoker { "ok" }
        val onDevice = agent("agent-1").copy(provider = "on-device")
        val executor = executor(agents = listOf(onDevice), keys = emptyList(), invoker = invoker)

        val result = executor.execute(
            RoutineActionContext(
                routine =
                    routine(
                        action =
                            RoutineAction.AgentPrompt(
                                agentId = "agent-1",
                                promptTemplate = "Hi",
                            ),
                    ),
                source = RoutineTriggerSource.MANUAL,
            ),
        )

        assertTrue(result is RoutineActionResult.Success)
        assertEquals("agent-1", invoker.agent?.id)
    }

    @Test
    @DisplayName("maps invoker errors to readable failure")
    fun `invoker error becomes failure`() = runTest {
        val invoker = RecordingInvoker { throw RoutineActionException("No API key configured for Alex.") }
        val executor = executor(
            agents = listOf(agent("agent-1")),
            keys = listOf(ApiKey(id = "key-1", provider = "openai", key = "sk-test")),
            invoker = invoker,
        )

        val result = executor.execute(
            RoutineActionContext(
                routine =
                    routine(
                        action =
                            RoutineAction.AgentPrompt(
                                agentId = "agent-1",
                                promptTemplate = "Hi",
                            ),
                    ),
                source = RoutineTriggerSource.MANUAL,
            ),
        )

        assertEquals("No API key configured for Alex.", (result as RoutineActionResult.Failure).message)
    }

    @Test
    @DisplayName("credential checker respects provider auth types")
    fun `credential checker auth types`() {
        val key = ApiKey(id = "key-1", provider = "openai", key = "sk-test")
        assertTrue(RoutineCredentialChecker.isConfigured(ProviderAuthType.API_KEY_ONLY, key))
        assertTrue(RoutineCredentialChecker.isConfigured(ProviderAuthType.API_KEY_OR_OAUTH, key))
        assertEquals(false, RoutineCredentialChecker.isConfigured(ProviderAuthType.API_KEY_ONLY, null))
        assertTrue(RoutineCredentialChecker.isConfigured(ProviderAuthType.NONE, null))
        assertTrue(RoutineCredentialChecker.isConfigured(ProviderAuthType.ON_DEVICE, null))
        assertTrue(RoutineCredentialChecker.isConfigured(ProviderAuthType.URL_ONLY, null, defaultBaseUrl = "http://localhost"))
        assertEquals(false, RoutineCredentialChecker.isConfigured(ProviderAuthType.URL_ONLY, null, defaultBaseUrl = ""))
        assertTrue(
            RoutineCredentialChecker.isConfigured(
                ProviderAuthType.URL_AND_OPTIONAL_KEY,
                ApiKey(id = "key-2", provider = "custom", key = "", baseUrl = "http://host"),
            ),
        )
    }

    private suspend fun executor(
        agents: List<Agent>,
        keys: List<ApiKey>,
        invoker: RoutinePromptInvoker,
    ): RoutineAgentExecutor {
        val apiKeys = InMemoryApiKeyRepository()
        keys.forEach { key -> apiKeys.save(key) }
        return RoutineAgentExecutor(
            agentRepository = FakeAgentRepository(agents),
            apiKeyRepository = apiKeys,
            promptInvoker = invoker,
            clock = { now },
            zoneProvider = { ZoneOffset.UTC },
        )
    }

    private fun agent(
        id: String,
        isEnabled: Boolean = true,
    ): Agent =
        Agent(
            id = id,
            name = "Alex",
            provider = "openai",
            modelName = "gpt-4o-mini",
            isEnabled = isEnabled,
        )

    private fun masterAgent(): Agent =
        Agent(
            id = "master",
            name = "Master",
            provider = "openai",
            modelName = "gpt-4o-mini",
            role = AgentRole.MASTER,
            isMaster = true,
        )

    private fun routine(
        action: RoutineAction = RoutineAction.AgentPrompt(promptTemplate = "Summarize today"),
    ): Routine =
        Routine(
            id = "routine-1",
            name = "Morning Briefing",
            enabled = true,
            trigger = RoutineTrigger.Time(minuteOfDay = 8 * 60),
            constraints = RoutineConstraints(),
            action = action,
            createdAtEpochMs = 100L,
            updatedAtEpochMs = 200L,
        )

    private class RecordingInvoker(
        private val responder: suspend () -> String,
    ) : RoutinePromptInvoker {
        var agent: Agent? = null
        var prompt: String? = null
        var timeoutMs: Long? = null

        override suspend fun invoke(
            agent: Agent,
            prompt: String,
            timeoutMs: Long,
        ): String {
            this.agent = agent
            this.prompt = prompt
            this.timeoutMs = timeoutMs
            return responder()
        }
    }
}
