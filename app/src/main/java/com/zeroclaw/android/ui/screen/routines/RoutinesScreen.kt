/*
 * Copyright 2026 Zero-Assist Community
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 */

package com.zeroclaw.android.ui.screen.routines

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.outlined.Apps
import androidx.compose.material.icons.outlined.BatteryChargingFull
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.LocationOn
import androidx.compose.material.icons.outlined.Notifications
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.Schedule
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.zeroclaw.android.model.Agent
import com.zeroclaw.android.routine.Routine
import com.zeroclaw.android.routine.RoutineAction
import com.zeroclaw.android.routine.RoutineAgentResolver
import com.zeroclaw.android.routine.RoutineRun
import com.zeroclaw.android.routine.RoutineRunStatus
import com.zeroclaw.android.routine.RoutineScheduleCalculator
import com.zeroclaw.android.routine.RoutineSummaryFormatter
import com.zeroclaw.android.routine.RoutineTemplate
import com.zeroclaw.android.routine.RoutineTemplates
import com.zeroclaw.android.routine.RoutineTrigger
import com.zeroclaw.android.ui.component.ConfirmDeleteDialog
import com.zeroclaw.android.ui.component.SectionHeader
import com.zeroclaw.android.ui.component.SettingsToggleRow

/**
 * Stateful proactive routines list screen.
 *
 * Collects routines, recent runs, and agents from [RoutinesViewModel] and
 * delegates rendering to [RoutinesContent].
 *
 * @param onNavigateToEditor Callback invoked with a routine id, or null for a new routine.
 * @param edgeMargin Horizontal padding based on window width size class.
 * @param viewModel ViewModel providing routine state and actions.
 * @param modifier Modifier applied to the root layout.
 */
@Composable
fun RoutinesScreen(
    onNavigateToEditor: (String?) -> Unit,
    edgeMargin: Dp,
    viewModel: RoutinesViewModel = viewModel(),
    modifier: Modifier = Modifier,
) {
    val routines by viewModel.routines.collectAsStateWithLifecycle()
    val recentRuns by viewModel.recentRuns.collectAsStateWithLifecycle()
    val agents by viewModel.agents.collectAsStateWithLifecycle()
    val nextRuns by viewModel.nextRuns.collectAsStateWithLifecycle()
    val proactiveEnabled by viewModel.proactiveRoutinesEnabled.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }
    var pendingDelete by remember { mutableStateOf<Routine?>(null) }

    LaunchedEffect(viewModel) {
        viewModel.messages.collect { message ->
            snackbarHostState.showSnackbar(message)
        }
    }

    RoutinesContent(
        routines = routines,
        recentRuns = recentRuns,
        agents = agents,
        nextRuns = nextRuns,
        proactiveRoutinesEnabled = proactiveEnabled,
        onProactiveRoutinesEnabledChange = viewModel::setProactiveRoutinesEnabled,
        onNavigateToEditor = onNavigateToEditor,
        onToggleEnabled = viewModel::setEnabled,
        onRunNow = viewModel::runNow,
        onDeleteRequest = { pendingDelete = it },
        onCreateFromTemplate = { template ->
            viewModel.createFromTemplate(template, onNavigateToEditor)
        },
        snackbarHostState = snackbarHostState,
        edgeMargin = edgeMargin,
        modifier = modifier,
    )

    pendingDelete?.let { routine ->
        ConfirmDeleteDialog(
            title = "Delete routine",
            message =
                "Delete \"${routine.name}\" and its run history? This cannot be undone.",
            onConfirm = {
                viewModel.deleteRoutine(routine.id)
                pendingDelete = null
            },
            onDismiss = { pendingDelete = null },
        )
    }
}

/**
 * Stateless routines content composable for previews and tests.
 *
 * @param routines Routines to display.
 * @param recentRuns Recent run history across routines, newest first.
 * @param agents Agents used to resolve routine target names.
 * @param onNavigateToEditor Callback for opening the editor (null creates new).
 * @param onToggleEnabled Callback when a routine's enabled switch changes.
 * @param onRunNow Callback when "Run now" is tapped.
 * @param onDeleteRequest Callback when delete is requested for a routine.
 * @param onCreateFromTemplate Callback when an empty-state template is tapped.
 * @param snackbarHostState Host state for snackbar messages.
 * @param edgeMargin Horizontal padding based on window width size class.
 * @param modifier Modifier applied to the root layout.
 */
