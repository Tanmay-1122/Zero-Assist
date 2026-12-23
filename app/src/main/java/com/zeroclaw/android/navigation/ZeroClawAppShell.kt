/*
 * Copyright 2026 Zero-Assist Community
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 */

package com.zeroclaw.android.navigation

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.outlined.CloudOff
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar


import androidx.compose.material3.windowsizeclass.WindowWidthSizeClass
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavDestination
import androidx.navigation.NavDestination.Companion.hasRoute
import androidx.navigation.NavDestination.Companion.hierarchy
import androidx.navigation.NavHostController
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import com.zeroclaw.android.ZeroClawApplication
import com.zeroclaw.android.model.ServiceState
import com.zeroclaw.android.service.ChatCompletionEvent
import com.zeroclaw.android.service.ChatSurface
import com.zeroclaw.android.service.VoiceAssistantCommandLauncher
import com.zeroclaw.android.service.VoiceAssistantCommandLaunchResult
import com.zeroclaw.android.service.VoiceAssistantLaunchRequests
import com.zeroclaw.android.service.wake.WakeCommandSource
import com.zeroclaw.android.ui.component.LockGateScreen
import com.zeroclaw.android.ui.component.ZeroAssistBottomBar
import com.zeroclaw.android.ui.screen.voice.VoiceAssistantHost
import com.zeroclaw.android.ui.screen.voice.VoiceAssistantViewModel
import com.zeroclaw.android.ui.screen.voice.rememberVoiceAssistantViewModel
import com.zeroclaw.android.ui.theme.ZeroAssistDimens
import com.zeroclaw.android.viewmodel.DaemonViewModel
import kotlinx.coroutines.delay
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import com.zeroclaw.android.backup.BackupViewModel
import com.zeroclaw.android.backup.SyncStatus
import com.zeroclaw.android.ui.backup.SyncStatusIndicator

/** Set of top-level routes where the bottom navigation bar should be visible. */
private val topLevelRoutes = TopLevelDestination.entries.map { it.route::class }

