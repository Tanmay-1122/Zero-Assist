/* Copyright 2026 Zero-Assist Community. MIT License. */
package com.zeroclaw.android.ui.screen.plugins

import android.app.Application
import android.content.Intent
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.zeroclaw.android.ZeroClawApplication
import com.zeroclaw.android.model.ServiceState
import com.zeroclaw.android.service.ZeroClawDaemonService
import com.zeroclaw.android.service.composio.ComposioFailure
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

internal enum class ComposioStep(val label: String) {
    Starting("Preparing sign-in…"),
    Waiting("Finish in your browser, then return to Zero-Assist."),
    Verifying("Checking your Composio tools…"),
    Disconnecting("Disconnecting…"),
}

/** Survives rotations without keeping an Activity or putting the authorization URL in saved state. */
internal class ComposioLoginViewModel(application: Application) : AndroidViewModel(application) {
    private val app = application as ZeroClawApplication
    private val connect = app.composioConnect
    private val browser = Channel<String>()
    private val step = MutableStateFlow<ComposioStep?>(null)
    private val error = MutableStateFlow<String?>(null)
    private var operation: Job? = null

    val openBrowser = browser.receiveAsFlow()
    val progress = step.asStateFlow()
    val message = error.asStateFlow()
    val connectionIssue = connect.connectionIssue

    fun signIn() {
        if (operation?.isCompleted == false) return
        error.value = null
        step.value = ComposioStep.Starting
        operation = viewModelScope.launch {
            var holding = false
            try {
                if (app.daemonBridge.serviceState.value in setOf(ServiceState.STOPPED, ServiceState.ERROR)) {
                    app.startForegroundService(serviceIntent(ZeroClawDaemonService.ACTION_OAUTH_HOLD))
                    holding = true
                }
                connect.signIn(
                    openBrowser = { url ->
                        step.value = ComposioStep.Waiting
                        withTimeoutOrNull(15_000) { browser.send(url) }
                            ?: throw ComposioFailure("Return to the Composio plugin and start sign-in again.")
                    },
                    verifying = { step.value = ComposioStep.Verifying },
                )
            } catch (canceled: CancellationException) {
                throw canceled
            } catch (failure: ComposioFailure) {
                error.value = failure.message
            } catch (_: Exception) {
                error.value = "Couldn’t connect to Composio. Check your internet connection and try again."
            } finally {
                if (holding) {
                    runCatching { app.startService(serviceIntent(ZeroClawDaemonService.ACTION_RELEASE_OAUTH_HOLD)) }
                }
                step.value = null
            }
        }
    }

    fun cancel(browserUnavailable: Boolean = false) {
        if (step.value == ComposioStep.Disconnecting) return
        if (browserUnavailable) error.value = "Install or enable a browser to sign in to Composio."
        operation?.cancel()
    }

    fun disconnect() {
        if (operation?.isCompleted == false) return
        error.value = null
        step.value = ComposioStep.Disconnecting
        operation = viewModelScope.launch {
            try {
                if (!connect.disconnect()) {
                    error.value = "Disconnected on this device. To revoke remote access, check your Composio account."
                }
            } catch (canceled: CancellationException) {
                throw canceled
            } catch (_: Exception) {
                error.value = "Couldn’t finish disconnecting. Check your Composio account and try again."
            } finally {
                step.value = null
            }
        }
    }

    private fun serviceIntent(action: String) = Intent(app, ZeroClawDaemonService::class.java).setAction(action)
}