@Composable
fun RoutinesContent(
    routines: List<Routine>,
    recentRuns: List<RoutineRun>,
    agents: List<Agent>,
    nextRuns: Map<String, Long?> = emptyMap(),
    proactiveRoutinesEnabled: Boolean = false,
    onProactiveRoutinesEnabledChange: (Boolean) -> Unit = {},
    onNavigateToEditor: (String?) -> Unit,
    onToggleEnabled: (Routine, Boolean) -> Unit,
    onRunNow: (String) -> Unit,
    onDeleteRequest: (Routine) -> Unit,
    onCreateFromTemplate: (RoutineTemplate) -> Unit,
    snackbarHostState: SnackbarHostState,
    edgeMargin: Dp,
    modifier: Modifier = Modifier,
) {
    Scaffold(
        modifier = modifier,
        snackbarHost = { SnackbarHost(snackbarHostState) },
        floatingActionButton = {
            FloatingActionButton(
                onClick = { onNavigateToEditor(null) },
                modifier =
                    Modifier.semantics {
                        contentDescription = "Add routine"
                    },
            ) {
                Icon(Icons.Filled.Add, contentDescription = null)
            }
        },
    ) { innerPadding ->
        Column(
            modifier =
                Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
                    .padding(horizontal = edgeMargin),
        ) {
            SettingsToggleRow(
                title = "Proactive routines",
                subtitle =
                    if (proactiveRoutinesEnabled) {
                        "Enabled — routines can run from their triggers and Run now"
                    } else {
                        "Off — all triggers and Run now requests are ignored"
                    },
                checked = proactiveRoutinesEnabled,
                onCheckedChange = onProactiveRoutinesEnabledChange,
                contentDescription = "Proactive routines enabled",
            )
            if (routines.isEmpty()) {
                EmptyRoutinesContent(
                    onCreateFromTemplate = onCreateFromTemplate,
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .weight(1f),
                )
            } else {
                RoutineList(
                    routines = routines,
                    recentRuns = recentRuns,
                    agents = agents,
                    nextRuns = nextRuns,
                    proactiveRoutinesEnabled = proactiveRoutinesEnabled,
                    onNavigateToEditor = onNavigateToEditor,
                    onToggleEnabled = onToggleEnabled,
                    onRunNow = onRunNow,
                    onDeleteRequest = onDeleteRequest,
                )
            }
        }
    }
}

@Composable
private fun RoutineList(
    routines: List<Routine>,
    recentRuns: List<RoutineRun>,
    agents: List<Agent>,
    nextRuns: Map<String, Long?>,
    proactiveRoutinesEnabled: Boolean,
    onNavigateToEditor: (String?) -> Unit,
    onToggleEnabled: (Routine, Boolean) -> Unit,
    onRunNow: (String) -> Unit,
    onDeleteRequest: (Routine) -> Unit,
) {
    val latestRunByRoutine = remember(recentRuns) {
        recentRuns.groupBy { it.routineId }.mapValues { entry -> entry.value.first() }
    }
    val agentNames = remember(agents) { agents.associate { it.id to it.name } }
    val nowEpochMs = remember(routines) { System.currentTimeMillis() }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(top = 8.dp, bottom = 96.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        items(
            items = routines,
            key = { it.id },
        ) { routine ->
            RoutineCard(
                routine = routine,
                lastRun = latestRunByRoutine[routine.id],
                nextRunAtEpochMs = nextRuns[routine.id],
                proactiveRoutinesEnabled = proactiveRoutinesEnabled,
                agentName =
                    (routine.action as? RoutineAction.AgentPrompt)
                        ?.let { action ->
                            action.agentId?.let(agentNames::get)
                        },
                defaultAgentLabel =
                    (routine.action as? RoutineAction.AgentPrompt)
                        ?.takeIf { it.agentId == null }
                        ?.let { RoutineAgentResolver.defaultAgentLabel(agents) },
                nowEpochMs = nowEpochMs,
                onToggleEnabled = { enabled -> onToggleEnabled(routine, enabled) },
                onRunNow = { onRunNow(routine.id) },
                onEdit = { onNavigateToEditor(routine.id) },
                onDelete = { onDeleteRequest(routine) },
            )
        }
    }
}

/**
 * Card showing one routine's name, trigger, action, switch, and controls.
 */
