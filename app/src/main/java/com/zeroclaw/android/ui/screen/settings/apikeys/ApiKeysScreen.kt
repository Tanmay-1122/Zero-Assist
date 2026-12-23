/*
 * Copyright 2026 Zero-Assist Community
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 */

@file:Suppress("MatchingDeclarationName")

package com.zeroclaw.android.ui.screen.settings.apikeys

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Sync
import androidx.compose.material.icons.filled.Verified
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material.icons.outlined.FileDownload
import androidx.compose.material.icons.outlined.FileUpload
import androidx.compose.material.icons.outlined.Key
import androidx.compose.material.icons.outlined.Memory
import androidx.compose.material.icons.outlined.Upload
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.zeroclaw.android.data.ProviderRegistry
import com.zeroclaw.android.data.StorageHealth
import com.zeroclaw.android.data.repository.canonicalProviderId
import com.zeroclaw.android.data.validation.ProviderValidator
import com.zeroclaw.android.data.validation.ValidationResult
import com.zeroclaw.android.model.ApiKey
import com.zeroclaw.android.model.KeyStatus
import com.zeroclaw.android.model.ProviderCategory
import com.zeroclaw.android.model.ProviderInfo
import com.zeroclaw.android.model.isOAuthToken
import com.zeroclaw.android.service.EngineState
import com.zeroclaw.android.ui.component.ErrorCard
import com.zeroclaw.android.ui.component.MaskedText
import com.zeroclaw.android.ui.component.SetupBottomSheet
import com.zeroclaw.android.ui.component.setup.ValidationIndicator
import java.text.DateFormat
import java.util.Date
import kotlinx.coroutines.launch

/** Minimum passphrase length required for export/import operations. */
private const val MIN_PASSPHRASE_LENGTH = 8

/** Number of trailing key characters used to identify a key in content descriptions. */
private const val KEY_SUFFIX_LENGTH = 4

/**
 * Aggregated state for the API keys content composable.
 *
 * @property keys List of stored API keys.
 * @property revealedKeyId ID of the currently revealed key, or null.
 * @property corruptCount Number of corrupted keys detected.
 * @property unusedKeyIds Set of key IDs not used by any agent.
 * @property unreachableKeyIds Set of key IDs whose base URL failed a reachability probe.
 * @property storageHealth Current encrypted storage health status.
 */
data class ApiKeysState(
    val keys: List<ApiKey>,
    val revealedKeyId: String?,
    val corruptCount: Int,
    val unusedKeyIds: Set<String>,
    val unreachableKeyIds: Set<String>,
    val storageHealth: StorageHealth,
)

/**
 * All keys stored for a single provider, used by the expandable provider list.
 *
 * @property providerId Canonical provider identifier.
 * @property displayName Human-readable provider name.
 * @property keys Keys stored for the provider, newest first.
 */
private data class ProviderKeyGroup(
    val providerId: String,
    val displayName: String,
    val keys: List<ApiKey>,
)

/**
 * API key list screen with masked display and action buttons.
 *
 * Thin stateful wrapper that collects ViewModel flows and delegates
 * rendering to [ApiKeysContent].
 *
 * @param onNavigateToDetail Navigate to the key detail/add screen.
 * @param onRequestBiometric Callback to request PIN authentication
 *   for revealing a key.
 * @param onExportResult Callback invoked with the encrypted export payload
 *   so the caller can share or save it.
 * @param onImportCredentials Callback to open the file picker for
 *   importing a Claude Code `.credentials.json` file.
 * @param onNavigateToOnDeviceModels Callback to navigate to the on-device models screen.
 * @param onOnDeviceSelected Callback when the user selects on-device AI as the active connection.
 * @param onNavigateToAddKeyForProvider Callback to add a key for a specific provider.
 * @param onSetActiveKey Callback to make a stored key the active credential.
 * @param edgeMargin Horizontal padding based on window width size class.
 * @param apiKeysViewModel The [ApiKeysViewModel] for key management.
 * @param modifier Modifier applied to the root layout.
 */
