/* Copyright 2026 Zero-Assist Community. MIT License. */
package com.zeroclaw.android.service.composio

import com.zeroclaw.android.ui.screen.settings.TestSettingsRepository
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.Base64
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import okhttp3.FormBody
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.json.JSONArray
import org.json.JSONObject
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows

/** The browser hits a real, ephemeral loopback listener. All outbound HTTP is intercepted locally. */
class ComposioConnectTest {
    private val prefs = TestSettingsRepository()
    private var now = 1_000_000L
    private var grant: ComposioGrant? = null
    private val store = object : ComposioGrantStore {
        override fun read() = grant
        override fun write(grant: ComposioGrant?) {
            this@ComposioConnectTest.grant = grant
        }
    }
    private val requests = mutableListOf<Request>()
    private var mcpStatus = 200
    private var callStatus = 200
    private var tokenStatus = 200
    private var revokeStatus = 200
    private var challenge = ""
    private var redirect = ""
    private var listEmpty = false
    private var echoCredential = false
    private var refreshCount = 0
    private var changed = 0
    private val http = OkHttpClient.Builder().addInterceptor { chain ->
        val request = chain.request()
        requests.add(request)
        when (request.url.toString()) {
            "https://login.composio.dev/oauth2/register" -> {
                val registration = request.json()
                assertEquals("none", registration.getString("token_endpoint_auth_method"))
                assertTrue(registration.getString("scope").contains("offline_access"))
                assertFalse(registration.has("client_secret"))
                redirect = registration.getJSONArray("redirect_uris").getString(0)
                request.reply("""{"client_id":"client-1","token_endpoint_auth_method":"none"}""", 201)
            }
            "https://login.composio.dev/oauth2/token" -> {
                val form = request.body as FormBody
                val fields = (0 until form.size).associate { form.name(it) to form.value(it) }
                assertEquals("client-1", fields["client_id"])
                assertEquals(COMPOSIO_RESOURCE, fields["resource"])
                assertFalse("client_secret" in fields)
                if (fields["grant_type"] == "authorization_code") {
                    assertEquals("test+code", fields["code"])
                    assertEquals(redirect, fields["redirect_uri"])
                    val digest = MessageDigest.getInstance("SHA-256").digest(fields.getValue("code_verifier").toByteArray())
                    assertEquals(challenge, Base64.getUrlEncoder().withoutPadding().encodeToString(digest))
                } else {
                    assertEquals("refresh_token", fields["grant_type"])
                    assertEquals("private-refresh-$refreshCount", fields["refresh_token"])
                    refreshCount++
                }
                if (tokenStatus == 200) {
                    request.reply(
                        """{"token_type":"bearer","access_token":"private-access-$refreshCount","expires_in":600,"refresh_token":"private-refresh-$refreshCount"}""",
                    )
                } else {
                    request.reply("""{"error":"invalid_grant","error_description":"private-detail"}""", tokenStatus)
                }
            }
            "https://login.composio.dev/oauth2/revoke" -> request.reply("", revokeStatus)
            COMPOSIO_RESOURCE -> request.mcp()
            else -> error("Unexpected outbound request")
        }
    }.build()
    private fun client() = ComposioConnect(http, store, prefs, { now }) { changed++ }
    private val connect = client()

    private fun Request.reply(body: String, status: Int = 200, mime: String = "application/json"): Response =
        Response.Builder().protocol(Protocol.HTTP_1_1).request(this).code(status).message("fixture")
            .header("Content-Type", mime).body(body.toResponseBody(mime.toMediaType())).build()

    private fun Request.json() = JSONObject(Buffer().also { body!!.writeTo(it) }.readUtf8())

