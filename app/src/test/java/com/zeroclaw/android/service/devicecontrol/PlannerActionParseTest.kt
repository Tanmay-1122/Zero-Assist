package com.zeroclaw.android.service.devicecontrol

import com.zeroclaw.android.service.DaemonServiceBridge
import io.mockk.mockk
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test

@DisplayName("ModelBackedDeviceControlPlanner action parsing")
class PlannerActionParseTest {

    private lateinit var planner: ModelBackedDeviceControlPlanner

    @BeforeEach
    fun setUp() {
        planner = ModelBackedDeviceControlPlanner(mockk<DaemonServiceBridge>(relaxed = true))
    }

    private fun parseDecision(raw: String): PlannerDecision? =
        planner.parseDecisionResponse(raw)

    // ─── Valid action parsing tests ───

    @Test
    @DisplayName("parse click_text action")
    fun `parse click_text`() {
        val r = parseDecision("""{"action":{"type":"click_text","text":"Search"},"reasoning":"tap search","is_complete":false}""")
        assertNotNull(r)
        assertTrue(r!!.action is DeviceAction.ClickText)
        assertEquals("Search", (r.action as DeviceAction.ClickText).text)
    }

    @Test
    @DisplayName("parse click_index action")
    fun `parse click_index`() {
        val r = parseDecision("""{"action":{"type":"click_index","index":0},"reasoning":"first item","is_complete":false}""")
        assertNotNull(r)
        assertTrue(r!!.action is DeviceAction.ClickIndex)
        assertEquals(0, (r.action as DeviceAction.ClickIndex).index)
    }

    @Test
    @DisplayName("parse click_at action")
    fun `parse click_at`() {
        val r = parseDecision("""{"action":{"type":"click_at","x":682,"y":109},"reasoning":"coordinates","is_complete":false}""")
        assertNotNull(r)
        assertTrue(r!!.action is DeviceAction.ClickAt)
        assertEquals(682f, (r.action as DeviceAction.ClickAt).x)
        assertEquals(109f, (r.action as DeviceAction.ClickAt).y)
    }

    @Test
    @DisplayName("parse type_text action")
    fun `parse type_text`() {
        val r = parseDecision("""{"action":{"type":"type_text","text":"hello","field_hint":"search"},"reasoning":"type","is_complete":false}""")
        assertNotNull(r)
        assertTrue(r!!.action is DeviceAction.TypeText)
        assertEquals("hello", (r.action as DeviceAction.TypeText).text)
        assertEquals("search", (r.action as DeviceAction.TypeText).fieldHint)
    }

    @Test
    @DisplayName("parse press_enter action")
    fun `parse press_enter`() {
        val r = parseDecision("""{"action":{"type":"press_enter"},"reasoning":"submit","is_complete":false}""")
        assertNotNull(r)
        assertTrue(r!!.action is DeviceAction.PressEnter)
    }

    @Test
    @DisplayName("parse scroll action with direction DOWN")
    fun `parse scroll down`() {
        val r = parseDecision("""{"action":{"type":"scroll","direction":"DOWN"},"reasoning":"scroll","is_complete":false}""")
        assertNotNull(r)
        assertTrue(r!!.action is DeviceAction.Scroll)
        assertEquals(DeviceAction.Direction.DOWN, (r.action as DeviceAction.Scroll).direction)
    }

    @Test
    @DisplayName("parse scroll action with direction UP")
    fun `parse scroll up`() {
        val r = parseDecision("""{"action":{"type":"scroll","direction":"UP"},"reasoning":"scroll up","is_complete":false}""")
        assertNotNull(r)
        assertTrue(r!!.action is DeviceAction.Scroll)
        assertEquals(DeviceAction.Direction.UP, (r.action as DeviceAction.Scroll).direction)
    }

    @Test
    @DisplayName("parse scroll action without direction defaults to DOWN")
    fun `parse scroll without direction defaults to DOWN`() {
        val r = parseDecision("""{"action":{"type":"scroll"},"reasoning":"scroll","is_complete":false}""")
        assertNotNull(r)
        assertTrue(r!!.action is DeviceAction.Scroll)
        assertEquals(DeviceAction.Direction.DOWN, (r.action as DeviceAction.Scroll).direction)
    }

