/*
 * Copyright 2026 Zero-Assist Community
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 */

package com.zeroclaw.android.ui.screen.plugins

import android.content.ActivityNotFoundException
import android.net.Uri
import androidx.browser.customtabs.CustomTabsIntent
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import android.graphics.BitmapFactory
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExposedDropdownMenuBox
import androidx.compose.material3.ExposedDropdownMenuDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.MenuAnchorType
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.zeroclaw.android.ZeroClawApplication
import com.zeroclaw.android.model.AppSettings
import com.zeroclaw.android.model.ComposioReadiness
import com.zeroclaw.android.model.OfficialPlugins
import com.zeroclaw.android.service.sandbox.AccountSandboxState
import com.zeroclaw.android.service.sandbox.LinuxDesktopState
import com.zeroclaw.android.service.sandbox.SandboxState
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import com.zeroclaw.android.ui.component.SettingsToggleRow
import com.zeroclaw.android.ui.component.setup.DeepLinkButton
import com.zeroclaw.android.ui.screen.settings.SettingsViewModel
import com.zeroclaw.android.ui.screen.settings.googleworkspace.ALL_GWS_SERVICES
import com.zeroclaw.android.ui.screen.settings.googleworkspace.GWS_SERVICE_LABELS
import com.zeroclaw.android.ui.theme.zeroAssistOutlinedTextFieldColors
import com.zeroclaw.android.ui.theme.zeroAssistSecondaryActionButtonColors
import com.zeroclaw.android.util.ExternalAppLauncher

/** Available web search engine options. */
private val WEB_SEARCH_ENGINES = listOf("duckduckgo", "brave")

/**
 * Renders a purpose-built configuration form for an official plugin.
 *
 * Dispatches to a per-plugin section composable based on [officialPluginId].
 * Each section reads from [settings] and writes changes via [viewModel],
 * mirroring the fields previously found in `WebAccessScreen` and
 * `ToolManagementScreen`.
 *
 * @param officialPluginId One of the [OfficialPlugins] constant IDs.
 * @param settings Current application settings.
 * @param viewModel The [SettingsViewModel] for persisting changes.
 * @param onSelectSharedFolder Callback to launch folder picker for shared folder plugin.
 * @param onSelectWorkflowFolder Callback to launch folder picker for workflow folder plugin.
 * @param modifier Modifier applied to the root layout.
 */
@Composable
fun OfficialPluginConfigSection(
    officialPluginId: String,
    settings: AppSettings,
    viewModel: SettingsViewModel,
    onSelectSharedFolder: (() -> Unit)? = null,
    onSelectWorkflowFolder: (() -> Unit)? = null,
    onGwsSignIn: (() -> Unit)? = null,
    onGwsSignOut: (() -> Unit)? = null,
    gwsIsSignedIn: Boolean = false,
    gwsAccountEmail: String? = null,
    modifier: Modifier = Modifier,
) {
    Column(modifier = modifier) {
        when (officialPluginId) {
            OfficialPlugins.WEB_SEARCH -> WebSearchConfig(settings, viewModel)
            OfficialPlugins.WEB_FETCH -> WebFetchConfig(settings, viewModel)
            OfficialPlugins.HTTP_REQUEST -> HttpRequestConfig(settings, viewModel)
            OfficialPlugins.BROWSER -> BrowserConfig(settings, viewModel)
            OfficialPlugins.COMPOSIO -> ComposioConfig(settings, viewModel)

            OfficialPlugins.SHARED_FOLDER -> SharedFolderConfig(settings, viewModel, onSelectSharedFolder)
            OfficialPlugins.WORKFLOW_FOLDER -> WorkflowFolderConfig(settings, viewModel, onSelectWorkflowFolder)
            OfficialPlugins.LINUX_SANDBOX -> LinuxSandboxConfig()
            OfficialPlugins.ACCOUNT_SANDBOX -> AccountSandboxConfig(settings, viewModel)
            OfficialPlugins.LINUX_DESKTOP -> LinuxDesktopConfig(settings, viewModel)
            OfficialPlugins.TERMUX -> TermuxPluginConfigSection(settings = settings, viewModel = viewModel)
            OfficialPlugins.GOOGLE_WORKSPACE -> GoogleWorkspaceConfig(
                settings = settings,
                viewModel = viewModel,
                isSignedIn = gwsIsSignedIn,
                accountEmail = gwsAccountEmail,
                onSignIn = onGwsSignIn,
                onSignOut = onGwsSignOut,
            )
        }
    }
}

/**
 * Web search plugin configuration.
 *
 * Controls the search engine provider, Brave API key, max results, and
 * timeout. Maps to upstream `[tools.web_search]` TOML section.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun WebSearchConfig(
    settings: AppSettings,
    viewModel: SettingsViewModel,
) {
    var engineExpanded by remember { mutableStateOf(false) }

    ExposedDropdownMenuBox(
        expanded = engineExpanded,
        onExpandedChange = { engineExpanded = it },
    ) {
        OutlinedTextField(
        colors = zeroAssistOutlinedTextFieldColors(),
            value = settings.webSearchProvider,
            onValueChange = {},
            readOnly = true,
            label = { Text("Search engine") },
            trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(engineExpanded) },
            enabled = settings.webSearchEnabled,
            modifier =
                Modifier
                    .menuAnchor(MenuAnchorType.PrimaryNotEditable)
                    .fillMaxWidth(),
        )
        ExposedDropdownMenu(
            expanded = engineExpanded,
            onDismissRequest = { engineExpanded = false },
        ) {
            for (engine in WEB_SEARCH_ENGINES) {
                DropdownMenuItem(
                    text = { Text(engine) },
                    onClick = {
                        viewModel.updateWebSearchProvider(engine)
                        engineExpanded = false
                    },
                )
            }
        }
    }

    if (settings.webSearchProvider == "brave") {
        OutlinedTextField(
        colors = zeroAssistOutlinedTextFieldColors(),
            value = settings.webSearchBraveApiKey,
            onValueChange = { viewModel.updateWebSearchBraveApiKey(it) },
            label = { Text("Brave Search API key") },
            supportingText = { Text("Required for Brave search engine") },
            singleLine = true,
            enabled = settings.webSearchEnabled,
            visualTransformation = PasswordVisualTransformation(),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
            modifier = Modifier.fillMaxWidth(),
        )
        if (settings.webSearchEnabled && settings.webSearchBraveApiKey.isBlank()) {
            Text(
                text = "Brave Search requires an API key",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
                modifier = Modifier.padding(top = 4.dp),
            )
        }
    }

    OutlinedTextField(
        colors = zeroAssistOutlinedTextFieldColors(),
        value = settings.webSearchMaxResults.toString(),
        onValueChange = { v ->
            v.toIntOrNull()?.let { viewModel.updateWebSearchMaxResults(it) }
        },
        label = { Text("Max results") },
        supportingText = { Text("Number of search results (1\u201310)") },
        singleLine = true,
        enabled = settings.webSearchEnabled,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
        modifier = Modifier.fillMaxWidth(),
    )

    OutlinedTextField(
        colors = zeroAssistOutlinedTextFieldColors(),
        value = settings.webSearchTimeoutSecs.toString(),
        onValueChange = { v ->
            v.toIntOrNull()?.let { viewModel.updateWebSearchTimeoutSecs(it) }
        },
        label = { Text("Timeout (seconds)") },
        singleLine = true,
        enabled = settings.webSearchEnabled,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
        modifier = Modifier.fillMaxWidth(),
    )
}

/**
 * Web fetch plugin configuration.
 *
 * Controls domain allowlists, blocklists, response size limits, and
 * timeouts. Maps to upstream `[tools.web_fetch]` TOML section.
 */
