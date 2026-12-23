/*
 * Copyright 2026 Zero-Assist Community
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 */

package com.zeroclaw.android.ui.screen.routines

import android.content.Intent
import android.provider.Settings
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Apps
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Schedule
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExposedDropdownMenuBox
import androidx.compose.material3.ExposedDropdownMenuDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.MenuAnchorType
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TimeInput
import androidx.compose.material3.rememberTimePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.zeroclaw.android.model.Agent
import com.zeroclaw.android.routine.RoutineDraft
import com.zeroclaw.android.routine.RoutineDraftError
import com.zeroclaw.android.routine.RoutineEditorValidator
import com.zeroclaw.android.routine.RoutineNotifyPolicy
import com.zeroclaw.android.routine.RoutinePreflightItem
import com.zeroclaw.android.routine.RoutinePreflightReport
import com.zeroclaw.android.routine.RoutineSummaryFormatter
import com.zeroclaw.android.routine.RoutineTriggerKind
import com.zeroclaw.android.service.devicecontrol.DeviceControlAccessibilityService
import com.zeroclaw.android.ui.component.ErrorCard
import com.zeroclaw.android.ui.component.LoadingIndicator
import com.zeroclaw.android.ui.component.SectionHeader
import com.zeroclaw.android.ui.component.SettingsToggleRow
import com.zeroclaw.android.ui.theme.zeroAssistOutlinedTextFieldColors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Stateful routine create/edit screen.
 *
 * Loads the requested routine, collects draft state from
 * [RoutineEditorViewModel], and navigates back when saved or missing.
 *
 * @param routineId Identifier of the routine to edit, or null for a new routine.
 * @param proposalId Identifier of a chat proposal to prefill from and resolve on save.
 * @param onSaved Callback invoked after a successful save.
 * @param onBack Callback invoked when the routine no longer exists.
 * @param edgeMargin Horizontal padding based on window width size class.
 * @param viewModel ViewModel owning the editable draft.
 * @param modifier Modifier applied to the root layout.
 */
@Composable
fun RoutineEditorScreen(
    routineId: String?,
    proposalId: String? = null,
    onSaved: () -> Unit,
    onBack: () -> Unit,
    edgeMargin: Dp,
    viewModel: RoutineEditorViewModel = viewModel(),
    modifier: Modifier = Modifier,
) {
    LaunchedEffect(routineId, proposalId) {
        viewModel.loadRoutine(routineId, proposalId)
    }
    LaunchedEffect(viewModel) {
        viewModel.events.collect { event ->
            when (event) {
                RoutineEditorEvent.Saved -> onSaved()
                RoutineEditorEvent.NotFound -> onBack()
            }
        }
    }

    val draft by viewModel.draft.collectAsStateWithLifecycle()
    val errors by viewModel.errors.collectAsStateWithLifecycle()
    val saveError by viewModel.saveError.collectAsStateWithLifecycle()
    val loaded by viewModel.loaded.collectAsStateWithLifecycle()
    val isEditing by viewModel.isEditing.collectAsStateWithLifecycle()
    val agents by viewModel.agents.collectAsStateWithLifecycle()
    val preflight by viewModel.preflight.collectAsStateWithLifecycle()
    LaunchedEffect(Unit) {
        viewModel.refreshPreflight()
    }

    RoutineEditorContent(
        draft = draft,
        errors = errors,
        agents = agents,
        preflight = preflight,
        saveError = saveError,
        loaded = loaded,
        isEditing = isEditing,
        onDraftChange = viewModel::updateDraft,
        onSave = viewModel::save,
        edgeMargin = edgeMargin,
        modifier = modifier,
    )
}

/**
 * Stateless routine editor form composable.
 */
