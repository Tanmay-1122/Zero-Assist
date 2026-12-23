/*
 * Copyright 2026 Zero-Assist Community
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 */

package com.zeroclaw.android.ui.component

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AddCircleOutline
import androidx.compose.material.icons.outlined.Block
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.Notifications
import androidx.compose.material.icons.outlined.PowerSettingsNew
import androidx.compose.material.icons.outlined.WarningAmber
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.zeroclaw.android.model.Agent
import com.zeroclaw.android.routine.RoutineAction
import com.zeroclaw.android.routine.RoutineAgentResolver
import com.zeroclaw.android.routine.RoutineNotifyPolicy
import com.zeroclaw.android.routine.RoutineProposal
import com.zeroclaw.android.routine.RoutineProposalAction
import com.zeroclaw.android.routine.RoutineProposalStatus
import com.zeroclaw.android.routine.RoutineSummaryFormatter
import com.zeroclaw.android.routine.RoutineTrigger

/**
 * Pure, testable presentation model for a [RoutineProposal] confirmation card.
 *
 * @property badgeLabel Short action label shown in the card header.
 * @property routineName Name of the proposed or targeted routine.
 * @property triggerSummary Human-readable trigger description.
 * @property constraintsSummary Human-readable constraints description.
 * @property agentName Display name of the resolved agent, or `Master agent`.
 * @property promptText Full prompt template text.
 * @property notifyPolicyLabel Human-readable notification policy label.
 * @property actionSummary Combined agent + prompt preview summary.
 * @property warnings Caution notes such as master-switch-off or unarmed triggers.
 * @property statusLabel Resolved status label, or null while pending.
 * @property errorMessage Failure or stale explanation, if any.
 * @property isPending Whether action buttons should be shown.
 * @property primaryActionLabel Confirm button label, or null when resolved.
 * @property editActionLabel Edit button label, or null when unavailable.
 * @property dismissActionLabel Dismiss button label, or null when resolved.
 * @property isPrimaryDestructive Whether the primary action is destructive (delete).
 */
data class RoutineProposalCardModel(
    val badgeLabel: String,
    val routineName: String,
    val triggerSummary: String? = null,
    val constraintsSummary: String? = null,
    val agentName: String? = null,
    val promptText: String? = null,
    val notifyPolicyLabel: String? = null,
    val actionSummary: String? = null,
    val warnings: List<String> = emptyList(),
    val statusLabel: String? = null,
    val errorMessage: String? = null,
    val isPending: Boolean = true,
    val primaryActionLabel: String? = null,
    val editActionLabel: String? = null,
    val dismissActionLabel: String? = null,
    val isPrimaryDestructive: Boolean = false,
)

/**
 * Maps persisted routine proposals into card labels, warnings, and actions.
 */
object RoutineProposalCardPresenter {
    /** Warning shown when confirming a create/enable turns on the master switch. */
    const val MASTER_SWITCH_WARNING =
        "Proactive routines are off. Confirming will turn them on."

    /** Warning shown for trigger kinds that are not executed yet. */
    const val TRIGGER_NOT_ARMED_WARNING = "This trigger type is not armed yet."

    /** Warning shown when no enabled agent is available for a default-target routine. */
    const val NO_MASTER_AGENT_WARNING =
        "No enabled agent is available; this routine cannot run yet."