@Composable
private fun WebFetchConfig(
    settings: AppSettings,
    viewModel: SettingsViewModel,
) {
    OutlinedTextField(
        colors = zeroAssistOutlinedTextFieldColors(),
        value = settings.webFetchAllowedDomains,
        onValueChange = { viewModel.updateWebFetchAllowedDomains(it) },
        label = { Text("Allowed domains") },
        supportingText = { Text("Comma-separated (empty allows all)") },
        enabled = settings.webFetchEnabled,
        minLines = 2,
        modifier = Modifier.fillMaxWidth(),
    )

    OutlinedTextField(
        colors = zeroAssistOutlinedTextFieldColors(),
        value = settings.webFetchBlockedDomains,
        onValueChange = { viewModel.updateWebFetchBlockedDomains(it) },
        label = { Text("Blocked domains") },
        supportingText = { Text("Comma-separated domains to deny") },
        enabled = settings.webFetchEnabled,
        minLines = 2,
        modifier = Modifier.fillMaxWidth(),
    )

    OutlinedTextField(
        colors = zeroAssistOutlinedTextFieldColors(),
        value = settings.webFetchMaxResponseSize.toString(),
        onValueChange = { v ->
            v.toIntOrNull()?.let { viewModel.updateWebFetchMaxResponseSize(it) }
        },
        label = { Text("Max response size (bytes)") },
        singleLine = true,
        enabled = settings.webFetchEnabled,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
        modifier = Modifier.fillMaxWidth(),
    )

    OutlinedTextField(
        colors = zeroAssistOutlinedTextFieldColors(),
        value = settings.webFetchTimeoutSecs.toString(),
        onValueChange = { v ->
            v.toIntOrNull()?.let { viewModel.updateWebFetchTimeoutSecs(it) }
        },
        label = { Text("Timeout (seconds)") },
        singleLine = true,
        enabled = settings.webFetchEnabled,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
        modifier = Modifier.fillMaxWidth(),
    )
}

/**
 * HTTP request plugin configuration.
 *
 * Controls domain allowlists, response size limits, and timeouts.
 * Uses a deny-by-default policy. Maps to upstream `[tools.http_request]`
 * TOML section.
 */
@Composable
private fun HttpRequestConfig(
    settings: AppSettings,
    viewModel: SettingsViewModel,
) {
    OutlinedTextField(
        colors = zeroAssistOutlinedTextFieldColors(),
        value = settings.httpRequestAllowedDomains,
        onValueChange = { viewModel.updateHttpRequestAllowedDomains(it) },
        label = { Text("Allowed domains") },
        supportingText = { Text("Comma-separated (required, deny-by-default)") },
        enabled = settings.httpRequestEnabled,
        minLines = 2,
        modifier = Modifier.fillMaxWidth(),
    )

    OutlinedTextField(
        colors = zeroAssistOutlinedTextFieldColors(),
        value = settings.httpRequestMaxResponseSize.toString(),
        onValueChange = { v ->
            v.toIntOrNull()?.let { viewModel.updateHttpRequestMaxResponseSize(it) }
        },
        label = { Text("Max response size (bytes)") },
        singleLine = true,
        enabled = settings.httpRequestEnabled,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
        modifier = Modifier.fillMaxWidth(),
    )

    OutlinedTextField(
        colors = zeroAssistOutlinedTextFieldColors(),
        value = settings.httpRequestTimeoutSecs.toString(),
        onValueChange = { v ->
            v.toIntOrNull()?.let { viewModel.updateHttpRequestTimeoutSecs(it) }
        },
        label = { Text("Timeout (seconds)") },
        singleLine = true,
        enabled = settings.httpRequestEnabled,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
        modifier = Modifier.fillMaxWidth(),
    )

    Text(
        text =
            "HTTP requests use a deny-by-default policy. Only domains listed " +
                "above will be accessible. Leave empty to block all requests.",
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(top = 4.dp),
    )

    if (settings.httpRequestEnabled && settings.httpRequestAllowedDomains.isBlank()) {
        Text(
            text = "No allowed domains configured \u2014 HTTP requests will be rejected",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.error,
            modifier = Modifier.padding(top = 4.dp),
        )
    }
}

/**
 * Browser plugin configuration.
 *
 * Controls domain allowlists for web page browsing. Maps to upstream
 * `[browser]` TOML section.
 */
@Composable
private fun BrowserConfig(
    settings: AppSettings,
    viewModel: SettingsViewModel,
) {
    OutlinedTextField(
        colors = zeroAssistOutlinedTextFieldColors(),
        value = settings.browserAllowedDomains,
        onValueChange = { viewModel.updateBrowserAllowedDomains(it) },
        label = { Text("Allowed domains") },
        supportingText = { Text("Comma-separated (empty allows all)") },
        enabled = settings.browserEnabled,
        minLines = 2,
        modifier = Modifier.fillMaxWidth(),
    )
}

/** Browser authorization is available even when the plugin switch is off. */
@Composable
private fun ComposioConfig(
    settings: AppSettings,
    viewModel: SettingsViewModel,
    login: ComposioLoginViewModel = androidx.lifecycle.viewmodel.compose.viewModel(),
) {
    val context = LocalContext.current
    val progress by login.progress.collectAsStateWithLifecycle()
    val message by login.message.collectAsStateWithLifecycle()
    val issue by login.connectionIssue.collectAsStateWithLifecycle()
    LaunchedEffect(login, context) {
        login.openBrowser.collect { url ->
            try {
                CustomTabsIntent.Builder().build().launchUrl(context, Uri.parse(url))
            } catch (_: ActivityNotFoundException) {
                login.cancel(browserUnavailable = true)
            } catch (_: SecurityException) {
                login.cancel(browserUnavailable = true)
            }
        }
    }

    ComposioSettingsContent(
        settings = settings,
        progress = progress,
        message = message,
        issue = issue,
        signIn = login::signIn,
        cancel = { login.cancel() },
        disconnect = login::disconnect,
        updateKey = viewModel::updateComposioApiKey,
        updateEntity = viewModel::updateComposioEntityId,
    )
}

