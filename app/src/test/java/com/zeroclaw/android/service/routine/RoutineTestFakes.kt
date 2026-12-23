/*
 * Copyright 2026 Zero-Assist Community
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 */

package com.zeroclaw.android.service.routine

import com.zeroclaw.android.data.repository.AgentRepository
import com.zeroclaw.android.model.Agent
import com.zeroclaw.android.model.AgentRole
import com.zeroclaw.android.ui.screen.settings.TestSettingsRepository
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf

/** In-memory scheduler recording routine execution and time-work requests. */
internal class FakeRoutineWorkScheduler : RoutineWorkScheduler {
    val executions = mutableListOf<RoutineExecutionRequest>()
    val executionConstraints = mutableListOf<RoutineExecutionConstraints>()
    private val timeByRoutine = linkedMapOf<String, RoutineTimeWorkRequest>()
    val timeRequests: List<RoutineTimeWorkRequest> get() = timeByRoutine.values.toList()
    val cancelledExecutionIds = mutableListOf<String>()
    val cancelledTimeIds = mutableListOf<String>()
    var failExecutionEnqueue = false

    override fun enqueueExecution(
        request: RoutineExecutionRequest,
        constraints: RoutineExecutionConstraints,
    ): Boolean {
        if (failExecutionEnqueue) return false
        executions += request
        executionConstraints += constraints
        return true
    }

    override fun cancelExecution(routineId: String) {
        cancelledExecutionIds += routineId
    }

    override fun scheduleTime(request: RoutineTimeWorkRequest): Boolean {
        timeByRoutine[request.routineId] = request
        return true
    }

    override fun cancelTime(routineId: String) {
        cancelledTimeIds += routineId
        timeByRoutine.remove(routineId)
    }
}

/** Simple in-memory agent repository for routine executor tests. */
internal class FakeAgentRepository(
    agents: List<Agent> = emptyList(),
) : AgentRepository {
    val storedAgents = agents.toMutableList()

    override val agents: Flow<List<Agent>> = flowOf(storedAgents)

    override suspend fun getById(id: String): Agent? = storedAgents.firstOrNull { it.id == id }

    override suspend fun save(agent: Agent) {
        storedAgents.removeAll { it.id == agent.id }
        storedAgents += agent
    }

    override suspend fun delete(id: String) {
        storedAgents.removeAll { it.id == id }
    }

    override suspend fun toggleEnabled(id: String) {
        val index = storedAgents.indexOfFirst { it.id == id }
        if (index >= 0) {
            storedAgents[index] = storedAgents[index].copy(isEnabled = !storedAgents[index].isEnabled)
        }
    }

    override fun observeByRole(role: AgentRole): Flow<List<Agent>> =
        flowOf(storedAgents.filter { it.role == role })

    override val masterAgent: Flow<Agent?> = flowOf(
        storedAgents.firstOrNull { it.isMaster || it.role == AgentRole.MASTER },
    )

    override val activeAgentsByPriority: Flow<List<Agent>> =
        flowOf(storedAgents.filter { it.isEnabled }.sortedByDescending { it.priority })
}

/** Creates a test settings repository with the proactive master switch set. */
internal suspend fun routineSettings(enabled: Boolean): TestSettingsRepository =
    TestSettingsRepository().also { it.setProactiveRoutinesEnabled(enabled) }
