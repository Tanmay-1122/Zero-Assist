package com.zeroclaw.android.service.devicecontrol

import android.graphics.Rect
import android.view.accessibility.AccessibilityWindowInfo
import io.mockk.every
import io.mockk.mockk
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test

@DisplayName("DeviceControlAccessibilityService window/event helpers")
class DeviceControlAccessibilityServiceTest {

    @Test
    @DisplayName("IME packages are detected by package hints")
    fun `ime package detection`() {
        assertTrue(DeviceControlAccessibilityService.isImePackage("com.google.android.inputmethod.latin"))
        assertTrue(DeviceControlAccessibilityService.isImePackage("com.samsung.android.honeyboard"))
        assertTrue(DeviceControlAccessibilityService.isImePackage("com.touchtype.swiftkey"))
        assertTrue(DeviceControlAccessibilityService.isImePackage("com.google.android.inputmethod"))
        assertFalse(DeviceControlAccessibilityService.isImePackage("com.google.android.youtube"))
        assertFalse(DeviceControlAccessibilityService.isImePackage(null))
        assertFalse(DeviceControlAccessibilityService.isImePackage(""))
    }

    @Test
    @DisplayName("IME and blank event packages are ignored")
    fun `relevant event package filtering`() {
        assertTrue(DeviceControlAccessibilityService.isRelevantEventPackage("com.android.settings"))
        assertFalse(DeviceControlAccessibilityService.isRelevantEventPackage("com.google.android.inputmethod.latin"))
        assertFalse(DeviceControlAccessibilityService.isRelevantEventPackage(null))
        assertFalse(DeviceControlAccessibilityService.isRelevantEventPackage("   "))
    }

    @Test
    @DisplayName("window package transitions ignore repeats and blanks")
    fun `window package transition detection`() {
        assertNull(DeviceControlAccessibilityService.nextWindowPackage(null, null))
        assertNull(DeviceControlAccessibilityService.nextWindowPackage(null, "   "))
        assertEquals(
            "com.example.app",
            DeviceControlAccessibilityService.nextWindowPackage(null, "com.example.app"),
        )
        assertNull(
            DeviceControlAccessibilityService.nextWindowPackage(
                "com.example.app",
                "com.example.app",
            ),
        )
        assertEquals(
            "com.example.other",
            DeviceControlAccessibilityService.nextWindowPackage(
                "com.example.app",
                "com.example.other",
            ),
        )
    }

    @Test
    @DisplayName("application window filter excludes IME and system windows")
    fun `filters non application windows`() {
        val app = mockk<AccessibilityWindowInfo>(relaxed = true) {
            every { type } returns AccessibilityWindowInfo.TYPE_APPLICATION
        }
        val ime = mockk<AccessibilityWindowInfo>(relaxed = true) {
            every { type } returns AccessibilityWindowInfo.TYPE_INPUT_METHOD
        }
        val system = mockk<AccessibilityWindowInfo>(relaxed = true) {
            every { type } returns AccessibilityWindowInfo.TYPE_SYSTEM
        }

        val filtered = DeviceControlAccessibilityService.filterApplicationWindows(listOf(ime, app, system))

        assertEquals(1, filtered.size)
        assertTrue(filtered.single() === app)
    }

    @Test
    @DisplayName("active-window root fallback only accepts application content")
    fun `active root fallback filtering`() {
        val appWindowIds = setOf(42)

        assertTrue(
            DeviceControlAccessibilityService.isAllowedActiveRoot(
                "com.google.android.youtube", 42, appWindowIds,
            ),
        )
        assertFalse(
            DeviceControlAccessibilityService.isAllowedActiveRoot(
                "com.google.android.youtube", 7, appWindowIds,
            ),
            "A root outside the application window set must be rejected",
        )
        assertFalse(
            DeviceControlAccessibilityService.isAllowedActiveRoot(
                "com.google.android.inputmethod.latin", 42, appWindowIds,
            ),
            "IME roots must never become app content",
        )
        assertFalse(
            DeviceControlAccessibilityService.isAllowedActiveRoot(
                "com.android.systemui", 42, appWindowIds,
            ),
            "System UI overlays must never become app content",
        )
        assertFalse(DeviceControlAccessibilityService.isAllowedActiveRoot(null, 42, appWindowIds))
        assertTrue(
            DeviceControlAccessibilityService.isAllowedActiveRoot(
                "com.android.settings", -1, appWindowIds,
            ),
            "Unknown window id is acceptable when the package is app content",
        )
    }

    @Test
    @DisplayName("scroll swipe fallback moves the finger in the requested direction")
    fun `scroll swipe fallback direction`() {
        val down = DeviceControlAccessibilityService.scrollSwipePath(
            DeviceAction.Direction.DOWN, 1080, 2400,
        )
        assertEquals(540f, down.startX)
        assertEquals(540f, down.endX)
        assertTrue(down.startY > down.endY, "DOWN must move the finger up the screen")
        assertTrue(down.startY in 0f..2400f && down.endY in 0f..2400f)

        val up = DeviceControlAccessibilityService.scrollSwipePath(
            DeviceAction.Direction.UP, 1080, 2400,
        )
        assertEquals(540f, up.startX)
        assertTrue(up.startY < up.endY, "UP must move the finger down the screen")
    }

    @Test
    @DisplayName("cached click fallback prefers exact enabled labels")
    fun `cached click fallback scoring`() {
        val exact = node(index = 0, text = "Subscribe", clickable = true)
        val prefix = node(index = 1, text = "Subscribe to MrBeast.", clickable = true)
        val disabled = node(index = 2, text = "Subscribe", clickable = true, enabled = false)

        val match = DeviceControlAccessibilityService.bestCachedTextMatch(
            "Subscribe",
            listOf(prefix, disabled, exact),
        )

        assertEquals(exact, match, "Exact enabled label must win over prefix/disabled matches")
        assertNull(
            DeviceControlAccessibilityService.bestCachedTextMatch(
                "Missing",
                listOf(prefix, exact),
            ),
        )
    }

    private fun node(
        index: Int,
        text: String = "",
        contentDescription: String = "",
        clickable: Boolean = false,
        enabled: Boolean = true,
        bounds: Rect = Rect(0, 0, 100, 100),
    ) = UiNodeSnapshot(
        index = index,
        text = text,
        contentDescription = contentDescription,
        className = "Button",
        viewId = "",
        clickable = clickable,
        editable = false,
        scrollable = false,
        checkable = false,
        checked = false,
        focused = false,
        focusable = true,
        enabled = enabled,
        bounds = bounds,
        depth = 0,
    )
}