@Composable
fun RoutineEditorContent(
    draft: RoutineDraft,
    errors: Map<RoutineDraftError, String>,
    agents: List<Agent>,
    saveError: String?,
    loaded: Boolean,
    isEditing: Boolean,
    onDraftChange: ((RoutineDraft) -> RoutineDraft) -> Unit,
    onSave: () -> Unit,
    edgeMargin: Dp,
    preflight: RoutinePreflightReport = RoutinePreflightReport(),
    modifier: Modifier = Modifier,
) {
    if (!loaded) {
        Box(
            modifier = modifier.fillMaxSize(),
            contentAlignment = Alignment.Center,
        ) {
            LoadingIndicator()
        }
        return
    }

    Column(
        modifier =
            modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = edgeMargin)
                .padding(top = 8.dp, bottom = 32.dp),
    ) {
        if (saveError != null) {
            ErrorCard(message = saveError, onRetry = onSave)
            Spacer(modifier = Modifier.height(12.dp))
        }

        BasicsSection(draft, errors, onDraftChange)
        Spacer(modifier = Modifier.height(16.dp))
        TriggerSection(draft, errors, onDraftChange)
        Spacer(modifier = Modifier.height(16.dp))
        ActionSection(draft, errors, agents, onDraftChange)
        Spacer(modifier = Modifier.height(16.dp))
        ConstraintsSection(draft, errors, onDraftChange)
        if (preflight.items.isNotEmpty()) {
            Spacer(modifier = Modifier.height(16.dp))
            PreflightSection(preflight)
        }
        Spacer(modifier = Modifier.height(24.dp))
        SaveButton(isEditing, onSave)
    }
}

@Composable
private fun PreflightSection(report: RoutinePreflightReport) {
    SectionHeader(title = "Preflight checks")
    if (!report.masterSwitchEnabled) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.padding(bottom = 8.dp),
        ) {
            Icon(
                imageVector = Icons.Outlined.Info,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.tertiary,
                modifier = Modifier.size(16.dp),
            )
            Spacer(modifier = Modifier.width(6.dp))
            Text(
                text = "Proactive routines are off — enable the master switch on the Routines screen.",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.tertiary,
            )
        }
    }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        report.items.forEach { item ->
            PreflightRow(item)
        }
    }
}

@Composable
private fun PreflightRow(item: RoutinePreflightItem) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Icon(
            imageVector =
                if (item.passed) {
                    Icons.Outlined.CheckCircle
                } else {
                    Icons.Outlined.ErrorOutline
                },
            contentDescription = null,
            tint =
                if (item.passed) {
                    MaterialTheme.colorScheme.primary
                } else {
                    MaterialTheme.colorScheme.error
                },
            modifier = Modifier.size(18.dp),
        )
        Spacer(modifier = Modifier.width(8.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = item.title,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.Medium,
            )
            Text(
                text = item.detail,
                style = MaterialTheme.typography.labelSmall,
                color =
                    if (item.passed) {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    } else {
                        MaterialTheme.colorScheme.error
                    },
            )
        }
    }
}