@Composable
private fun RoutineCard(
    routine: Routine,
    lastRun: RoutineRun?,
    nextRunAtEpochMs: Long?,
    proactiveRoutinesEnabled: Boolean,
    agentName: String?,
    defaultAgentLabel: String?,
    nowEpochMs: Long,
    onToggleEnabled: (Boolean) -> Unit,
    onRunNow: () -> Unit,
    onEdit: () -> Unit,
    onDelete: () -> Unit,
) {
    Card(
        colors =
            CardDefaults.cardColors(
                containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
            ),
        modifier =
            Modifier
                .fillMaxWidth()
                .clickable(onClick = onEdit),
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    imageVector = triggerIcon(routine.trigger),
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(24.dp),
                )
                Spacer(modifier = Modifier.width(12.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = routine.name,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = RoutineSummaryFormatter.triggerSummary(routine.trigger),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Switch(
                    checked = routine.enabled,
                    onCheckedChange = onToggleEnabled,
                    colors =
                        SwitchDefaults.colors(
                            checkedThumbColor = MaterialTheme.colorScheme.onPrimary,
                            checkedTrackColor = MaterialTheme.colorScheme.primary,
                            checkedBorderColor = MaterialTheme.colorScheme.primary,
                        ),
                    modifier =
                        Modifier.semantics {
                            contentDescription = "Enable ${routine.name}"
                        },
                )
            }
            Spacer(modifier = Modifier.height(8.dp))
            Text(
                text =
                    RoutineSummaryFormatter.actionSummary(
                        routine.action,
                        agentName = agentName ?: defaultAgentLabel,
                    ),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            if (routine.trigger !is RoutineTrigger.Time &&
                routine.trigger !is RoutineTrigger.Charging &&
                routine.trigger !is RoutineTrigger.AppOpened
            ) {
                Spacer(modifier = Modifier.height(6.dp))
                Text(
                    text = "Trigger not armed yet",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.tertiary,
                )
            }
            Spacer(modifier = Modifier.height(6.dp))
            Text(
                text =
                    scheduleStatusText(
                        routine = routine,
                        lastRun = lastRun,
                        nextRunAtEpochMs = nextRunAtEpochMs,
                        proactiveRoutinesEnabled = proactiveRoutinesEnabled,
                        nowEpochMs = nowEpochMs,
                    ),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            lastRun?.takeIf { it.status == RoutineRunStatus.FAILED }?.errorMessage?.let { error ->
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    text = error,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.error,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            lastRun?.takeIf { it.status == RoutineRunStatus.SUCCESS }?.resultSummary?.let { summary ->
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    text = summary,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Spacer(modifier = Modifier.weight(1f))
                TextButton(onClick = onRunNow) {
                    Icon(
                        imageVector = Icons.Outlined.PlayArrow,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(modifier = Modifier.width(4.dp))
                    Text("Run now")
                }
                IconButton(onClick = onDelete) {
                    Icon(
                        imageVector = Icons.Outlined.Delete,
                        contentDescription = "Delete ${routine.name}",
                    )
                }
            }
        }
    }
}

private fun scheduleStatusText(
    routine: Routine,
    lastRun: RoutineRun?,
    nextRunAtEpochMs: Long?,
    proactiveRoutinesEnabled: Boolean,
    nowEpochMs: Long,
): String {
    val lastRunText = RoutineSummaryFormatter.lastRunSummary(lastRun, nowEpochMs)
    if (!proactiveRoutinesEnabled) return "Paused by master switch · $lastRunText"
    if (!routine.enabled) return "Paused · $lastRunText"
    return if (routine.trigger is RoutineTrigger.Time) {
        val next =
            nextRunAtEpochMs
                ?: RoutineScheduleCalculator.nextOccurrence(
                    trigger = routine.trigger,
                    afterEpochMs = nowEpochMs,
                )
        val nextText = RoutineSummaryFormatter.nextRunSummary(next, nowEpochMs)
        "$nextText · $lastRunText"
    } else {
        lastRunText
    }
}

@Composable
private fun EmptyRoutinesContent(
    onCreateFromTemplate: (RoutineTemplate) -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier =
            modifier
                .verticalScroll(rememberScrollState())
                .padding(bottom = 96.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Spacer(modifier = Modifier.height(32.dp))
        Icon(
            imageVector = Icons.Outlined.Schedule,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.primary,
            modifier = Modifier.size(56.dp),
        )
        Spacer(modifier = Modifier.height(16.dp))
        Text(
            text = "No routines yet",
            style = MaterialTheme.typography.titleLarge,
            fontWeight = FontWeight.SemiBold,
        )
        Spacer(modifier = Modifier.height(8.dp))
        Text(
            text =
                "Automate prompts that run on a schedule or when the charger " +
                    "connects. More triggers arrive in later updates.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
            modifier = Modifier.padding(horizontal = 8.dp),
        )
        Spacer(modifier = Modifier.height(24.dp))
        SectionHeader(title = "Start from a template")
        Column(
            verticalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier.fillMaxWidth(),
        ) {
            RoutineTemplates.all.forEach { template ->
                TemplateCard(
                    template = template,
                    onClick = { onCreateFromTemplate(template) },
                )
            }
        }
    }
}

@Composable
private fun TemplateCard(
    template: RoutineTemplate,
    onClick: () -> Unit,
) {
    Card(
        colors =
            CardDefaults.cardColors(
                containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
            ),
        modifier =
            Modifier
                .fillMaxWidth()
                .clickable(onClick = onClick),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.padding(14.dp),
        ) {
            Icon(
                imageVector = triggerIcon(template.trigger),
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(24.dp),
            )
            Spacer(modifier = Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = template.title,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Medium,
                )
                Text(
                    text = template.description,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

private fun triggerIcon(trigger: RoutineTrigger): ImageVector =
    when (trigger) {
        is RoutineTrigger.Time -> Icons.Outlined.Schedule
        is RoutineTrigger.Charging -> Icons.Outlined.BatteryChargingFull
        is RoutineTrigger.AppOpened -> Icons.Outlined.Apps
        is RoutineTrigger.NotificationPosted -> Icons.Outlined.Notifications
        is RoutineTrigger.Location -> Icons.Outlined.LocationOn
    }