@Composable
internal fun ComposioSettingsContent(
    settings: AppSettings,
    progress: ComposioStep?,
    message: String?,
    issue: String?,
    signIn: () -> Unit,
    cancel: () -> Unit,
    disconnect: () -> Unit,
    updateKey: (String) -> Unit,
    updateEntity: (String) -> Unit,
) {
    val selected = settings.composioAccountSelected
    Text("Composio account", style = MaterialTheme.typography.titleMedium)
    Spacer(Modifier.height(6.dp))
    Text(
        when {
            selected && issue != null -> "Your Composio connection needs attention."
            selected && settings.composioEnabled -> "Connected. Your assistant can use the apps you’ve authorized."
            selected -> "Signed in. Turn the plugin back on to resume access."
            else -> "Sign in with Google or another Composio login to let your assistant use your connected apps."
        },
        style = MaterialTheme.typography.bodyMedium,
    )
    Spacer(Modifier.height(12.dp))
    if (progress != null) {
        LinearProgressIndicator(Modifier.fillMaxWidth())
        Text(progress.label, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 8.dp))
        if (progress != ComposioStep.Disconnecting) {
            TextButton(onClick = cancel) { Text("Cancel sign-in") }
        }
    } else {
        if (!selected || issue != null) {
            Button(onClick = signIn, modifier = Modifier.fillMaxWidth()) {
                Text(if (selected) "Reconnect Composio" else "Sign in to Composio")
            }
        }
        if (selected) {
            OutlinedButton(onClick = disconnect, modifier = Modifier.fillMaxWidth()) {
                Text("Disconnect account")
            }
        }
        (message ?: issue)?.let {
            Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
        }
    }
    Text(
        "Gmail and other apps may ask for separate approval the first time you use them.",
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(top = 6.dp),
    )
    if (selected) {
        if (settings.composioApiKey.isNotBlank()) {
            Text(
                "Your saved key is inactive. Disconnect this account to use the key again.",
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.padding(top = 8.dp),
            )
        }
        return
    }
    if (progress != null) return
    var showKey by remember { mutableStateOf(settings.composioApiKey.isNotBlank()) }
    TextButton(onClick = { showKey = !showKey }) {
        Text(if (showKey) "Hide API key settings" else "Use an API key instead")
    }
    if (!showKey) return
    if (!settings.composioEnabled) {
        Text("Enable the plugin above to use a manual key.", style = MaterialTheme.typography.bodySmall)
    }
    val readiness =
        ComposioReadiness.from(
            enabled = settings.composioEnabled,
            apiKey = settings.composioApiKey,
        )

    OutlinedTextField(
        colors = zeroAssistOutlinedTextFieldColors(),
        value = settings.composioApiKey,
        onValueChange = updateKey,
        label = { Text("Composio key") },
        supportingText = {
            Text(
                "Use a ck_ Sessions/MCP consumer key for connected account tools. " +
                    "Legacy REST keys use entity ID; uak_ CLI login keys stay inactive.",
            )
        },
        singleLine = true,
        enabled = settings.composioEnabled,
        visualTransformation = PasswordVisualTransformation(),
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
        modifier = Modifier.fillMaxWidth(),
    )

    Spacer(modifier = Modifier.height(8.dp))
    DeepLinkButton(
        target = ExternalAppLauncher.COMPOSIO_API_KEYS,
        modifier = Modifier.fillMaxWidth(),
    )

    if (settings.composioEnabled) {
        Text(
            text = readiness.statusMessage,
            style = MaterialTheme.typography.bodySmall,
            color =
                if (readiness.isActive) {
                    MaterialTheme.colorScheme.onSurfaceVariant
                } else {
                    MaterialTheme.colorScheme.error
                },
            modifier = Modifier.padding(top = 4.dp),
        )
    }

    if (!readiness.usesSessionsKey && !readiness.usesCliUserKey) {
        OutlinedTextField(
            colors = zeroAssistOutlinedTextFieldColors(),
            value = settings.composioEntityId,
            onValueChange = updateEntity,
            label = { Text("Legacy REST user/entity ID") },
            supportingText = {
                Text("Only used by legacy REST keys. ck_ Sessions keys ignore this value.")
            },
            singleLine = true,
            enabled = settings.composioEnabled,
            modifier = Modifier.fillMaxWidth(),
        )
    }

    if (
        settings.composioEnabled &&
        readiness.usesLegacyRestKey &&
        settings.composioEntityId.equals("youtube", ignoreCase = true)
    ) {
        Text(
            text =
                "Entity ID should be the Composio user id, usually default. " +
                    "YouTube belongs in the app/tool call.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.error,
            modifier = Modifier.padding(top = 4.dp),
        )
    }
}


/**
 * Shared folder plugin configuration.
 *
 * Displays the currently selected shared folder URI/path. The file picker
 * is launched from the plugin detail screen when clicking the plugin.
 *
 * @param settings Current application settings.
 * @param viewModel The [SettingsViewModel] for persisting changes.
 * @param onSelectFolder Callback to launch the folder picker (optional).
 */
@Composable
private fun SharedFolderConfig(
    settings: AppSettings,
    @Suppress("UNUSED_PARAMETER") viewModel: SettingsViewModel,
    onSelectFolder: (() -> Unit)? = null,
) {
    FolderAccessConfig(
        enabled = settings.sharedFolderEnabled,
        folderUri = settings.sharedFolderUri,
        introText =
            "Select a folder on your device to grant the AI agent access to read, write, " +
                "and manage files within it.",
        defaultFolderName = null,
        selectedFolderLabel = "Selected folder",
        selectButtonText = "Select Folder",
        changeButtonText = "Change Folder",
        selectedHelpText = "Tap the button above to change the selected folder",
        emptyEnabledText =
            if (onSelectFolder != null) {
                "No folder selected. Tap the button above to select a folder to share."
            } else {
                "No folder selected. Please click the plugin to select a folder with which to share."
            },
        disabledText = "Enable the plugin to select a folder to share with the AI agent.",
        onSelectFolder = onSelectFolder,
    )
}

@Composable
private fun WorkflowFolderConfig(
    settings: AppSettings,
    viewModel: SettingsViewModel,
    onSelectFolder: (() -> Unit)? = null,
) {
    FolderAccessConfig(
        enabled = settings.workflowFolderEnabled,
        folderUri = settings.workflowFolderUri,
        introText =
            "Workflow Folder is available by default in app storage. Select a custom " +
                "folder only if you want workflow files in a device folder.",
        defaultFolderName = "Default app Workflow Folder",
        selectedFolderLabel = "Workflow folder",
        selectButtonText = "Select Custom Folder",
        changeButtonText = "Change Workflow Folder",
        selectedHelpText = "Tap the button above to use a different workflow folder",
        emptyEnabledText = "Using the app's default Workflow Folder.",
        disabledText = "Enable the plugin to use the default Workflow Folder.",
        onSelectFolder = onSelectFolder,
        onUseDefaultFolder = { viewModel.setWorkflowFolderUri("") },
    )
}