@Composable
private fun BasicsSection(
    draft: RoutineDraft,
    errors: Map<RoutineDraftError, String>,
    onDraftChange: ((RoutineDraft) -> RoutineDraft) -> Unit,
) {
    SectionHeader(title = "Basics")
    val nameError = fieldError(errors, RoutineDraftError.NAME_REQUIRED, RoutineDraftError.NAME_TOO_LONG)
    OutlinedTextField(
        value = draft.name,
        onValueChange = { value -> onDraftChange { it.copy(name = value) } },
        label = { Text("Name") },
        placeholder = { Text("e.g. Morning Briefing") },
        singleLine = true,
        isError = nameError != null,
        supportingText =
            if (nameError != null) {
                { Text(nameError) }
            } else {
                null
            },
        colors = zeroAssistOutlinedTextFieldColors(),
        modifier = Modifier.fillMaxWidth(),
    )
    SettingsToggleRow(
        title = "Enabled",
        subtitle = if (draft.enabled) "Armed to run when triggered" else "Paused",
        checked = draft.enabled,
        onCheckedChange = { enabled -> onDraftChange { it.copy(enabled = enabled) } },
        contentDescription = "Routine enabled",
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun TriggerSection(
    draft: RoutineDraft,
    errors: Map<RoutineDraftError, String>,
    onDraftChange: ((RoutineDraft) -> RoutineDraft) -> Unit,
) {
    SectionHeader(title = "Trigger")
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        TRIGGER_KIND_OPTIONS.forEach { (kind, label) ->
            FilterChip(
                selected = draft.triggerKind == kind,
                onClick = { onDraftChange { it.copy(triggerKind = kind) } },
                label = { Text(label) },
            )
        }
    }
    Spacer(modifier = Modifier.height(8.dp))
    when (draft.triggerKind) {
        RoutineTriggerKind.TIME -> TimeTriggerConfig(draft, errors, onDraftChange)
        RoutineTriggerKind.CHARGING -> ChargingTriggerConfig(draft, onDraftChange)
        RoutineTriggerKind.APP_OPENED -> AppOpenedTriggerConfig(draft, errors, onDraftChange)
        RoutineTriggerKind.NOTIFICATION_POSTED ->
            NotificationTriggerConfig(draft, errors, onDraftChange)
        RoutineTriggerKind.LOCATION -> LocationTriggerConfig(draft, errors, onDraftChange)
    }
}

@Composable
private fun TimeTriggerConfig(
    draft: RoutineDraft,
    errors: Map<RoutineDraftError, String>,
    onDraftChange: ((RoutineDraft) -> RoutineDraft) -> Unit,
) {
    var showTimePicker by remember { mutableStateOf(false) }
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(text = "Time of day", style = MaterialTheme.typography.bodyLarge)
            fieldError(errors, RoutineDraftError.TIME_INVALID)?.let { message ->
                Text(
                    text = message,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.error,
                )
            }
        }
        OutlinedButton(
            onClick = { showTimePicker = true },
            modifier =
                Modifier.semantics {
                    contentDescription =
                        "Time of day ${RoutineSummaryFormatter.formatMinuteOfDay(draft.minuteOfDay)}"
                },
        ) {
            Icon(
                imageVector = Icons.Outlined.Schedule,
                contentDescription = null,
                modifier = Modifier.size(18.dp),
            )
            Spacer(modifier = Modifier.width(6.dp))
            Text(RoutineSummaryFormatter.formatMinuteOfDay(draft.minuteOfDay))
        }
    }
    Spacer(modifier = Modifier.height(10.dp))
    Text(text = "Days", style = MaterialTheme.typography.bodyMedium)
    Spacer(modifier = Modifier.height(4.dp))
    DayOfWeekChips(
        selected = draft.daysOfWeek,
        contentDescriptionPrefix = "Trigger day",
        onToggle = { day ->
            onDraftChange { current ->
                current.copy(daysOfWeek = current.daysOfWeek.toggleDay(day))
            }
        },
    )
    fieldError(errors, RoutineDraftError.TIME_DAYS_REQUIRED)?.let { message ->
        Text(
            text = message,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.error,
        )
    }
    if (showTimePicker) {
        RoutineTimePickerDialog(
            initialMinuteOfDay = draft.minuteOfDay,
            onConfirm = { minuteOfDay ->
                onDraftChange { it.copy(minuteOfDay = minuteOfDay) }
            },
            onDismiss = { showTimePicker = false },
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ChargingTriggerConfig(
    draft: RoutineDraft,
    onDraftChange: ((RoutineDraft) -> RoutineDraft) -> Unit,
) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        FilterChip(
            selected = draft.chargingOnConnect,
            onClick = { onDraftChange { it.copy(chargingOnConnect = true) } },
            label = { Text("Charger connects") },
        )
        FilterChip(
            selected = !draft.chargingOnConnect,
            onClick = { onDraftChange { it.copy(chargingOnConnect = false) } },
            label = { Text("Charger disconnects") },
        )
    }
}