@Suppress("LongParameterList")
@Composable
fun ApiKeysScreen(
    onNavigateToDetail: (String?) -> Unit,
    onRequestBiometric: (keyId: String) -> Unit,
    onExportResult: (String) -> Unit,
    onImportCredentials: () -> Unit,
    onNavigateToOnDeviceModels: () -> Unit = {},
    onOnDeviceSelected: () -> Unit = {},
    onNavigateToAddKeyForProvider: (String) -> Unit = {},
    onSetActiveKey: (String) -> Unit = {},
    edgeMargin: Dp,
    apiKeysViewModel: ApiKeysViewModel = viewModel(),
    modifier: Modifier = Modifier,
) {
    val keys by apiKeysViewModel.keys.collectAsStateWithLifecycle()
    val revealedKeyId by apiKeysViewModel.revealedKeyId.collectAsStateWithLifecycle()
    val snackbarMessage by apiKeysViewModel.snackbarMessage.collectAsStateWithLifecycle()
    val corruptCount by apiKeysViewModel.corruptKeyCount.collectAsStateWithLifecycle()
    val unusedKeyIds by apiKeysViewModel.unusedKeyIds.collectAsStateWithLifecycle()
    val unreachableKeyIds by apiKeysViewModel.unreachableKeyIds.collectAsStateWithLifecycle()
    val showSheet by apiKeysViewModel.showHotReloadSheet.collectAsStateWithLifecycle()
    val onDeviceEngineState by apiKeysViewModel.onDeviceEngineState.collectAsStateWithLifecycle()
    val onDeviceLoadedModelId by apiKeysViewModel.onDeviceLoadedModelId.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }

    LaunchedEffect(Unit) {
        apiKeysViewModel.probeStoredConnections()
    }

    LaunchedEffect(snackbarMessage) {
        snackbarMessage?.let { message ->
            snackbarHostState.showSnackbar(message)
            apiKeysViewModel.dismissSnackbar()
        }
    }

    if (showSheet) {
        SetupBottomSheet(
            progressFlow = apiKeysViewModel.hotReloadProgress,
            onDismiss = apiKeysViewModel::dismissHotReloadSheet,
        )
    }

    ApiKeysContent(
        state =
            ApiKeysState(
                keys = keys,
                revealedKeyId = revealedKeyId,
                corruptCount = corruptCount,
                unusedKeyIds = unusedKeyIds,
                unreachableKeyIds = unreachableKeyIds,
                storageHealth = apiKeysViewModel.storageHealth,
            ),
        snackbarHostState = snackbarHostState,
        edgeMargin = edgeMargin,
        onDeviceEngineState = onDeviceEngineState,
        onDeviceLoadedModelId = onDeviceLoadedModelId,
        onNavigateToDetail = onNavigateToDetail,
        onRequestBiometric = onRequestBiometric,
        onHideRevealedKey = apiKeysViewModel::hideRevealedKey,
        onDeleteKey = apiKeysViewModel::deleteKey,
        onCountAgentsForKey = apiKeysViewModel::countAgentsForKey,
        onRotateKey = apiKeysViewModel::rotateKey,
        onExportKeys = apiKeysViewModel::exportKeys,
        onImportKeys = apiKeysViewModel::importKeys,
        onShowSnackbar = apiKeysViewModel::showSnackbar,
        onExportResult = onExportResult,
        onImportCredentials = onImportCredentials,
        onNavigateToOnDeviceModels = onNavigateToOnDeviceModels,
        onOnDeviceSelected = onOnDeviceSelected,
        onNavigateToAddKeyForProvider = onNavigateToAddKeyForProvider,
        onSetActiveKey = onSetActiveKey,
        modifier = modifier,
    )
}

/**
 * Stateless API keys content composable for testing.
 *
 * @param state Aggregated API keys state snapshot.
 * @param snackbarHostState Snackbar host state for messages.
 * @param edgeMargin Horizontal padding based on window width size class.
 * @param onNavigateToDetail Navigate to key detail screen.
 * @param onRequestBiometric Request PIN auth for a key.
 * @param onHideRevealedKey Callback to hide the currently revealed key.
 * @param onDeleteKey Callback to delete a key by ID with optional agent cascade.
 * @param onCountAgentsForKey Suspend function returning the number of agents using a key's provider.
 * @param onRotateKey Callback to rotate a key with a new value.
 * @param onExportKeys Callback to export keys with a passphrase.
 * @param onImportKeys Callback to import keys from encrypted payload.
 * @param onShowSnackbar Callback to show a snackbar message.
 * @param onExportResult Callback with the encrypted export payload.
 * @param onImportCredentials Callback to open the credentials file picker.
 * @param onNavigateToAddKeyForProvider Callback to add a key for a specific provider.
 * @param onSetActiveKey Callback to make a stored key the active credential.
 * @param modifier Modifier applied to the root layout.
 */