/**
 * Root composable providing the application shell with adaptive navigation
 * and a top app bar.
 *
 * Uses [NavigationSuiteScaffold] to automatically switch between a bottom
 * navigation bar (< 600dp), navigation rail (600-840dp), and navigation
 * drawer (840dp+) based on the current window width.
 *
 * A compact status indicator is visible in the top bar to provide
 * persistent daemon status feedback.
 *
 * @param windowWidthSizeClass Current [WindowWidthSizeClass] for responsive layout.
 * @param viewModel The [DaemonViewModel] for daemon state.
 */

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ZeroAssistAppShell(
    windowWidthSizeClass: WindowWidthSizeClass,
) {
    val context = LocalContext.current
    val app = context.applicationContext as ZeroClawApplication

    // Wait for repositories to be ready before creating ViewModels that depend on them
    val repositoriesReady by app.repositoriesReady.collectAsStateWithLifecycle(initialValue = false)

    if (!repositoriesReady) {
        Box(
            modifier = Modifier.fillMaxSize(),
            contentAlignment = Alignment.Center,
        ) {
            // Show loading indicator while repositories initialize
            androidx.compose.material3.CircularProgressIndicator()
        }
        return
    }

    val viewModel: DaemonViewModel = viewModel()
    val voiceAssistantViewModel = rememberVoiceAssistantViewModel(app)
    val onboardingCompleted by app.onboardingRepository.isCompleted.collectAsStateWithLifecycle(
        initialValue = true,
    )
    val backupViewModel = rememberBackupViewModel(context, onboardingCompleted)
    val isDriveSignedIn by (backupViewModel?.isSignedIn?.collectAsStateWithLifecycle()
        ?: remember { mutableStateOf(false) })
    val syncStatus by (backupViewModel?.syncStatus?.collectAsStateWithLifecycle()
        ?: remember { mutableStateOf(SyncStatus.IDLE) })

    val startDestination: Any =
        if (onboardingCompleted) DashboardRoute else OnboardingRoute

    val navController = rememberNavController()
    LaunchVoiceCommandCollector(voiceAssistantViewModel, app, context)

    val navBackStackEntry by navController.currentBackStackEntryAsState()
    val currentDestination = navBackStackEntry?.destination
    val serviceState by viewModel.serviceState.collectAsStateWithLifecycle()

    val isLocked by app.sessionLockManager.isLocked.collectAsStateWithLifecycle()
    val loadedSettings by app.settingsRepository.settings.collectAsStateWithLifecycle(initialValue = null)
    val settings = loadedSettings ?: com.zeroclaw.android.model.AppSettings()
    val isOnboarding = currentDestination?.hasRoute(OnboardingRoute::class) == true
    val shouldShowLock =
        isLocked && settings.lockEnabled && settings.pinHash.isNotEmpty() && !isOnboarding
    LaunchRoutineOpenRequestCollector(app, navController, isOnboarding, shouldShowLock)
    LaunchChatOpenRequestCollector(app, navController, isOnboarding, shouldShowLock)

    var activeCompletion by remember { mutableStateOf<ChatCompletionEvent?>(null) }
    LaunchedEffect(app) {
        app.chatConversationCoordinator.completionEvents.collect { event ->
            activeCompletion = event
        }
    }
    LaunchedEffect(activeCompletion?.id) {
        val currentEvent = activeCompletion ?: return@LaunchedEffect
        delay(CHAT_COMPLETION_BANNER_TIMEOUT_MS)
        if (activeCompletion?.id == currentEvent.id) {
            activeCompletion = null
        }
    }

    val isTopLevel =
        !isOnboarding &&
            currentDestination?.hierarchy?.any { dest ->
                topLevelRoutes.any { routeClass -> dest.hasRoute(routeClass) }
            } == true

    val edgeMargin =
        if (windowWidthSizeClass == WindowWidthSizeClass.Compact) {
            ZeroAssistDimens.CompactEdgeMargin
        } else {
            ZeroAssistDimens.ExpandedEdgeMargin
        }

    Box(modifier = Modifier.fillMaxSize()) {
        if (isOnboarding) {
            OnboardingScaffold(
                navController = navController,
                startDestination = startDestination,
                edgeMargin = edgeMargin,
                voiceAssistantViewModel = voiceAssistantViewModel,
            )
        } else {
            // A single Scaffold + NavHost call site is shared between top-level
            // and detail destinations. Switching between them only swaps the
            // app-bar/bottom-bar chrome; the NavHost and its saved screen state
            // are never torn down and recreated on navigation.
            AppChromeScaffold(
                isTopLevel = isTopLevel,
                navController = navController,
                startDestination = startDestination,
                edgeMargin = edgeMargin,
                voiceAssistantViewModel = voiceAssistantViewModel,
                serviceState = serviceState,
                isDriveSignedIn = isDriveSignedIn,
                syncStatus = syncStatus,
                currentDestination = currentDestination,
            )
        }

        if (shouldShowLock) {
            LockGateScreen(
                pinHash = settings.pinHash,
                onUnlock = { app.sessionLockManager.unlock() },
            )
        }

        if (!shouldShowLock && !isOnboarding) {
            activeCompletion?.let { event ->
                Box(
                    modifier =
                        Modifier
                            .align(Alignment.TopCenter)
                            .padding(top = 72.dp),
                ) {
                    ChatCompletionBanner(
                        event = event,
                        onOpen = {
                            activeCompletion = null
                            app.chatConversationCoordinator.requestOpenConversation(
                                conversationId = event.conversationId,
                                surface = event.surface,
                            )
                        },
                        onDismiss = {
                            if (activeCompletion?.id == event.id) {
                                activeCompletion = null
                            }
                        },
                    )
                }
            }
        }
        if (loadedSettings != null && onboardingCompleted && currentDestination != null && !isOnboarding && !shouldShowLock) {
            VoiceAssistantLayer(
                app.voiceWakeupDetector,
                app.voiceAssistantLaunchRequests,
                voiceAssistantViewModel,
                navController,
            )
        }
    }
}

