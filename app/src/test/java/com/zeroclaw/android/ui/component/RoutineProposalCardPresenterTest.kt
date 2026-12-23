/*
 * Copyright 2026 Zero-Assist Community
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 */

package com.zeroclaw.android.ui.component

import com.zeroclaw.android.model.Agent
import com.zeroclaw.android.model.AgentRole
import com.zeroclaw.android.routine.Routine
import com.zeroclaw.android.routine.RoutineAction
import com.zeroclaw.android.routine.RoutineNotifyPolicy
import com.zeroclaw.android.routine.RoutinePlace
import com.zeroclaw.android.routine.RoutineProposal
import com.zeroclaw.android.routine.RoutineProposalAction
import com.zeroclaw.android.routine.RoutineProposalPayload
import com.zeroclaw.android.routine.RoutineProposalStatus
import com.zeroclaw.android.routine.RoutineTrigger
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test

@DisplayName("RoutineProposalCardPresenter")
class RoutineProposalCardPresenterTest {
    @Test
    @DisplayName("create proposal uses Add routine, Edit, and Dismiss labels")
    fun `create proposal labels`() {
        val model =
            RoutineProposalCardPresenter.present(
                proposal = proposal(action = RoutineProposalAction.CREATE),
                masterSwitchEnabled = true,
                agents = listOf(masterAgent()),
            )

        assertEquals("New routine", model.badgeLabel)
        assertEquals("Drink water", model.routineName)
        assertEquals("Add routine", model.primaryActionLabel)
        assertEquals("Edit", model.editActionLabel)
        assertEquals("Dismiss", model.dismissActionLabel)
        assertTrue(model.isPending)
        assertFalse(model.isPrimaryDestructive)
        assertTrue(model.warnings.isEmpty())
        assertNull(model.statusLabel)
    }

    @Test
    @DisplayName("update, delete, enable, and disable expose the expected actions")
    fun `action labels per action`() {
        val routines =
            listOf(
                RoutineProposalAction.UPDATE to listOf("Apply changes", "Edit", "Dismiss"),
                RoutineProposalAction.DELETE to listOf("Delete routine", null, "Dismiss"),
                RoutineProposalAction.ENABLE to listOf("Enable", null, "Dismiss"),
                RoutineProposalAction.DISABLE to listOf("Disable", null, "Dismiss"),
            )

        routines.forEach { (action, expected) ->
            val model =
                RoutineProposalCardPresenter.present(
                    proposal = proposal(action = action),
                    masterSwitchEnabled = true,
                    agents = listOf(masterAgent()),
                )
            assertEquals(expected[0], model.primaryActionLabel)
            assertEquals(expected[1], model.editActionLabel)
            assertEquals(expected[2], model.dismissActionLabel)
            assertEquals(action == RoutineProposalAction.DELETE, model.isPrimaryDestructive)
        }
    }

    @Test
    @DisplayName("master switch off warns for create and enable only")
    fun `master switch warning`() {
        val create =
            RoutineProposalCardPresenter.present(
                proposal = proposal(action = RoutineProposalAction.CREATE),
                masterSwitchEnabled = false,
                agents = listOf(masterAgent()),
            )
        val enable =
            RoutineProposalCardPresenter.present(
                proposal = proposal(action = RoutineProposalAction.ENABLE),
                masterSwitchEnabled = false,
                agents = listOf(masterAgent()),
            )
        val update =
            RoutineProposalCardPresenter.present(
                proposal = proposal(action = RoutineProposalAction.UPDATE),
                masterSwitchEnabled = false,
                agents = listOf(masterAgent()),
            )
        val disable =
            RoutineProposalCardPresenter.present(
                proposal = proposal(action = RoutineProposalAction.DISABLE),
                masterSwitchEnabled = false,
                agents = listOf(masterAgent()),
            )

        assertTrue(RoutineProposalCardPresenter.MASTER_SWITCH_WARNING in create.warnings)
        assertTrue(RoutineProposalCardPresenter.MASTER_SWITCH_WARNING in enable.warnings)
        assertFalse(RoutineProposalCardPresenter.MASTER_SWITCH_WARNING in update.warnings)
        assertFalse(RoutineProposalCardPresenter.MASTER_SWITCH_WARNING in disable.warnings)
    }