@Suppress("CognitiveComplexMethod", "LongMethod", "LongParameterList")
@Composable
internal fun ApiKeysContent(
    state: ApiKeysState,
    snackbarHostState: SnackbarHostState,
    edgeMargin: Dp,
    onDeviceEngineState: EngineState = EngineState.UNINITIALIZED,
    onDeviceLoadedModelId: String? = null,
    onNavigateToDetail: (String?) -> Unit,
    onRequestBiometric: (keyId: String) -> Unit,
    onHideRevealedKey: () -> Unit,
    onDeleteKey: (String, Boolean) -> Unit,
    onCountAgentsForKey: suspend (String) -> Int,
    onRotateKey: (String, String) -> Unit,
    onExportKeys: (String, (String) -> Unit) -> Unit,
    onImportKeys: (String, String, (Int) -> Unit) -> Unit,
    onShowSnackbar: (String) -> Unit,
    onExportResult: (String) -> Unit,
    onImportCredentials: () -> Unit,
    onNavigateToOnDeviceModels: () -> Unit = {},
    onOnDeviceSelected: () -> Unit = {},
    onNavigateToAddKeyForProvider: (String) -> Unit = {},
    onSetActiveKey: (String) -> Unit = {},
    modifier: Modifier = Modifier,
) {
    var deleteTarget by remember { mutableStateOf<ApiKey?>(null) }
    var deleteTargetAgentCount by remember { mutableStateOf(0) }
    var rotatingKeyId by remember { mutableStateOf<String?>(null) }
    var showExportDialog by remember { mutableStateOf(false) }
    var showImportDialog by remember { mutableStateOf(false) }
    var expandedProviderIds by remember { mutableStateOf(emptySet<String>()) }
    val validationResults = remember { mutableStateMapOf<String, ValidationResult>() }
    val validationScope = rememberCoroutineScope()

    val providerGroups =
        remember(state.keys) {
            state.keys
                .groupBy { canonicalProviderId(it.provider) }
                .map { (providerId, keys) ->
                    ProviderKeyGroup(
                        providerId = providerId,
                        displayName =
                            ProviderRegistry.findById(providerId)?.displayName
                                ?: keys.first().provider,
                        keys = keys,
                    )
                }.sortedBy { it.displayName.lowercase() }
        }
    val configuredProviderIds = remember(providerGroups) { providerGroups.map { it.providerId }.toSet() }
    val availableProviders =
        remember(configuredProviderIds) {
            ProviderRegistry.allProviders
                .filter {
                    !it.internal &&
                        it.category != ProviderCategory.ON_DEVICE &&
                        it.id !in configuredProviderIds
                }.sortedBy { it.displayName.lowercase() }
        }

    LaunchedEffect(deleteTarget) {
        deleteTargetAgentCount = deleteTarget?.let { onCountAgentsForKey(it.id) } ?: 0
    }

    if (deleteTarget != null) {
        ApiKeyDeleteDialog(
            providerName = deleteTarget?.provider ?: "",
            agentCount = deleteTargetAgentCount,
            onConfirm = { alsoDeleteAgents ->
                deleteTarget?.let { onDeleteKey(it.id, alsoDeleteAgents) }
                deleteTarget = null
            },
            onDismiss = { deleteTarget = null },
        )
    }

    if (rotatingKeyId != null) {
        val rotatingKey = state.keys.find { it.id == rotatingKeyId }
        if (rotatingKey != null) {
            KeyRotateDialog(
                providerName = rotatingKey.provider,
                onConfirm = { newKey ->
                    onRotateKey(rotatingKey.id, newKey)
                    rotatingKeyId = null
                },
                onDismiss = { rotatingKeyId = null },
            )
        }
    }

    if (showExportDialog) {
        ExportPassphraseDialog(
            onConfirm = { passphrase ->
                showExportDialog = false
                onExportKeys(passphrase) { result ->
                    onExportResult(result)
                }
            },
            onDismiss = { showExportDialog = false },
        )
    }

    if (showImportDialog) {
        ImportPassphraseDialog(
            onConfirm = { payload, passphrase ->
                showImportDialog = false
                onImportKeys(payload, passphrase) { count ->
                    onShowSnackbar(
                        if (count > 0) {
                            "$count key(s) imported"
                        } else {
                            "Import failed: wrong passphrase or invalid data"
                        },
                    )
                }
            },
            onDismiss = { showImportDialog = false },
        )
    }

    Scaffold(
        snackbarHost = { SnackbarHost(snackbarHostState) },
        floatingActionButton = {
            FloatingActionButton(
                onClick = { onNavigateToDetail(null) },
                modifier =
                    Modifier.semantics {
                        contentDescription = "Add API key"
                    },
            ) {
                Icon(
                    imageVector = Icons.Filled.Add,
                    contentDescription = "Add",
                )
            }
        },
        modifier = modifier,
    ) { innerPadding ->
        // Always show the on-device card + lazy list together — the on-device
        // option is always present regardless of whether any API keys are stored.
        LazyColumn(
            modifier =
                Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
                    .padding(horizontal = edgeMargin),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            item { Spacer(modifier = Modifier.height(8.dp)) }

            // ── On-Device AI card (always at top) ──────────────────────────────
            item(key = "on_device_card", contentType = "on_device") {
                OnDeviceConnectionCard(
                    engineState = onDeviceEngineState,
                    loadedModelId = onDeviceLoadedModelId,
                    onManageModels = onNavigateToOnDeviceModels,
                    onSelect = onOnDeviceSelected,
                )
            }

            if (state.storageHealth is StorageHealth.Degraded) {
                item {
                    ErrorCard(
                        message =
                            "Encrypted storage unavailable. Keys are " +
                                "stored in memory only and will be lost when " +
                                "the app restarts.",
                        onRetry = null,
                    )
                }
            }

            if (state.storageHealth is StorageHealth.Recovered) {
                item {
                    ErrorCard(
                        message =
                            "Encrypted storage was corrupted and has " +
                                "been reset. Previously stored keys were lost.",
                        onRetry = null,
                    )
                }
            }

            if (state.corruptCount > 0) {
                item {
                    ErrorCard(
                        message =
                            "${state.corruptCount} stored key(s) could not " +
                                "be read and may be corrupted.",
                        onRetry = null,
                    )
                }
            }

            item {
                ExportImportRow(
                    hasKeys = state.keys.isNotEmpty(),
                    onExport = { showExportDialog = true },
                    onImport = { showImportDialog = true },
                    onImportCredentials = onImportCredentials,
                )
            }

            item {
                Text(
                    text = "Providers",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.padding(top = 8.dp),
                )
            }

            if (providerGroups.isEmpty()) {
                item {
                    Text(
                        text = "No API keys stored",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(vertical = 8.dp),
                    )
                }
            } else {
                items(
                    items = providerGroups,
                    key = { "provider_${it.providerId}" },
                    contentType = { "provider" },
                ) { group ->
                    ProviderKeyCard(
                        group = group,
                        expanded = group.providerId in expandedProviderIds,
                        revealedKeyId = state.revealedKeyId,
                        unusedKeyIds = state.unusedKeyIds,
                        unreachableKeyIds = state.unreachableKeyIds,
                        validationResults = validationResults,
                        onToggleExpand = {
                            expandedProviderIds =
                                if (group.providerId in expandedProviderIds) {
                                    expandedProviderIds - group.providerId
                                } else {
                                    expandedProviderIds + group.providerId
                                }
                        },
                        onAddKey = { onNavigateToAddKeyForProvider(group.providerId) },
                        onSetActive = onSetActiveKey,
                        onRevealToggle = { keyId ->
                            if (state.revealedKeyId == keyId) {
                                onHideRevealedKey()
                            } else {
                                onRequestBiometric(keyId)
                            }
                        },
                        onEdit = { keyId -> onNavigateToDetail(keyId) },
                        onRotate = { keyId -> rotatingKeyId = keyId },
                        onDelete = { apiKey -> deleteTarget = apiKey },
                        onValidate = { apiKey ->
                            validationScope.launch {
                                validationResults[apiKey.id] =
                                    ValidationResult.Loading
                                validationResults[apiKey.id] =
                                    ProviderValidator.validate(
                                        providerId = apiKey.provider.lowercase(),
                                        apiKey = apiKey.key,
                                        baseUrl = apiKey.baseUrl,
                                    )
                            }
                        },
                    )
                }
            }

            if (availableProviders.isNotEmpty()) {
                item {
                    Text(
                        text = "Add a provider",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.padding(top = 12.dp),
                    )
                }
                items(
                    items = availableProviders,
                    key = { "available_${it.id}" },
                    contentType = { "available_provider" },
                ) { provider ->
                    AvailableProviderRow(
                        provider = provider,
                        onAdd = { onNavigateToAddKeyForProvider(provider.id) },
                    )
                }
            }

            item { Spacer(modifier = Modifier.height(80.dp)) }
        }
    }
}

