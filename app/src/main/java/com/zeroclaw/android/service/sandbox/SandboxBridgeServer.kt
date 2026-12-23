/*
 * Copyright 2026 Zero-Assist Community
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 */

package com.zeroclaw.android.service.sandbox

import android.util.Log
import com.zeroclaw.android.google.GoogleWorkspaceAuditLogger
import com.zeroclaw.android.google.GoogleWorkspaceValidator
import fi.iki.elonen.NanoHTTPD
import java.io.ByteArrayOutputStream
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import org.json.JSONArray
import org.json.JSONObject

/**
 * Lightweight NanoHTTPD server that bridges the Rust daemon's app-tool callback
 * mechanism to the in-process [LinuxSandboxManager].
 *
 * The Rust daemon executes `sandbox_execute` and `sandbox_manage_process` tool
 * calls by making HTTP POST requests to this server on localhost. The server
 * validates the bearer token, delegates to the sandbox manager, and returns
 * a JSON result.
 *
 * Uses [NanoHTTPD] (already in the app's dependency set) to avoid the
 * `com.sun.net.httpserver` JDK class that is unavailable on Android.
 *
 * @param sandboxManager In-process sandbox runtime.
 * @param authToken      Bearer token registered with the Rust daemon via FFI.
 * @param port           Localhost port to bind (default [DEFAULT_PORT]).
 * @param maxTimeoutSecs Maximum timeout in seconds for background commands
 *   (default 10800 = 3 hours). Foreground commands are capped at
 *   [MAX_FOREGROUND_TIMEOUT_SECS] so they finish inside the Rust bridge
 *   client's 65s HTTP timeout.
 */
