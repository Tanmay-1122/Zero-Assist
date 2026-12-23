/*
 * Zero-Assist Community
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 */

package com.zeroclaw.android.service.sandbox

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test

@DisplayName("SandboxBridgeServer timeout resolution")
class SandboxBridgeTimeoutTest {

    @Test
    @DisplayName("foreground default is 30 seconds")
    fun `foreground default is 30 seconds`() {
        assertEquals(
            30L,
            SandboxBridgeServer.resolveTimeoutSeconds(
                requestedTimeout = null,
                background = false,
                isLongRunning = false,
            ),
        )
    }

    @Test
    @DisplayName("foreground long-running commands use the foreground cap")
    fun `foreground long-running commands use the foreground cap`() {
        assertEquals(
            SandboxBridgeServer.MAX_FOREGROUND_TIMEOUT_SECS,
            SandboxBridgeServer.resolveTimeoutSeconds(
                requestedTimeout = null,
                background = false,
                isLongRunning = true,
            ),
        )
    }

    @Test
    @DisplayName("foreground timeouts are clamped below the Rust client timeout")
    fun `foreground timeouts are clamped below the Rust client timeout`() {
        assertEquals(
            50L,
            SandboxBridgeServer.resolveTimeoutSeconds(
                requestedTimeout = 180L,
                background = false,
                isLongRunning = false,
            ),
        )
        assertEquals(
            45L,
            SandboxBridgeServer.resolveTimeoutSeconds(
                requestedTimeout = 45L,
                background = false,
                isLongRunning = false,
            ),
        )
        assertEquals(
            1L,
            SandboxBridgeServer.resolveTimeoutSeconds(
                requestedTimeout = 0L,
                background = false,
                isLongRunning = false,
            ),
        )
    }

    @Test
    @DisplayName("background timeouts can use the full background maximum")
    fun `background timeouts can use the full background maximum`() {
        assertEquals(
            10800L,
            SandboxBridgeServer.resolveTimeoutSeconds(
                requestedTimeout = null,
                background = true,
                isLongRunning = false,
            ),
        )
        assertEquals(
            600L,
            SandboxBridgeServer.resolveTimeoutSeconds(
                requestedTimeout = 600L,
                background = true,
                isLongRunning = false,
            ),
        )
        assertEquals(
            10800L,
            SandboxBridgeServer.resolveTimeoutSeconds(
                requestedTimeout = 20000L,
                background = true,
                isLongRunning = false,
            ),
        )
        assertEquals(
            120L,
            SandboxBridgeServer.resolveTimeoutSeconds(
                requestedTimeout = 300L,
                background = true,
                isLongRunning = false,
                maxBackgroundTimeoutSecs = 120L,
            ),
        )
    }
}