@Composable
private fun FolderAccessConfig(
    enabled: Boolean,
    folderUri: String,
    introText: String,
    defaultFolderName: String?,
    selectedFolderLabel: String,
    selectButtonText: String,
    changeButtonText: String,
    selectedHelpText: String,
    emptyEnabledText: String,
    disabledText: String,
    onSelectFolder: (() -> Unit)? = null,
    onUseDefaultFolder: (() -> Unit)? = null,
) {
    Column {
        Text(
            text = introText,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(bottom = 12.dp),
        )

        if (folderUri.isNotEmpty() || (enabled && defaultFolderName != null)) {
            OutlinedTextField(
                colors = zeroAssistOutlinedTextFieldColors(),
                value =
                    if (folderUri.isNotEmpty()) {
                        try {
                            android.net.Uri.decode(folderUri).substringAfterLast('/')
                        } catch (e: Exception) {
                            folderUri
                        }
                    } else {
                        defaultFolderName.orEmpty()
                    },
                onValueChange = {},
                label = { Text(selectedFolderLabel) },
                readOnly = true,
                singleLine = true,
                enabled = enabled,
                modifier = Modifier.fillMaxWidth(),
            )
            Spacer(modifier = Modifier.height(12.dp))

            if (onSelectFolder != null) {
                FilledTonalButton(
                    colors = zeroAssistSecondaryActionButtonColors(),
                    onClick = onSelectFolder,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(if (folderUri.isNotEmpty()) changeButtonText else selectButtonText)
                }
            }
            if (folderUri.isNotEmpty() && onUseDefaultFolder != null) {
                Spacer(modifier = Modifier.height(8.dp))
                OutlinedButton(
                    onClick = onUseDefaultFolder,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text("Use Default Folder")
                }
            }

            Spacer(modifier = Modifier.height(8.dp))
            Text(
                text = if (folderUri.isNotEmpty()) selectedHelpText else emptyEnabledText,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 4.dp),
            )
        } else if (enabled) {
            if (onSelectFolder != null) {
                FilledTonalButton(
                    colors = zeroAssistSecondaryActionButtonColors(),
                    onClick = onSelectFolder,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(selectButtonText)
                }
            }

            Spacer(modifier = Modifier.height(8.dp))
            Text(
                text = emptyEnabledText,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
                modifier = Modifier.padding(top = 4.dp),
            )
        } else {
            Text(
                text = disabledText,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 4.dp),
            )
        }
    }
}

@Composable
private fun LinuxSandboxConfig() {
    val context = LocalContext.current
    val app = context.applicationContext as ZeroClawApplication
    val sandboxState by app.linuxSandboxManager.state.collectAsStateWithLifecycle()

    Column {
        when (val state = sandboxState) {
            is SandboxState.NotInstalled -> {
                Text("Linux Sandbox is not installed.", style = MaterialTheme.typography.bodyMedium)
                Spacer(Modifier.height(8.dp))
                Button(onClick = { app.linuxSandboxManager.setup() }) {
                    Text("Install Sandbox")
                }
            }

            is SandboxState.Downloading -> {
                Text("Downloading Alpine Linux rootfs...", style = MaterialTheme.typography.bodyMedium)
                Spacer(Modifier.height(8.dp))
                LinearProgressIndicator(
                    progress = { state.progress },
                    modifier = Modifier.fillMaxWidth(),
                )
            }

            is SandboxState.Extracting -> {
                Text("Extracting rootfs...", style = MaterialTheme.typography.bodyMedium)
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            }

            is SandboxState.Installing -> {
                Text("Configuring: ${state.detail}", style = MaterialTheme.typography.bodyMedium)
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            }

            is SandboxState.Ready -> {
                Text("Sandbox is ready.", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.primary)
                Spacer(Modifier.height(8.dp))
                val mb = remember(state) { app.linuxSandboxManager.getDiskUsageMB() }
                Text("Disk usage: $mb MB", style = MaterialTheme.typography.bodySmall)
                val packagesOk = remember(state) { app.linuxSandboxManager.arePackagesInstalled() }
                Text(
                    if (packagesOk) "Packages: installed" else "Packages: not installed",
                    style = MaterialTheme.typography.bodySmall,
                )
                Spacer(Modifier.height(12.dp))
                Row {
                    if (!packagesOk) {
                        Button(onClick = { app.linuxSandboxManager.installPackages() }) {
                            Text("Install Packages")
                        }
                        Spacer(Modifier.width(8.dp))
                    }
                    OutlinedButton(
                        onClick = { app.linuxSandboxManager.reset() },
                        colors = ButtonDefaults.outlinedButtonColors(
                            contentColor = MaterialTheme.colorScheme.error,
                        ),
                    ) {
                        Text("Reset Sandbox")
                    }
                }
            }

            is SandboxState.Error -> {
                Text("Error: ${state.message}", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error)
                Spacer(Modifier.height(8.dp))
                Button(onClick = { app.linuxSandboxManager.setup() }) {
                    Text("Retry Install")
                }
            }
        }
    }
}

/**
 * Account sandbox plugin configuration.
 *
 * Installs the GUI stack (Xvfb + Chromium + Node helper), starts/stops the
 * supervisor, provides an in-app Virtual Desktop for manual login/2FA/captcha
 * and screenshots, and offers an explicit "Disconnect account" action that
 * deletes the persistent browser profile. Resetting the regular Linux sandbox
 * does not remove the account profile.
 */