    private fun Request.mcp(): Response {
        if (mcpStatus != 200) return reply("private-detail", mcpStatus)
        assertTrue(body!!.isOneShot())
        val rpc = json()
        val method = rpc.getString("method")
        assertEquals("2.0", rpc.getString("jsonrpc"))
        assertTrue(header("Accept")!!.contains("text/event-stream"))
        if (header("x-consumer-api-key") != null) {
            assertNull(header("Authorization"))
        } else {
            assertEquals("Bearer private-access-$refreshCount", header("Authorization"))
        }
        if (method != "initialize") {
            assertEquals("private-session", header("Mcp-Session-Id"))
            assertEquals("2025-06-18", header("MCP-Protocol-Version"))
        }
        if (method == "notifications/initialized") {
            assertFalse(rpc.has("id"))
            return reply("", 202)
        }
        val id = rpc.getLong("id")
        val params = rpc.getJSONObject("params")
        val result = JSONObject()
        when (method) {
            "initialize" -> {
                assertNull(header("Mcp-Session-Id"))
                result.put("protocolVersion", "2025-06-18")
            }
            "tools/list" -> {
                val tools = JSONArray()
                if (!listEmpty) {
                    val first = !params.has("cursor")
                    if (first) result.put("nextCursor", "second") else assertEquals("second", params.getString("cursor"))
                    val page = if (first) toolNames.take(3) else toolNames.drop(3)
                    for (name in page) {
                        val tool = JSONObject()
                            .put("name", name)
                            .put("description", "Composio")
                            .put("inputSchema", JSONObject().put("type", "object"))
                            .put("_meta", "private-meta")
                        tools.put(tool)
                    }
                }
                tools.put(JSONObject().put("name", "device_control"))
                result.put("tools", tools)
            }
            "tools/call" -> {
                if (callStatus == 401) {
                    callStatus = 200
                    return reply("private-detail", 401)
                }
                if (callStatus == -1) throw IOException("private-network-details")
                if (callStatus != 200) return reply("private-detail", callStatus)
                assertEquals(SEARCH, params.getString("name"))
                assertEquals("gmail", params.getJSONObject("arguments").getString("query"))
                val text = if (echoCredential) header("Authorization") else "Found Gmail"
                result.put("content", JSONArray().put(JSONObject().put("type", "text").put("text", text)))
                result.put("_meta", "private-meta")
            }
            else -> error("Unexpected method $method")
        }
        val envelope = JSONObject().put("jsonrpc", "2.0").put("id", id).put("result", result)
        return if (method == "initialize") {
            reply(envelope.toString()).newBuilder().header("Mcp-Session-Id", "private-session").build()
        } else {
            reply(": keepalive\n\ndata: {\"method\":\"notifications/progress\"}\n\nevent: message\ndata: $envelope\n\n", mime = "text/event-stream")
        }
    }

    private fun callback(query: String): Int {
        val connection = URL("$redirect?$query").openConnection() as HttpURLConnection
        return try {
            connection.readTimeout = 3000
            connection.responseCode
        } finally {
            connection.disconnect()
        }
    }

    private fun approve(url: String) {
        val auth = url.toHttpUrl()
        assertEquals("https://connect.composio.dev/oauth/authorize", url.substringBefore('?'))
        assertEquals(COMPOSIO_RESOURCE, auth.queryParameter("resource"))
        assertEquals("client-1", auth.queryParameter("client_id"))
        assertEquals("S256", auth.queryParameter("code_challenge_method"))
        assertEquals(redirect, auth.queryParameter("redirect_uri"))
        assertTrue(redirect.matches(Regex("http://127\\.0\\.0\\.1:[1-9][0-9]*/auth/callback")))
        assertNull(auth.queryParameter("code_verifier"))
        challenge = auth.queryParameter("code_challenge")!!
        val state = auth.queryParameter("state")!!
        assertTrue(state.length >= 24)
        assertEquals(400, callback("code=wrong&state=unrelated"))
        assertEquals(400, callback("code=one&code=two&state=$state"))
        assertEquals(400, callback("code=one&error=access_denied&state=$state"))
        assertEquals(200, callback("code=test%2Bcode&state=$state"))
        assertEquals(400, callback("code=replayed&state=$state"))
    }

    private suspend fun login() {
        var verifying = false
        connect.signIn(::approve) { verifying = true }
        assertTrue(verifying)
    }

    private fun ComposioConnect.catalog(discover: Boolean = true) = JSONObject(composioCatalog(discover))
    private fun ComposioConnect.call(id: String, name: String = SEARCH) =
        JSONObject(executeComposioTool(id, name, """{"query":"gmail"}"""))

