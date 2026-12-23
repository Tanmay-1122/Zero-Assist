package com.zeroclaw.android.service.devicecontrol

import android.content.Context
import io.mockk.mockk
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test

@DisplayName("AppLauncher")
class AppLauncherTest {

    private val launcher = AppLauncher(mockk<Context>(relaxed = true))

    @Test
    @DisplayName("exact package matches even with whitespace")
    fun `exact package matches`() {
        assertTrue(launcher.matchesPackage("com.google.android.youtube", "com.google.android.youtube"))
        assertTrue(launcher.matchesPackage(" com.google.android.youtube ", "com.google.android.youtube"))
    }

    @Test
    @DisplayName("null, blank, or sibling package does not match expected")
    fun `non matching packages rejected`() {
        assertFalse(launcher.matchesPackage(null, "com.whatsapp"))
        assertFalse(launcher.matchesPackage("", "com.whatsapp"))
        assertFalse(launcher.matchesPackage("com.whatsapp.w4b", "com.whatsapp"))
        assertFalse(launcher.matchesPackage("com.foobar", "com.foo"))
        assertFalse(launcher.matchesPackage("com.android.launcher", "com.google.android.youtube"))
    }
}
