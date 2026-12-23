/*
 * Copyright 2026 Zero-Assist Community
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 */

package com.zeroclaw.android.routine

import com.zeroclaw.android.model.Agent
import com.zeroclaw.android.model.AgentRole
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test

@DisplayName("RoutinePreflightEvaluator")
class RoutinePreflightTest {
    private val agent =
        Agent(
            id = "agent-1",
            name = "Alex",
            provider = "openai",
            modelName = "gpt-4o-mini",
        )
    private val master =
        Agent(
            id = "master",
            name = "Master",
            provider = "openai",
            modelName = "gpt-4o-mini",
            role = AgentRole.MASTER,
            isMaster = true,
        )

    @Test
    @DisplayName("passes when agent, credentials, daemon, and notifications are ready")
    fun `all checks pass`() {
        val report =
            RoutinePreflightEvaluator.evaluate(
                agentId = "agent-1",
                agents = listOf(agent, master),
                masterAgent = master,
                credentialConfigured = { true },
                daemonRunning = true,
                notificationsAllowed = true,
            )

        assertTrue(report.allPassed)
        assertEquals(4, report.items.size)
        assertTrue(report.masterSwitchEnabled)
    }

    @Test
    @DisplayName("reports missing or disabled selected agent")
    fun `agent checks fail`() {
        val missing =
            RoutinePreflightEvaluator.evaluate(
                agentId = "missing",
                agents = listOf(agent),
                masterAgent = master,
                credentialConfigured = { true },
                daemonRunning = true,
                notificationsAllowed = true,
            )
        val disabled =
            RoutinePreflightEvaluator.evaluate(
                agentId = "disabled",
                agents = listOf(agent.copy(id = "disabled", isEnabled = false)),
                masterAgent = master,
                credentialConfigured = { true },
                daemonRunning = true,
                notificationsAllowed = true,
            )
        val noMaster =
            RoutinePreflightEvaluator.evaluate(
                agentId = null,
                agents = listOf(agent),
                masterAgent = null,
                credentialConfigured = { true },
                daemonRunning = true,
                notificationsAllowed = true,
            )

        assertFalse(missing.items.first { it.check == RoutinePreflightCheck.AGENT }.passed)
        assertEquals("Selected agent no longer exists", missing.items.first { it.check == RoutinePreflightCheck.AGENT }.detail)
        assertFalse(disabled.items.first { it.check == RoutinePreflightCheck.AGENT }.passed)
        assertTrue(noMaster.items.first { it.check == RoutinePreflightCheck.AGENT }.passed)
        assertTrue(noMaster.items.first { it.check == RoutinePreflightCheck.AGENT }.detail.contains("Alex"))
    }

    @Test
    @DisplayName("disabled master falls back to the highest-priority enabled agent")
    fun `disabled master falls back to available agent`() {
        val disabledMaster = master.copy(isEnabled = false)
        val report =
            RoutinePreflightEvaluator.evaluate(
                agentId = null,
                agents = listOf(agent, disabledMaster),
                masterAgent = disabledMaster,
                credentialConfigured = { true },
                daemonRunning = true,
                notificationsAllowed = true,
            )

        val agentCheck = report.items.first { it.check == RoutinePreflightCheck.AGENT }
        assertTrue(agentCheck.passed)
        assertTrue(agentCheck.detail.contains("Agent 'Alex' is ready"))

        val noneEnabled =
            RoutinePreflightEvaluator.evaluate(
                agentId = null,
                agents = listOf(agent.copy(isEnabled = false), disabledMaster),
                masterAgent = disabledMaster,
                credentialConfigured = { true },
                daemonRunning = true,
                notificationsAllowed = true,
            )
        assertFalse(noneEnabled.items.first { it.check == RoutinePreflightCheck.AGENT }.passed)
    }

    @Test
    @DisplayName("reports credential, daemon, and notification failures")
    fun `environment checks fail`() {
        val report =
            RoutinePreflightEvaluator.evaluate(
                agentId = "agent-1",
                agents = listOf(agent),
                masterAgent = master,
                credentialConfigured = { false },
                daemonRunning = false,
                notificationsAllowed = false,
                masterSwitchEnabled = false,
            )

        assertFalse(report.allPassed)
        assertFalse(report.masterSwitchEnabled)
        assertFalse(report.items.first { it.check == RoutinePreflightCheck.CREDENTIALS }.passed)
        assertFalse(report.items.first { it.check == RoutinePreflightCheck.DAEMON }.passed)
        assertFalse(report.items.first { it.check == RoutinePreflightCheck.NOTIFICATIONS }.passed)
    }

    @Test
    @DisplayName("silent policy does not require notification permission")
    fun `silent routine notification check passes`() {
        val report =
            RoutinePreflightEvaluator.evaluate(
                agentId = null,
                agents = listOf(master),
                masterAgent = master,
                credentialConfigured = { true },
                daemonRunning = true,
                notificationsAllowed = false,
                notificationsRequired = false,
            )

        assertTrue(report.allPassed)
        assertTrue(report.items.first { it.check == RoutinePreflightCheck.NOTIFICATIONS }.passed)
    }

    @Test
    @DisplayName("finds master agent from flow defaults")
    fun `find master`() {
        assertEquals(master, RoutinePreflightEvaluator.findMaster(listOf(agent, master)))
        assertEquals(null, RoutinePreflightEvaluator.findMaster(listOf(agent)))
    }
}