    @Test
    fun `browser grant enables all discovered tools and sends only public fields to Rust`() = runBlocking {
        prefs.setComposioApiKey("old-project-key")
        login()
        val state = prefs.settings.first()
        assertTrue(state.composioEnabled && state.composioAccountSelected)
        assertEquals("old-project-key", state.composioApiKey)
        assertTrue(changed > 0)
        val catalog = connect.catalog(false)
        assertEquals("connect", catalog.getString("mode"))
        val tools = catalog.getJSONArray("tools")
        assertEquals(toolNames, (0 until tools.length()).map { tools.getJSONObject(it).getString("name") })
        assertFalse(catalog.toString().contains("private-"))
        val id = catalog.getString("id")
        assertFalse(grant.toString().contains("private-"))
        val count = requests.size
        assertTrue(connect.call(id, "device_control").getBoolean("isError"))
        assertTrue(connect.call(id, "COMPOSIO_NOT_LISTED").getBoolean("isError"))
        assertTrue(connect.call("old-handle").getBoolean("isError"))
        assertEquals(count, requests.size)
        val result = connect.call(id)
        assertTrue(result.toString().contains("Found Gmail"))
        assertFalse(result.toString().contains("private-"))
        assertFalse(result.getBoolean("isError"))
        assertEquals(count + 1, requests.size)
    }

    @Test
    fun `denial and cancellation never enable Composio or exchange a code`() = runBlocking {
        val denied = runCatching {
            connect.signIn({ url ->
                val state = url.toHttpUrl().queryParameter("state")
                assertEquals(200, callback("state=$state&error=access_denied"))
            }) { error("should not verify") }
        }
        assertTrue(denied.exceptionOrNull() is ComposioFailure)
        val opened = CompletableDeferred<Unit>()
        val signin = async { connect.signIn({ opened.complete(Unit) }) {} }
        withTimeout(5000) { opened.await() }
        signin.cancelAndJoin()
        assertFalse(prefs.settings.first().composioEnabled)
        assertNull(grant)
        assertTrue(requests.all { it.url.encodedPath.endsWith("register") })
    }

    @Test
    fun `empty discovery or rejected replacement preserves current authorization`() = runBlocking {
        login()
        val previous = grant
        val catalog = connect.composioCatalog(false)
        listEmpty = true
        assertThrows<ComposioFailure> { runBlocking { login() } }
        mcpStatus = 401
        assertThrows<ComposioFailure> { runBlocking { login() } }
        assertEquals(0, refreshCount)
        assertEquals(previous, grant)
        assertEquals(catalog, connect.composioCatalog(false))
        assertTrue(prefs.settings.first().composioEnabled)
    }

    @Test
    fun `rotated refresh credentials survive restart and one 401 is retried once`() = runBlocking {
        login()
        val original = grant!!.id
        grant = Json.decodeFromString<ComposioGrant>(Json.encodeToString(grant!!))
        val restarted = client()
        now += 600_000
        assertEquals("unavailable", restarted.catalog(false).getString("mode"))
        assertEquals(0, refreshCount)
        val id = restarted.catalog().getString("id")
        assertEquals(1, refreshCount)
        callStatus = 401
        assertFalse(restarted.call(id).getBoolean("isError"))
        assertEquals(2, refreshCount)
        assertEquals("private-refresh-2", grant!!.refreshToken)
        assertEquals(original, grant!!.id)
    }

    @Test
    fun `invalid refresh disables account without activating saved project key`() = runBlocking {
        prefs.setComposioApiKey("saved-project-key")
        login()
        val id = connect.catalog().getString("id")
        now += 600_000
        tokenStatus = 400
        val result = connect.call(id)
        assertTrue(result.getBoolean("isError"))
        assertFalse(result.toString().contains("private-"))
        assertNull(grant)
        assertNotNull(connect.connectionIssue.value)
        assertFalse(prefs.settings.first().composioEnabled)
        assertEquals("disabled", connect.catalog().getString("mode"))
        assertTrue(prefs.settings.first().composioAccountSelected)
    }

