/*
 * Copyright 2026 Zero-Assist Community
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 */

package com.zeroclaw.android.service.sandbox

/** Lifecycle state of the optional logged-in account sandbox. */
sealed interface AccountSandboxState {
    /** The GUI/browser stack or helper has not been installed. */
    data object NotInstalled : AccountSandboxState

    /** Packages or helper files are being installed. */
    data class Installing(val message: String) : AccountSandboxState

    /** The stack is installed but the browser supervisor is stopped. */
    data object Stopped : AccountSandboxState

    /** The browser supervisor is starting. */
    data object Starting : AccountSandboxState

    /** Chromium is running on the virtual display and the bridge is ready. */
    data object Running : AccountSandboxState

    /** Installation or startup failed. */
    data class Error(
        val message: String,
        val recoverable: Boolean = true,
    ) : AccountSandboxState
}

/** Raised when an account browser action violates a policy or the stack is not ready. */
class AccountSandboxException(
    message: String,
    val code: String = "account_sandbox_error",
) : IllegalStateException(message)