/**
 * Connection card for the on-device LiteRT inference engine.
 *
 * Renders a premium-styled card that:
 * - Shows a coloured status badge reflecting the current [EngineState]
 * - Displays the currently loaded model name when ready
 * - Offers a "Manage Models" action to navigate to [LiteRTModelsScreen]
 * - Can be clicked to select on-device AI as the active connection
 *
 * @param engineState Current lifecycle state of the local inference engine.
 * @param loadedModelId Currently loaded model ID, or null if none.
 * @param onManageModels Callback to open the model management screen.
 * @param onSelect Callback when the user selects on-device AI as the connection.
 * @param modifier Modifier applied to the card.
 */
@Composable
private fun OnDeviceConnectionCard(
    engineState: EngineState,
    loadedModelId: String? = null,
    onManageModels: () -> Unit,
    onSelect: () -> Unit = {},
    modifier: Modifier = Modifier,
) {
    val statusColor = when (engineState) {
        EngineState.READY -> MaterialTheme.colorScheme.tertiary
        EngineState.INITIALIZING -> MaterialTheme.colorScheme.primary
        EngineState.ERROR -> MaterialTheme.colorScheme.error
        EngineState.UNINITIALIZED -> MaterialTheme.colorScheme.outline
    }
    val statusLabel = when (engineState) {
        EngineState.READY -> loadedModelId?.let { "Ready — $it" } ?: "Ready"
        EngineState.INITIALIZING -> "Loading…"
        EngineState.ERROR -> "Error"
        EngineState.UNINITIALIZED -> "No model loaded"
    }

    OutlinedCard(
        modifier = modifier
            .fillMaxWidth()
            .clickable(onClick = onSelect)
            .semantics(mergeDescendants = true) {
                contentDescription = "On-Device AI connection, $statusLabel"
            },
        border = BorderStroke(
            width = 1.5.dp,
            color = MaterialTheme.colorScheme.outlineVariant,
        ),
        colors = CardDefaults.outlinedCardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
        ),
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                // Icon + title
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = MaterialTheme.colorScheme.primaryContainer,
                        modifier = Modifier.size(44.dp),
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                imageVector = Icons.Outlined.Memory,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onPrimaryContainer,
                                modifier = Modifier.size(24.dp),
                            )
                        }
                    }
                    Column {
                        Text(
                            text = "On-Device AI",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold,
                        )
                        Text(
                            text = "Gemini Nano · LiteRT",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }

                // Status badge
                Surface(
                    shape = RoundedCornerShape(50),
                    color = statusColor.copy(alpha = 0.15f),
                ) {
                    Text(
                        text = statusLabel,
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.Medium,
                        color = statusColor,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                    )
                }
            }

            Spacer(modifier = Modifier.height(10.dp))

            Text(
                text = "Runs entirely on your device — no API key or internet required. " +
                    "Supports Gemini Nano, Phi-3 Mini, LLaMA 3.2, and more.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            Spacer(modifier = Modifier.height(12.dp))

            OutlinedButton(
                onClick = onManageModels,
                modifier = Modifier
                    .semantics { contentDescription = "Manage on-device models" },
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary),
            ) {
                Text(
                    text = "Manage Models",
                    style = MaterialTheme.typography.labelMedium,
                )
            }
        }
    }
}

/**
 * Row containing Export, Import, and Import Credentials action buttons.
 *
 * The export button is disabled when there are no keys to export.
 *
 * @param hasKeys Whether the key store contains at least one key.
 * @param onExport Callback when the user taps Export.
 * @param onImport Callback when the user taps Import.
 * @param onImportCredentials Callback when the user taps Import Credentials.
 */