class SandboxBridgeServer(
    private val sandboxManager: LinuxSandboxManager,
    private val authToken: String,
    port: Int = DEFAULT_PORT,
    private val maxTimeoutSecs: Long = DEFAULT_MAX_TIMEOUT_SECS,
    private val accountSandboxManager: AccountSandboxManager? = null,
    private val linuxDesktopManager: LinuxDesktopManager? = null,
) : NanoHTTPD("127.0.0.1", port) {

    // Cap concurrent proot executions to avoid unbounded process spawning.
    // Kept separate from [execSemaphore] so /manage_process (kill/list) is
    // never starved while a long-running command holds a permit.
    private val executeSemaphore = Semaphore(4)

    // Cap concurrent sandbox operations to avoid unbounded proot process spawning.
    private val execSemaphore = Semaphore(4)

    // Dedicated scope for in-flight commands. Lives as long as the server
    // (which itself lives for the process lifetime via ZeroClawApplication).
    private val bridgeScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    // Track in-flight long-running commands to prevent duplicate concurrent executions
    // Map: command -> Deferred<Map<String, Any>>
    private val inflightCommands = mutableMapOf<String, Deferred<Map<String, Any>>>()
    private val inflightLock = Any()

    override fun serve(session: IHTTPSession): Response {
        // ── Auth ────────────────────────────────────────────────────────────
        val authHeader = session.headers["authorization"] ?: ""
        if (authHeader != "Bearer $authToken") {
            return errorJson(Response.Status.UNAUTHORIZED, "Unauthorized")
        }

        if (session.method != Method.POST) {
            return errorJson(Response.Status.METHOD_NOT_ALLOWED, "Method Not Allowed")
        }

        return when (session.uri) {
            "/health" -> handleHealth()
            "/execute" -> handleExecute(session)
            "/execute/gws" -> handleGwsExecute(session)
            "/manage_process" -> handleManageProcess(session)
            "/account/status" -> handleAccountStatus()
            "/account/browser" -> handleAccountBrowser(session)
            "/account/desktop" -> handleAccountDesktop(session)
            "/desktop/status" -> handleDesktopStatus()
            "/desktop/action" -> handleDesktopAction(session)
            else -> errorJson(Response.Status.NOT_FOUND, "Unknown path: ${session.uri}")
        }
    }

    // ── Handlers ────────────────────────────────────────────────────────────

    private fun handleHealth(): Response {
        val ready = sandboxManager.state.value is SandboxState.Ready
        Log.d(TAG, "Health check: sandbox_ready=$ready")
        return okJson(JSONObject().apply {
            put("status", "ok")
            put("sandbox_ready", ready)
        })
    }

    /**
     * POST /execute
     *
     * JSON body fields:
     *  - command (required): shell command string
     *  - timeout: seconds (default 30, max [MAX_FOREGROUND_TIMEOUT_SECS] for
     *    foreground calls or [maxTimeoutSecs] for background calls)
     *  - working_dir: optional directory; cd persists in the session shell
     *  - env: object of key/value pairs scoped to this call only
     *  - background: boolean – run detached, returns session_id
     *  - fresh: boolean – one-shot isolated shell
     *  - session_id: string – conversation session key (default "default")
     */
    private fun handleExecute(session: IHTTPSession): Response {
        val json = readJson(session) ?: return errorJson(Response.Status.BAD_REQUEST, "Invalid JSON body")

        val command = json.optString("command", "").trim()
        Log.d(TAG, "Received execute request: $command")
        if (command.isEmpty()) {
            // Provide detailed diagnostic feedback to help the AI understand what went wrong
            val diagnosticMessage = buildString {
                append("Missing or empty 'command' field. ")
                append("The sandbox_execute tool requires a non-empty command parameter. ")
                append("Received JSON keys: ${json.keys().asSequence().joinToString(", ")}. ")
                if (json.length() == 0) {
                    append("The request body was empty or contained no fields. ")
                }
                append("Example: {\"command\": \"pwd\"}")
            }
            return errorJson(Response.Status.BAD_REQUEST, diagnosticMessage)
        }

        if (sandboxManager.state.value !is SandboxState.Ready) {
            return okJson(JSONObject().apply {
                put("success", false)
                put("error", "Linux Sandbox is not installed. Enable it in Plugins -> Installed.")
            }, status = Response.Status.SERVICE_UNAVAILABLE)
        }

        val background = json.optBoolean("background", false)

        // Detect long-running commands and suggest appropriate timeout.
        // Foreground calls must return before the Rust bridge client's 65s
        // HTTP timeout; a longer server-side wait makes the client retry and
        // leaves the persistent shell wedged behind the first request. Long
        // operations belong in background mode.
        val isLongRunningCommand = detectLongRunningCommand(command)
        val suggestedTimeout = when {
            background -> maxTimeoutSecs  // Use configured max for background tasks
            isLongRunningCommand -> MAX_FOREGROUND_TIMEOUT_SECS
            else -> DEFAULT_FOREGROUND_TIMEOUT_SECS
        }
        val requestedTimeout = if (json.has("timeout")) json.optLong("timeout", 0L) else null
        val timeoutSeconds = resolveTimeoutSeconds(
            requestedTimeout = requestedTimeout,
            background = background,
            isLongRunning = isLongRunningCommand,
            maxBackgroundTimeoutSecs = maxTimeoutSecs,
        )

        // Log diagnostic info when the timeout differs from the model's request.
        if (isLongRunningCommand && !json.has("timeout")) {
            Log.d(TAG, "Detected long-running command; foreground timeout set to ${timeoutSeconds}s (use background=true for longer work): $command")
        } else if (requestedTimeout != null && timeoutSeconds != requestedTimeout) {
            Log.d(TAG, "Adjusted requested timeout ${requestedTimeout}s to ${timeoutSeconds}s (background=$background): $command")
        }

        // Check if this exact command is already running (deduplication for long-running commands)
        if (isLongRunningCommand && !background) {
            synchronized(inflightLock) {
                val deferred = inflightCommands[command]
                if (deferred != null && deferred.isActive) {
                    Log.d(TAG, "Duplicate long-running command detected, returning wait message: $command")
                    return okJson(JSONObject().apply {
                        put("success", false)
                        put("stdout", "")
                        put("stderr", "This exact command is already running in another request. Wait for it to finish instead of retrying.")
                        put("exit_code", -2)
                        put("duplicate_request", true)
                    })
                }
            }
        }

        val workingDir = json.optString("working_dir", "").ifEmpty { null }
        val fresh = json.optBoolean("fresh", false)
        val sessionId = json.optString("session_id", SessionShell.DEFAULT_SESSION_ID)
        val envMap: Map<String, String> = json.optJSONObject("env")
            ?.let { obj -> obj.keys().asSequence().associateWith { obj.optString(it) } }
            ?: emptyMap()

        // Create async job for long-running commands
        val resultDeferred = if (isLongRunningCommand && !background) {
            val deferred = bridgeScope.async {
                executeCommand(command, background, fresh, sessionId, timeoutSeconds, workingDir, envMap)
            }
            synchronized(inflightLock) {
                inflightCommands[command] = deferred
            }
            deferred
        } else {
            null
        }

        return try {
            val result = if (resultDeferred != null) {
                runBlocking(Dispatchers.IO) {
                    try {
                        resultDeferred.await()
                    } finally {
                        synchronized(inflightLock) {
                            inflightCommands.remove(command)
                        }
                    }
                }
            } else {
                runBlocking(Dispatchers.IO) {
                    executeCommand(command, background, fresh, sessionId, timeoutSeconds, workingDir, envMap)
                }
            }

            // Enhance error messages with diagnostic hints for the AI
            val enhancedResult = if (result["success"] != true) {
                enhanceErrorResult(result, command, timeoutSeconds, isLongRunningCommand)
            } else {
                result
            }

            Log.d(TAG, "Execute result: $enhancedResult")
            okJson(resultToJson(enhancedResult))
        } catch (e: Exception) {
            synchronized(inflightLock) {
                inflightCommands.remove(command)
            }
            Log.e(TAG, "Execute failed with exception: ${e.message}", e)
            return errorJson(Response.Status.INTERNAL_ERROR, "Execution failed: ${e.message}")
        }
    }

    private suspend fun executeCommand(
        command: String,
        background: Boolean,
        fresh: Boolean,
        sessionId: String,
        timeoutSeconds: Long,
        workingDir: String?,
        envMap: Map<String, String>
    ): Map<String, Any> {
        // Bound concurrent proot executions — a burst of /execute calls must
        // not spawn unbounded processes.
        return executeSemaphore.withPermit {
            when {
                background -> sandboxManager.processManager.startBackground(
                    command = command,
                    timeoutSeconds = timeoutSeconds,
                    workingDir = workingDir ?: "/root",
                    env = envMap,
                )
                fresh -> sandboxManager.createProotExecutor()
                    .execute(command, timeoutSeconds, workingDir ?: "/root", envMap)
                else -> {
                    val prefix = buildString {
                        if (workingDir != null) {
                            append("cd ").append(shellQuote(workingDir)).append(" && ")
                        }
                        envMap.forEach { (k, v) ->
                            append(shellQuote(k)).append('=').append(shellQuote(v)).append(' ')
                        }
                    }
                    val wrapped = if (prefix.isEmpty()) command else "$prefix$command"
                    sandboxManager.shellFor(sessionId).run(
                        command = wrapped,
                        timeoutSeconds = timeoutSeconds,
                        displayCommand = command,
                    )
                }
            }
        }
    }

    /**
     * POST /manage_process
     *
     * JSON body fields:
     *  - action (required): "list" | "log" | "kill" | "remove"
     *  - session_id: process session ID (required for log/kill/remove)
     *  - offset: log line offset (default 0)
     *  - limit: max log lines (default 200)
     */
    private fun handleManageProcess(session: IHTTPSession): Response {
        val json = readJson(session) ?: return errorJson(Response.Status.BAD_REQUEST, "Invalid JSON body")

        val action = json.optString("action", "").trim()
        val sessionId = json.optString("session_id", "")
        val offset = json.optInt("offset", 0)
        val limit = json.optInt("limit", 200)

        Log.d(TAG, "manage_process action=$action session_id=$sessionId offset=$offset limit=$limit")

        val result = runBlocking(Dispatchers.IO) {
            execSemaphore.withPermit {
                sandboxManager.processManager.dispatch(action, sessionId, offset, limit)
            }
        }
        Log.d(TAG, "manage_process result=$result")
        return okJson(resultToJson(result))
    }

    /**
     * POST /execute/gws
     *
     * JSON body fields:
     *  - service (required): Google Workspace service (e.g. drive, gmail, calendar)
     *  - resource (required): Service resource (e.g. files, messages, events)
     *  - method (required): Method to call (e.g. list, get, create)
     *  - sub_resource: optional sub-resource for nested operations
     *  - params: object of URL/query parameters
     *  - body: object for POST/PATCH/PUT request body
     *  - format: output format (json, table, yaml, csv)
     *  - page_all: boolean, auto-paginate results
     *  - page_limit: integer, max pages when using page_all
     */
    private fun handleGwsExecute(session: IHTTPSession): Response {
        val json = readJson(session) ?: return errorJson(Response.Status.BAD_REQUEST, "Invalid JSON body")

        val service = json.optString("service", "").trim()
        val resource = json.optString("resource", "").trim()
        val method = json.optString("method", "").trim()
        val subResource = json.optString("sub_resource", "").trim().ifEmpty { null }
        val format = json.optString("format", "").trim().ifEmpty { null }

        val validationError = GoogleWorkspaceValidator.validate(service, resource, method, subResource, format)
        if (validationError != null) {
            return errorJson(Response.Status.BAD_REQUEST, validationError)
        }

        val params: Map<String, Any>? = json.optJSONObject("params")
            ?.let { obj -> obj.keys().asSequence().associateWith { obj.get(it) } }
        val body: Map<String, Any>? = json.optJSONObject("body")
            ?.let { obj -> obj.keys().asSequence().associateWith { obj.get(it) } }
        val pageAll = json.optBoolean("page_all", false)
        val pageLimit = json.optInt("page_limit", 10).takeIf { json.has("page_limit") }

        val cmdArgs = GoogleWorkspaceValidator.buildCommandArgs(
            service = service,
            resource = resource,
            method = method,
            subResource = subResource,
            params = params,
            body = body,
            format = format,
            pageAll = pageAll,
            pageLimit = pageLimit,
        )

        val command = cmdArgs.joinToString(" ")

        if (sandboxManager.state.value !is SandboxState.Ready) {
            return okJson(JSONObject().apply {
                put("success", false)
                put("error", "Linux Sandbox is not installed")
            }, status = Response.Status.SERVICE_UNAVAILABLE)
        }

        val startTime = System.currentTimeMillis()
        val result = runBlocking(Dispatchers.IO) {
            sandboxManager.shellFor("gws").run(
                command = command,
                timeoutSeconds = 30,
                displayCommand = command,
            )
        }
        val durationMs = System.currentTimeMillis() - startTime

        val success = result is Map<*, *> && result["exit_code"] == 0
        val error = if (!success) (result as? Map<*, *>)?.get("error")?.toString()
            ?: (result as? Map<*, *>)?.get("stderr")?.toString()?.take(200)
        else null
        GoogleWorkspaceAuditLogger.logExecution(service, resource, method, subResource, success, durationMs, error)

        return okJson(resultToJson(result))
    }

    // ── Helpers ─────────────────────────────────────────────────────────────

    /**
     * POST /account/status
     *
     * Returns the account sandbox lifecycle state without starting Chromium.
     */
    private fun handleAccountStatus(): Response {
        val manager = accountSandboxManager
            ?: return errorJson(Response.Status.SERVICE_UNAVAILABLE, "Account sandbox is not configured")
        val result = runBlocking(Dispatchers.IO) {
            runCatching { manager.currentStatus() }
        }
        return result.fold(
            onSuccess = { data ->
                okJson(JSONObject().apply {
                    put("success", true)
                    data.forEach { (k, v) -> put(k, toJsonValue(v)) }
                })
            },
            onFailure = { accountErrorResponse(it) },
        )
    }

    /**
     * POST /account/browser
     *
     * Dispatches an account_browser action. The manager enforces the domain
     * allowlist, rate limits, and confirmation-sensitive click guard.
     */
    private fun handleAccountBrowser(session: IHTTPSession): Response {
        val manager = accountSandboxManager
            ?: return errorJson(Response.Status.SERVICE_UNAVAILABLE, "Account sandbox is not configured")
        val json = readJson(session) ?: return errorJson(Response.Status.BAD_REQUEST, "Invalid JSON body")
        val result = runBlocking(Dispatchers.IO) {
            runCatching { manager.dispatchBrowser(json) }
        }
        return result.fold(
            onSuccess = { data ->
                okJson(JSONObject().apply {
                    put("success", true)
                    data.forEach { (k, v) -> put(k, toJsonValue(v)) }
                })
            },
            onFailure = { accountErrorResponse(it) },
        )
    }

    /**
     * POST /account/desktop
     *
     * Dispatches an account_desktop action for the in-app virtual desktop.
     */
    private fun handleAccountDesktop(session: IHTTPSession): Response {
        val manager = accountSandboxManager
            ?: return errorJson(Response.Status.SERVICE_UNAVAILABLE, "Account sandbox is not configured")
        val json = readJson(session) ?: return errorJson(Response.Status.BAD_REQUEST, "Invalid JSON body")
        val result = runBlocking(Dispatchers.IO) {
            runCatching { manager.dispatchDesktop(json) }
        }
        return result.fold(
            onSuccess = { data ->
                okJson(JSONObject().apply {
                    put("success", true)
                    data.forEach { (k, v) -> put(k, toJsonValue(v)) }
                })
            },
            onFailure = { accountErrorResponse(it) },
        )
    }

    private fun accountErrorResponse(error: Throwable): Response {
        val code = (error as? AccountSandboxException)?.code ?: "account_sandbox_error"
        Log.w(TAG, "Account sandbox request failed ($code): ${error.message}")
        return okJson(JSONObject().apply {
            put("success", false)
            put("code", code)
            put("error", error.message ?: "Account sandbox request failed")
        })
    }

    /**
     * POST /desktop/status
     *
     * Returns the Linux Desktop (XFCE) lifecycle state without starting the
     * desktop session.
     */
    private fun handleDesktopStatus(): Response {
        val manager = linuxDesktopManager
            ?: return errorJson(Response.Status.SERVICE_UNAVAILABLE, "Linux Desktop is not configured")
        val result = runBlocking(Dispatchers.IO) {
            runCatching { manager.currentStatus() }
        }
        return result.fold(
            onSuccess = { data ->
                okJson(JSONObject().apply {
                    put("success", true)
                    data.forEach { (k, v) -> put(k, toJsonValue(v)) }
                })
            },
            onFailure = { desktopErrorResponse(it) },
        )
    }

    /**
     * POST /desktop/action
     *
     * Dispatches a linux_desktop action to the XFCE supervisor.
     */
    private fun handleDesktopAction(session: IHTTPSession): Response {
        val manager = linuxDesktopManager
            ?: return errorJson(Response.Status.SERVICE_UNAVAILABLE, "Linux Desktop is not configured")
        val json = readJson(session) ?: return errorJson(Response.Status.BAD_REQUEST, "Invalid JSON body")
        val result = runBlocking(Dispatchers.IO) {
            runCatching { manager.dispatch(json) }
        }
        return result.fold(
            onSuccess = { data ->
                okJson(JSONObject().apply {
                    put("success", true)
                    data.forEach { (k, v) -> put(k, toJsonValue(v)) }
                })
            },
            onFailure = { desktopErrorResponse(it) },
        )
    }

    private fun desktopErrorResponse(error: Throwable): Response {
        val code = (error as? LinuxDesktopException)?.code ?: "linux_desktop_error"
        Log.w(TAG, "Linux Desktop request failed ($code): ${error.message}")
        return okJson(JSONObject().apply {
            put("success", false)
            put("code", code)
            put("error", error.message ?: "Linux Desktop request failed")
        })
    }

    /** Reads and parses the POST body as JSON, returning null on parse failure. */
    private fun readJson(session: IHTTPSession): JSONObject? {
        return try {
            val contentLength =
                session.headers["content-length"]?.toIntOrNull() ?: 0
            val expected = contentLength.coerceIn(0, MAX_REQUEST_BODY_BYTES)
            val body = if (expected == 0) {
                // No content-length header (chunked/unknown) — read to EOF.
                ByteArrayOutputStream().use { out ->
                    val buf = ByteArray(8192)
                    var read: Int
                    var total = 0
                    while (total < MAX_REQUEST_BODY_BYTES) {
                        read = session.inputStream.read(buf)
                        if (read < 0) break
                        if (read == 0) continue
                        out.write(buf, 0, read)
                        total += read
                    }
                    out.toByteArray()
                }
            } else {
                // Loop until the full declared body is read — a single read()
                // may return fewer bytes than requested.
                ByteArrayOutputStream(expected).use { out ->
                    val buf = ByteArray(8192)
                    var remaining = expected
                    while (remaining > 0) {
                        val read = session.inputStream.read(buf, 0, minOf(buf.size, remaining))
                        if (read < 0) break
                        if (read == 0) continue
                        out.write(buf, 0, read)
                        remaining -= read
                    }
                    out.toByteArray()
                }
            }
            JSONObject(String(body, Charsets.UTF_8))
        } catch (e: Exception) {
            Log.w(TAG, "Failed to read JSON body: ${e.message}")
            null
        }
    }

    private fun okJson(body: JSONObject, status: Response.Status = Response.Status.OK): Response =
        newFixedLengthResponse(status, "application/json", body.toString())

    private fun errorJson(status: Response.Status, message: String): Response =
        newFixedLengthResponse(
            status, "application/json",
            JSONObject().apply { put("success", false); put("error", message) }.toString(),
        )

    @Suppress("UNCHECKED_CAST")
    private fun resultToJson(result: Any?): JSONObject = when (result) {
        is Map<*, *> -> toJsonValue(result) as JSONObject
        is String -> JSONObject().apply { put("output", result) }
        null -> JSONObject().apply { put("success", false); put("error", "null result") }
        else -> JSONObject().apply { put("output", result.toString()) }
    }

    /** Recursively converts maps/lists so nested tool results stay structured JSON. */
    private fun toJsonValue(value: Any?): Any? = when (value) {
        null -> JSONObject.NULL
        is Int, is Long, is Boolean, is String, is Double, is Float -> value
        is Map<*, *> -> JSONObject().apply {
            value.forEach { (k, v) -> put(k.toString(), toJsonValue(v)) }
        }
        is Iterable<*> -> JSONArray().apply { value.forEach { put(toJsonValue(it)) } }
        is Array<*> -> JSONArray().apply { value.forEach { put(toJsonValue(it)) } }
        else -> value.toString()
    }

    private fun shellQuote(s: String): String = "'" + s.replace("'", "'\\''") + "'"

    /**
     * Detects commands that typically take longer than 30 seconds to complete.
     * Used to automatically extend timeout for package installations, builds, etc.
     */
    /**
     * Enhances error results with diagnostic hints to help the AI understand
     * what went wrong and how to fix it.
     */
    private fun enhanceErrorResult(
        result: Map<String, Any>,
        command: String,
        timeoutSeconds: Long,
        isLongRunning: Boolean
    ): Map<String, Any> {
        val diagnostics = mutableListOf<String>()

        // Timeout diagnostics
        if (result["timed_out"] == true) {
            diagnostics.add("[TIMEOUT after ${timeoutSeconds}s]")
            if (isLongRunning) {
                diagnostics.add("Foreground commands are capped at ${MAX_FOREGROUND_TIMEOUT_SECS}s. Use background=true for long-running operations and poll with sandbox_manage_process.")
            } else {
                diagnostics.add("Consider increasing the timeout parameter (up to ${MAX_FOREGROUND_TIMEOUT_SECS}s) or using background=true.")
            }

            // Specific hints for common timeout scenarios
            when {
                command.contains("pip install") || command.contains("pip3 install") -> {
                    diagnostics.add("Tip: Python package installations can be slow. Try: 1) Use --no-cache-dir flag, 2) Install specific versions, 3) Check if package name is correct.")
                }
                command.contains("apk add") -> {
                    diagnostics.add("Tip: Alpine package installation timed out. The package manager may be fetching indexes or large packages. Retry or use background=true.")
                }
                command.contains("docker") -> {
                    diagnostics.add("Note: Docker is not available in this sandbox environment. Use native Alpine Linux tools instead.")
                }
            }
        }

        // Process killed diagnostics (exit code 137 = SIGKILL)
        if (result["exit_code"] == 137) {
            diagnostics.add("[PROCESS KILLED - exit code 137]")
            diagnostics.add("The process was forcibly terminated, likely due to:")
            when {
                command.contains("pip install") || command.contains("pip3 install") -> {
                    diagnostics.add("1. The package name may be incorrect or doesn't exist on PyPI")
                    diagnostics.add("2. Memory/resource limits were exceeded during installation")
                    diagnostics.add("3. Consider: Search PyPI first, use --no-cache-dir flag, or install lighter alternatives")
                }
                else -> {
                    diagnostics.add("1. Memory/resource constraints (OOM killer)")
                    diagnostics.add("2. System resource limits exceeded")
                    diagnostics.add("3. Consider: breaking the operation into smaller steps or using background=true")
                }
            }
        }

        // Exit code diagnostics
        if (result["exit_code"] == 1 && result["timed_out"] != true) {
            when {
                command.contains("which") -> {
                    diagnostics.add("Command not found. Check if the tool is installed. Use 'apk search <package>' to find packages.")
                }
                command.contains("pip") && (result["stderr"] as? String)?.contains("externally-managed-environment") == true -> {
                    diagnostics.add("Python externally-managed-environment error detected. Use --break-system-packages flag or create a virtual environment.")
                }
            }
        }

        // Network/connectivity issues
        val stderr = result["stderr"] as? String ?: ""
        val stdout = result["stdout"] as? String ?: ""
        if (stderr.contains("Could not resolve host") ||
            stderr.contains("Network is unreachable") ||
            stdout.contains("Could not resolve host")) {
            diagnostics.add("Network connectivity issue detected. Check internet connection or try again later.")
        }

        // Build enhanced error message
        val enhancedStdout = if (diagnostics.isNotEmpty()) {
            buildString {
                append(stdout)
                if (stdout.isNotEmpty()) append("\n\n")
                append("=== DIAGNOSTICS ===\n")
                diagnostics.forEach { append("• $it\n") }
            }
        } else {
            stdout
        }

        return result.toMutableMap().apply {
            put("stdout", enhancedStdout)
        }
    }

    private fun detectLongRunningCommand(command: String): Boolean {
        val lowercaseCmd = command.lowercase().trim()

        // Package managers
        if (lowercaseCmd.contains("pip install") ||
            lowercaseCmd.contains("pip3 install") ||
            lowercaseCmd.contains("apk add") ||
            lowercaseCmd.contains("npm install") ||
            lowercaseCmd.contains("yarn install") ||
            lowercaseCmd.contains("cargo install") ||
            lowercaseCmd.contains("gem install") ||
            lowercaseCmd.contains("apt-get install") ||
            lowercaseCmd.contains("apt install")) {
            return true
        }

        // Build commands
        if (lowercaseCmd.contains("cargo build") ||
            lowercaseCmd.contains("npm run build") ||
            lowercaseCmd.contains("yarn build") ||
            lowercaseCmd.contains("mvn package") ||
            lowercaseCmd.contains("gradle build") ||
            lowercaseCmd.contains("make install")) {
            return true
        }

        // Large file operations
        if (lowercaseCmd.contains("wget") ||
            lowercaseCmd.contains("curl") && (lowercaseCmd.contains("-o") || lowercaseCmd.contains("--output"))) {
            return true
        }

        return false
    }

    companion object {
        private const val TAG = "SandboxBridgeServer"

        /** Default localhost port for the sandbox bridge. */
        const val DEFAULT_PORT = 49481

        /** Default maximum timeout in seconds for background execute commands (3 hours). */
        const val DEFAULT_MAX_TIMEOUT_SECS = 10800L

        /** Default foreground timeout when the caller does not specify one. */
        internal const val DEFAULT_FOREGROUND_TIMEOUT_SECS = 30L

        /**
         * Maximum foreground timeout. Kept below the Rust bridge client's 65s
         * HTTP request timeout so the client receives a real tool result
         * (including timeout diagnostics) instead of a transport error.
         */
        internal const val MAX_FOREGROUND_TIMEOUT_SECS = 50L

        /** Maximum accepted request body size (1 MiB) to bound memory usage. */
        private const val MAX_REQUEST_BODY_BYTES = 1 * 1024 * 1024

        /**
         * Resolves the effective command timeout for an execute request.
         *
         * Foreground timeouts are always clamped to [MAX_FOREGROUND_TIMEOUT_SECS];
         * background timeouts are clamped to [maxBackgroundTimeoutSecs].
         */
        internal fun resolveTimeoutSeconds(
            requestedTimeout: Long?,
            background: Boolean,
            isLongRunning: Boolean,
            maxBackgroundTimeoutSecs: Long = DEFAULT_MAX_TIMEOUT_SECS,
        ): Long {
            val suggested = when {
                background -> maxBackgroundTimeoutSecs
                isLongRunning -> MAX_FOREGROUND_TIMEOUT_SECS
                else -> DEFAULT_FOREGROUND_TIMEOUT_SECS
            }
            val max = if (background) {
                maxBackgroundTimeoutSecs.coerceAtLeast(1L)
            } else {
                MAX_FOREGROUND_TIMEOUT_SECS
            }
            return (requestedTimeout ?: suggested).coerceIn(1L, max)
        }
    }
}