@Composable
private fun AccountSandboxConfig(
    settings: AppSettings,
    viewModel: SettingsViewModel,
) {
    val context = LocalContext.current
    val app = context.applicationContext as ZeroClawApplication
    val state by app.accountSandboxManager.state.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    var statusText by remember { mutableStateOf("") }
    var screenshot by remember { mutableStateOf<ImageBitmap?>(null) }
    var remoteInput by remember { mutableStateOf("") }
    var actionError by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    val diskUsageMb by produceState(0L, state) {
        value = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            app.accountSandboxManager.getDiskUsageMB()
        }
    }

    LaunchedEffect(Unit) {
        app.accountSandboxManager.refreshInstallState()
    }

    LaunchedEffect(state) {
        if (state is AccountSandboxState.Running) {
            while (true) {
                runCatching { app.accountSandboxManager.screenshotBytes() }
                    .getOrNull()
                    ?.let { bytes ->
                        runCatching { BitmapFactory.decodeByteArray(bytes, 0, bytes.size) }
                            .getOrNull()
                            ?.let { bitmap ->
                                screenshot = bitmap.asImageBitmap()
                            }
                    }
                runCatching { app.accountSandboxManager.currentStatus() }
                    .getOrNull()
                    ?.let { status ->
                        statusText = buildString {
                            val url = status["url"] as? String ?: ""
                            val title = status["title"] as? String ?: ""
                            if (url.isNotBlank()) append("$url\n")
                            if (title.isNotBlank()) append("$title\n")
                            if (status["challenge"] == true) {
                                append("Manual action needed: ")
                                append(status["challenge_reason"] as? String ?: "complete the login/2FA challenge in Virtual Desktop.")
                            }
                        }.trim()
                    }
                delay(2000)
            }
        } else {
            screenshot = null
            statusText = ""
        }
    }

    Column {
        Spacer(Modifier.height(8.dp))
        Card(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(12.dp),
            colors = CardDefaults.cardColors(
                containerColor = MaterialTheme.colorScheme.errorContainer,
            ),
        ) {
            Column(Modifier.padding(12.dp)) {
                Text(
                    text = "Automation & account risk",
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onErrorContainer,
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    text = "This sandbox keeps a logged-in browser profile and lets the agent operate the site on your " +
                        "behalf using browser and desktop tools only. It never gives shell access to the profile. " +
                        "Some sites (including Meta/Instagram) restrict automated interaction; use the official API " +
                        "where possible, expect challenges, and never share your password or one-time codes in chat. " +
                        "You log in manually in Virtual Desktop and can disconnect at any time.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onErrorContainer,
                )
            }
        }
        Spacer(Modifier.height(12.dp))

        when (val current = state) {
            is AccountSandboxState.NotInstalled -> {
                Text(
                    text = "Account Sandbox is not installed. Installing adds Xvfb, Chromium, and Node.js to the " +
                        "Linux sandbox rootfs. The regular Linux sandbox stays headless for terminal tasks.",
                    style = MaterialTheme.typography.bodyMedium,
                )
                Spacer(Modifier.height(8.dp))
                Button(
                    onClick = {
                        scope.launch { app.accountSandboxManager.installGuiStack() }
                    },
                ) {
                    Text("Install Account Sandbox")
                }
            }

            is AccountSandboxState.Installing -> {
                Text(current.message, style = MaterialTheme.typography.bodyMedium)
                Spacer(Modifier.height(8.dp))
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            }

            is AccountSandboxState.Starting -> {
                Text("Starting Chromium on the virtual display...", style = MaterialTheme.typography.bodyMedium)
                Spacer(Modifier.height(8.dp))
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            }

            is AccountSandboxState.Stopped -> {
                Text("Account Sandbox is installed and stopped.", style = MaterialTheme.typography.bodyMedium)
                Spacer(Modifier.height(4.dp))
                Text(
                    text = if (app.accountSandboxManager.hasAccountProfile()) {
                        "Account profile: saved (stays logged in)"
                    } else {
                        "Account profile: not set up yet"
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    text = "Disk usage: $diskUsageMb MB",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(8.dp))
                Row {
                    Button(
                        onClick = {
                            busy = true
                            actionError = ""
                            scope.launch {
                                runCatching { app.accountSandboxManager.start() }
                                    .onFailure { actionError = it.message ?: "Could not start the account browser" }
                                busy = false
                            }
                        },
                        enabled = !busy,
                    ) {
                        Text("Start Virtual Desktop")
                    }
                    Spacer(Modifier.width(8.dp))
                    OutlinedButton(
                        onClick = {
                            scope.launch { app.accountSandboxManager.disconnectAccount() }
                        },
                        enabled = !busy && app.accountSandboxManager.hasAccountProfile(),
                        colors = ButtonDefaults.outlinedButtonColors(
                            contentColor = MaterialTheme.colorScheme.error,
                        ),
                    ) {
                        Text("Disconnect Account")
                    }
                }
            }

            is AccountSandboxState.Running -> {
                Text(
                    text = "Virtual Desktop (1440x900)",
                    style = MaterialTheme.typography.titleSmall,
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    text = statusText.ifBlank { "Use the desktop below to sign in manually, or let the agent operate the page." },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(8.dp))
                val image = screenshot
                if (image != null) {
                    val interactionModifier = Modifier
                        .fillMaxWidth()
                        .aspectRatio(1440f / 900f)
                        .pointerInput(Unit) {
                            detectTapGestures { offset ->
                                val x = (offset.x / size.width * 1440).toInt().coerceIn(0, 1439)
                                val y = (offset.y / size.height * 900).toInt().coerceIn(0, 899)
                                actionError = ""
                                scope.launch {
                                    runCatching { app.accountSandboxManager.tap(x, y) }
                                        .onFailure { actionError = it.message ?: "Tap failed" }
                                }
                            }
                        }
                    Image(
                        bitmap = image,
                        contentDescription = "Account sandbox virtual desktop",
                        contentScale = ContentScale.FillBounds,
                        modifier = interactionModifier,
                    )
                } else {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .aspectRatio(1440f / 900f)
                            .background(MaterialTheme.colorScheme.surfaceVariant),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text("Capturing screenshot...", style = MaterialTheme.typography.bodySmall)
                    }
                }
                Spacer(Modifier.height(8.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    OutlinedTextField(
                        colors = zeroAssistOutlinedTextFieldColors(),
                        value = remoteInput,
                        onValueChange = { remoteInput = it },
                        label = { Text("Type into focused field") },
                        singleLine = true,
                        modifier = Modifier.weight(1f),
                    )
                    Spacer(Modifier.width(8.dp))
                    FilledTonalButton(
                        onClick = {
                            val text = remoteInput
                            remoteInput = ""
                            actionError = ""
                            scope.launch {
                                runCatching { app.accountSandboxManager.typeText(text) }
                                    .onFailure { actionError = it.message ?: "Type failed" }
                            }
                        },
                    ) {
                        Text("Type")
                    }
                }
                Spacer(Modifier.height(8.dp))
                Row {
                    FilledTonalButton(
                        onClick = {
                            actionError = ""
                            scope.launch {
                                runCatching { app.accountSandboxManager.pressKey("Enter") }
                                    .onFailure { actionError = it.message ?: "Key failed" }
                            }
                        },
                    ) { Text("Enter") }
                    Spacer(Modifier.width(8.dp))
                    FilledTonalButton(
                        onClick = {
                            actionError = ""
                            scope.launch {
                                runCatching { app.accountSandboxManager.pressKey("Tab") }
                                    .onFailure { actionError = it.message ?: "Key failed" }
                            }
                        },
                    ) { Text("Tab") }
                    Spacer(Modifier.width(8.dp))
                    FilledTonalButton(
                        onClick = {
                            actionError = ""
                            scope.launch {
                                runCatching { app.accountSandboxManager.scroll(600) }
                                    .onFailure { actionError = it.message ?: "Scroll failed" }
                            }
                        },
                    ) { Text("Scroll down") }
                }
                Spacer(Modifier.height(8.dp))
                Row {
                    OutlinedButton(
                        onClick = {
                            busy = true
                            scope.launch {
                                runCatching { app.accountSandboxManager.stop() }
                                    .onFailure { actionError = it.message ?: "Stop failed" }
                                busy = false
                            }
                        },
                        enabled = !busy,
                    ) {
                        Text("Stop Browser")
                    }
                    Spacer(Modifier.width(8.dp))
                    OutlinedButton(
                        onClick = {
                            scope.launch {
                                app.accountSandboxManager.stop()
                                app.accountSandboxManager.disconnectAccount()
                            }
                        },
                        colors = ButtonDefaults.outlinedButtonColors(
                            contentColor = MaterialTheme.colorScheme.error,
                        ),
                    ) {
                        Text("Disconnect Account")
                    }
                }
                if (actionError.isNotBlank()) {
                    Text(
                        text = actionError,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                        modifier = Modifier.padding(top = 4.dp),
                    )
                }
            }

            is AccountSandboxState.Error -> {
                Text(
                    text = "Error: ${current.message}",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.error,
                )
                Spacer(Modifier.height(8.dp))
                Row {
                    Button(
                        onClick = {
                            busy = true
                            actionError = ""
                            scope.launch {
                                runCatching { app.accountSandboxManager.start() }
                                    .onFailure { actionError = it.message ?: "Retry failed" }
                                busy = false
                            }
                        },
                        enabled = !busy,
                    ) {
                        Text("Retry Start")
                    }
                    Spacer(Modifier.width(8.dp))
                    OutlinedButton(
                        onClick = {
                            scope.launch { app.accountSandboxManager.disconnectAccount() }
                        },
                        colors = ButtonDefaults.outlinedButtonColors(
                            contentColor = MaterialTheme.colorScheme.error,
                        ),
                    ) {
                        Text("Disconnect Account")
                    }
                }
            }
        }

        Spacer(Modifier.height(16.dp))
        SettingsToggleRow(
            title = "Enable Account Sandbox",
            subtitle = "Expose account_browser and account_desktop tools to agents",
            checked = settings.accountSandboxEnabled,
            onCheckedChange = { viewModel.updateAccountSandboxEnabled(it) },
            contentDescription = "Enable Account Sandbox",
        )
        Spacer(Modifier.height(8.dp))
        OutlinedTextField(
            colors = zeroAssistOutlinedTextFieldColors(),
            value = settings.accountSandboxAllowedDomains,
            onValueChange = { viewModel.updateAccountSandboxAllowedDomains(it) },
            label = { Text("Allowed domains") },
            supportingText = { Text("Comma-separated host suffixes (e.g. instagram.com, facebook.com)") },
            minLines = 2,
            modifier = Modifier.fillMaxWidth(),
        )
        Spacer(Modifier.height(8.dp))
        OutlinedTextField(
            colors = zeroAssistOutlinedTextFieldColors(),
            value = settings.accountSandboxMaxActionsPerHour.toString(),
            onValueChange = { value ->
                value.toIntOrNull()?.takeIf { it > 0 }?.let { viewModel.updateAccountSandboxMaxActionsPerHour(it) }
            },
            label = { Text("Max actions per hour") },
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )
        Spacer(Modifier.height(4.dp))
        Text(
            text = "The account profile lives in app-private storage outside the Linux sandbox and is never mounted " +
                "into sandbox_execute. Reset Sandbox does not delete it; use Disconnect Account to remove it.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (state is AccountSandboxState.NotInstalled) {
            Spacer(Modifier.height(8.dp))
            Text(
                text = "The regular Linux Sandbox must be installed first; this installer prepares it automatically.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

/**
 * Linux Desktop (XFCE) plugin configuration.
 *
 * Installs the XFCE desktop stack on top of the existing Linux sandbox
 * rootfs, starts/stops the desktop supervisor on a private display (`:2`), and
 * provides an embedded 1440x900 viewer with tap, long-press right-click,
 * typing, key, scroll, and app-launch controls. The desktop workspace is
 * app-private and is never mounted into `sandbox_execute` or the Account
 * Sandbox.
 */
@Composable
private fun LinuxDesktopConfig(
    settings: AppSettings,
    viewModel: SettingsViewModel,
) {
    val context = LocalContext.current
    val app = context.applicationContext as ZeroClawApplication
    val state by app.linuxDesktopManager.state.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    var statusText by remember { mutableStateOf("") }
    var screenshot by remember { mutableStateOf<ImageBitmap?>(null) }
    var remoteInput by remember { mutableStateOf("") }
    var launchCommand by remember { mutableStateOf("xfce4-terminal") }
    var actionError by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    val diskUsageMb by produceState(0L, state) {
        value = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            app.linuxDesktopManager.getDiskUsageMB()
        }
    }

    LaunchedEffect(Unit) {
        app.linuxDesktopManager.refreshInstallState()
    }

    LaunchedEffect(state) {
        if (state is LinuxDesktopState.Running) {
            while (true) {
                runCatching { app.linuxDesktopManager.screenshotBytes() }
                    .getOrNull()
                    ?.let { bytes ->
                        val decoded = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
                            runCatching { BitmapFactory.decodeByteArray(bytes, 0, bytes.size) }.getOrNull()
                        }
                        if (decoded != null) {
                            screenshot = decoded.asImageBitmap()
                        }
                    }
                runCatching { app.linuxDesktopManager.currentStatus() }
                    .getOrNull()
                    ?.let { status ->
                        statusText = buildString {
                            val display = status["display"] as? String ?: ":2"
                            val environment = status["desktop_environment"] as? String ?: "xfce4"
                            append("$environment on $display")
                            if (status["session_alive"] == true) append(" - session active")
                        }
                    }
                delay(2000)
            }
        } else {
            screenshot = null
            statusText = ""
        }
    }

    Column {
        Spacer(Modifier.height(8.dp))
        Card(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(12.dp),
            colors = CardDefaults.cardColors(
                containerColor = MaterialTheme.colorScheme.surfaceVariant,
            ),
        ) {
            Column(Modifier.padding(12.dp)) {
                Text(
                    text = "Isolated desktop",
                    style = MaterialTheme.typography.titleSmall,
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    text = "XFCE runs inside the same Alpine rootfs as the Linux sandbox on a private display. It can " +
                        "only see sandbox files and the desktop workspace, not your real device files or the " +
                        "logged-in Account Sandbox browser. Installing adds the XFCE desktop packages to the " +
                        "sandbox rootfs, so it needs extra disk space and a network connection.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        Spacer(Modifier.height(12.dp))

        when (val current = state) {
            is LinuxDesktopState.NotInstalled -> {
                Text(
                    text = "Linux Desktop is not installed. Installing adds XFCE, Xvfb, xdotool, scrot, and D-Bus " +
                        "to the Linux sandbox rootfs. The regular Linux sandbox stays headless for terminal tasks.",
                    style = MaterialTheme.typography.bodyMedium,
                )
                Spacer(Modifier.height(8.dp))
                Button(
                    onClick = {
                        scope.launch { app.linuxDesktopManager.installGuiStack() }
                    },
                ) {
                    Text("Install Linux Desktop")
                }
            }

            is LinuxDesktopState.Installing -> {
                Text(current.message, style = MaterialTheme.typography.bodyMedium)
                Spacer(Modifier.height(8.dp))
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            }

            is LinuxDesktopState.Starting -> {
                Text("Starting XFCE on the virtual display...", style = MaterialTheme.typography.bodyMedium)
                Spacer(Modifier.height(8.dp))
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            }

            is LinuxDesktopState.Stopped -> {
                Text("Linux Desktop is installed and stopped.", style = MaterialTheme.typography.bodyMedium)
                Spacer(Modifier.height(4.dp))
                Text(
                    text = if (app.linuxDesktopManager.hasWorkspace()) {
                        "Desktop workspace: saved"
                    } else {
                        "Desktop workspace: fresh"
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    text = "Desktop data usage: $diskUsageMb MB",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(8.dp))
                Row {
                    Button(
                        onClick = {
                            busy = true
                            actionError = ""
                            scope.launch {
                                runCatching { app.linuxDesktopManager.start() }
                                    .onFailure { actionError = it.message ?: "Could not start the Linux desktop" }
                                busy = false
                            }
                        },
                        enabled = !busy,
                    ) {
                        Text("Start Desktop")
                    }
                    Spacer(Modifier.width(8.dp))
                    OutlinedButton(
                        onClick = {
                            scope.launch { app.linuxDesktopManager.reset() }
                        },
                        enabled = !busy,
                        colors = ButtonDefaults.outlinedButtonColors(
                            contentColor = MaterialTheme.colorScheme.error,
                        ),
                    ) {
                        Text("Reset Workspace")
                    }
                }
            }

            is LinuxDesktopState.Running -> {
                Text(
                    text = "Linux Desktop (1440x900)",
                    style = MaterialTheme.typography.titleSmall,
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    text = statusText.ifBlank { "Tap to click, long-press to right-click, or launch an app below." },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(8.dp))
                val image = screenshot
                if (image != null) {
                    val interactionModifier = Modifier
                        .fillMaxWidth()
                        .aspectRatio(1440f / 900f)
                        .pointerInput(Unit) {
                            detectTapGestures(
                                onTap = { offset ->
                                    val x = (offset.x / size.width * 1440).toInt().coerceIn(0, 1439)
                                    val y = (offset.y / size.height * 900).toInt().coerceIn(0, 899)
                                    actionError = ""
                                    scope.launch {
                                        runCatching { app.linuxDesktopManager.tap(x, y) }
                                            .onFailure { actionError = it.message ?: "Tap failed" }
                                    }
                                },
                                onLongPress = { offset ->
                                    val x = (offset.x / size.width * 1440).toInt().coerceIn(0, 1439)
                                    val y = (offset.y / size.height * 900).toInt().coerceIn(0, 899)
                                    actionError = ""
                                    scope.launch {
                                        runCatching { app.linuxDesktopManager.rightClick(x, y) }
                                            .onFailure { actionError = it.message ?: "Right-click failed" }
                                    }
                                },
                            )
                        }
                    Image(
                        bitmap = image,
                        contentDescription = "Linux desktop virtual display",
                        contentScale = ContentScale.FillBounds,
                        modifier = interactionModifier,
                    )
                } else {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .aspectRatio(1440f / 900f)
                            .background(MaterialTheme.colorScheme.surfaceVariant),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text("Capturing screenshot...", style = MaterialTheme.typography.bodySmall)
                    }
                }
                Spacer(Modifier.height(8.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    OutlinedTextField(
                        colors = zeroAssistOutlinedTextFieldColors(),
                        value = remoteInput,
                        onValueChange = { remoteInput = it },
                        label = { Text("Type into focused window") },
                        singleLine = true,
                        modifier = Modifier.weight(1f),
                    )
                    Spacer(Modifier.width(8.dp))
                    FilledTonalButton(
                        onClick = {
                            val text = remoteInput
                            remoteInput = ""
                            actionError = ""
                            scope.launch {
                                runCatching { app.linuxDesktopManager.typeText(text) }
                                    .onFailure { actionError = it.message ?: "Type failed" }
                            }
                        },
                    ) {
                        Text("Type")
                    }
                }
                Spacer(Modifier.height(8.dp))
                Row {
                    FilledTonalButton(
                        onClick = {
                            actionError = ""
                            scope.launch {
                                runCatching { app.linuxDesktopManager.pressKey("Enter") }
                                    .onFailure { actionError = it.message ?: "Key failed" }
                            }
                        },
                    ) { Text("Enter") }
                    Spacer(Modifier.width(8.dp))
                    FilledTonalButton(
                        onClick = {
                            actionError = ""
                            scope.launch {
                                runCatching { app.linuxDesktopManager.pressKey("Tab") }
                                    .onFailure { actionError = it.message ?: "Key failed" }
                            }
                        },
                    ) { Text("Tab") }
                    Spacer(Modifier.width(8.dp))
                    FilledTonalButton(
                        onClick = {
                            actionError = ""
                            scope.launch {
                                runCatching { app.linuxDesktopManager.pressKey("Escape") }
                                    .onFailure { actionError = it.message ?: "Key failed" }
                            }
                        },
                    ) { Text("Escape") }
                    Spacer(Modifier.width(8.dp))
                    FilledTonalButton(
                        onClick = {
                            actionError = ""
                            scope.launch {
                                runCatching { app.linuxDesktopManager.scroll(600) }
                                    .onFailure { actionError = it.message ?: "Scroll failed" }
                            }
                        },
                    ) { Text("Scroll down") }
                }
                Spacer(Modifier.height(8.dp))
                Row {
                    FilledTonalButton(
                        onClick = {
                            actionError = ""
                            scope.launch {
                                runCatching { app.linuxDesktopManager.launchApp("xfce4-terminal") }
                                    .onFailure { actionError = it.message ?: "Launch failed" }
                            }
                        },
                    ) { Text("Terminal") }
                    Spacer(Modifier.width(8.dp))
                    FilledTonalButton(
                        onClick = {
                            actionError = ""
                            scope.launch {
                                runCatching { app.linuxDesktopManager.launchApp("thunar") }
                                    .onFailure { actionError = it.message ?: "Launch failed" }
                            }
                        },
                    ) { Text("Files") }
                    Spacer(Modifier.width(8.dp))
                    FilledTonalButton(
                        onClick = {
                            actionError = ""
                            scope.launch {
                                runCatching { app.linuxDesktopManager.launchApp("mousepad") }
                                    .onFailure { actionError = it.message ?: "Launch failed" }
                            }
                        },
                    ) { Text("Editor") }
                }
                Spacer(Modifier.height(8.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    OutlinedTextField(
                        colors = zeroAssistOutlinedTextFieldColors(),
                        value = launchCommand,
                        onValueChange = { launchCommand = it },
                        label = { Text("Launch command") },
                        singleLine = true,
                        modifier = Modifier.weight(1f),
                    )
                    Spacer(Modifier.width(8.dp))
                    FilledTonalButton(
                        onClick = {
                            val command = launchCommand.trim()
                            actionError = ""
                            scope.launch {
                                runCatching { app.linuxDesktopManager.launchApp(command) }
                                    .onFailure { actionError = it.message ?: "Launch failed" }
                            }
                        },
                        enabled = launchCommand.isNotBlank(),
                    ) {
                        Text("Launch")
                    }
                }
                Spacer(Modifier.height(8.dp))
                Row {
                    OutlinedButton(
                        onClick = {
                            busy = true
                            scope.launch {
                                runCatching { app.linuxDesktopManager.stop() }
                                    .onFailure { actionError = it.message ?: "Stop failed" }
                                busy = false
                            }
                        },
                        enabled = !busy,
                    ) {
                        Text("Stop Desktop")
                    }
                    Spacer(Modifier.width(8.dp))
                    OutlinedButton(
                        onClick = {
                            scope.launch { app.linuxDesktopManager.reset() }
                        },
                        colors = ButtonDefaults.outlinedButtonColors(
                            contentColor = MaterialTheme.colorScheme.error,
                        ),
                    ) {
                        Text("Reset Workspace")
                    }
                }
                if (actionError.isNotBlank()) {
                    Text(
                        text = actionError,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                        modifier = Modifier.padding(top = 4.dp),
                    )
                }
            }

            is LinuxDesktopState.Error -> {
                val installNeeded = !app.linuxDesktopManager.isGuiStackInstalled()
                Text(
                    text = "Error: ${current.message}",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.error,
                )
                Spacer(Modifier.height(8.dp))
                Row {
                    Button(
                        onClick = {
                            busy = true
                            actionError = ""
                            scope.launch {
                                runCatching {
                                    if (installNeeded) {
                                        app.linuxDesktopManager.installAndAwait()
                                    } else {
                                        app.linuxDesktopManager.start()
                                    }
                                }.onFailure {
                                    actionError =
                                        it.message ?: if (installNeeded) "Retry install failed" else "Retry failed"
                                }
                                busy = false
                            }
                        },
                        enabled = !busy,
                    ) {
                        Text(if (installNeeded) "Retry Install" else "Retry Start")
                    }
                    Spacer(Modifier.width(8.dp))
                    OutlinedButton(
                        onClick = {
                            scope.launch { app.linuxDesktopManager.reset() }
                        },
                        colors = ButtonDefaults.outlinedButtonColors(
                            contentColor = MaterialTheme.colorScheme.error,
                        ),
                    ) {
                        Text("Reset Workspace")
                    }
                }
            }
        }

        Spacer(Modifier.height(16.dp))
        SettingsToggleRow(
            title = "Enable Linux Desktop",
            subtitle = "Expose the linux_desktop tool to agents",
            checked = settings.linuxDesktopEnabled,
            onCheckedChange = { viewModel.updateLinuxDesktopEnabled(it) },
            contentDescription = "Enable Linux Desktop",
        )
        Spacer(Modifier.height(4.dp))
        Text(
            text = "The desktop workspace lives in app-private storage outside the Linux sandbox home and is never " +
                "mounted into sandbox_execute or the Account Sandbox. Resetting the regular Linux sandbox removes " +
                "the XFCE packages too.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (state is LinuxDesktopState.NotInstalled) {
            Spacer(Modifier.height(8.dp))
            Text(
                text = "The regular Linux Sandbox must be installed first; this installer prepares it automatically.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

/**
 * Google Workspace plugin configuration.
 *
 * Shows sign-in status, per-service toggles for all 13 GWS services,
 * audit logging toggle, and a test connection button. Reads from
 * [AppSettings] and persists via [SettingsViewModel].
 */
@Composable
private fun GoogleWorkspaceConfig(
    settings: AppSettings,
    viewModel: SettingsViewModel,
    isSignedIn: Boolean,
    accountEmail: String?,
    onSignIn: (() -> Unit)? = null,
    onSignOut: (() -> Unit)? = null,
) {
    val allowedServices = remember(settings.googleWorkspaceAllowedServices) {
        settings.googleWorkspaceAllowedServices
            .split(",")
            .map { it.trim() }
            .filter { it in ALL_GWS_SERVICES }
            .ifEmpty { ALL_GWS_SERVICES }
            .toSet()
    }

    Column {
        // Sign-in status
        if (isSignedIn) {
            Card(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(12.dp),
                colors = CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.primaryContainer,
                ),
            ) {
                Row(
                    modifier = Modifier.padding(16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(
                        imageVector = Icons.Outlined.CheckCircle,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(20.dp),
                    )
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        Text(
                            text = "Connected",
                            style = MaterialTheme.typography.titleSmall,
                        )
                        if (accountEmail != null) {
                            Text(
                                text = accountEmail,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                    if (onSignOut != null) {
                        OutlinedButton(onClick = onSignOut) {
                            Text("Sign Out")
                        }
                    }
                }
            }
        } else {
            if (onSignIn != null) {
                FilledTonalButton(
                    onClick = onSignIn,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text("Sign in with Google")
                }
                Spacer(Modifier.height(4.dp))
                Text(
                    text = "Required to access Gmail, Drive, Calendar, and other Workspace services",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }

        Spacer(Modifier.height(16.dp))

        // Enable toggle
        SettingsToggleRow(
            title = "Enable Google Workspace",
            subtitle = "Allow agents to use Gmail, Drive, Calendar, and more",
            checked = settings.googleWorkspaceEnabled,
            onCheckedChange = { viewModel.updateGoogleWorkspaceEnabled(it) },
            contentDescription = "Enable Google Workspace",
        )

        Spacer(Modifier.height(16.dp))

        // Service toggles
        Text(
            text = "Allowed Services",
            style = MaterialTheme.typography.titleSmall,
        )
        Spacer(Modifier.height(8.dp))

        ALL_GWS_SERVICES.forEach { service ->
            val label = GWS_SERVICE_LABELS[service] ?: service
            val isChecked = service in allowedServices
            SettingsToggleRow(
                title = label,
                subtitle = service,
                checked = isChecked,
                onCheckedChange = {
                    val newServices = if (isChecked) {
                        allowedServices - service
                    } else {
                        allowedServices + service
                    }
                    viewModel.updateGoogleWorkspaceAllowedServices(
                        newServices.sorted().joinToString(","),
                    )
                },
                contentDescription = "Toggle $label",
            )
        }

        Spacer(Modifier.height(16.dp))

        // Audit log
        SettingsToggleRow(
            title = "Audit Logging",
            subtitle = "Log all Google Workspace API calls",
            checked = settings.googleWorkspaceAuditLog,
            onCheckedChange = { viewModel.updateGoogleWorkspaceAuditLog(it) },
            contentDescription = "Toggle audit logging",
        )
    }
}
