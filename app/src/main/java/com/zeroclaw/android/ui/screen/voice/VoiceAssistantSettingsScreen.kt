/*
 * Copyright 2026 Zero-Assist Community
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 */

package com.zeroclaw.android.ui.screen.voice

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.OpenableColumns
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.automirrored.outlined.OpenInNew
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.RadioButtonUnchecked
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.outlined.CloudDownload
import androidx.compose.material.icons.outlined.FileUpload
import androidx.compose.material.icons.outlined.GraphicEq
import androidx.compose.material.icons.outlined.Insights
import androidx.compose.material.icons.outlined.Layers
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.zeroclaw.android.ZeroClawApplication
import com.zeroclaw.android.ui.theme.ZeroAssistSpacing
import com.zeroclaw.android.model.VoiceImportState
import com.zeroclaw.android.model.VoiceModel
import com.zeroclaw.android.model.VoiceModelStatus
import com.zeroclaw.android.model.VoicePreviewState
import com.zeroclaw.android.service.DefaultAssistantSettingsLauncher
import com.zeroclaw.android.service.LocalSpeechEngineStatus
import com.zeroclaw.android.service.LocalVoiceCatalogRepository
import com.zeroclaw.android.service.VoicePackageImportFile
import com.zeroclaw.android.service.VoicePerformanceMode
import com.zeroclaw.android.service.VoiceTurnBenchmarkStatus
import com.zeroclaw.android.service.VoiceTurnTraceSnapshot

