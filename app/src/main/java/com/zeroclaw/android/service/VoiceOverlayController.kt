/* Copyright 2026 Zero-Assist Community. MIT License. */
package com.zeroclaw.android.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.provider.Settings
import androidx.core.content.ContextCompat
import com.zeroclaw.android.MainActivity
import com.zeroclaw.android.ZeroClawApplication
import com.zeroclaw.android.ui.screen.voice.VoiceAssistantStandaloneHost
import java.io.Closeable
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/** Owned by the microphone service. A wake never launches an activity from the background. */
internal class VoiceOverlayController(
    private val app: ZeroClawApplication,
    private val scope: CoroutineScope,
) : Closeable {
    private val detector = app.voiceWakeupDetector
    private val inbox = detector.inbox
    private var panel: VoiceOverlayWindow? = null
    private var monitor: Job? = null
    private val screenOff = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action == Intent.ACTION_SCREEN_OFF) {
                inbox.requireReview()
                hide()
            }
        }
    }

    init {
        ContextCompat.registerReceiver(
            app, screenOff, IntentFilter(Intent.ACTION_SCREEN_OFF), ContextCompat.RECEIVER_NOT_EXPORTED,
        )
    }

    private val observer = scope.launch {
        combine(inbox.turn, inbox.hasForegroundHost) { turn, foreground -> turn to foreground }
            .collect { (turn, foreground) ->
                when {
                    foreground -> hide()
                    turn == null || turn.recorded || panel != null -> Unit
                    inbox.canPresentOverlay(turn.id) && allowed() -> show()
                }
            }
    }

    private fun allowed() = detector.unlocked() && Settings.canDrawOverlays(app) && !inbox.hasForegroundHost.value

    private fun show() {
        try {
            lateinit var window: VoiceOverlayWindow
            window = VoiceOverlayWindow(
                context = app,
                onFocus = inbox::setOverlayFocused,
                onDismiss = {
                    if (panel === window) {
                        inbox.discard()
                        hide()
                    }
                },
                onHidden = { if (panel === window) hide() },
            )
            panel = window
            window.show {
                VoiceAssistantStandaloneHost(
                    app = app,
                    systemOverlay = true,
                    onCloseSurface = { if (panel === window) hide() },
                    onOpenVoiceSettings = {
                        val intent = Intent(app, MainActivity::class.java)
                            .setAction(VoiceAssistantIntentRouter.ACTION_OPEN_VOICE_SETTINGS)
                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                        runCatching { app.startActivity(intent) }
                    },
                    launchCommand = { command, _ ->
                        if (panel === window && window.focused && allowed()) {
                            VoiceAssistantCommandLauncher.launch(app, command)
                        } else {
                            VoiceAssistantCommandLaunchResult(false, "Unlock Zero-Assist to try again.", shouldSpeak = false)
                        }
                    },
                )
            }
            monitor = scope.launch {
                // Only run while a panel exists. Some OEMs silently deny focus or revoke access.
                delay(1_500)
                while (isActive && panel === window) {
                    if (!window.focused || !allowed()) {
                        hide()
                        return@launch
                    }
                    delay(500)
                }
            }
        } catch (_: RuntimeException) {
            // Special access may be revoked between canDrawOverlays and addView.
            inbox.requireReview()
            hide()
        }
    }

    private fun hide() {
        monitor?.cancel()
        monitor = null
        val window = panel ?: return
        panel = null
        window.close()
    }

    override fun close() {
        observer.cancel()
        app.unregisterReceiver(screenOff)
        hide()
    }
}
