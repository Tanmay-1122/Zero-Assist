/* Copyright 2026 Zero-Assist Community. MIT License. */
package com.zeroclaw.android.ui.screen.voice

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.compose.currentStateAsState
import com.zeroclaw.android.service.wake.WakeCommandSource
import com.zeroclaw.android.service.wake.WakeTurn
import kotlinx.coroutines.CancellationException

/** A null transcript is still being captured/decoded. An empty one needs a typed correction. */
internal data class WakeCommandUi(val turn: WakeTurn, val transcript: String? = null)

/** For the unlocked activity or a focused assistant window. No recording goes in saved state. */
@Composable
internal fun rememberWakeCommand(
    detector: WakeCommandSource,
    viewModel: VoiceAssistantViewModel,
): WakeCommandUi? {
    val current by detector.inbox.turn.collectAsStateWithLifecycle()
    val active = current ?: return null
    val lifecycle by LocalLifecycleOwner.current.lifecycle.currentStateAsState()
    if (lifecycle != Lifecycle.State.RESUMED) return WakeCommandUi(active)

    var review by remember(active.id) { mutableStateOf<String?>(null) }
    LaunchedEffect(active.id, active.recorded) {
        if (!active.recorded) return@LaunchedEffect
        val result = try {
            detector.transcribe(active.id).orEmpty().trim()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            ""
        } catch (_: LinkageError) {
            ""
        }
        // consume() rechecks the lock, expiry and confirmation requirement after inference.
        if (result.isNotEmpty() && detector.inbox.consume(active.id, confirmed = false)) {
            viewModel.openAssistant()
            viewModel.submitTextPrompt(result)
        } else {
            review = result
        }
    }
    return WakeCommandUi(active, review)
}
