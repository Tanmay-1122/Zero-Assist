/* Copyright 2026 Zero-Assist Community. MIT License. */
package com.zeroclaw.android.service.composio

import java.util.concurrent.TimeUnit
import okhttp3.Call
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.Response
import okio.BufferedSink
import org.json.JSONArray
import org.json.JSONObject

/** Exactly one authorization method per request. The model cannot supply headers or a URL. */
internal class ComposioAccess(private val value: String, private val account: Boolean) {
    fun authorize(request: Request.Builder) {
        if (account) request.header("Authorization", "Bearer $value") else request.header("x-consumer-api-key", value)
    }

    fun checkResponse(result: JSONObject) {
        if (result.toString().contains(value)) {
            throw ComposioFailure("Composio returned sensitive information. The response has been withheld.")
        }
    }
}

// Even HTTP follow-ups such as a 503 with Retry-After: 0 must not replay a write.
private class RpcBody(rpc: JSONObject) : RequestBody() {
    private val bytes = rpc.toString().toByteArray()
    override fun contentType() = JSON_MEDIA
    override fun contentLength() = bytes.size.toLong()
    override fun isOneShot() = true
    override fun writeTo(sink: BufferedSink) {
        sink.write(bytes)
    }
}

/** A single Streamable HTTP session, serialized by ComposioConnect. Server IDs stay on this device. */
internal class ComposioMcp(client: OkHttpClient) {
    private val http = client.newBuilder()
        .followRedirects(false)
        .followSslRedirects(false)
        .retryOnConnectionFailure(false)
        .readTimeout(120, TimeUnit.SECONDS)
        .callTimeout(125, TimeUnit.SECONDS)
        .build()
    private var session: String? = null
    private var protocol = "2025-06-18"
    private var nextId = 1L
    private val definitions = linkedMapOf<String, JSONObject>()
    @Volatile private var pending: Call? = null

    fun cancel() {
        pending?.cancel()
    }

    fun discover(access: ComposioAccess) {
        val init = JSONObject()
            .put("protocolVersion", protocol)
            .put("capabilities", JSONObject())
            .put("clientInfo", JSONObject().put("name", "zero-assist").put("version", "1.0"))
        val result = post(access, "initialize", init)
        protocol = result.nonBlank("protocolVersion") ?: throw invalidResponse()
        if (protocol !in setOf("2024-11-05", "2025-03-26", "2025-06-18", "2025-11-25")) {
            throw ComposioFailure("Composio requires a different MCP version. Update Zero-Assist and try again.")
        }
        post(access, "notifications/initialized", JSONObject())
        var cursor: String? = null
        val seen = mutableSetOf<String>()
        do {
            val page = post(access, "tools/list", JSONObject().put("cursor", cursor))
            val tools = page.getJSONArray("tools")
            for (index in 0 until tools.length()) {
                val tool = tools.getJSONObject(index)
                val name = tool.getString("name")
                if (!TOOL_NAME.matches(name)) continue
                // Forward only the model-facing fields, never server metadata or response headers.
                definitions[name] = JSONObject()
                    .put("name", name)
                    .put("description", tool.nonBlank("description") ?: name)
                    .put("inputSchema", tool.getJSONObject("inputSchema"))
            }
            cursor = page.nonBlank("nextCursor")
            if (cursor != null && (!seen.add(cursor) || seen.size > 16)) throw invalidResponse()
        } while (cursor != null)
        if (definitions.isEmpty()) throw ComposioFailure("Composio didn’t return any tools. Check your account access.")
    }

    fun catalog(connectionId: String): String = JSONObject()
        .put("mode", "connect")
        .put("id", connectionId)
        .put("tools", JSONArray(definitions.values))
        .toString()

    fun execute(access: ComposioAccess, name: String, arguments: JSONObject): String {
        if (name !in definitions) throw ComposioFailure("That tool is unavailable on this Composio connection.")
        val result = post(access, "tools/call", JSONObject().put("name", name).put("arguments", arguments))
        val content = result.optJSONArray("content")
        val structured = result.optJSONObject("structuredContent")
        if (content == null && structured == null) throw invalidResponse()
        return JSONObject()
            .put("isError", result.optBoolean("isError", false) || structured?.opt("successful") == false)
            .put("content", content)
            .put("structuredContent", structured)
            .toString()
    }

    private fun post(access: ComposioAccess, method: String, params: JSONObject): JSONObject {
        val notification = method == "notifications/initialized"
        val id = nextId++
        val rpc = JSONObject().put("jsonrpc", "2.0").put("method", method).put("params", params)
        if (!notification) rpc.put("id", id)
        val request = Request.Builder().url(COMPOSIO_RESOURCE)
            .header("Accept", "application/json, text/event-stream")
            .post(RpcBody(rpc))
        access.authorize(request)
        if (method != "initialize") request.header("MCP-Protocol-Version", protocol)
        session?.let { request.header("Mcp-Session-Id", it) }
        val call = http.newCall(request.build())
        if (method != "tools/call") call.timeout().timeout(15, TimeUnit.SECONDS)
        pending = call
        try {
            return call.execute().use { response ->
                if (!response.isSuccessful) {
                    throw ComposioFailure("Composio refused this request (HTTP ${response.code}).", response.code)
                }
                if (method == "initialize") session = response.header("Mcp-Session-Id")?.takeIf { it.isNotBlank() }
                if (notification) return@use JSONObject()
                val message = readMessage(response, id)
                if (message.optString("jsonrpc") != "2.0" || message.optLong("id", -1) != id) throw invalidResponse()
                if (message.has("error")) {
                    val code = message.optJSONObject("error")?.optInt("code")
                    throw ComposioFailure("Composio rejected $method (MCP error $code). Check the tool and its inputs.")
                }
                message.optJSONObject("result")?.also(access::checkResponse) ?: throw invalidResponse()
            }
        } finally {
            pending = null
        }
    }

    /** SSE connections may be kept open after the matching result. Never wait for EOF in that case. */
    private fun readMessage(response: Response, id: Long): JSONObject {
        val source = response.body?.source() ?: throw invalidResponse()
        if (!response.header("Content-Type").orEmpty().startsWith("text/event-stream", ignoreCase = true)) {
            if (source.request(MAX_BYTES + 1)) throw invalidResponse()
            return JSONObject(source.readUtf8())
        }
        var remaining = MAX_BYTES
        val data = StringBuilder()
        while (remaining > 0 && !source.exhausted()) {
            val line = source.readUtf8LineStrict(remaining)
            remaining -= line.length + 1L
            if (line.startsWith("data:")) {
                data.appendLine(line.removePrefix("data:").trimStart())
            } else if (line.isEmpty() && data.isNotEmpty()) {
                val message = JSONObject(data.toString())
                if (message.optLong("id", -1) == id) return message
                data.clear()
            }
        }
        throw invalidResponse()
    }

    private fun invalidResponse() = ComposioFailure("Couldn’t verify the Composio response. Check before retrying an action.")

    private companion object {
        val TOOL_NAME = Regex("COMPOSIO_[a-zA-Z0-9_]{1,55}")
        const val MAX_BYTES = 4L * 1024 * 1024
    }
}