    @Test
    @DisplayName("unarmed triggers show the not-armed warning")
    fun `unarmed trigger warning`() {
        val unarmedTriggers =
            listOf(
                RoutineTrigger.NotificationPosted(setOf("com.example.chat")),
                RoutineTrigger.Location(RoutinePlace("Home", 37.77, -122.42)),
            )
        val armedTriggers =
            listOf(
                RoutineTrigger.Time(minuteOfDay = 1380),
                RoutineTrigger.Charging(onConnect = true),
                RoutineTrigger.AppOpened("com.example.app"),
            )

        unarmedTriggers.forEach { trigger ->
            val model =
                RoutineProposalCardPresenter.present(
                    proposal = proposal(action = RoutineProposalAction.CREATE, trigger = trigger),
                    masterSwitchEnabled = true,
                    agents = listOf(masterAgent()),
                )
            assertTrue(
                RoutineProposalCardPresenter.TRIGGER_NOT_ARMED_WARNING in model.warnings,
                "Expected warning for $trigger",
            )
        }
        armedTriggers.forEach { trigger ->
            val model =
                RoutineProposalCardPresenter.present(
                    proposal = proposal(action = RoutineProposalAction.CREATE, trigger = trigger),
                    masterSwitchEnabled = true,
                    agents = listOf(masterAgent()),
                )
            assertFalse(
                RoutineProposalCardPresenter.TRIGGER_NOT_ARMED_WARNING in model.warnings,
                "Unexpected warning for $trigger",
            )
        }
    }

    @Test
    @DisplayName("missing master and disabled explicit agent show preflight warnings")
    fun `agent preflight warnings`() {
        val noAgents =
            RoutineProposalCardPresenter.present(
                proposal = proposal(action = RoutineProposalAction.CREATE),
                masterSwitchEnabled = true,
                agents = emptyList(),
            )
        assertTrue(RoutineProposalCardPresenter.NO_MASTER_AGENT_WARNING in noAgents.warnings)

        val disabledMaster =
            RoutineProposalCardPresenter.present(
                proposal = proposal(action = RoutineProposalAction.CREATE),
                masterSwitchEnabled = true,
                agents = listOf(masterAgent(enabled = false)),
            )
        assertTrue(disabledMaster.warnings.any { it.contains("No enabled agent") })

        val fallback =
            RoutineProposalCardPresenter.present(
                proposal = proposal(action = RoutineProposalAction.CREATE),
                masterSwitchEnabled = true,
                agents = listOf(masterAgent(enabled = false), workerAgent()),
            )
        assertEquals("Worker", fallback.agentName)
        assertTrue(fallback.actionSummary?.contains("Ask Worker:") == true)
        assertTrue(fallback.warnings.isEmpty())

        val disabledTarget =
            RoutineProposalCardPresenter.present(
                proposal =
                    proposal(
                        action = RoutineProposalAction.CREATE,
                        agentId = "worker-1",
                    ),
                masterSwitchEnabled = true,
                agents = listOf(masterAgent(), workerAgent(enabled = false)),
            )
        assertEquals("Worker", disabledTarget.agentName)
        assertTrue(disabledTarget.warnings.any { it.contains("Worker") && it.contains("disabled") })

        val missingTarget =
            RoutineProposalCardPresenter.present(
                proposal =
                    proposal(
                        action = RoutineProposalAction.CREATE,
                        agentId = "missing",
                    ),
                masterSwitchEnabled = true,
                agents = listOf(masterAgent()),
            )
        assertTrue(missingTarget.warnings.any { it.contains("no longer available") })
    }

    @Test
    @DisplayName("display uses proposed routine for update and target snapshot otherwise")
    fun `display routine selection`() {
        val update =
            RoutineProposalCardPresenter.present(
                proposal =
                    proposal(
                        action = RoutineProposalAction.UPDATE,
                        routineName = "Proposed name",
                        targetName = "Target name",
                    ),
                masterSwitchEnabled = true,
                agents = listOf(masterAgent()),
            )
        val delete =
            RoutineProposalCardPresenter.present(
                proposal =
                    proposal(
                        action = RoutineProposalAction.DELETE,
                        routineName = "Proposed name",
                        targetName = "Target name",
                    ),
                masterSwitchEnabled = true,
                agents = listOf(masterAgent()),
            )

        assertEquals("Proposed name", update.routineName)
        assertEquals("Target name", delete.routineName)
        assertTrue(update.triggerSummary?.contains("23:00") == true)
        assertTrue(delete.triggerSummary?.contains("23:00") == true)
    }

