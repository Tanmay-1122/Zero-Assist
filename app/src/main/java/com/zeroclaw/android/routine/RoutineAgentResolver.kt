/*
 * Copyright 2026 Zero-Assist Community
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 */

package com.zeroclaw.android.routine

import com.zeroclaw.android.model.Agent
import com.zeroclaw.android.model.AgentRole
import java.util.Locale

/**
 * Shared agent-selection rules for routines that do not name an explicit agent.
 *
 * The master agent is preferred. If the master is missing or disabled, the
 * highest-priority enabled agent is used instead so routines can still run.
 */
object RoutineAgentResolver {
    /** Returns the master agent from [agents], even when it is disabled. */
    fun findMaster(agents: List<Agent>): Agent? =
        agents.firstOrNull { isMaster(it) }

    /** True when [agent] is flagged as the master agent. */
    fun isMaster(agent: Agent): Boolean =
        agent.isMaster || agent.role == AgentRole.MASTER

    /**
     * Resolves the agent used when a routine targets the default agent.
     *
     * Prefers an enabled master agent; otherwise picks the highest-priority
     * enabled agent, breaking ties by name and id. Returns null when no
     * enabled agent exists.
     */
    fun resolveDefaultAgent(agents: List<Agent>): Agent? {
        val master = findMaster(agents)
        if (master != null && master.isEnabled) return master
        return agents
            .asSequence()
            .filter { it.isEnabled }
            .sortedWith(
                compareByDescending<Agent> { it.priority }
                    .thenBy { it.name.lowercase(Locale.US) }
                    .thenBy { it.id },
            )
            .firstOrNull()
    }

    /**
     * Human-readable label for a default-target routine.
     *
     * Uses `Master agent` while the master is enabled, otherwise the fallback
     * agent's display name when one is available.
     */
    fun defaultAgentLabel(agents: List<Agent>): String {
        val master = findMaster(agents)
        if (master != null && master.isEnabled) return "Master agent"
        return resolveDefaultAgent(agents)?.name ?: "Master agent"
    }

    /**
     * True when a default-target routine can run with [agents].
     */
    fun hasDefaultAgent(agents: List<Agent>): Boolean =
        resolveDefaultAgent(agents) != null
}
