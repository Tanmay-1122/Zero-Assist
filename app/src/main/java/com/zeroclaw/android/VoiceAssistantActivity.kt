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
import com.zeroclaw.android.service.VoiceAssistantCommandLauncher
import com.zeroclaw.android.service.VoiceAssistantIntentRouter
import com.zeroclaw.android.ui.screen.voice.VoiceAssistantStandaloneHost

/** Translucent host for user-invoked Android Assist and the wake notification. */
class VoiceAssistantActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)

        setContent {
            val app = application as ZeroClawApplication
            VoiceAssistantStandaloneHost(
                app = app,
                onCloseSurface = { finish() },
                onOpenVoiceSettings = {
                    startActivity(
                        Intent(this@VoiceAssistantActivity, MainActivity::class.java)
                            .setAction(VoiceAssistantIntentRouter.ACTION_OPEN_VOICE_SETTINGS)
                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP),
                    )
                    finish()
                },
                launchCommand = { command, _ ->
                    VoiceAssistantCommandLauncher.launch(
                        context = this@VoiceAssistantActivity,
                        command = command,
                    )
                },
            )
        }
    }
}