    @Test
    @DisplayName("parse swipe action")
    fun `parse swipe`() {
        val r = parseDecision("""{"action":{"type":"swipe","startX":100,"startY":200,"endX":300,"endY":400},"reasoning":"swipe","is_complete":false}""")
        assertNotNull(r)
        assertTrue(r!!.action is DeviceAction.Swipe)
        val swipe = r.action as DeviceAction.Swipe
        assertEquals(100f, swipe.startX)
        assertEquals(400f, swipe.endY)
        assertEquals(350L, swipe.durationMs)
    }

    @Test
    @DisplayName("parse back action and alias")
    fun `parse back`() {
        val r = parseDecision("""{"action":{"type":"back"},"reasoning":"go back","is_complete":false}""")
        assertNotNull(r)
        assertTrue(r!!.action is DeviceAction.Back)
        val alias = parseDecision("""{"action":{"type":"press_back"},"reasoning":"go back","is_complete":false}""")
        assertTrue(alias!!.action is DeviceAction.Back)
    }

    @Test
    @DisplayName("parse home action")
    fun `parse home`() {
        val r = parseDecision("""{"action":{"type":"home"},"reasoning":"go home","is_complete":true}""")
        assertNotNull(r)
        assertTrue(r!!.action is DeviceAction.Home)
    }

    @Test
    @DisplayName("parse open_app action")
    fun `parse open_app`() {
        val r = parseDecision("""{"action":{"type":"open_app","app_name":"Instagram","package_name":"com.instagram.android"},"reasoning":"launch","is_complete":false}""")
        assertNotNull(r)
        assertTrue(r!!.action is DeviceAction.OpenApp)
        assertEquals("Instagram", (r.action as DeviceAction.OpenApp).appName)
        assertEquals("com.instagram.android", (r.action as DeviceAction.OpenApp).packageName)
    }

    @Test
    @DisplayName("parse recents, notifications, and share_file actions")
    fun `parse extended actions`() {
        assertTrue(parseDecision("""{"action":{"type":"recents"}}""")!!.action is DeviceAction.Recents)
        assertTrue(parseDecision("""{"action":{"type":"notifications"}}""")!!.action is DeviceAction.Notifications)
        val share = parseDecision("""{"action":{"type":"share_file","uri":"content://test","mime_type":"text/plain","target_package":"com.app"}}""")
        assertTrue(share!!.action is DeviceAction.ShareFile)
        val shareAction = share.action as DeviceAction.ShareFile
        assertEquals("content://test", shareAction.uri)
        assertEquals("text/plain", shareAction.mimeType)
        assertEquals("com.app", shareAction.targetPackage)
    }

    @Test
    @DisplayName("parse wait action")
    fun `parse wait`() {
        val r = parseDecision("""{"action":{"type":"wait","millis":2000},"reasoning":"wait","is_complete":false}""")
        assertNotNull(r)
        assertTrue(r!!.action is DeviceAction.Wait)
        assertEquals(2000L, (r.action as DeviceAction.Wait).millis)
    }

    @Test
    @DisplayName("parse done action")
    fun `parse done`() {
        val r = parseDecision("""{"action":{"type":"done","message":"Goal achieved"},"reasoning":"complete","is_complete":true}""")
        assertNotNull(r)
        assertTrue(r!!.action is DeviceAction.Done)
        assertEquals("Goal achieved", (r.action as DeviceAction.Done).message)
    }

    @Test
    @DisplayName("parse follow_up_actions")
    fun `parse follow ups`() {
        val r = parseDecision(
            """{"action":{"type":"click_text","text":"Search"},"reasoning":"focus","is_complete":false,"follow_up_actions":[{"type":"type_text","text":"cats"},{"type":"press_enter"}]}"""
        )
        assertNotNull(r)
        assertEquals(2, r!!.followUpActions.size)
        assertTrue(r.followUpActions[0] is DeviceAction.TypeText)
        assertTrue(r.followUpActions[1] is DeviceAction.PressEnter)
    }

    // ─── Unknown/malformed action tests ───

    @Test
    @DisplayName("unknown action type returns null")
    fun `unknown action type returns null`() {
        val r = parseDecision("""{"action":{"type":"tap"},"reasoning":"tap","is_complete":false}""")
        assertNull(r, "Unknown action type 'tap' should return null")
    }

    @Test
    @DisplayName("malformed JSON returns null")
    fun `malformed JSON returns null`() {
        val r = parseDecision("not json at all")
        assertNull(r)
    }

