package com.zeroclaw.android.service.devicecontrol

import android.content.Context
import com.zeroclaw.android.service.DaemonServiceBridge
import io.mockk.mockk
import org.json.JSONObject
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test

@DisplayName("DeviceControlCallbackHandler")
class DeviceControlCallbackHandlerTest {

    private val handler = DeviceControlCallbackHandler(
        context = mockk<Context>(relaxed = true),
        daemonBridge = mockk<DaemonServiceBridge>(relaxed = true),
    )

    @Test
    @DisplayName("invalid JSON returns structured internal error")
    fun `invalid json returns structured error`() {
        val result = JSONObject(handler.executeDeviceControl("not json"))

        assertFalse(result.getBoolean("success"))
        assertEquals("INTERNAL_ERROR", result.getString("error_code"))
        assertTrue(result.has("retryable"))
    }

    @Test
    @DisplayName("missing goal returns structured error")
    fun `missing goal returns structured error`() {
        val result = JSONObject(handler.executeDeviceControl("{}"))

        assertFalse(result.getBoolean("success"))
        assertEquals("INTERNAL_ERROR", result.getString("error_code"))
        assertTrue(result.getString("error").contains("goal"))
    }
}