@Composable
fun VoiceAssistantSettingsScreen(
    edgeMargin: Dp,
    viewModel: VoiceAssistantViewModel,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val voices by viewModel.voices.collectAsStateWithLifecycle()
    val selectedVoiceId by viewModel.selectedVoiceId.collectAsStateWithLifecycle()
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val previewState by viewModel.previewState.collectAsStateWithLifecycle()
    val importState by viewModel.importState.collectAsStateWithLifecycle()
    val voicePerformanceMode by viewModel.voicePerformanceMode.collectAsStateWithLifecycle()
    LaunchedEffect(viewModel) {
        viewModel.activateVoiceSettingsStatus()
    }
    val importVoiceLauncher =
        rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris: List<Uri> ->
            if (uris.isEmpty()) return@rememberLauncherForActivityResult
            val files =
                uris.map { uri ->
                    runCatching {
                        context.contentResolver.takePersistableUriPermission(
                            uri,
                            Intent.FLAG_GRANT_READ_URI_PERMISSION,
                        )
                    }
                    val fileInfo = voiceFileInfo(context, uri)
                    VoicePackageImportFile(
                        displayName = fileInfo.displayName,
                        sourceUri = uri.toString(),
                        declaredSizeBytes = fileInfo.sizeBytes,
                    )
                }
            viewModel.importVoiceFiles(files)
        }

    Column(
        modifier =
            modifier
                .fillMaxSize()
                .padding(horizontal = edgeMargin)
                .verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(ZeroAssistSpacing.Medium),
    ) {
        Spacer(modifier = Modifier.height(8.dp))
        Button(
            onClick = viewModel::openAssistant,
            modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp),
            colors = ButtonDefaults.buttonColors(
                containerColor = MaterialTheme.colorScheme.onBackground,
                contentColor = MaterialTheme.colorScheme.background,
            ),
        ) {
            Icon(Icons.Default.Mic, contentDescription = null, modifier = Modifier.size(20.dp))
            Spacer(Modifier.size(8.dp))
            Text("Open assistant")
        }
        VoiceOverlaySettings()
        WakeProfileCard(
            detector = (context.applicationContext as ZeroClawApplication).voiceWakeupDetector,
            enabled = uiState.wakeupEnabled,
            onEnabled = viewModel::setWakeupEnabled,
        )
        Card(
            shape = RoundedCornerShape(12.dp),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        ) {
            VoiceSettingsSection(
                icon = Icons.AutoMirrored.Filled.VolumeUp,
                title = "Assistant voice",
                summary = uiState.selectedVoice?.displayName ?: "Text only · Choose a voice for spoken replies",
            ) {
                val app = context.applicationContext as ZeroClawApplication
                val phoneStatus by app.phoneSpeechDriver.status.collectAsStateWithLifecycle()
                when (phoneStatus) {
                    LocalSpeechEngineStatus.Initializing -> Text("Checking for offline phone voices…")
                    LocalSpeechEngineStatus.Ready -> Unit
                    else -> Text("No offline English phone voice available. Choose a local voice below.")
                }
                if (selectedVoiceId != null) {
                    TextButton(onClick = viewModel::selectTextOnly) { Text("Use text only") }
                }
                PreviewStateText(previewState = previewState)
                voices.forEach { voice ->
                    VoiceModelCard(
                        voice = voice,
                        selected = voice.id == selectedVoiceId,
                        previewState = previewState,
                        onDownload = { viewModel.downloadVoice(voice.id) },
                        onSelect = { viewModel.selectVoice(voice.id) },
                        onPreview = {
                            if ((previewState as? VoicePreviewState.Speaking)?.voiceId == voice.id) {
                                viewModel.stopPreview()
                            } else {
                                viewModel.previewVoice(voice.id)
                            }
                        },
                        onDelete = { viewModel.deleteVoice(voice.id) },
                    )
                }
                ImportVoiceCard(
                    importState = importState,
                    onImport = { importVoiceLauncher.launch(arrayOf("*/*")) },
                )
            }
            VoiceSettingsSection(
                icon = Icons.Outlined.GraphicEq,
                title = "Speech mode",
                summary = "${voicePerformanceMode.displayLabel()} · ${voicePerformanceMode.summaryText()}",
            ) {
                VoicePerformanceCard(voicePerformanceMode, viewModel::setVoicePerformanceMode)
            }
            ListItem(
                headlineContent = { Text("Default assistant") },
                leadingContent = { Icon(Icons.Outlined.Settings, contentDescription = null) },
                trailingContent = { Icon(Icons.AutoMirrored.Outlined.OpenInNew, contentDescription = null) },
                modifier = Modifier.clickable(role = Role.Button) { DefaultAssistantSettingsLauncher.open(context) },
            )
            VoiceSettingsSection(icon = Icons.Outlined.Insights, title = "Voice diagnostics") {
                val turns by viewModel.voiceDiagnostics.collectAsStateWithLifecycle()
                VoiceDiagnosticsCard(turns, viewModel::clearVoiceDiagnostics)
            }
        }
        Spacer(modifier = Modifier.height(24.dp))
    }
}

@Composable
internal fun VoiceOverlaySettings() {
    val context = LocalContext.current
    var allowed by remember { mutableStateOf(false) }
    var unavailable by remember { mutableStateOf(false) }
    LifecycleResumeEffect(context) {
        allowed = Settings.canDrawOverlays(context)
        onPauseOrDispose {}
    }
    Card(
        shape = RoundedCornerShape(12.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
    ) {
        ListItem(
            headlineContent = { Text("Display over other apps") },
            supportingContent = {
                Text(
                    when {
                        unavailable -> "Open Android Settings → Special app access → Display over other apps → Zero-Assist."
                        allowed -> "Allowed. With hands-free wake-up on, the assistant appears above other apps while unlocked."
                        else -> "Allow Zero-Assist to show the voice panel over other apps. Otherwise, tap the notification to review."
                    },
                )
            },
            leadingContent = { Icon(Icons.Outlined.Layers, contentDescription = null) },
            trailingContent = { Icon(Icons.AutoMirrored.Outlined.OpenInNew, contentDescription = null) },
            modifier = Modifier.clickable(role = Role.Button) {
                val intent = Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:${context.packageName}"))
                unavailable = runCatching { context.startActivity(intent) }
                    .recoverCatching { context.startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION)) }
                    .isFailure
            },
        )
    }
}