    /**
     * Builds the display model for [proposal].
     *
     * @param proposal Persisted proposal to present.
     * @param masterSwitchEnabled Current value of the global proactive routines switch.
     * @param agents Known agents used to resolve names and preflight warnings.
     */
    fun present(
        proposal: RoutineProposal,
        masterSwitchEnabled: Boolean,
        agents: List<Agent>,
    ): RoutineProposalCardModel {
        val routine = proposal.displayRoutine
        val action = proposal.action
        val pending = proposal.isPending
        val promptAction = routine?.action as? RoutineAction.AgentPrompt
        val agentName = resolveAgentName(promptAction, agents)
        val warnings = buildList {
            if (pending && !masterSwitchEnabled && action in MASTER_SWITCH_ACTIONS) {
                add(MASTER_SWITCH_WARNING)
            }
            if (
                pending &&
                action in ARMING_ACTIONS &&
                routine != null &&
                isUnarmedTrigger(routine.trigger)
            ) {
                add(TRIGGER_NOT_ARMED_WARNING)
            }
            if (pending && action in ARMING_ACTIONS && routine != null) {
                addAll(agentWarnings(routine.action, agents))
            }
        }
        val labels = actionLabels(action)
        return RoutineProposalCardModel(
            badgeLabel = badgeLabel(action),
            routineName = routine?.name?.takeIf { it.isNotBlank() } ?: "Routine",
            triggerSummary = routine?.let { RoutineSummaryFormatter.triggerSummary(it.trigger) },
            constraintsSummary = routine?.let {
                RoutineSummaryFormatter.constraintsSummary(it.constraints)
            },
            agentName = agentName,
            promptText = promptAction?.promptTemplate,
            notifyPolicyLabel = promptAction?.let { notifyPolicyLabel(it.notifyPolicy) },
            actionSummary = routine?.let {
                RoutineSummaryFormatter.actionSummary(it.action, agentName)
            },
            warnings = warnings,
            statusLabel = if (pending) null else statusLabel(proposal.status),
            errorMessage = if (pending) null else proposalErrorMessage(proposal),
            isPending = pending,
            primaryActionLabel = if (pending) labels.primary else null,
            editActionLabel = if (pending) labels.edit else null,
            dismissActionLabel = if (pending) labels.dismiss else null,
            isPrimaryDestructive = action == RoutineProposalAction.DELETE,
        )
    }

    private fun badgeLabel(action: RoutineProposalAction): String =
        when (action) {
            RoutineProposalAction.CREATE -> "New routine"
            RoutineProposalAction.UPDATE -> "Update routine"
            RoutineProposalAction.DELETE -> "Delete routine"
            RoutineProposalAction.ENABLE -> "Enable routine"
            RoutineProposalAction.DISABLE -> "Disable routine"
        }

    private fun statusLabel(status: RoutineProposalStatus): String? =
        when (status) {
            RoutineProposalStatus.PENDING -> null
            RoutineProposalStatus.ADDED -> "Added"
            RoutineProposalStatus.APPLIED -> "Changes applied"
            RoutineProposalStatus.DELETED -> "Deleted"
            RoutineProposalStatus.ENABLED -> "Enabled"
            RoutineProposalStatus.DISABLED -> "Disabled"
            RoutineProposalStatus.DISMISSED -> "Dismissed"
            RoutineProposalStatus.FAILED -> "Failed"
            RoutineProposalStatus.STALE -> "Out of date"
        }

    private fun proposalErrorMessage(proposal: RoutineProposal): String? =
        when (proposal.status) {
            RoutineProposalStatus.FAILED ->
                proposal.errorMessage ?: "Could not apply this routine change."
            RoutineProposalStatus.STALE ->
                proposal.errorMessage ?: "Routine changed since this proposal was created."
            else -> proposal.errorMessage
        }

    private data class ActionLabels(
        val primary: String?,
        val edit: String?,
        val dismiss: String?,
    )

    private fun actionLabels(action: RoutineProposalAction): ActionLabels =
        when (action) {
            RoutineProposalAction.CREATE ->
                ActionLabels(primary = "Add routine", edit = "Edit", dismiss = "Dismiss")
            RoutineProposalAction.UPDATE ->
                ActionLabels(primary = "Apply changes", edit = "Edit", dismiss = "Dismiss")
            RoutineProposalAction.DELETE ->
                ActionLabels(primary = "Delete routine", edit = null, dismiss = "Dismiss")
            RoutineProposalAction.ENABLE ->
                ActionLabels(primary = "Enable", edit = null, dismiss = "Dismiss")
            RoutineProposalAction.DISABLE ->
                ActionLabels(primary = "Disable", edit = null, dismiss = "Dismiss")
        }

    private fun resolveAgentName(
        action: RoutineAction.AgentPrompt?,
        agents: List<Agent>,
    ): String? {
        if (action == null) return null
        val agentId = action.agentId
            ?: return RoutineAgentResolver.defaultAgentLabel(agents)
        return agents.firstOrNull { it.id == agentId }?.name ?: "Selected agent"
    }