/** How long a background completion banner stays visible before auto-dismissing. */
private const val CHAT_COMPLETION_BANNER_TIMEOUT_MS = 6_000L

@Composable
private fun ChatCompletionBanner(
    event: ChatCompletionEvent,
    onOpen: () -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        modifier =
            modifier
                .padding(horizontal = 12.dp)
                .widthIn(max = 520.dp)
                .fillMaxWidth(),
        shape = RoundedCornerShape(14.dp),
        tonalElevation = 6.dp,
        shadowElevation = 6.dp,
        color = MaterialTheme.colorScheme.surface,
    ) {
        Column(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .clickable(onClick = onOpen)
                    .padding(start = 14.dp, end = 4.dp, top = 10.dp, bottom = 10.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Chat finished",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.primary,
                    )
                    Text(
                        text = event.title,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                IconButton(onClick = onDismiss) {
                    Icon(
                        imageVector = Icons.Default.Close,
                        contentDescription = "Dismiss completion notification",
                    )
                }
            }
            Text(
                text = event.outputPreview,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(end = 10.dp),
            )
        }
    }
}

@Composable
private fun rememberBackupViewModel(
    context: android.content.Context,
    onboardingCompleted: Boolean,
): BackupViewModel? {
    if (!onboardingCompleted) return null
    val factory = remember(context) {
        object : ViewModelProvider.Factory {
            override fun <T : ViewModel> create(modelClass: Class<T>): T {
                val appInstance = context.applicationContext as ZeroClawApplication
                @Suppress("UNCHECKED_CAST")
                return BackupViewModel(
                    syncRepository = appInstance.syncRepository,
                    settingsRepository = appInstance.settingsRepository,
                ) as T
            }
        }
    }
    return viewModel(factory = factory)
}

@Composable
private fun LaunchVoiceCommandCollector(
    voiceAssistantViewModel: VoiceAssistantViewModel,
    app: ZeroClawApplication,
    context: android.content.Context,
) {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(voiceAssistantViewModel, lifecycle, context) {
        voiceAssistantViewModel.voiceCommands.collect { command ->
            voiceAssistantViewModel.runCommandLaunch(
                command = command,
                launchCommand = { launchedCommand, _ ->
                    // Contact lookup can finish after the activity has paused or the phone has locked.
                    if (lifecycle.currentState != Lifecycle.State.RESUMED || !app.voiceWakeupDetector.unlocked()) {
                        VoiceAssistantCommandLaunchResult(
                            success = false,
                            failureMessage = "Open and unlock Zero-Assist to try this command again.",
                            shouldSpeak = false,
                        )
                    } else {
                        VoiceAssistantCommandLauncher.launch(context, launchedCommand)
                    }
                },
            )
        }
    }
}

@Composable
internal fun VoiceAssistantLayer(
    detector: WakeCommandSource,
    requests: VoiceAssistantLaunchRequests,
    viewModel: VoiceAssistantViewModel,
    navController: NavHostController,
) {
    val inbox = detector.inbox
    var resumed by remember { mutableStateOf(false) }
    LifecycleResumeEffect(inbox) {
        inbox.setResumed(true, viewModel)
        resumed = true
        onPauseOrDispose {
            inbox.setResumed(false, viewModel)
            resumed = false
        }
    }
    val turn by inbox.turn.collectAsStateWithLifecycle()
    val opened by viewModel.assistantVisible.collectAsStateWithLifecycle()
    if (resumed) {
        LaunchedEffect(requests, viewModel, navController) {
            requests.requests.collect { destination ->
                // A launch request cannot grant permission to submit a recording.
                if (inbox.turn.value != null) return@collect
                when (destination) {
                    VoiceAssistantLaunchRequests.Destination.Assistant -> viewModel.openAssistant()
                    VoiceAssistantLaunchRequests.Destination.Settings -> {
                        if (viewModel.assistantVisible.value) viewModel.closeAssistant()
                        navController.openVoiceSettings()
                    }
                }
            }
        }
    }
    // Keep permission launchers registered across the pause caused by a system permission dialog.
    if (opened || (resumed && turn != null)) {
        VoiceAssistantHost(viewModel, { navController.openVoiceSettings() }, detector = detector)
    }
}