@Composable
private fun AppOpenedTriggerConfig(
    draft: RoutineDraft,
    errors: Map<RoutineDraftError, String>,
    onDraftChange: ((RoutineDraft) -> RoutineDraft) -> Unit,
) {
    val appContext = LocalContext.current.applicationContext
    val installedApps by
        produceState(
            initialValue = emptyList<InstalledAppOption>(),
            key1 = appContext,
        ) {
            value =
                withContext(Dispatchers.IO) {
                    InstalledAppCatalog.loadLauncherApps(appContext.packageManager)
                }
        }
    var showPicker by remember { mutableStateOf(false) }
    val packageError = fieldError(errors, RoutineDraftError.PACKAGE_REQUIRED)
    val selectedPackage = draft.packageName.trim()
    val selectedApp = installedApps.firstOrNull { it.packageName == selectedPackage }

    Text(text = "App to detect", style = MaterialTheme.typography.bodyMedium)
    Spacer(modifier = Modifier.height(6.dp))
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.fillMaxWidth(),
    ) {
        AppIcon(icon = selectedApp?.icon, size = 40.dp)
        Spacer(modifier = Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text =
                    when {
                        selectedPackage.isEmpty() -> "No app selected"
                        selectedApp != null -> selectedApp.label
                        else -> selectedPackage
                    },
                style = MaterialTheme.typography.bodyLarge,
                fontWeight = FontWeight.Medium,
            )
            when {
                selectedApp != null -> {
                    Text(
                        text = selectedApp.packageName,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                selectedPackage.isNotEmpty() -> {
                    Text(
                        text = "Not found in launcher apps",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
        Spacer(modifier = Modifier.width(8.dp))
        OutlinedButton(
            onClick = { showPicker = true },
            modifier = Modifier.semantics { contentDescription = "Choose trigger app" },
        ) {
            Text(if (selectedPackage.isEmpty()) "Choose" else "Change")
        }
    }
    if (packageError != null) {
        Text(
            text = packageError,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.error,
            modifier = Modifier.padding(top = 4.dp),
        )
    }
    Spacer(modifier = Modifier.height(12.dp))
    AccessibilityPermissionCard()

    if (showPicker) {
        AppPickerDialog(
            apps = installedApps,
            selectedPackage = selectedPackage,
            onSelect = { packageName ->
                onDraftChange { it.copy(packageName = packageName) }
                showPicker = false
            },
            onDismiss = { showPicker = false },
        )
    }
}

@Composable
private fun AccessibilityPermissionCard() {
    val context = LocalContext.current
    val connected by DeviceControlAccessibilityService.connected.collectAsStateWithLifecycle()
    var enabledInSettings by remember {
        mutableStateOf(DeviceControlAccessibilityService.isEnabledInSettings(context))
    }
    LifecycleResumeEffect(Unit) {
        enabledInSettings = DeviceControlAccessibilityService.isEnabledInSettings(context)
        onPauseOrDispose {}
    }
    LaunchedEffect(connected) {
        enabledInSettings = DeviceControlAccessibilityService.isEnabledInSettings(context)
    }
    val enabled = connected || enabledInSettings
    Column(modifier = Modifier.fillMaxWidth()) {
        if (enabled) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    imageVector = Icons.Outlined.CheckCircle,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(18.dp),
                )
                Spacer(modifier = Modifier.width(8.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Accessibility service enabled",
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.Medium,
                    )
                    Text(
                        text = "Zero-Assist can detect when the chosen app opens.",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        } else {
            Text(
                text = "Requires Accessibility service",
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.Medium,
            )
            Text(
                text =
                    "Zero-Assist uses the accessibility service to notice when " +
                        "the chosen app moves to the foreground. No screen content " +
                        "is stored for this trigger.",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 2.dp),
            )
            Spacer(modifier = Modifier.height(8.dp))
            OutlinedButton(
                onClick = {
                    context.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
                },
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .semantics { contentDescription = "Open accessibility settings" },
            ) {
                Text("Open accessibility settings")
            }
        }
    }
}

@Composable
private fun AppPickerDialog(
    apps: List<InstalledAppOption>,
    selectedPackage: String,
    onSelect: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    var query by remember { mutableStateOf("") }
    val filtered =
        remember(apps, query) {
            val normalized = query.trim().lowercase()
            if (normalized.isEmpty()) {
                apps
            } else {
                apps.filter { app ->
                    app.label.lowercase().contains(normalized) ||
                        app.packageName.lowercase().contains(normalized)
                }
            }
        }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Choose an app") },
        text = {
            Column {
                OutlinedTextField(
                    value = query,
                    onValueChange = { query = it },
                    label = { Text("Search apps") },
                    singleLine = true,
                    colors = zeroAssistOutlinedTextFieldColors(),
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(modifier = Modifier.height(8.dp))
                when {
                    apps.isEmpty() -> {
                        Text(
                            text = "No launchable apps found on this device.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    filtered.isEmpty() -> {
                        Text(
                            text = "No apps match \"${query.trim()}\".",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    else -> {
                        LazyColumn(
                            modifier =
                                Modifier
                                    .fillMaxWidth()
                                    .heightIn(max = 360.dp),
                        ) {
                            items(items = filtered, key = { it.packageName }) { app ->
                                AppPickerRow(
                                    app = app,
                                    selected = app.packageName == selectedPackage,
                                    onClick = { onSelect(app.packageName) },
                                )
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text("Cancel")
            }
        },
    )
}

@Composable
private fun AppPickerRow(
    app: InstalledAppOption,
    selected: Boolean,
    onClick: () -> Unit,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier =
            Modifier
                .fillMaxWidth()
                .clickable(onClick = onClick)
                .padding(vertical = 8.dp),
    ) {
        AppIcon(icon = app.icon, size = 32.dp)
        Spacer(modifier = Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = app.label,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
            )
            Text(
                text = app.packageName,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        if (selected) {
            Icon(
                imageVector = Icons.Outlined.CheckCircle,
                contentDescription = "Selected",
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(18.dp),
            )
        }
    }
}

@Composable
private fun AppIcon(
    icon: ImageBitmap?,
    size: Dp,
) {
    if (icon != null) {
        Image(
            bitmap = icon,
            contentDescription = null,
            contentScale = ContentScale.Fit,
            modifier = Modifier.size(size),
        )
    } else {
        Icon(
            imageVector = Icons.Outlined.Apps,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(size),
        )
    }
}

@Composable
private fun NotificationTriggerConfig(
    draft: RoutineDraft,
    errors: Map<RoutineDraftError, String>,
    onDraftChange: ((RoutineDraft) -> RoutineDraft) -> Unit,
) {
    val filterError = fieldError(errors, RoutineDraftError.NOTIFICATION_FILTER_REQUIRED)
    val keywordError = fieldError(errors, RoutineDraftError.NOTIFICATION_KEYWORD_TOO_LONG)
    OutlinedTextField(
        value = draft.notificationPackages,
        onValueChange = { value -> onDraftChange { it.copy(notificationPackages = value) } },
        label = { Text("Package names (optional)") },
        placeholder = { Text("com.whatsapp, org.telegram.messenger") },
        singleLine = true,
        isError = filterError != null,
        supportingText =
            if (filterError != null) {
                { Text(filterError) }
            } else {
                { Text("Separate multiple packages with commas") }
            },
        colors = zeroAssistOutlinedTextFieldColors(),
        modifier = Modifier.fillMaxWidth(),
    )
    Spacer(modifier = Modifier.height(8.dp))
    OutlinedTextField(
        value = draft.notificationKeyword,
        onValueChange = { value -> onDraftChange { it.copy(notificationKeyword = value) } },
        label = { Text("Keyword (optional)") },
        singleLine = true,
        isError = keywordError != null,
        supportingText =
            if (keywordError != null) {
                { Text(keywordError) }
            } else {
                { Text("Matches notifications containing this text") }
            },
        colors = zeroAssistOutlinedTextFieldColors(),
        modifier = Modifier.fillMaxWidth(),
    )
    Text(
        text = "Notification-listener access is requested when this trigger is armed.",
        style = MaterialTheme.typography.labelSmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(top = 6.dp),
    )
    TriggerNotArmedNote()
}

@Composable
private fun LocationTriggerConfig(
    draft: RoutineDraft,
    errors: Map<RoutineDraftError, String>,
    onDraftChange: ((RoutineDraft) -> RoutineDraft) -> Unit,
) {
    val labelError = fieldError(errors, RoutineDraftError.LOCATION_LABEL_REQUIRED)
    val coordinatesError = fieldError(errors, RoutineDraftError.LOCATION_COORDINATES_INVALID)
    val radiusError = fieldError(errors, RoutineDraftError.LOCATION_RADIUS_INVALID)
    OutlinedTextField(
        value = draft.placeLabel,
        onValueChange = { value -> onDraftChange { it.copy(placeLabel = value) } },
        label = { Text("Place name") },
        placeholder = { Text("e.g. Home") },
        singleLine = true,
        isError = labelError != null,
        supportingText =
            if (labelError != null) {
                { Text(labelError) }
            } else {
                null
            },
        colors = zeroAssistOutlinedTextFieldColors(),
        modifier = Modifier.fillMaxWidth(),
    )
    Spacer(modifier = Modifier.height(8.dp))
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedTextField(
            value = draft.latitude,
            onValueChange = { value -> onDraftChange { it.copy(latitude = value) } },
            label = { Text("Latitude") },
            singleLine = true,
            isError = coordinatesError != null,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
            colors = zeroAssistOutlinedTextFieldColors(),
            modifier = Modifier.weight(1f),
        )
        OutlinedTextField(
            value = draft.longitude,
            onValueChange = { value -> onDraftChange { it.copy(longitude = value) } },
            label = { Text("Longitude") },
            singleLine = true,
            isError = coordinatesError != null,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
            colors = zeroAssistOutlinedTextFieldColors(),
            modifier = Modifier.weight(1f),
        )
    }
    coordinatesError?.let { message ->
        Text(
            text = message,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.error,
        )
    }
    Spacer(modifier = Modifier.height(8.dp))
    OutlinedTextField(
        value = draft.radiusMeters,
        onValueChange = { value -> onDraftChange { it.copy(radiusMeters = value) } },
        label = { Text("Radius (meters)") },
        singleLine = true,
        isError = radiusError != null,
        supportingText =
            if (radiusError != null) {
                { Text(radiusError) }
            } else {
                null
            },
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
        colors = zeroAssistOutlinedTextFieldColors(),
        modifier = Modifier.fillMaxWidth(),
    )
    Spacer(modifier = Modifier.height(8.dp))
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        FilterChip(
            selected = draft.locationEnter,
            onClick = { onDraftChange { it.copy(locationEnter = true) } },
            label = { Text("On arrival") },
        )
        FilterChip(
            selected = !draft.locationEnter,
            onClick = { onDraftChange { it.copy(locationEnter = false) } },
            label = { Text("On departure") },
        )
    }
    TriggerNotArmedNote()
}

@Composable
private fun ActionSection(
    draft: RoutineDraft,
    errors: Map<RoutineDraftError, String>,
    agents: List<Agent>,
    onDraftChange: ((RoutineDraft) -> RoutineDraft) -> Unit,
) {
    SectionHeader(title = "Action")
    AgentPicker(
        agents = agents,
        selectedAgentId = draft.agentId,
        onAgentSelected = { agentId -> onDraftChange { it.copy(agentId = agentId) } },
    )
    Spacer(modifier = Modifier.height(8.dp))
    val promptError = fieldError(errors, RoutineDraftError.PROMPT_REQUIRED, RoutineDraftError.PROMPT_TOO_LONG)
    OutlinedTextField(
        value = draft.promptTemplate,
        onValueChange = { value -> onDraftChange { it.copy(promptTemplate = value) } },
        label = { Text("Prompt") },
        minLines = 4,
        isError = promptError != null,
        supportingText = {
            Text(promptError ?: "Use {{date}}, {{time}}, or {{trigger.type}} placeholders")
        },
        colors = zeroAssistOutlinedTextFieldColors(),
        modifier = Modifier.fillMaxWidth(),
    )
    Spacer(modifier = Modifier.height(8.dp))
    Text(text = "Result notification", style = MaterialTheme.typography.bodyMedium)
    Spacer(modifier = Modifier.height(4.dp))
    NotifyPolicyChips(
        selected = draft.notifyPolicy,
        onPolicySelected = { policy -> onDraftChange { it.copy(notifyPolicy = policy) } },
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun NotifyPolicyChips(
    selected: RoutineNotifyPolicy,
    onPolicySelected: (RoutineNotifyPolicy) -> Unit,
) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        NOTIFY_POLICY_OPTIONS.forEach { (policy, label) ->
            FilterChip(
                selected = selected == policy,
                onClick = { onPolicySelected(policy) },
                label = { Text(label) },
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ConstraintsSection(
    draft: RoutineDraft,
    errors: Map<RoutineDraftError, String>,
    onDraftChange: ((RoutineDraft) -> RoutineDraft) -> Unit,
) {
    SectionHeader(title = "Constraints")
    Text(text = "Active days", style = MaterialTheme.typography.bodyMedium)
    Spacer(modifier = Modifier.height(4.dp))
    DayOfWeekChips(
        selected = draft.activeDays,
        contentDescriptionPrefix = "Active day",
        onToggle = { day ->
            onDraftChange { current ->
                current.copy(activeDays = current.activeDays.toggleDay(day))
            }
        },
    )
    fieldError(errors, RoutineDraftError.ACTIVE_DAYS_REQUIRED)?.let { message ->
        Text(
            text = message,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.error,
        )
    }
    Spacer(modifier = Modifier.height(8.dp))
    SettingsToggleRow(
        title = "Limit active hours",
        subtitle = "Only run inside this local time window",
        checked = draft.activeHoursEnabled,
        onCheckedChange = { enabled -> onDraftChange { it.copy(activeHoursEnabled = enabled) } },
        contentDescription = "Limit active hours",
    )
    if (draft.activeHoursEnabled) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            HourDropdown(
                label = "From",
                selectedHour = draft.activeHoursStart,
                onHourSelected = { hour -> onDraftChange { it.copy(activeHoursStart = hour) } },
                modifier = Modifier.weight(1f),
            )
            HourDropdown(
                label = "To",
                selectedHour = draft.activeHoursEnd,
                onHourSelected = { hour -> onDraftChange { it.copy(activeHoursEnd = hour) } },
                modifier = Modifier.weight(1f),
            )
        }
        fieldError(errors, RoutineDraftError.ACTIVE_HOURS_INVALID)?.let { message ->
            Text(
                text = message,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.error,
            )
        }
    }
    Spacer(modifier = Modifier.height(8.dp))
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        val minIntervalError = fieldError(errors, RoutineDraftError.MIN_INTERVAL_INVALID)
        OutlinedTextField(
            value = draft.minIntervalMinutes,
            onValueChange = { value -> onDraftChange { it.copy(minIntervalMinutes = value) } },
            label = { Text("Cooldown (min)") },
            singleLine = true,
            isError = minIntervalError != null,
            supportingText =
                if (minIntervalError != null) {
                    { Text(minIntervalError) }
                } else {
                    null
                },
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
            colors = zeroAssistOutlinedTextFieldColors(),
            modifier = Modifier.weight(1f),
        )
        val maxRunsError = fieldError(errors, RoutineDraftError.MAX_RUNS_INVALID)
        OutlinedTextField(
            value = draft.maxRunsPerDay,
            onValueChange = { value -> onDraftChange { it.copy(maxRunsPerDay = value) } },
            label = { Text("Max runs/day") },
            singleLine = true,
            isError = maxRunsError != null,
            supportingText =
                if (maxRunsError != null) {
                    { Text(maxRunsError) }
                } else {
                    null
                },
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
            colors = zeroAssistOutlinedTextFieldColors(),
            modifier = Modifier.weight(1f),
        )
    }
    SettingsToggleRow(
        title = "Require charging",
        subtitle = "Skip runs while on battery",
        checked = draft.requireCharging,
        onCheckedChange = { value -> onDraftChange { it.copy(requireCharging = value) } },
        contentDescription = "Require charging",
    )
    SettingsToggleRow(
        title = "Require network",
        subtitle = "Skip runs while offline",
        checked = draft.requireNetwork,
        onCheckedChange = { value -> onDraftChange { it.copy(requireNetwork = value) } },
        contentDescription = "Require network",
    )
}

@Composable
private fun SaveButton(
    isEditing: Boolean,
    onSave: () -> Unit,
) {
    Button(
        onClick = onSave,
        modifier =
            Modifier
                .fillMaxWidth()
                .defaultMinSize(minHeight = 56.dp)
                .semantics { contentDescription = "Save routine" },
    ) {
        Text(
            text = if (isEditing) "Save Changes" else "Create Routine",
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.SemiBold,
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun DayOfWeekChips(
    selected: Set<Int>,
    contentDescriptionPrefix: String,
    onToggle: (Int) -> Unit,
) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        WEEKDAY_OPTIONS.forEach { (day, label) ->
            val isSelected = day in selected
            FilterChip(
                selected = isSelected,
                onClick = { onToggle(day) },
                label = { Text(label) },
                modifier =
                    Modifier.semantics {
                        contentDescription =
                            "$contentDescriptionPrefix $label, " +
                                if (isSelected) "selected" else "not selected"
                    },
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun AgentPicker(
    agents: List<Agent>,
    selectedAgentId: String?,
    onAgentSelected: (String?) -> Unit,
) {
    var expanded by remember { mutableStateOf(false) }
    val selectedLabel =
        selectedAgentId
            ?.let { id -> agents.firstOrNull { it.id == id }?.name }
            ?: MASTER_AGENT_LABEL

    ExposedDropdownMenuBox(
        expanded = expanded,
        onExpandedChange = { expanded = !expanded },
    ) {
        OutlinedTextField(
            value = selectedLabel,
            onValueChange = {},
            readOnly = true,
            label = { Text("Agent") },
            trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = expanded) },
            colors = zeroAssistOutlinedTextFieldColors(),
            modifier =
                Modifier
                    .menuAnchor(MenuAnchorType.PrimaryNotEditable)
                    .fillMaxWidth(),
        )
        ExposedDropdownMenu(
            expanded = expanded,
            onDismissRequest = { expanded = false },
        ) {
            DropdownMenuItem(
                text = { Text(MASTER_AGENT_LABEL) },
                onClick = {
                    onAgentSelected(null)
                    expanded = false
                },
            )
            agents.forEach { agent ->
                val suffix = if (agent.isEnabled) "" else " (disabled)"
                DropdownMenuItem(
                    text = { Text(agent.name + suffix) },
                    onClick = {
                        onAgentSelected(agent.id)
                        expanded = false
                    },
                )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun HourDropdown(
    label: String,
    selectedHour: Int,
    onHourSelected: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    var expanded by remember { mutableStateOf(false) }
    ExposedDropdownMenuBox(
        expanded = expanded,
        onExpandedChange = { expanded = !expanded },
        modifier = modifier,
    ) {
        OutlinedTextField(
            value = RoutineSummaryFormatter.formatHour(selectedHour),
            onValueChange = {},
            readOnly = true,
            label = { Text(label) },
            trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = expanded) },
            colors = zeroAssistOutlinedTextFieldColors(),
            modifier =
                Modifier
                    .menuAnchor(MenuAnchorType.PrimaryNotEditable)
                    .fillMaxWidth(),
        )
        ExposedDropdownMenu(
            expanded = expanded,
            onDismissRequest = { expanded = false },
        ) {
            RoutineEditorValidator.VALID_HOURS.forEach { hour ->
                DropdownMenuItem(
                    text = { Text(RoutineSummaryFormatter.formatHour(hour)) },
                    onClick = {
                        onHourSelected(hour)
                        expanded = false
                    },
                )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun RoutineTimePickerDialog(
    initialMinuteOfDay: Int,
    onConfirm: (Int) -> Unit,
    onDismiss: () -> Unit,
) {
    val state =
        rememberTimePickerState(
            initialHour = (initialMinuteOfDay / MINUTES_PER_HOUR).coerceIn(0, MAX_HOUR),
            initialMinute = (initialMinuteOfDay % MINUTES_PER_HOUR).coerceIn(0, MAX_MINUTE),
            is24Hour = true,
        )
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Time of day") },
        text = { TimeInput(state = state) },
        confirmButton = {
            TextButton(
                onClick = {
                    onConfirm(state.hour * MINUTES_PER_HOUR + state.minute)
                    onDismiss()
                },
            ) {
                Text("Set")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Cancel")
            }
        },
    )
}

@Composable
private fun TriggerNotArmedNote() {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.padding(top = 8.dp),
    ) {
        Icon(
            imageVector = Icons.Outlined.Info,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.tertiary,
            modifier = Modifier.size(16.dp),
        )
        Spacer(modifier = Modifier.width(6.dp))
        Text(
            text = "Trigger not armed yet — this trigger type arrives in a later update.",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.tertiary,
        )
    }
}

private fun Set<Int>.toggleDay(day: Int): Set<Int> =
    if (day in this) this - day else this + day

private fun fieldError(errors: Map<RoutineDraftError, String>, vararg keys: RoutineDraftError): String? =
    keys.firstNotNullOfOrNull { errors[it] }

private val WEEKDAY_OPTIONS: List<Pair<Int, String>> =
    listOf(
        1 to "Mon",
        2 to "Tue",
        3 to "Wed",
        4 to "Thu",
        5 to "Fri",
        6 to "Sat",
        7 to "Sun",
    )

private val TRIGGER_KIND_OPTIONS: List<Pair<RoutineTriggerKind, String>> =
    listOf(
        RoutineTriggerKind.TIME to "Time",
        RoutineTriggerKind.CHARGING to "Charging",
        RoutineTriggerKind.APP_OPENED to "App opened",
        RoutineTriggerKind.NOTIFICATION_POSTED to "Notification",
        RoutineTriggerKind.LOCATION to "Location",
    )

private val NOTIFY_POLICY_OPTIONS: List<Pair<RoutineNotifyPolicy, String>> =
    listOf(
        RoutineNotifyPolicy.SUMMARY to "Summary",
        RoutineNotifyPolicy.FULL to "Full result",
        RoutineNotifyPolicy.SILENT to "Silent",
    )

private const val MASTER_AGENT_LABEL = "Default agent (master when enabled)"
private const val MINUTES_PER_HOUR = 60
private const val MAX_HOUR = 23
private const val MAX_MINUTE = 59