    @Test
    fun `pause resume and offline revocation invalidate outstanding handles`() = runBlocking {
        login()
        val old = connect.catalog().getString("id")
        prefs.setComposioEnabled(false)
        connect.settingsChanged(prefs.settings.first())
        assertTrue(connect.call(old).getBoolean("isError"))
        assertNotNull(grant)
        prefs.setComposioEnabled(true)
        val current = connect.catalog().getString("id")
        assertNotEquals(old, current)
        revokeStatus = 503
        assertFalse(connect.disconnect())
        assertNull(grant)
        assertFalse(prefs.settings.first().composioAccountSelected)
        assertFalse(prefs.settings.first().composioEnabled)
        assertTrue(requests.last().url.encodedPath.endsWith("revoke"))
        val count = requests.size
        assertTrue(connect.call(current).getBoolean("isError"))
        assertEquals("disabled", connect.catalog().getString("mode"))
        assertEquals(count, requests.size)
    }

    @Test
    fun `manual consumer uses MCP key header and legacy mode stays separate`() = runBlocking {
        prefs.setComposioEnabled(true)
        prefs.setComposioApiKey("uak_unsupported")
        assertEquals("disabled", connect.catalog().getString("mode"))
        prefs.setComposioApiKey("legacy-project")
        assertEquals("legacy", connect.catalog().getString("mode"))
        prefs.setComposioApiKey(" ck_example ")
        assertEquals("unavailable", connect.catalog(false).getString("mode"))
        assertTrue(requests.isEmpty())
        val id = connect.catalog().getString("id")
        assertFalse(connect.call(id).getBoolean("isError"))
        assertTrue(requests.all { it.header("x-consumer-api-key") == "ck_example" })
        prefs.setComposioApiKey("ck_changed")
        assertTrue(connect.call(id).getBoolean("isError"))
        assertNotEquals(id, connect.catalog().getString("id"))
    }

    @Test
    fun `unexpected credential echoes never cross the tool bridge`() = runBlocking {
        login()
        echoCredential = true
        val result = connect.call(connect.catalog().getString("id"))
        assertTrue(result.getBoolean("isError"))
        assertFalse(result.toString().contains("private-"))
    }

    @Test
    fun `transient refresh failure preserves grant for a later request`() = runBlocking {
        login()
        val original = grant
        val id = connect.catalog().getString("id")
        now += 600_000
        tokenStatus = 503
        assertTrue(connect.call(id).getBoolean("isError"))
        assertEquals(original, grant)
        assertTrue(prefs.settings.first().composioEnabled)
        tokenStatus = 200
        refreshCount = 0
        assertEquals("connect", connect.catalog().getString("mode"))
    }

    @Test
    fun `account selected without a local grant stays disabled until reconnection`() = runBlocking {
        prefs.setComposioApiKey("old-key")
        prefs.setComposioAccountConnected(true)
        connect.settingsChanged(prefs.settings.first())
        assertFalse(prefs.settings.first().composioEnabled)
        assertEquals("disabled", connect.catalog().getString("mode"))
        assertEquals(ComposioOAuth.SIGN_IN_AGAIN, connect.connectionIssue.value)
        assertTrue(requests.isEmpty())
        login()
        assertNull(connect.connectionIssue.value)
        assertEquals("connect", connect.catalog().getString("mode"))
    }

    @Test
    fun `uncertain calls are never replayed or echoed and expired MCP sessions refresh next turn`() = runBlocking {
        login()
        val id = connect.catalog().getString("id")
        for (code in listOf(-1, 503, 404)) {
            callStatus = code
            val count = requests.size
            val error = connect.call(id)
            assertTrue(error.getBoolean("isError"))
            assertFalse(error.toString().contains("private-"))
            assertEquals(count + 1, requests.size)
        }
        assertNotEquals(id, connect.catalog().getString("id"))
        assertEquals(0, refreshCount)
    }

    companion object {
        private const val SEARCH = "COMPOSIO_SEARCH_TOOLS"
        private val toolNames = listOf(
            SEARCH,
            "COMPOSIO_GET_TOOL_SCHEMAS",
            "COMPOSIO_MULTI_EXECUTE_TOOL",
            "COMPOSIO_MANAGE_CONNECTIONS",
            "COMPOSIO_WAIT_FOR_CONNECTIONS",
            "COMPOSIO_REMOTE_WORKBENCH",
            "COMPOSIO_REMOTE_BASH_TOOL",
        )
    }
}