@Composable
private fun ExportImportRow(
    hasKeys: Boolean,
    onExport: () -> Unit,
    onImport: () -> Unit,
    onImportCredentials: () -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        TextButton(
            onClick = onExport,
            enabled = hasKeys,
            modifier =
                Modifier.semantics {
                    contentDescription = "Export API keys"
                },
        ) {
            Icon(
                imageVector = Icons.Outlined.FileUpload,
                contentDescription = null,
                modifier = Modifier.padding(end = 4.dp),
            )
            Text("Export")
        }
        TextButton(
            onClick = onImport,
            modifier =
                Modifier.semantics {
                    contentDescription = "Import API keys"
                },
        ) {
            Icon(
                imageVector = Icons.Outlined.FileDownload,
                contentDescription = null,
                modifier = Modifier.padding(end = 4.dp),
            )
            Text("Import")
        }
        TextButton(
            onClick = onImportCredentials,
            modifier =
                Modifier.semantics {
                    contentDescription = "Import credentials file"
                },
        ) {
            Icon(
                imageVector = Icons.Outlined.Upload,
                contentDescription = null,
                modifier = Modifier.padding(end = 4.dp),
            )
            Text("Credentials")
        }
    }
}

/**
 * Dialog for entering and confirming an export passphrase.
 *
 * Requires a minimum of [MIN_PASSPHRASE_LENGTH] characters and both
 * fields must match before the Encrypt button is enabled.
 *
 * @param onConfirm Callback with the confirmed passphrase.
 * @param onDismiss Callback when the dialog is dismissed without action.
 */
@Composable
private fun ExportPassphraseDialog(
    onConfirm: (passphrase: String) -> Unit,
    onDismiss: () -> Unit,
) {
    var passphrase by remember { mutableStateOf("") }
    var confirm by remember { mutableStateOf("") }

    val matchesAndValid =
        passphrase.length >= MIN_PASSPHRASE_LENGTH &&
            passphrase == confirm

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Encrypt Export") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(
                    text =
                        "Enter a passphrase to encrypt your API keys. " +
                            "You will need this passphrase to import them later.",
                    style = MaterialTheme.typography.bodyMedium,
                )
                OutlinedTextField(
                    value = passphrase,
                    onValueChange = { passphrase = it },
                    label = { Text("Passphrase") },
                    singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions =
                        KeyboardOptions(
                            keyboardType = KeyboardType.Password,
                            imeAction = ImeAction.Next,
                        ),
                    supportingText = {
                        if (passphrase.isNotEmpty() &&
                            passphrase.length < MIN_PASSPHRASE_LENGTH
                        ) {
                            Text("At least $MIN_PASSPHRASE_LENGTH characters")
                        }
                    },
                    isError =
                        passphrase.isNotEmpty() &&
                            passphrase.length < MIN_PASSPHRASE_LENGTH,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = confirm,
                    onValueChange = { confirm = it },
                    label = { Text("Confirm passphrase") },
                    singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions =
                        KeyboardOptions(
                            keyboardType = KeyboardType.Password,
                            imeAction = ImeAction.Done,
                        ),
                    supportingText = {
                        if (confirm.isNotEmpty() && passphrase != confirm) {
                            Text("Passphrases do not match")
                        }
                    },
                    isError = confirm.isNotEmpty() && passphrase != confirm,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        },
        confirmButton = {
            TextButton(
                onClick = { onConfirm(passphrase) },
                enabled = matchesAndValid,
            ) {
                Text("Encrypt & Export")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Cancel")
            }
        },
    )
}

/**
 * Dialog for entering an encrypted payload and passphrase for import.
 *
 * The payload field accepts the Base64-encoded string from a previous
 * export. The Import button is enabled only when both fields are non-empty.
 *
 * @param onConfirm Callback with the encrypted payload and passphrase.
 * @param onDismiss Callback when the dialog is dismissed without action.
 */
@Composable
private fun ImportPassphraseDialog(
    onConfirm: (payload: String, passphrase: String) -> Unit,
    onDismiss: () -> Unit,
) {
    var payload by remember { mutableStateOf("") }
    var passphrase by remember { mutableStateOf("") }

    val importEnabled = payload.isNotBlank() && passphrase.isNotEmpty()

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Import Keys") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(
                    text =
                        "Paste the encrypted export data and enter the " +
                            "passphrase that was used during export.",
                    style = MaterialTheme.typography.bodyMedium,
                )
                OutlinedTextField(
                    value = payload,
                    onValueChange = { payload = it },
                    label = { Text("Encrypted data") },
                    minLines = 3,
                    maxLines = 5,
                    keyboardOptions =
                        KeyboardOptions(
                            imeAction = ImeAction.Next,
                        ),
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = passphrase,
                    onValueChange = { passphrase = it },
                    label = { Text("Passphrase") },
                    singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions =
                        KeyboardOptions(
                            keyboardType = KeyboardType.Password,
                            imeAction = ImeAction.Done,
                        ),
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        },
        confirmButton = {
            TextButton(
                onClick = { onConfirm(payload.trim(), passphrase) },
                enabled = importEnabled,
            ) {
                Text("Decrypt & Import")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Cancel")
            }
        },
    )
}

