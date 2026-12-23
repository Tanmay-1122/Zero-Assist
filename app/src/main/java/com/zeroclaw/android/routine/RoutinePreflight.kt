/*
 * Copyright 2026 Zero-Assist Community
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 */

package com.zeroclaw.android.routine

import com.zeroclaw.android.model.Agent

/** Preflight checks shown in the routine editor before saving. */
enum class RoutinePreflightCheck {
    AGENT,
    CREDENTIALS,
    DAEMON,
    NOTIFICATIONS,
}

/**
 * Outcome of one preflight check.
 *
 * @property check Check category.
 * @property title Short label.
 * @property passed Whether the check passed.
 * @property detail Human-readable explanation.
 */
data class RoutinePreflightItem(
    val check: RoutinePreflightCheck,
    val title: String,
    val passed: Boolean,
    val detail: String,
)

/**
 * Full preflight report for a routine draft.
 *
 * @property items Individual check results.
 * @property masterSwitchEnabled Whether the global master switch is on.
 */
data class RoutinePreflightReport(
    val items: List<RoutinePreflightItem> = emptyList(),
    val masterSwitchEnabled: Boolean = true,
) {
    /** True when every preflight item passed. */
    val allPassed: Boolean get() = items.all { it.passed }
}

/**
 * Pure preflight evaluator for routine editor checks.
 */
object RoutinePreflightEvaluator {
    /**
     * Evaluates agent, credential, daemon, and notification readiness.
     *
     * When [agentId] is null the default target is the enabled master agent,
     * falling back to the highest-priority enabled agent.
     *
     * @param agentId Draft target agent id, or null for the default agent.
     * @param agents Known agents.
     * @param masterAgent Resolved master agent, if any.
     * @param credentialConfigured Predicate reporting provider credential readiness.
     * @param daemonRunning Whether the daemon service is running.
     * @param notificationsAllowed Whether notification permission is granted.
     * @param notificationsRequired Whether the routine's notify policy posts notifications.
     * @param masterSwitchEnabled Whether the global master switch is enabled.
     */
    @Suppress("LongParameterList")
    fun evaluate(
        agentId: String?,
        agents: List<Agent>,
        masterAgent: Agent?,
        credentialConfigured: (String) -> Boolean,
        daemonRunning: Boolean,
        notificationsAllowed: Boolean,
        notificationsRequired: Boolean = true,
        masterSwitchEnabled: Boolean = true,
    ): RoutinePreflightReport {
        val items =
            listOf(
                evaluateAgent(agentId, agents, masterAgent),
                evaluateCredentials(agentId, agents, masterAgent, credentialConfigured),
                evaluateDaemon(daemonRunning),
                evaluateNotifications(notificationsAllowed, notificationsRequired),
            )
        return RoutinePreflightReport(
            items = items,
            masterSwitchEnabled = masterSwitchEnabled,
        )
    }

    private fun evaluateAgent(
        agentId: String?,
        agents: List<Agent>,
        masterAgent: Agent?,
    ): RoutinePreflightItem {
        val check = RoutinePreflightCheck.AGENT
        val defaultTarget = resolveDefaultTarget(agents, masterAgent)
        if (agentId == null) {
            if (defaultTarget == null) {
                return RoutinePreflightItem(
                    check,
                    "Agent available",
                    false,
                    "No enabled agent is available",
                )
            }
            return if (RoutineAgentResolver.isMaster(defaultTarget)) {
                RoutinePreflightItem(
                    check,
                    "Agent available",
                    true,
                    "Master agent '${defaultTarget.name}' is ready",
                )
            } else {
                RoutinePreflightItem(
                    check,
                    "Agent available",
                    true,
                    "Agent '${defaultTarget.name}' is ready",
                )
            }
        }
        val agent = agents.firstOrNull { it.id == agentId }
            ?: return RoutinePreflightItem(
                check,
                "Agent available",
                false,
                "Selected agent no longer exists",
            )
        return if (agent.isEnabled) {
            RoutinePreflightItem(check, "Agent available", true, "Agent '${agent.name}' is ready")
        } else {
            RoutinePreflightItem(check, "Agent available", false, "Agent '${agent.name}' is disabled")
        }
    }

    private fun evaluateCredentials(
        agentId: String?,
        agents: List<Agent>,
        masterAgent: Agent?,
        credentialConfigured: (String) -> Boolean,
    ): RoutinePreflightItem {
        val check = RoutinePreflightCheck.CREDENTIALS
        val target =
            if (agentId == null) {
                resolveDefaultTarget(agents, masterAgent)
            } else {
                agents.firstOrNull { it.id == agentId }
            }
        if (target == null) {
            return RoutinePreflightItem(
                check,
                "Provider credentials",
                false,
                "Choose an available agent first",
            )
        }
        return if (credentialConfigured(target.provider)) {
            RoutinePreflightItem(
                check,
                "Provider credentials",
                true,
                "Credentials configured for ${target.provider}",
            )
        } else {
            RoutinePreflightItem(
                check,
                "Provider credentials",
                false,
                "No credentials configured for ${target.provider}",
            )
        }
    }

    private fun evaluateDaemon(daemonRunning: Boolean): RoutinePreflightItem =
        if (daemonRunning) {
            RoutinePreflightItem(
                RoutinePreflightCheck.DAEMON,
                "Daemon health",
                true,
                "Daemon is running",
            )
        } else {
            RoutinePreflightItem(
                RoutinePreflightCheck.DAEMON,
                "Daemon health",
                false,
                "Daemon is not running; start it before routines can run",
            )
        }

    private fun evaluateNotifications(
        notificationsAllowed: Boolean,
        notificationsRequired: Boolean,
    ): RoutinePreflightItem {
        val check = RoutinePreflightCheck.NOTIFICATIONS
        if (!notificationsRequired) {
            return RoutinePreflightItem(
                check,
                "Notifications",
                true,
                "Silent routine; no notification needed",
            )
        }
        return if (notificationsAllowed) {
            RoutinePreflightItem(
                check,
                "Notifications",
                true,
                "Notification permission granted",
            )
        } else {
            RoutinePreflightItem(
                check,
                "Notifications",
                false,
                "Notifications are disabled; results are recorded without alerts",
            )
        }
    }

    /** Returns the master agent from [agents] when available. */
    fun findMaster(agents: List<Agent>): Agent? = RoutineAgentResolver.findMaster(agents)

    private fun resolveDefaultTarget(
        agents: List<Agent>,
        masterAgent: Agent?,
    ): Agent? {
        val master = masterAgent ?: RoutineAgentResolver.findMaster(agents)
        if (master != null && master.isEnabled) return master
        return RoutineAgentResolver.resolveDefaultAgent(agents)
    }
}
