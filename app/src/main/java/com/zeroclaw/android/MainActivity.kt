/*
 * Copyright 2026 Zero-Assist Community
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 */

package com.zeroclaw.android

import android.content.Intent
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.windowsizeclass.ExperimentalMaterial3WindowSizeClassApi
import androidx.compose.material3.windowsizeclass.calculateWindowSizeClass
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.withFrameNanos
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.zeroclaw.android.model.AppSettings
import com.zeroclaw.android.model.ThemeMode
import com.zeroclaw.android.navigation.ZeroAssistAppShell
import com.zeroclaw.android.startup.AppStartupTrace
import com.zeroclaw.android.service.VoiceAssistantIntentRouter
import com.zeroclaw.android.service.VoiceAssistantLaunchRequests
import com.zeroclaw.android.service.routine.RoutineNotificationManager
import com.zeroclaw.android.ui.theme.ZeroAssistTheme

/**
 * Main entry point for the Zero-Assist Android application.
 *
 * Sets up edge-to-edge display and delegates all UI to
 * [ZeroAssistAppShell] which manages navigation, the adaptive
 * navigation bar, and all screens.
 */
class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (savedInstanceState == null) handleVoiceAssistantIntent(intent)
        handleRoutineIntent(intent)
        enableEdgeToEdge()
        if (!BuildConfig.DEBUG) {
            window.setFlags(
                WindowManager.LayoutParams.FLAG_SECURE,
                WindowManager.LayoutParams.FLAG_SECURE,
            )
        }
        setContent {
            val app = application as ZeroClawApplication
            LaunchedEffect(Unit) {
                withFrameNanos { }
                AppStartupTrace.mark("first_compose_frame")
                app.initializeDeferredWorkManager()
            }
            val settings by app.settingsRepository.settings
                .collectAsStateWithLifecycle(
                    initialValue = AppSettings(),
                )
            val darkTheme =
                when (settings.theme) {
                    ThemeMode.SYSTEM -> isSystemInDarkTheme()
                    ThemeMode.LIGHT -> false
                    ThemeMode.DARK -> true
                }
            ZeroAssistTheme(darkTheme = darkTheme) {
                @OptIn(ExperimentalMaterial3WindowSizeClassApi::class)
                val windowSizeClass = calculateWindowSizeClass(this@MainActivity)
                ZeroAssistAppShell(
                    windowWidthSizeClass = windowSizeClass.widthSizeClass,
                )
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleVoiceAssistantIntent(intent)
        handleRoutineIntent(intent)
    }

    private fun handleRoutineIntent(intent: Intent?) {
        if (intent?.getBooleanExtra(RoutineNotificationManager.EXTRA_OPEN_ROUTINES, false) != true) {
            return
        }
        intent.removeExtra(RoutineNotificationManager.EXTRA_OPEN_ROUTINES)
        (application as ZeroClawApplication).routineOpenRequests.requestOpen()
    }

    private fun handleVoiceAssistantIntent(intent: Intent?) {
        val target = when {
            intent?.action == VoiceAssistantIntentRouter.ACTION_OPEN_VOICE_SETTINGS ->
                VoiceAssistantLaunchRequests.Destination.Settings
            VoiceAssistantIntentRouter.opensVoiceAssistant(intent) ->
                VoiceAssistantLaunchRequests.Destination.Assistant
            else -> return
        }
        (application as ZeroClawApplication).voiceAssistantLaunchRequests.requestOpen(target)
    }
}