/**
 * Expandable card for one provider showing every key stored for it.
 *
 * The header displays the provider name and key count. Tapping it expands
 * the card to reveal each stored key with reveal, rotate, delete, validate,
 * and "Use" actions. The trailing `+` button adds another key for the same
 * provider without leaving the screen.
 *
 * @param group Provider and its stored keys.
 * @param expanded Whether the key list is currently expanded.
 * @param revealedKeyId ID of the key whose value is revealed, or null.
 * @param unusedKeyIds Key IDs not referenced by any agent.
 * @param unreachableKeyIds Key IDs whose base URL failed a reachability probe.
 * @param validationResults Inline validation results keyed by key ID.
 * @param onToggleExpand Callback to expand or collapse the key list.
 * @param onAddKey Callback to add another key for this provider.
 * @param onSetActive Callback to make a key the active credential.
 * @param onRevealToggle Callback to reveal or hide a key.
 * @param onEdit Callback to edit a key.
 * @param onRotate Callback to open the rotation dialog for a key.
 * @param onDelete Callback to delete a key.
 * @param onValidate Callback to validate a key.
 */
@Suppress("LongParameterList", "LongMethod")
@Composable
private fun ProviderKeyCard(
    group: ProviderKeyGroup,
    expanded: Boolean,
    revealedKeyId: String?,
    unusedKeyIds: Set<String>,
    unreachableKeyIds: Set<String>,
    validationResults: Map<String, ValidationResult>,
    onToggleExpand: () -> Unit,
    onAddKey: () -> Unit,
    onSetActive: (String) -> Unit,
    onRevealToggle: (String) -> Unit,
    onEdit: (String) -> Unit,
    onRotate: (String) -> Unit,
    onDelete: (ApiKey) -> Unit,
    onValidate: (ApiKey) -> Unit,
) {
    val effectiveActiveId =
        group.keys.firstOrNull { it.isActive }?.id ?: group.keys.firstOrNull()?.id
    val orderedKeys =
        remember(group.keys, effectiveActiveId) {
            group.keys.sortedWith(
                compareByDescending<ApiKey> { it.id == effectiveActiveId }
                    .thenByDescending { it.createdAt },
            )
        }
    val keyCountLabel = if (group.keys.size == 1) "1 key" else "${group.keys.size} keys"
    val activeKey = group.keys.firstOrNull { it.id == effectiveActiveId }
    val hasInvalidKey = group.keys.any { it.status == KeyStatus.INVALID }
    val hasUnreachableKey = group.keys.any { it.id in unreachableKeyIds }
    val isUnused = activeKey != null && activeKey.id in unusedKeyIds

    OutlinedCard(
        modifier = Modifier.fillMaxWidth(),
        colors =
            CardDefaults.outlinedCardColors(
                containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
            ),
    ) {
        Row(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .clickable(onClick = onToggleExpand)
                    .padding(start = 16.dp, end = 4.dp, top = 8.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Surface(
                shape = RoundedCornerShape(10.dp),
                color = MaterialTheme.colorScheme.secondaryContainer,
                modifier = Modifier.size(40.dp),
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        imageVector = Icons.Outlined.Key,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSecondaryContainer,
                        modifier = Modifier.size(20.dp),
                    )
                }
            }
            Spacer(modifier = Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = group.displayName,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                )
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text(
                        text = keyCountLabel,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    if (hasInvalidKey) {
                        Icon(
                            imageVector = Icons.Filled.Warning,
                            contentDescription = "Contains a key that may be invalid",
                            tint = MaterialTheme.colorScheme.error,
                            modifier = Modifier.size(14.dp),
                        )
                    }
                    if (hasUnreachableKey) {
                        Text(
                            text = "Offline",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                    if (isUnused) {
                        Text(
                            text = "Unused",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.tertiary,
                        )
                    }
                }
            }
            IconButton(
                onClick = onAddKey,
                modifier =
                    Modifier.semantics {
                        contentDescription = "Add ${group.displayName} key"
                    },
            ) {
                Icon(
                    imageVector = Icons.Filled.Add,
                    contentDescription = null,
                )
            }
            IconButton(
                onClick = onToggleExpand,
                modifier =
                    Modifier.semantics {
                        contentDescription =
                            if (expanded) {
                                "Collapse ${group.displayName} keys"
                            } else {
                                "Expand ${group.displayName} keys"
                            }
                    },
            ) {
                Icon(
                    imageVector =
                        if (expanded) {
                            Icons.Filled.ExpandLess
                        } else {
                            Icons.Filled.ExpandMore
                        },
                    contentDescription = null,
                )
            }
        }

        if (expanded) {
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            orderedKeys.forEach { apiKey ->
                ProviderKeyRow(
                    apiKey = apiKey,
                    isActive = apiKey.id == effectiveActiveId,
                    isRevealed = revealedKeyId == apiKey.id,
                    isUnused = apiKey.id == effectiveActiveId && apiKey.id in unusedKeyIds,
                    isUnreachable = apiKey.id in unreachableKeyIds,
                    validationResult = validationResults[apiKey.id] ?: ValidationResult.Idle,
                    onSetActive = { onSetActive(apiKey.id) },
                    onRevealToggle = { onRevealToggle(apiKey.id) },
                    onEdit = { onEdit(apiKey.id) },
                    onRotate = { onRotate(apiKey.id) },
                    onDelete = { onDelete(apiKey) },
                    onValidate = { onValidate(apiKey) },
                )
            }
            TextButton(
                onClick = onAddKey,
                modifier = Modifier.padding(horizontal = 8.dp),
            ) {
                Icon(
                    imageVector = Icons.Filled.Add,
                    contentDescription = null,
                    modifier = Modifier.padding(end = 4.dp),
                )
                Text("Add another ${group.displayName} key")
            }
        }
    }
}