    private fun agentWarnings(
        action: RoutineAction,
        agents: List<Agent>,
    ): List<String> {
        val prompt = action as? RoutineAction.AgentPrompt ?: return emptyList()
        val agentId = prompt.agentId
        if (agentId == null) {
            if (RoutineAgentResolver.hasDefaultAgent(agents)) return emptyList()
            return listOf(NO_MASTER_AGENT_WARNING)
        }
        val agent = agents.firstOrNull { it.id == agentId }
        return when {
            agent == null -> listOf("Selected agent is no longer available.")
            !agent.isEnabled -> listOf("Selected agent \"${agent.name}\" is disabled.")
            else -> emptyList()
        }
    }

    private fun isUnarmedTrigger(trigger: RoutineTrigger): Boolean =
        trigger !is RoutineTrigger.Time &&
            trigger !is RoutineTrigger.Charging &&
            trigger !is RoutineTrigger.AppOpened

    private fun notifyPolicyLabel(policy: RoutineNotifyPolicy): String =
        when (policy) {
            RoutineNotifyPolicy.SUMMARY -> "Summary notification"
            RoutineNotifyPolicy.FULL -> "Full notification"
            RoutineNotifyPolicy.SILENT -> "Silent (record only)"
        }

    private val MASTER_SWITCH_ACTIONS: Set<RoutineProposalAction> =
        setOf(RoutineProposalAction.CREATE, RoutineProposalAction.ENABLE)

    private val ARMING_ACTIONS: Set<RoutineProposalAction> =
        setOf(
            RoutineProposalAction.CREATE,
            RoutineProposalAction.UPDATE,
            RoutineProposalAction.ENABLE,
        )
}

