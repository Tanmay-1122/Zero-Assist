/*
 * Copyright 2026 Zero-Assist Community
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 */

package com.zeroclaw.android.ui.screen.voice

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.zeroclaw.android.ZeroClawApplication
import com.zeroclaw.android.model.ThemeMode
import com.zeroclaw.android.model.VoiceAssistantCommand
import com.zeroclaw.android.service.VoiceAssistantCommandLaunchResult
import com.zeroclaw.android.service.SettingsVoiceWakeupPreferences
import com.zeroclaw.android.ui.component.LockGateScreen
import com.zeroclaw.android.ui.theme.ZeroAssistTheme

@Composable
internal fun rememberVoiceAssistantViewModel(app: ZeroClawApplication): VoiceAssistantViewModel {
    val factory = remember(app) {
        VoiceAssistantViewModel.factory(
            repository = app.localVoiceCatalogRepository,
            localVoiceStorage = app.localVoiceStorage,
            localSpeechRecognizerProvider = { app.localSpeechRecognizer },
            voiceContactLookup = app.voiceContactLookup,
            voiceAssistantConversation = app.voiceAssistantConversation,
            localSpeechSynthesizerProvider = { app.localSpeechSynthesizer },
            voiceDownloadManager = app.voiceDownloadManager,
            voiceOutputPreferences = app.voiceOutputPreferences,
            voiceWakeupPreferences = SettingsVoiceWakeupPreferences(app.settingsRepository),
            voiceWakeupDetectorProvider = { app.voiceWakeupDetector },
            voiceWakeupServiceController = app.voiceWakeupServiceController,
            canInteract = { app.voiceWakeupDetector.inbox.canInteract() },
        )
    }
    return viewModel(factory = factory)
}

/** Android Assist has an activity. A hands-free window never impersonates a resumed activity. */
@Composable
fun VoiceAssistantStandaloneHost(
    app: ZeroClawApplication,
    onCloseSurface: () -> Unit,
    onOpenVoiceSettings: () -> Unit,
    launchCommand: suspend (
        VoiceAssistantCommand,
        suspend (String) -> Unit,
    ) -> VoiceAssistantCommandLaunchResult,
    modifier: Modifier = Modifier,
    systemOverlay: Boolean = false,
) {
    val ready by app.repositoriesReady.collectAsStateWithLifecycle(initialValue = false)
    if (!ready) return
    val loadedSettings by app.settingsRepository.settings.collectAsStateWithLifecycle(initialValue = null)
    val settings = loadedSettings ?: return
    val locked by app.sessionLockManager.isLocked.collectAsStateWithLifecycle()
    val darkTheme =
        when (settings.theme) {
            ThemeMode.SYSTEM -> isSystemInDarkTheme()
            ThemeMode.LIGHT -> false
            ThemeMode.DARK -> true
        }
    val voiceAssistantViewModel = rememberVoiceAssistantViewModel(app)
    val detector = app.voiceWakeupDetector
    val turn by detector.inbox.turn.collectAsStateWithLifecycle()
    val visible by voiceAssistantViewModel.assistantVisible.collectAsStateWithLifecycle()
    var opened by remember { mutableStateOf(false) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val launch by rememberUpdatedState(launchCommand)

    LaunchedEffect(voiceAssistantViewModel, lifecycle) {
        voiceAssistantViewModel.voiceCommands.collect { command ->
            voiceAssistantViewModel.runCommandLaunch(
                command = command,
                launchCommand = { request, progress ->
                    if (lifecycle.currentState == Lifecycle.State.RESUMED && app.voiceWakeupDetector.unlocked()) {
                        launch(request, progress)
                    } else {
                        VoiceAssistantCommandLaunchResult(
                            success = false,
                            failureMessage = "Unlock Zero-Assist to try this command again.",
                            shouldSpeak = false,
                        )
                    }
                },
            )
        }
    }
    LaunchedEffect(visible, turn?.id) {
        if (visible || turn != null) {
            opened = true
        } else if (opened || systemOverlay) {
            onCloseSurface()
        }
    }

    ZeroAssistTheme(darkTheme = darkTheme) {
        if (locked && settings.lockEnabled && settings.pinHash.isNotEmpty()) {
            // A service window must never collect a PIN above a different application.
            if (systemOverlay) {
                LaunchedEffect(Unit) { onCloseSurface() }
            } else {
                LockGateScreen(pinHash = settings.pinHash, onUnlock = app.sessionLockManager::unlock)
            }
        } else {
            if (!systemOverlay) {
                LifecycleResumeEffect(detector) {
                    detector.inbox.setResumed(true, voiceAssistantViewModel)
                    onPauseOrDispose { detector.inbox.setResumed(false, voiceAssistantViewModel) }
                }
                LaunchedEffect(voiceAssistantViewModel) {
                    if (!opened && detector.inbox.turn.value == null) voiceAssistantViewModel.openAssistant()
                }
            }
            VoiceAssistantHost(
                viewModel = voiceAssistantViewModel,
                detector = detector,
                systemOverlay = systemOverlay,
                onOpenVoiceSettings = onOpenVoiceSettings,
                modifier = modifier,
            )
        }
    }
}