@Composable
private fun VoiceSettingsSection(
    icon: ImageVector,
    title: String,
    summary: String? = null,
    content: @Composable () -> Unit,
) {
    var expanded by rememberSaveable { mutableStateOf(false) }
    ListItem(
        headlineContent = { Text(title) },
        supportingContent = summary?.let { { Text(it) } },
        leadingContent = { Icon(icon, contentDescription = null) },
        trailingContent = {
            Icon(if (expanded) Icons.Filled.ExpandLess else Icons.Filled.ExpandMore, contentDescription = null)
        },
        modifier = Modifier
            .semantics { stateDescription = if (expanded) "Expanded" else "Collapsed" }
            .clickable(role = Role.Button) { expanded = !expanded },
    )
    if (expanded) {
        Column(
            Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) { content() }
    }
}

@Composable
private fun VoicePerformanceCard(
    selectedMode: VoicePerformanceMode,
    onModeSelected: (VoicePerformanceMode) -> Unit,
) {
    val modeRows =
        listOf(
            listOf(VoicePerformanceMode.AUTO, VoicePerformanceMode.FAST),
            listOf(VoicePerformanceMode.BALANCED, VoicePerformanceMode.QUALITY),
        )
    Card(
        shape = RoundedCornerShape(8.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.padding(ZeroAssistSpacing.Large),
            verticalArrangement = Arrangement.spacedBy(ZeroAssistSpacing.Medium),
        ) {
            modeRows.forEach { modes ->
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(ZeroAssistSpacing.Small),
                ) {
                    modes.forEach { mode ->
                        val selected = mode == selectedMode
                        if (selected) {
                            Button(
                                onClick = { onModeSelected(mode) },
                                modifier = Modifier.weight(1f),
                            ) {
                                Text(text = mode.displayLabel())
                            }
                        } else {
                            OutlinedButton(
                                onClick = { onModeSelected(mode) },
                                modifier = Modifier.weight(1f),
                            ) {
                                Text(text = mode.displayLabel())
                            }
                        }
                    }
                }
            }
        }
    }
}

private fun VoicePerformanceMode.displayLabel(): String =
    when (this) {
        VoicePerformanceMode.AUTO -> "Auto"
        VoicePerformanceMode.FAST -> "Fast"
        VoicePerformanceMode.BALANCED -> "Balanced"
        VoicePerformanceMode.QUALITY -> "Quality"
    }

private fun VoicePerformanceMode.summaryText(): String =
    when (this) {
        VoicePerformanceMode.AUTO -> "Device-aware routing"
        VoicePerformanceMode.FAST -> "Fastest response"
        VoicePerformanceMode.BALANCED -> "Speed with local voice"
        VoicePerformanceMode.QUALITY -> "Best local voice"
    }

@Composable
private fun VoiceDiagnosticsCard(
    turns: List<VoiceTurnTraceSnapshot>,
    onClear: () -> Unit,
) {
    Card(
        shape = RoundedCornerShape(8.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.padding(ZeroAssistSpacing.Large),
            verticalArrangement = Arrangement.spacedBy(ZeroAssistSpacing.Medium),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Last voice turns",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Text(
                        text = "${turns.size} recorded",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                TextButton(
                    onClick = onClear,
                    enabled = turns.isNotEmpty(),
                ) {
                    Text("Clear")
                }
            }

            if (turns.isEmpty()) {
                Text(
                    text = "No voice turns recorded yet.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            } else {
                turns.forEach { turn ->
                    VoiceTurnSummary(turn = turn)
                }
            }
        }
    }
}