    @Test
    @DisplayName("resolved statuses hide actions and map status labels and errors")
    fun `resolved statuses`() {
        val statuses =
            mapOf(
                RoutineProposalStatus.ADDED to "Added",
                RoutineProposalStatus.APPLIED to "Changes applied",
                RoutineProposalStatus.DELETED to "Deleted",
                RoutineProposalStatus.ENABLED to "Enabled",
                RoutineProposalStatus.DISABLED to "Disabled",
                RoutineProposalStatus.DISMISSED to "Dismissed",
                RoutineProposalStatus.FAILED to "Failed",
                RoutineProposalStatus.STALE to "Out of date",
            )

        statuses.forEach { (status, expectedLabel) ->
            val model =
                RoutineProposalCardPresenter.present(
                    proposal = proposal(action = RoutineProposalAction.CREATE, status = status),
                    masterSwitchEnabled = false,
                    agents = emptyList(),
                )
            assertFalse(model.isPending)
            assertEquals(expectedLabel, model.statusLabel)
            assertNull(model.primaryActionLabel)
            assertNull(model.editActionLabel)
            assertNull(model.dismissActionLabel)
            assertTrue(model.warnings.isEmpty())
        }

        val failed =
            RoutineProposalCardPresenter.present(
                proposal =
                    proposal(
                        action = RoutineProposalAction.CREATE,
                        status = RoutineProposalStatus.FAILED,
                        errorMessage = null,
                    ),
                masterSwitchEnabled = true,
                agents = listOf(masterAgent()),
            )
        assertEquals("Could not apply this routine change.", failed.errorMessage)

        val stale =
            RoutineProposalCardPresenter.present(
                proposal =
                    proposal(
                        action = RoutineProposalAction.UPDATE,
                        status = RoutineProposalStatus.STALE,
                        errorMessage = null,
                    ),
                masterSwitchEnabled = true,
                agents = listOf(masterAgent()),
            )
        assertEquals("Routine changed since this proposal was created.", stale.errorMessage)
    }

    private fun masterAgent(enabled: Boolean = true): Agent =
        Agent(
            id = "master-1",
            name = "Master",
            provider = "openai",
            modelName = "gpt-4",
            isEnabled = enabled,
            role = AgentRole.MASTER,
            isMaster = true,
        )

    private fun workerAgent(enabled: Boolean = true): Agent =
        Agent(
            id = "worker-1",
            name = "Worker",
            provider = "openai",
            modelName = "gpt-4",
            isEnabled = enabled,
            role = AgentRole.GENERAL,
        )

    private fun proposal(
        action: RoutineProposalAction,
        status: RoutineProposalStatus = RoutineProposalStatus.PENDING,
        routineName: String = "Drink water",
        targetName: String = "Target routine",
        trigger: RoutineTrigger = RoutineTrigger.Time(minuteOfDay = 23 * 60),
        agentId: String? = null,
        errorMessage: String? = null,
    ): RoutineProposal {
        val proposed =
            if (action == RoutineProposalAction.CREATE || action == RoutineProposalAction.UPDATE) {
                routine(
                    id = "routine-1",
                    name = routineName,
                    trigger = trigger,
                    agentId = agentId,
                )
            } else {
                null
            }
        val target =
            if (action == RoutineProposalAction.CREATE) {
                null
            } else {
                routine(
                    id = "routine-1",
                    name = targetName,
                    trigger = trigger,
                    agentId = agentId,
                )
            }
        return RoutineProposal(
            id = "proposal-1",
            scopeId = "agent:family-1",
            action = action,
            status = status,
            payload =
                RoutineProposalPayload(
                    proposedRoutine = proposed,
                    targetRoutineId = if (action == RoutineProposalAction.CREATE) null else "routine-1",
                    targetRoutineSnapshot = target,
                    expectedUpdatedAtEpochMs = target?.updatedAtEpochMs,
                ),
            createdAtEpochMs = 1_000L,
            updatedAtEpochMs = 1_000L,
            errorMessage = errorMessage,
        )
    }

    private fun routine(
        id: String,
        name: String,
        trigger: RoutineTrigger,
        agentId: String?,
    ): Routine =
        Routine(
            id = id,
            name = name,
            trigger = trigger,
            action =
                RoutineAction.AgentPrompt(
                    agentId = agentId,
                    promptTemplate = "Remind me to drink water",
                    notifyPolicy = RoutineNotifyPolicy.SUMMARY,
                ),
            createdAtEpochMs = 100L,
            updatedAtEpochMs = 200L,
        )
}