/**
 * Material 3 card that renders a [RoutineProposal] with confirmation actions.
 *
 * @param proposal Persisted proposal to render.
 * @param masterSwitchEnabled Current value of the global proactive routines switch.
 * @param agents Known agents for names and preflight warnings.
 * @param isProcessing Whether a confirm/dismiss operation is currently running.
 * @param onConfirm Invoked when the primary action is pressed.
 * @param onEdit Invoked when the Edit action is pressed (when offered).
 * @param onDismiss Invoked when the Dismiss action is pressed.
 * @param modifier Modifier applied to the outer card.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun RoutineProposalCard(
    proposal: RoutineProposal,
    masterSwitchEnabled: Boolean,
    agents: List<Agent>,
    isProcessing: Boolean,
    onConfirm: () -> Unit,
    onEdit: () -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val model =
        remember(proposal, masterSwitchEnabled, agents) {
            RoutineProposalCardPresenter.present(
                proposal = proposal,
                masterSwitchEnabled = masterSwitchEnabled,
                agents = agents,
            )
        }
    val hasStatus = model.statusLabel != null || model.errorMessage != null
    val statusIsError =
        proposal.status == RoutineProposalStatus.FAILED ||
            proposal.status == RoutineProposalStatus.STALE
    val badgeContainer =
        when (proposal.action) {
            RoutineProposalAction.DELETE -> MaterialTheme.colorScheme.errorContainer
            else -> MaterialTheme.colorScheme.primaryContainer
        }
    val badgeContent =
        when (proposal.action) {
            RoutineProposalAction.DELETE -> MaterialTheme.colorScheme.onErrorContainer
            else -> MaterialTheme.colorScheme.onPrimaryContainer
        }

    Card(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
        border =
            BorderStroke(
                1.dp,
                if (proposal.action == RoutineProposalAction.DELETE) {
                    MaterialTheme.colorScheme.error.copy(alpha = 0.35f)
                } else {
                    MaterialTheme.colorScheme.primary.copy(alpha = 0.3f)
                },
            ),
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Surface(
                    shape = RoundedCornerShape(8.dp),
                    color = badgeContainer,
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                    ) {
                        Icon(
                            imageVector = iconFor(proposal.action),
                            contentDescription = null,
                            tint = badgeContent,
                            modifier = Modifier.size(16.dp),
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = model.badgeLabel,
                            style = MaterialTheme.typography.labelMedium,
                            color = badgeContent,
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                }
                Spacer(modifier = Modifier.weight(1f))
                if (!model.isPending && model.statusLabel != null) {
                    Surface(
                        shape = RoundedCornerShape(8.dp),
                        color =
                            if (statusIsError) {
                                MaterialTheme.colorScheme.errorContainer
                            } else {
                                MaterialTheme.colorScheme.secondaryContainer
                            },
                    ) {
                        Text(
                            text = model.statusLabel,
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.SemiBold,
                            color =
                                if (statusIsError) {
                                    MaterialTheme.colorScheme.onErrorContainer
                                } else {
                                    MaterialTheme.colorScheme.onSecondaryContainer
                                },
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                        )
                    }
                }
            }

            Text(
                text = model.routineName,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurface,
            )

            model.triggerSummary?.let { ProposalDetailRow(label = "Trigger", value = it) }
            model.constraintsSummary?.let { ProposalDetailRow(label = "Constraints", value = it) }
            if (model.agentName != null || model.notifyPolicyLabel != null) {
                Column(verticalArrangement = Arrangement.spacedBy(1.dp)) {
                    Text(
                        text = "Action",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    model.agentName?.let {
                        Text(
                            text = "Agent: $it",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                    }
                    model.promptText?.takeIf { it.isNotBlank() }?.let {
                        Text(
                            text = "Prompt: $it",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurface,
                            maxLines = 5,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    model.notifyPolicyLabel?.let {
                        Text(
                            text = "Notify: $it",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }

            model.warnings.forEach { warning ->
                Surface(
                    shape = RoundedCornerShape(8.dp),
                    color = MaterialTheme.colorScheme.tertiaryContainer,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Row(
                        verticalAlignment = Alignment.Top,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.WarningAmber,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onTertiaryContainer,
                            modifier = Modifier.size(16.dp),
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = warning,
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onTertiaryContainer,
                        )
                    }
                }
            }

            if (hasStatus && statusIsError && model.errorMessage != null) {
                Surface(
                    shape = RoundedCornerShape(8.dp),
                    color = MaterialTheme.colorScheme.errorContainer,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Row(
                        verticalAlignment = Alignment.Top,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.ErrorOutline,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onErrorContainer,
                            modifier = Modifier.size(16.dp),
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = model.errorMessage,
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onErrorContainer,
                        )
                    }
                }
            }

            if (model.isPending) {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    model.primaryActionLabel?.let { label ->
                        Button(
                            onClick = onConfirm,
                            enabled = !isProcessing,
                            colors =
                                if (model.isPrimaryDestructive) {
                                    ButtonDefaults.buttonColors(
                                        containerColor = MaterialTheme.colorScheme.error,
                                        contentColor = MaterialTheme.colorScheme.onError,
                                    )
                                } else {
                                    ButtonDefaults.buttonColors()
                                },
                        ) {
                            if (isProcessing) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(16.dp),
                                    strokeWidth = 2.dp,
                                    color =
                                        if (model.isPrimaryDestructive) {
                                            MaterialTheme.colorScheme.onError
                                        } else {
                                            MaterialTheme.colorScheme.onPrimary
                                        },
                                )
                                Spacer(modifier = Modifier.width(8.dp))
                            }
                            Text(label)
                        }
                    }
                    model.editActionLabel?.let { label ->
                        OutlinedButton(onClick = onEdit, enabled = !isProcessing) {
                            Text(label)
                        }
                    }
                    model.dismissActionLabel?.let { label ->
                        TextButton(onClick = onDismiss, enabled = !isProcessing) {
                            Text(label)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ProposalDetailRow(
    label: String,
    value: String,
) {
    Column(verticalArrangement = Arrangement.spacedBy(1.dp)) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(
            text = value,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurface,
        )
    }
}

private fun iconFor(action: RoutineProposalAction): ImageVector =
    when (action) {
        RoutineProposalAction.CREATE -> Icons.Outlined.AddCircleOutline
        RoutineProposalAction.UPDATE -> Icons.Outlined.Notifications
        RoutineProposalAction.DELETE -> Icons.Outlined.Delete
        RoutineProposalAction.ENABLE -> Icons.Outlined.PowerSettingsNew
        RoutineProposalAction.DISABLE -> Icons.Outlined.Block
    }