@Composable
private fun VoiceTurnSummary(turn: VoiceTurnTraceSnapshot) {
    val benchmark = turn.benchmark
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(ZeroAssistSpacing.XSmall),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = turn.id.takeLast(12),
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.weight(1f),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = turn.outcome ?: turn.latestEvent?.event.orEmpty(),
                style = MaterialTheme.typography.labelMedium,
                color =
                    if (turn.outcome == null || turn.outcome == "success") {
                        MaterialTheme.colorScheme.primary
                    } else {
                        MaterialTheme.colorScheme.error
                    },
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Text(
            text =
                "${turn.source} | ${formatDurationMs(turn.durationMs)} | " +
                    "${turn.events.size} events | ${benchmark.summary}",
            style = MaterialTheme.typography.bodySmall,
            color =
                when (benchmark.status) {
                    VoiceTurnBenchmarkStatus.FAST -> MaterialTheme.colorScheme.primary
                    VoiceTurnBenchmarkStatus.SLOW -> MaterialTheme.colorScheme.tertiary
                    VoiceTurnBenchmarkStatus.FAILED -> MaterialTheme.colorScheme.error
                    VoiceTurnBenchmarkStatus.INCOMPLETE -> MaterialTheme.colorScheme.onSurfaceVariant
                },
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        turn.events.takeLast(4).forEach { event ->
            val detail = event.detail?.let { " | $it" }.orEmpty()
            Text(
                text = "${formatDurationMs(event.elapsedMs)}  ${event.event}$detail",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun VoiceModelCard(
    voice: VoiceModel,
    selected: Boolean,
    previewState: VoicePreviewState,
    onDownload: () -> Unit,
    onSelect: () -> Unit,
    onPreview: () -> Unit,
    onDelete: () -> Unit,
) {
    val phoneVoice = voice.id == LocalVoiceCatalogRepository.PHONE_VOICE_ID
    Card(
        shape = RoundedCornerShape(8.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.padding(ZeroAssistSpacing.Large),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    imageVector =
                        if (selected) {
                            Icons.Filled.CheckCircle
                        } else {
                            Icons.Filled.RadioButtonUnchecked
                        },
                    contentDescription = null,
                    tint =
                        if (selected) {
                            MaterialTheme.colorScheme.primary
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        },
                    modifier = Modifier.size(24.dp),
                )
                Column(
                    modifier =
                        Modifier
                            .weight(1f)
                            .padding(start = ZeroAssistSpacing.Medium),
                ) {
                    Text(
                        text = voice.displayName,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Text(
                        text = if (phoneVoice) "Offline · ${voice.localeTag}" else
                            "${voice.toneLabel} | ${voice.localeTag} | ${formatSize(voice.sizeBytes)}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            Text(
                text = voice.description,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                text = statusText(voice.status),
                style = MaterialTheme.typography.labelMedium,
                color =
                    if (voice.status == VoiceModelStatus.Installed) {
                        MaterialTheme.colorScheme.primary
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    },
            )

            Row(
                horizontalArrangement = Arrangement.spacedBy(ZeroAssistSpacing.Small),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                val isSpeaking =
                    previewState is VoicePreviewState.Speaking &&
                        previewState.voiceId == voice.id
                when (voice.status) {
                    VoiceModelStatus.AvailableForDownload,
                    is VoiceModelStatus.Failed -> {
                        Button(onClick = onDownload) {
                            Icon(
                                imageVector = Icons.Outlined.CloudDownload,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp),
                            )
                            Spacer(modifier = Modifier.size(8.dp))
                            Text("Download")
                        }
                    }
                    is VoiceModelStatus.Downloading -> {
                        Button(
                            onClick = {},
                            enabled = false,
                        ) {
                            Text("Downloading")
                        }
                    }
                    VoiceModelStatus.Installed -> {
                        IconButton(onClick = onPreview) {
                            Icon(
                                if (isSpeaking) Icons.Filled.Stop else Icons.Filled.PlayArrow,
                                contentDescription = if (isSpeaking) "Stop preview" else "Preview ${voice.displayName}",
                            )
                        }
                        TextButton(
                            onClick = onSelect,
                            enabled = !selected,
                        ) {
                            Text(if (selected) "Selected" else "Select")
                        }
                        Spacer(Modifier.weight(1f))
                        if (!phoneVoice) {
                            IconButton(onClick = onDelete) {
                                Icon(
                                    imageVector = Icons.Filled.Delete,
                                    contentDescription = "Delete ${voice.displayName}",
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun PreviewStateText(previewState: VoicePreviewState) {
    val message =
        when (previewState) {
            VoicePreviewState.Idle -> return
            is VoicePreviewState.Speaking -> "Playing local preview"
            is VoicePreviewState.Completed -> "Preview finished"
            is VoicePreviewState.Unavailable -> previewState.message
            is VoicePreviewState.Failed -> previewState.message
        }
    Text(
        text = message,
        style = MaterialTheme.typography.bodySmall,
        color =
            when (previewState) {
                is VoicePreviewState.Failed,
                is VoicePreviewState.Unavailable -> MaterialTheme.colorScheme.error
                else -> MaterialTheme.colorScheme.onSurfaceVariant
            },
        modifier = Modifier.fillMaxWidth(),
    )
}

@Composable
private fun ImportVoiceCard(
    importState: VoiceImportState,
    onImport: () -> Unit,
) {
    Card(
        shape = RoundedCornerShape(8.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier.padding(ZeroAssistSpacing.Large),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                imageVector = Icons.Outlined.FileUpload,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(24.dp),
            )
            Column(
                modifier =
                    Modifier
                        .weight(1f)
                        .padding(horizontal = ZeroAssistSpacing.Medium),
            ) {
                Text(
                    text = "Import voice",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                )
                Text(
                    text = importStateText(importState),
                    style = MaterialTheme.typography.bodySmall,
                    color =
                        if (importState is VoiceImportState.Failed) {
                            MaterialTheme.colorScheme.error
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        },
                )
            }
            OutlinedButton(
                onClick = onImport,
                enabled = importState != VoiceImportState.Importing,
            ) {
                Text(if (importState == VoiceImportState.Importing) "Importing" else "Import")
            }
        }
    }
}

private fun importStateText(importState: VoiceImportState): String =
    when (importState) {
        VoiceImportState.Idle -> "Select a .voicepkg/.zip, or both .onnx and .onnx.json."
        VoiceImportState.Importing -> "Copying voice into app-private storage."
        is VoiceImportState.Imported -> "${importState.displayName} is stored on this phone."
        is VoiceImportState.Failed -> importState.message
    }

private fun statusText(status: VoiceModelStatus): String =
    when (status) {
        VoiceModelStatus.AvailableForDownload -> "Available to download"
        is VoiceModelStatus.Downloading -> "Download queued"
        is VoiceModelStatus.Failed -> "Failed: ${status.reason}"
        VoiceModelStatus.Installed -> "Installed on phone"
    }

private fun formatSize(bytes: Long): String {
    val megabytes = bytes / (1024L * 1024L)
    return "${megabytes}MB"
}

private fun formatDurationMs(milliseconds: Long): String =
    if (milliseconds >= 1_000L) {
        "${milliseconds / 1_000L}.${(milliseconds % 1_000L) / 100L}s"
    } else {
        "${milliseconds}ms"
    }

private data class VoiceFileInfo(
    val displayName: String,
    val sizeBytes: Long,
)

private fun voiceFileInfo(
    context: Context,
    uri: Uri,
): VoiceFileInfo {
    var displayName = uri.lastPathSegment?.substringAfterLast('/') ?: "Imported Voice"
    var sizeBytes = 0L
    context.contentResolver
        .query(
            uri,
            arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE),
            null,
            null,
            null,
        )?.use { cursor ->
            if (cursor.moveToFirst()) {
                val nameIndex = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                val sizeIndex = cursor.getColumnIndex(OpenableColumns.SIZE)
                if (nameIndex >= 0) {
                    displayName = cursor.getString(nameIndex) ?: displayName
                }
                if (sizeIndex >= 0) {
                    sizeBytes = cursor.getLong(sizeIndex).coerceAtLeast(0L)
                }
            }
        }
    return VoiceFileInfo(
        displayName = displayName.ifBlank { "Imported Voice" },
        sizeBytes = sizeBytes,
    )
}