internal fun NavHostController.openVoiceSettings() {
    if (currentDestination?.hasRoute(VoiceAssistantSettingsRoute::class) != true) {
        navigate(VoiceAssistantSettingsRoute) { launchSingleTop = true }
    }
}

@Composable
private fun LaunchRoutineOpenRequestCollector(
    app: ZeroClawApplication,
    navController: androidx.navigation.NavHostController,
    isOnboarding: Boolean,
    shouldShowLock: Boolean,
) {
    LaunchedEffect(app, navController, isOnboarding, shouldShowLock) {
        app.routineOpenRequests.requests.collect {
            if (!isOnboarding && !shouldShowLock) {
                navController.navigate(RoutinesRoute) {
                    launchSingleTop = true
                }
            }
        }
    }
}

@Composable
private fun LaunchChatOpenRequestCollector(
    app: ZeroClawApplication,
    navController: androidx.navigation.NavHostController,
    isOnboarding: Boolean,
    shouldShowLock: Boolean,
) {
    val pendingOpenConversationId by
        app.chatConversationCoordinator.pendingOpenConversationId.collectAsStateWithLifecycle()
    val pendingOpenSurface by
        app.chatConversationCoordinator.pendingOpenSurface.collectAsStateWithLifecycle()
    LaunchedEffect(
        pendingOpenConversationId,
        pendingOpenSurface,
        navController,
        isOnboarding,
        shouldShowLock,
    ) {
        val targetId = pendingOpenConversationId?.takeIf { it.isNotBlank() } ?: return@LaunchedEffect
        if (isOnboarding || shouldShowLock) return@LaunchedEffect
        val currentDestination = navController.currentDestination
        when (pendingOpenSurface) {
            ChatSurface.GROUP_CHAT -> {
                if (currentDestination?.hasRoute(AgentGroupChatRoute::class) != true) {
                    navController.navigate(AgentGroupChatRoute(familyId = targetId)) {
                        popUpTo<TerminalRoute> { inclusive = false }
                        launchSingleTop = true
                    }
                }
            }
            ChatSurface.TERMINAL -> {
                if (currentDestination?.hasRoute(TerminalRoute::class) != true) {
                    navController.navigate(TerminalRoute()) {
                        popUpTo<TerminalRoute> { inclusive = false }
                        launchSingleTop = true
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun OnboardingScaffold(
    navController: androidx.navigation.NavHostController,
    startDestination: Any,
    edgeMargin: androidx.compose.ui.unit.Dp,
    voiceAssistantViewModel: VoiceAssistantViewModel,
) {
    Scaffold { innerPadding ->
        ZeroAssistNavHost(
            navController = navController,
            startDestination = startDestination,
            edgeMargin = edgeMargin,
            voiceAssistantViewModel = voiceAssistantViewModel,
            modifier = Modifier.padding(innerPadding),
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun AppChromeScaffold(
    isTopLevel: Boolean,
    navController: androidx.navigation.NavHostController,
    startDestination: Any,
    edgeMargin: androidx.compose.ui.unit.Dp,
    voiceAssistantViewModel: VoiceAssistantViewModel,
    serviceState: ServiceState,
    isDriveSignedIn: Boolean,
    syncStatus: com.zeroclaw.android.backup.SyncStatus,
    currentDestination: NavDestination?,
) {
    val selectedDestination =
        if (isTopLevel) {
            TopLevelDestination.entries.firstOrNull { destination ->
                currentDestination?.hierarchy?.any { dest ->
                    dest.hasRoute(destination.route::class)
                } == true
            }
        } else {
            null
        }
    val detailTitle =
        if (isTopLevel) {
            null
        } else {
            screenTitleFor(currentDestination) ?: "Zero-Assist"
        }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    if (isTopLevel) {
                        TopBarTitle(serviceState = serviceState)
                    } else {
                        TopBarTitle(
                            serviceState = serviceState,
                            title = detailTitle ?: "Zero-Assist",
                        )
                    }
                },
                navigationIcon = {
                    if (!isTopLevel) {
                        IconButton(onClick = { navController.popBackStack() }) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                                contentDescription = "Navigate back",
                            )
                        }
                    }
                },
                actions = {
                    if (isTopLevel) {
                        com.zeroclaw.android.ui.screen.plugins.TermuxStatusIndicator()
                        Spacer(modifier = Modifier.width(8.dp))
                    }
                    if (isDriveSignedIn) {
                        SyncStatusIndicator(status = syncStatus)
                    } else {
                        DriveUnavailableStub()
                    }
                },
            )
        },
        bottomBar = {
            if (isTopLevel) {
                ZeroAssistBottomBar(
                    selectedDestination = selectedDestination,
                    onNavigate = { destination ->
                        navController.navigate(destination.route) {
                            popUpTo(navController.graph.startDestinationId) { saveState = true }
                            launchSingleTop = true
                            restoreState = true
                        }
                    },
                )
            }
        },
    ) { innerPadding ->
        ZeroAssistNavHost(
            navController = navController,
            startDestination = startDestination,
            edgeMargin = edgeMargin,
            voiceAssistantViewModel = voiceAssistantViewModel,
            modifier = Modifier.padding(innerPadding),
        )
    }
}

@Composable
private fun TopBarTitle(
    serviceState: ServiceState,
    title: String = "Zero-Assist",
) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(
            text = title,
            style = MaterialTheme.typography.titleLarge,
            fontWeight = FontWeight.Bold,
        )
        Spacer(modifier = Modifier.width(6.dp))
        Box(
            modifier =
                Modifier
                    .size(6.dp)
                    .background(
                        color = when (serviceState) {
                            ServiceState.RUNNING -> MaterialTheme.colorScheme.primary
                            ServiceState.STARTING, ServiceState.STOPPING -> MaterialTheme.colorScheme.tertiary
                            else -> MaterialTheme.colorScheme.error
                        },
                        shape = CircleShape,
                    ),
        )
        Spacer(modifier = Modifier.width(6.dp))
        Text(
            text = statusLabelFor(serviceState),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}
@Composable
private fun DriveUnavailableStub() {
    Icon(
        imageVector = Icons.Outlined.CloudOff,
        contentDescription = "Drive not signed in",
        tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.38f),
        modifier = Modifier.padding(8.dp),
    )
}

private fun statusLabelFor(serviceState: ServiceState): String =
    when (serviceState) {
        ServiceState.STOPPED -> "Stopped"
        ServiceState.STARTING -> "Starting"
        ServiceState.RUNNING -> "Running"
        ServiceState.STOPPING -> "Stopping"
        ServiceState.ERROR -> "Error"
    }

private fun screenTitleFor(destination: NavDestination?): String? {
    TopLevelDestination.entries
        .find { destination?.hasRoute(it.route::class) == true }
        ?.let { return it.label }
    return when {
        destination?.hasRoute(VoiceAssistantSettingsRoute::class) == true -> "Voice Assistant"
        destination?.hasRoute(RoutinesRoute::class) == true -> "Routines"
        destination?.hasRoute(RoutineEditorRoute::class) == true -> "Routine"
        else -> null
    }
}
