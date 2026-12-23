package com.zeroclaw.android.service.devicecontrol

import com.zeroclaw.android.model.ServiceState
import com.zeroclaw.android.service.DaemonServiceBridge
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test

@DisplayName("ModelBackedDeviceControlPlanner")
class ModelBackedDeviceControlPlannerTest {

    private lateinit var bridge: DaemonServiceBridge

    @BeforeEach
    fun setUp() {
        bridge = mockk(relaxed = true)
        every { bridge.serviceState } returns MutableStateFlow(ServiceState.RUNNING)
    }

    private fun request() = PlannerRequest(
        requestId = "test",
        goal = "open settings",
        step = 1,
        maxSteps = 10,
        currentPackage = "com.test",
        screen = "PKG: com.test\nNODES (0 total)",
        previousAction = null,
        previousResult = null,
        failureCount = 0,
    )

    @Test
    @DisplayName("hung LLM call times out at the first-attempt budget with explicit Planner-failed action")
    fun `hung call times out at first attempt budget`() = runTest {
        coEvery { bridge.sendPlannerCompletion(any(), any(), any()) } coAnswers {
            kotlinx.coroutines.awaitCancellation()
        }
        val planner = ModelBackedDeviceControlPlanner(bridge, maxRetries = 1)

        val startVirtualMs = testScheduler.currentTime
        val decision = planner.nextAction(request())
        val elapsedVirtualMs = testScheduler.currentTime - startVirtualMs

        assertTrue(decision.action is DeviceAction.Failed)
        assertTrue(
            (decision.action as DeviceAction.Failed).message.startsWith("Planner failed"),
            "Unexpected message: ${(decision.action as DeviceAction.Failed).message}",
        )
        assertTrue(decision.isComplete, "Failure must terminate the planning loop")
        assertEquals(
            ModelBackedDeviceControlPlanner.FIRST_ATTEMPT_TIMEOUT_MS,
            elapsedVirtualMs,
            "First-attempt timeout must match the provider latency budget",
        )
    }

    @Test
    @DisplayName("timeout retries are bounded: full retry chain completes without parse backoff")
    fun `full retry chain is bounded`() = runTest {
        coEvery { bridge.sendPlannerCompletion(any(), any(), any()) } coAnswers {
            kotlinx.coroutines.awaitCancellation()
        }
        val planner = ModelBackedDeviceControlPlanner(bridge)

        val decision = planner.nextAction(request())
        val elapsedVirtualMs = testScheduler.currentTime

        assertTrue(decision.action is DeviceAction.Failed)
        // Three full provider-latency budgets, zero parse backoff on pure timeouts.
        assertEquals(
            ModelBackedDeviceControlPlanner.FIRST_ATTEMPT_TIMEOUT_MS +
                ModelBackedDeviceControlPlanner.RETRY_TIMEOUT_MS * 2,
            elapsedVirtualMs,
        )
    }

    @Test
    @DisplayName("sends planner system prompt separately and passes per-attempt timeout")
    fun `sends separate system prompt and timeout`() = runTest {
        val systemSlot = slot<String>()
        val promptSlot = slot<String>()
        val timeoutSlot = slot<Long>()
        coEvery {
            bridge.sendPlannerCompletion(capture(systemSlot), capture(promptSlot), capture(timeoutSlot))
        } returns """{"action":{"type":"home"},"reasoning":"go home","is_complete":false}"""

        ModelBackedDeviceControlPlanner(bridge).nextAction(request())

        assertEquals(DeviceControlPrompt.SYSTEM_PROMPT, systemSlot.captured)
        assertTrue(systemSlot.captured.contains("notifications"))
        assertTrue(systemSlot.captured.contains("recents"))
        assertTrue(systemSlot.captured.contains("share_file"))
        assertTrue(systemSlot.captured.contains("Max 4 follow_up_actions"))
        assertFalse(
            promptSlot.captured.contains("═══ DECISION ALGORITHM ═══"),
            "System prompt must not be duplicated in the user prompt",
        )
        assertTrue(promptSlot.captured.contains("GOAL: open settings"))
        assertEquals(
            ModelBackedDeviceControlPlanner.FIRST_ATTEMPT_TIMEOUT_MS,
            timeoutSlot.captured,
        )
    }

    @Test
    @DisplayName("invalid JSON retries with corrective context, then parses valid response")
    fun `parse retry recovers with corrective context`() = runTest {
        val validJson =
            """{"action":{"type":"home"},"reasoning":"go home","is_complete":false}"""
        var callIndex = 0
        val prompts = mutableListOf<String>()
        coEvery { bridge.sendPlannerCompletion(any(), any(), any()) } coAnswers {
            prompts.add(secondArg())
            if (callIndex++ == 0) {
                "this is definitely not json"
            } else {
                validJson
            }
        }

        val planner = ModelBackedDeviceControlPlanner(bridge)
        val decision = planner.nextAction(request())

        assertTrue(decision.action is DeviceAction.Home)
        assertEquals(2, prompts.size, "Expected exactly one corrective retry")
        assertTrue(
            prompts[1].contains("PREVIOUS RESPONSE WAS INVALID"),
            "Retry prompt must carry corrective context",
        )
        coVerify(exactly = 2) { bridge.sendPlannerCompletion(any(), any(), any()) }
    }

    @Test
    @DisplayName("parse failures apply exponential backoff before retrying")
    fun `parse failure applies backoff`() = runTest {
        var callIndex = 0
        coEvery { bridge.sendPlannerCompletion(any(), any(), any()) } coAnswers {
            if (callIndex++ == 0) {
                "not json"
            } else {
                """{"action":{"type":"back"},"reasoning":"b","is_complete":false}"""
            }
        }

        val planner = ModelBackedDeviceControlPlanner(bridge)
        val startVirtualMs = testScheduler.currentTime
        planner.nextAction(request())

        // Attempt 1 → 200ms backoff before the retry.
        assertEquals(200L, testScheduler.currentTime - startVirtualMs)
    }

    @Test
    @DisplayName("parses follow_up_actions and action aliases")
    fun `parses follow ups and aliases`() = runTest {
        coEvery { bridge.sendPlannerCompletion(any(), any(), any()) } returns
            """{
                "action":{"type":"click_text","text":"Search"},
                "reasoning":"focus search",
                "is_complete":false,
                "follow_up_actions":[
                    {"type":"type_text","text":"cats"},
                    {"type":"press_enter"},
                    {"type":"unknown_type"}
                ]
            }"""

        val decision = ModelBackedDeviceControlPlanner(bridge).nextAction(request())

        assertTrue(decision.action is DeviceAction.ClickText)
        assertEquals(2, decision.followUpActions.size)
        assertTrue(decision.followUpActions[0] is DeviceAction.TypeText)
        assertTrue(decision.followUpActions[1] is DeviceAction.PressEnter)
    }

    @Test
    @DisplayName("non-running daemon short-circuits to explicit failed action")
    fun `daemon not running aborts`() = runTest {
        every { bridge.serviceState } returns MutableStateFlow(ServiceState.STOPPED)

        val decision = ModelBackedDeviceControlPlanner(bridge).nextAction(request())

        assertTrue(decision.action is DeviceAction.Failed)
        assertTrue((decision.action as DeviceAction.Failed).message.contains("stopped"))
        assertTrue(decision.isComplete)
    }
}
