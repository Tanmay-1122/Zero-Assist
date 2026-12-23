/*
 * Copyright 2026 Zero-Assist Community
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 */

package com.zeroclaw.android.service.sandbox

/** Lifecycle state of the optional XFCE Linux desktop. */
sealed interface LinuxDesktopState {
    /** The GUI stack or helper has not been installed. */
    data object NotInstalled : LinuxDesktopState

    /** Packages or helper files are being installed. */
    data class Installing(val message: String) : LinuxDesktopState

    /** The stack is installed but the desktop supervisor is stopped. */
    data object Stopped : LinuxDesktopState

    /** The desktop supervisor is starting. */
    data object Starting : LinuxDesktopState

    /** XFCE is running on the virtual display and the bridge is ready. */
    data object Running : LinuxDesktopState

    /** Installation or startup failed. */
    data class Error(
        val message: String,
        val recoverable: Boolean = true,
    ) : LinuxDesktopState
}

/** Raised when a Linux desktop action cannot be completed. */
class LinuxDesktopException(
    message: String,
    val code: String = "linux_desktop_error",
) : IllegalStateException(message)