    @Test
    @DisplayName("missing type field returns null")
    fun `missing type field returns null`() {
        val r = parseDecision("""{"action":{"text":"Search"},"reasoning":"no type"}""")
        assertNull(r)
    }

    @Test
    @DisplayName("extra prose around JSON is handled")
    fun `extra prose around JSON is handled`() {
        val r = parseDecision(
            """Here is my response:
            {"action":{"type":"done","message":"done"},"reasoning":"complete","is_complete":true}
            Hope that helps!"""
        )
        assertNotNull(r, "Should extract JSON from surrounding prose")
        assertTrue(r!!.action is DeviceAction.Done)
    }

    @Test
    @DisplayName("markdown code fences around JSON are handled")
    fun `markdown code fences around JSON are handled`() {
        val r = parseDecision(
            """```json
            {"action":{"type":"back"},"reasoning":"go back","is_complete":false}
            ```"""
        )
        assertNotNull(r, "Should extract JSON from markdown code fences")
        assertTrue(r!!.action is DeviceAction.Back)
    }

    @Test
    @DisplayName("null/empty response returns null")
    fun `null empty response returns null`() {
        assertNull(parseDecision(""))
        assertNull(parseDecision("   "))
        assertNull(parseDecision("null"))
    }

    @Test
    @DisplayName("empty object returns null")
    fun `empty object returns null`() {
        val r = parseDecision("""{}""")
        assertNull(r)
    }

    @Test
    @DisplayName("action with null/invalid coordinates for click_at returns null")
    fun `click_at with invalid coords returns null`() {
        val r = parseDecision("""{"action":{"type":"click_at","x":"abc","y":"def"},"reasoning":"bad coords","is_complete":false}""")
        assertNull(r, "click_at with non-numeric coordinates should return null")
    }

    @Test
    @DisplayName("scroll with invalid direction defaults to DOWN")
    fun `scroll with invalid direction defaults`() {
        val r = parseDecision("""{"action":{"type":"scroll","direction":"LEFT"},"reasoning":"wrong","is_complete":false}""")
        assertNotNull(r, "scroll with invalid direction should default to DOWN, not fail")
        assertEquals(DeviceAction.Direction.DOWN, (r!!.action as DeviceAction.Scroll).direction)
    }

    // ─── Protocol completeness tests ───

    @Test
    @DisplayName("every action in SUPPORTED_ACTION_TYPES can be parsed")
    fun `all advertised actions parse successfully`() {
        val testCases = mapOf(
            "click_text" to """{"type":"click_text","text":"OK"}""",
            "click_index" to """{"type":"click_index","index":0}""",
            "click_at" to """{"type":"click_at","x":100,"y":200}""",
            "type_text" to """{"type":"type_text","text":"hello"}""",
            "press_enter" to """{"type":"press_enter"}""",
            "scroll" to """{"type":"scroll","direction":"DOWN"}""",
            "swipe" to """{"type":"swipe","startX":0,"startY":0,"endX":100,"endY":100}""",
            "back" to """{"type":"back"}""",
            "home" to """{"type":"home"}""",
            "recents" to """{"type":"recents"}""",
            "notifications" to """{"type":"notifications"}""",
            "open_app" to """{"type":"open_app","app_name":"Test"}""",
            "wait" to """{"type":"wait","millis":1000}""",
            "share_file" to """{"type":"share_file","uri":"content://test"}""",
            "done" to """{"type":"done","message":"done"}""",
        )

        for ((typeName, jsonPayload) in testCases) {
            assertTrue(
                ModelBackedDeviceControlPlanner.SUPPORTED_ACTION_TYPES.contains(typeName),
                "Action type '$typeName' missing from SUPPORTED_ACTION_TYPES",
            )
            val result = parseDecision(
                """{"action":$jsonPayload,"reasoning":"test","is_complete":false}"""
            )
            assertNotNull(result, "Action type '$typeName' failed to parse from: $jsonPayload")
            assertNotNull(result?.action, "Action type '$typeName' produced null action")
        }
    }

    @Test
    @DisplayName("prompt action reference lists every supported action")
    fun `prompt documents all supported actions`() {
        for (type in ModelBackedDeviceControlPlanner.SUPPORTED_ACTION_TYPES.split(",").map { it.trim() }) {
            assertTrue(
                DeviceControlPrompt.SYSTEM_PROMPT.contains("$type:"),
                "DeviceControlPrompt.SYSTEM_PROMPT is missing action reference for '$type'",
            )
        }
    }
}