/**
 * One stored key inside an expanded provider card.
 *
 * The active key is highlighted with an "Active" badge; standby keys expose
 * a "Use" action that promotes them to active. Tapping the row edits the key.
 *
 * @param apiKey The key to display.
 * @param isActive Whether this key is the provider's active credential.
 * @param isRevealed Whether the key value is currently unmasked.
 * @param isUnused Whether the active key's provider is unused by any agent.
 * @param isUnreachable Whether the key's base URL failed a reachability probe.
 * @param validationResult Current inline validation state for this key.
 * @param onSetActive Callback to make this key active.
 * @param onRevealToggle Callback to toggle reveal state.
 * @param onEdit Callback to navigate to the edit screen.
 * @param onRotate Callback to open the key rotation dialog.
 * @param onDelete Callback to delete this key.
 * @param onValidate Callback to trigger credential validation.
 */
@Suppress("LongParameterList", "LongMethod")
@Composable
private fun ProviderKeyRow(
    apiKey: ApiKey,
    isActive: Boolean,
    isRevealed: Boolean,
    isUnused: Boolean,
    isUnreachable: Boolean,
    validationResult: ValidationResult,
    onSetActive: () -> Unit,
    onRevealToggle: () -> Unit,
    onEdit: () -> Unit,
    onRotate: () -> Unit,
    onDelete: () -> Unit,
    onValidate: () -> Unit,
) {
    val addedLabel =
        remember(apiKey.createdAt) {
            if (apiKey.createdAt <= 0L) {
                null
            } else {
                DateFormat
                    .getDateInstance(DateFormat.MEDIUM)
                    .format(Date(apiKey.createdAt))
            }
        }
    val keySuffix = apiKey.key.trim().takeLast(KEY_SUFFIX_LENGTH).ifBlank { "OAuth" }
    val providerLabel = ProviderRegistry.findById(apiKey.provider)?.displayName ?: apiKey.provider

    Column(
        modifier =
            Modifier
                .fillMaxWidth()
                .clickable(onClick = onEdit)
                .padding(horizontal = 16.dp, vertical = 12.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        text = if (apiKey.isOAuthToken) "ChatGPT Login" else "API key",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    if (isActive) {
                        Surface(
                            shape = RoundedCornerShape(50),
                            color = MaterialTheme.colorScheme.primaryContainer,
                        ) {
                            Text(
                                text = "Active",
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.Medium,
                                color = MaterialTheme.colorScheme.onPrimaryContainer,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                            )
                        }
                    }
                    if (apiKey.status == KeyStatus.INVALID) {
                        Icon(
                            imageVector = Icons.Filled.Warning,
                            contentDescription = "Key may be invalid",
                            tint = MaterialTheme.colorScheme.error,
                            modifier = Modifier.size(16.dp),
                        )
                    }
                    if (isUnreachable) {
                        Text(
                            text = "Offline",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                    if (isUnused) {
                        Text(
                            text = "Unused",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.tertiary,
                        )
                    }
                }
                Spacer(modifier = Modifier.height(4.dp))
                if (apiKey.isOAuthToken) {
                    Text(
                        text = "OAuth token",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                } else {
                    MaskedText(
                        text = apiKey.key,
                        revealed = isRevealed,
                    )
                }
                if (addedLabel != null) {
                    Spacer(modifier = Modifier.height(2.dp))
                    Text(
                        text = "Added $addedLabel",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                if (apiKey.expiresAt > 0L) {
                    Spacer(modifier = Modifier.height(4.dp))
                    ExpiryLabel(expiresAt = apiKey.expiresAt)
                }
            }
            if (!isActive) {
                TextButton(
                    onClick = onSetActive,
                    modifier =
                        Modifier.semantics {
                            contentDescription =
                                "Use $providerLabel key ending $keySuffix"
                        },
                ) {
                    Text("Use")
                }
            }
        }
        Spacer(modifier = Modifier.height(4.dp))
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.fillMaxWidth(),
        ) {
            IconButton(
                onClick = onRevealToggle,
                modifier =
                    Modifier.semantics {
                        contentDescription =
                            if (isRevealed) {
                                "Hide key ending $keySuffix"
                            } else {
                                "Reveal key ending $keySuffix"
                            }
                    },
            ) {
                Icon(
                    imageVector =
                        if (isRevealed) {
                            Icons.Filled.VisibilityOff
                        } else {
                            Icons.Filled.Visibility
                        },
                    contentDescription = null,
                )
            }
            IconButton(
                onClick = onRotate,
                modifier =
                    Modifier.semantics {
                        contentDescription =
                            "Rotate $providerLabel key ending $keySuffix"
                    },
            ) {
                Icon(
                    imageVector = Icons.Filled.Sync,
                    contentDescription = null,
                )
            }
            IconButton(
                onClick = onDelete,
                modifier =
                    Modifier.semantics {
                        contentDescription =
                            "Delete $providerLabel key ending $keySuffix"
                    },
            ) {
                Icon(
                    imageVector = Icons.Filled.Delete,
                    contentDescription = null,
                )
            }
            TextButton(
                onClick = onValidate,
                enabled = validationResult !is ValidationResult.Loading,
                modifier =
                    Modifier.semantics {
                        contentDescription =
                            "Validate $providerLabel key ending $keySuffix"
                    },
            ) {
                Icon(
                    imageVector = Icons.Filled.Verified,
                    contentDescription = null,
                    modifier = Modifier.padding(end = 4.dp),
                )
                Text(
                    text =
                        if (validationResult is ValidationResult.Loading) {
                            "Validating\u2026"
                        } else {
                            "Validate"
                        },
                )
            }
        }
        if (validationResult !is ValidationResult.Idle) {
            ValidationIndicator(
                result = validationResult,
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
    HorizontalDivider(
        color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f),
        modifier = Modifier.padding(horizontal = 16.dp),
    )
}

/**
 * Compact row for a provider that has no stored keys.
 *
 * Tapping the row or its trailing `+` opens the add-key form with the
 * provider pre-selected.
 *
 * @param provider Provider metadata from the registry.
 * @param onAdd Callback to add a key for this provider.
 */
@Composable
private fun AvailableProviderRow(
    provider: ProviderInfo,
    onAdd: () -> Unit,
) {
    OutlinedCard(
        modifier =
            Modifier
                .fillMaxWidth()
                .clickable(onClick = onAdd),
        colors =
            CardDefaults.outlinedCardColors(
                containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
            ),
    ) {
        Row(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .padding(start = 16.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = provider.displayName,
                style = MaterialTheme.typography.bodyLarge,
                modifier = Modifier.weight(1f),
            )
            IconButton(
                onClick = onAdd,
                modifier =
                    Modifier.semantics {
                        contentDescription = "Add ${provider.displayName} key"
                    },
            ) {
                Icon(
                    imageVector = Icons.Filled.Add,
                    contentDescription = null,
                )
            }
        }
    }
}

/**
 * Dialog for entering a new key value during rotation.
 *
 * @param providerName Provider label shown in the dialog title.
 * @param onConfirm Callback with the new key value.
 * @param onDismiss Callback when the dialog is dismissed.
 */
@Composable
private fun KeyRotateDialog(
    providerName: String,
    onConfirm: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    var newKey by remember { mutableStateOf("") }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Rotate $providerName Key") },
        text = {
            OutlinedTextField(
                value = newKey,
                onValueChange = { newKey = it },
                label = { Text("New key") },
                singleLine = true,
                visualTransformation = PasswordVisualTransformation(),
                keyboardOptions =
                    KeyboardOptions(
                        keyboardType = KeyboardType.Password,
                        imeAction = ImeAction.Done,
                    ),
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .semantics {
                            contentDescription =
                                "Enter new API key for $providerName"
                        },
            )
        },
        confirmButton = {
            TextButton(
                onClick = { onConfirm(newKey) },
                enabled = newKey.isNotBlank(),
            ) {
                Text("Rotate")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Cancel")
            }
        },
    )
}

/**
 * Displays a human-readable expiry label for an OAuth token.
 *
 * Shows "Expired" in error color when past expiry, or a relative
 * time like "Expires in 3h 15m" in normal text color. Uses both
 * text and color to satisfy WCAG AA (not color-only).
 *
 * @param expiresAt Epoch milliseconds when the token expires.
 */
@Composable
private fun ExpiryLabel(expiresAt: Long) {
    val expiryText =
        remember(expiresAt) {
            val now = System.currentTimeMillis()
            val remainingMs = expiresAt - now
            if (remainingMs <= 0) {
                null
            } else {
                val totalMinutes = remainingMs / MILLIS_PER_MINUTE
                val hours = totalMinutes / MINUTES_PER_HOUR
                val minutes = totalMinutes % MINUTES_PER_HOUR
                when {
                    hours > 0 -> "Expires in ${hours}h ${minutes}m"
                    else -> "Expires in ${minutes}m"
                }
            }
        }

    if (expiryText == null) {
        Text(
            text = "Expired",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.error,
        )
    } else {
        Text(
            text = expiryText,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

/**
 * Confirmation dialog for API key deletion with optional agent cascade.
 *
 * When [agentCount] is greater than zero, displays a checkbox allowing
 * the user to also delete agents that reference the same provider. This
 * prevents orphaned agent entries that reference a provider with no
 * stored credentials.
 *
 * @param providerName Human-readable provider name shown in the dialog.
 * @param agentCount Number of agents using this provider.
 * @param onConfirm Callback with whether to also cascade-delete agents.
 * @param onDismiss Callback when the user cancels the dialog.
 */
@Composable
private fun ApiKeyDeleteDialog(
    providerName: String,
    agentCount: Int,
    onConfirm: (alsoDeleteAgents: Boolean) -> Unit,
    onDismiss: () -> Unit,
) {
    var alsoDeleteAgents by remember { mutableStateOf(false) }

    AlertDialog(
        onDismissRequest = onDismiss,
        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
        title = { Text("Delete API Key") },
        text = {
            Column {
                Text(
                    text =
                        "Delete the $providerName key? " +
                            "This action cannot be undone.",
                )
                if (agentCount > 0) {
                    Spacer(modifier = Modifier.height(12.dp))
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .clickable { alsoDeleteAgents = !alsoDeleteAgents },
                    ) {
                        Checkbox(
                            checked = alsoDeleteAgents,
                            onCheckedChange = { alsoDeleteAgents = it },
                        )
                        Text(
                            text =
                                "Also delete $agentCount agent(s) " +
                                    "using this provider",
                            style = MaterialTheme.typography.bodyMedium,
                        )
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { onConfirm(alsoDeleteAgents) }) {
                Text(
                    text = "Delete",
                    color = MaterialTheme.colorScheme.error,
                )
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(text = "Cancel")
            }
        },
    )
}

private const val MILLIS_PER_MINUTE = 60_000L
private const val MINUTES_PER_HOUR = 60L
