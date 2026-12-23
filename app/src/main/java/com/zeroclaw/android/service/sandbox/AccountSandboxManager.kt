/*
 * Copyright 2026 Zero-Assist Community
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 */

package com.zeroclaw.android.service.sandbox

import android.content.Context
import android.net.Uri
import android.util.Base64
import android.util.Log
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import com.zeroclaw.android.service.askuser.AskUserCoordinator
import org.json.JSONArray
import org.json.JSONObject

private const val TAG = "AccountSandboxManager"
private const val HELPER_GUEST_PATH = "/opt/zeroclaw-account/cdp_bridge.js"
private const val HELPER_ASSET_PATH = "account_sandbox/cdp_bridge.js"
private const val PROFILE_GUEST_PATH = "/account/chromium"
private const val DISPLAY = ":1"
private const val DEFAULT_MAX_ACTIONS_PER_HOUR = 100
private const val IDLE_STOP_MS = 10 * 60 * 1000L

/**
 * Manages the optional logged-in account sandbox.
 *
 * The account sandbox reuses the Alpine rootfs and X11 socket of the regular
 * Linux sandbox, but exposes the authenticated browser profile only through a
 * dedicated account-only PRoot invocation. The normal `sandbox_execute` path
 * never sees `/account`, so an agent cannot read cookies or session tokens with
 * shell commands.
 */
class AccountSandboxManager(
    private val context: Context,
    private val linuxSandboxManager: LinuxSandboxManager,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val lifecycleLock = Mutex()

    private val _state = MutableStateFlow<AccountSandboxState>(AccountSandboxState.NotInstalled)
    val state: StateFlow<AccountSandboxState> = _state.asStateFlow()

    /** Comma-separated host suffixes allowed for top-level navigation. */
    @Volatile var allowedDomains: String = "instagram.com"

    /** Mutating action budget per rolling hour. */
    @Volatile var maxActionsPerHour: Int = DEFAULT_MAX_ACTIONS_PER_HOUR

    private val accountDir: File
        get() = File(context.filesDir, "account-sandbox")

    private val profileDir: File
        get() = File(accountDir, "profile")

    private val helperDir: File
        get() = File(accountDir, "helper")

    private val helperFile: File
        get() = File(helperDir, "cdp_bridge.js")

    private val accountTmpDir: File
        get() = File(accountDir, "tmp")

    private var helper: ProotHandle? = null
    private var helperExitJob: Job? = null
    private var installJob: Job? = null
    private var idleJob: Job? = null

    private val pending = ConcurrentHashMap<String, CompletableDeferred<JSONObject>>()
    private val requestCounter = AtomicLong(0)
    private val actionTimes = ArrayDeque<Long>()
    private val writeLock = Any()
    @Volatile private var lastActivityMs: Long = 0L

    /** Confirmation tokens issued for this supervisor, with their expiry. */
    private val approvedTokens = ConcurrentHashMap<String, Long>()

    init {
        _state.value = if (isGuiStackInstalled()) {
            AccountSandboxState.Stopped
        } else {
            AccountSandboxState.NotInstalled
        }
    }

    /** Updates the policy values supplied by AppSettings. */
    fun updatePolicy(allowedDomains: String, maxActionsPerHour: Int) {
        this.allowedDomains = allowedDomains
        this.maxActionsPerHour = maxActionsPerHour.coerceAtLeast(1)
    }

    /** True when the GUI packages and helper are present on disk. */
    fun isGuiStackInstalled(): Boolean {
        val rootfs = File(linuxSandboxManager.rootfsPath)
        val hasXvfb = File(rootfs, "usr/bin/Xvfb").exists()
        val hasNode = File(rootfs, "usr/bin/node").exists()
        val hasChromium =
            File(rootfs, "usr/bin/chromium").exists() ||
                File(rootfs, "usr/bin/chromium-browser").exists()
        val hasHelper = helperFile.isFile && helperFile.length() > 0
        return hasXvfb && hasNode && hasChromium && hasHelper
    }

    /** True when the authenticated browser profile has data on disk. */
    fun hasAccountProfile(): Boolean = profileDir.isDirectory && !profileDir.listFiles().isNullOrEmpty()

    /** Returns the account sandbox's disk usage in MB (profile + helper). */
    fun getDiskUsageMB(): Long {
        var total = 0L
        val stack = ArrayDeque<File>()
        if (accountDir.isDirectory) stack.addLast(accountDir)
        while (stack.isNotEmpty()) {
            val dir = stack.removeLast()
            val children = runCatching { dir.listFiles() }.getOrNull() ?: continue
            for (child in children) {
                runCatching {
                    when {
                        child.isDirectory -> stack.addLast(child)
                        child.isFile -> total += child.length()
                    }
                }
            }
        }
        return total / (1024 * 1024)
    }

    /**
     * Installs Xvfb, Chromium, Node.js, and the CDP helper.
     *
     * The regular Linux sandbox must be installed first; this method installs
     * it automatically when needed.
     */
    fun installGuiStack() {
        if (installJob?.isActive == true) return
        installJob = scope.launch {
            try {
                _state.value = AccountSandboxState.Installing("Preparing Linux sandbox...")
                ensureLinuxSandboxReady()

                _state.value = AccountSandboxState.Installing("Installing Xvfb, Chromium, and Node.js...")
                val executor = linuxSandboxManager.createProotExecutor()
                val packages = listOf("xvfb", "chromium", "nodejs", "font-dejavu")
                var lastError = ""
                var installSucceeded = false
                for (pkg in packages) {
                    _state.value = AccountSandboxState.Installing("Installing GUI package: $pkg...")
                    val result = executor.execute(
                        command = "apk add --no-cache $pkg",
                        timeoutSeconds = 900,
                    )
                    val stdout = result["stdout"] as? String ?: ""
                    val stderr = result["stderr"] as? String ?: ""
                    val exitCode = result["exit_code"] as? Int ?: -1
                    val timedOut = result["timed_out"] as? Boolean ?: false
                    val hasError = stdout.lines().any { it.startsWith("ERROR:") } ||
                        stderr.lines().any { it.startsWith("ERROR:") }
                    if (timedOut || exitCode != 0 || hasError) {
                        // font-dejavu is optional (improves glyph coverage but
                        // is not required to run Xvfb/Chromium/Node).
                        if (pkg == "font-dejavu") {
                            Log.w(TAG, "Optional font package install failed: ${stderr.ifBlank { stdout }.take(200)}")
                            continue
                        }
                        lastError = stderr.ifBlank { stdout }.take(400).ifBlank { "exit code $exitCode" }
                        break
                    }
                    installSucceeded = true
                }
                if (!installSucceeded && lastError.isNotEmpty()) {
                    throw AccountSandboxException("GUI package install failed: $lastError")
                }

                _state.value = AccountSandboxState.Installing("Installing account bridge helper...")
                copyHelperAsset()
                profileDir.mkdirs()
                accountTmpDir.mkdirs()
                // Ensure the account-only bind targets exist in the rootfs.
                File(linuxSandboxManager.rootfsPath, "account").mkdirs()
                File(linuxSandboxManager.rootfsPath, "opt/zeroclaw-account").mkdirs()
                if (!isGuiStackInstalled()) {
                    throw AccountSandboxException(
                        "GUI stack verification failed. Expected Xvfb, Chromium, Node.js, and the private bridge helper.",
                    )
                }
                _state.value = AccountSandboxState.Stopped
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "Account sandbox install failed", e)
                _state.value = AccountSandboxState.Error(
                    e.message ?: "Account sandbox install failed",
                )
            }
        }
    }

    /** Starts the browser supervisor and waits until Chromium is ready. */
    suspend fun start() {
        lifecycleLock.withLock { startInternal() }
    }

    /** Installs the GUI stack (if needed) and suspends until it succeeds or fails. */
    suspend fun installAndAwait() {
        installGuiStack()
        installJob?.join()
        val state = _state.value
        if (state is AccountSandboxState.Error) {
            throw AccountSandboxException(state.message)
        }
    }

    /** Stops the browser supervisor and flushes the profile. */
    suspend fun stop() {
        lifecycleLock.withLock { stopInternal() }
    }

    /** Stops the supervisor and deletes the authenticated browser profile. */
    suspend fun disconnectAccount() {
        lifecycleLock.withLock {
            stopInternal()
            profileDir.deleteRecursively()
            accountDir.mkdirs()
            _state.value = if (isGuiStackInstalled()) {
                AccountSandboxState.Stopped
            } else {
                AccountSandboxState.NotInstalled
            }
        }
    }

    /** Alias used by the plugin reset button. */
    suspend fun reset() = disconnectAccount()

    /**
     * Reconciles the cached lifecycle state with the rootfs on disk.
     *
     * Called when the account sandbox UI or a tool dispatch runs, so resetting
     * or reinstalling the regular Linux sandbox is reflected without an app
     * restart. If the GUI stack disappeared while the browser was active, the
     * supervisor is stopped (the account profile itself is preserved).
     */
    fun refreshInstallState() {
        if (_state.value is AccountSandboxState.Installing) return
        val installed = isGuiStackInstalled()
        when {
            !installed && (_state.value is AccountSandboxState.Running ||
                _state.value is AccountSandboxState.Starting) -> {
                scope.launch { runCatching { stop() } }
            }
            !installed && _state.value !is AccountSandboxState.Error -> {
                _state.value = AccountSandboxState.NotInstalled
            }
            installed && _state.value is AccountSandboxState.NotInstalled -> {
                _state.value = AccountSandboxState.Stopped
            }
        }
    }

    /** Stops the supervisor if it is currently running or starting. */
    suspend fun stopIfActive() {
        if (_state.value is AccountSandboxState.Running || _state.value is AccountSandboxState.Starting) {
            stop()
        }
    }

    /** Dispatches an `account_browser` tool request. */
    suspend fun dispatchBrowser(args: JSONObject): Map<String, Any> {
        val action = args.optString("action", "status").trim().lowercase()
        if (action == "request_confirmation") {
            return requestActionConfirmation(args)
        }
        if (action == "status") {
            if (_state.value is AccountSandboxState.Running) {
                return sendRequest(args).toMap()
            }
            return statusMap()
        }
        ensureStarted()
        when (action) {
            "navigate", "open" -> {
                val url = args.optString("url", "").trim()
                validateNavigationUrl(url)
                args.put("action", "navigate")
                enforceRateLimit("navigate")
            }
            "click", "fill", "type", "press", "scroll" -> {
                enforceRateLimit(action)
                // Sensitive actions must carry a single-use token issued by
                // request_confirmation after the user approved the card.
                val confirmed = args.optBoolean("confirmed", false)
                val token = args.optString("confirmation_token", "")
                if (confirmed) {
                    if (!consumeApprovedToken(token)) {
                        throw AccountSandboxException(
                            "Confirmation token missing, expired, or already used. Call action=request_confirmation first and wait for the user to approve the card.",
                            code = "confirmation_required",
                        )
                    }
                    args.put("confirmed", true)
                } else {
                    args.remove("confirmation_token")
                }
            }
        }
        return sendRequest(args).toMap()
    }

    /** Dispatches an `account_desktop` tool request from the agent bridge. */
    suspend fun dispatchDesktop(args: JSONObject): Map<String, Any> =
        dispatchDesktopInternal(args, fromVirtualDesktop = false)

    private suspend fun dispatchDesktopInternal(
        args: JSONObject,
        fromVirtualDesktop: Boolean,
    ): Map<String, Any> {
        val action = args.optString("action", "status").trim().lowercase()
        if (action == "status") {
            if (_state.value is AccountSandboxState.Running) {
                return sendRequest(args).toMap()
            }
            return statusMap()
        }
        ensureStarted()
        // Normalize the tool-schema action names (screenshot/click/type/key/
        // scroll) to the helper's stable desktop_* protocol names.
        val normalizedAction = when (action) {
            "screenshot" -> "desktop_screenshot"
            "click" -> {
                if (fromVirtualDesktop) "desktop_click" else "desktop_click"
            }
            "type" -> "desktop_type"
            "key" -> "desktop_key"
            "scroll" -> "desktop_scroll"
            else -> action
        }
        args.put("action", normalizedAction)
        args.remove("from_virtual_desktop")
        if (normalizedAction in setOf("desktop_click", "desktop_type", "desktop_key", "desktop_scroll")) {
            // Manual Virtual Desktop input is user-driven and should not be
            // throttled by the agent's mutating-action budget.
            if (!fromVirtualDesktop) enforceRateLimit(normalizedAction)
            if (fromVirtualDesktop) {
                // Virtual Desktop input is a direct user gesture.
                args.put("confirmed", true)
            } else if (args.optBoolean("confirmed", false)) {
                val token = args.optString("confirmation_token", "")
                if (!consumeApprovedToken(token)) {
                    throw AccountSandboxException(
                        "Confirmation token missing, expired, or already used. Call action=request_confirmation on account_browser first.",
                        code = "confirmation_required",
                    )
                }
            } else {
                args.remove("confirmation_token")
                args.remove("confirmed")
            }
        }
        return sendRequest(args).toMap()
    }

    private fun consumeApprovedToken(token: String): Boolean {
        if (token.isBlank()) return false
        val expiresAt = approvedTokens.remove(token) ?: return false
        if (expiresAt < System.currentTimeMillis()) return false
        return AskUserCoordinator.consumeAccountConfirmation(token)
    }

    private suspend fun requestActionConfirmation(args: JSONObject): Map<String, Any> {
        val recipient = args.optString("recipient", "").trim()
        val content = args.optString("content", "").trim()
        if (recipient.isEmpty() || content.isEmpty()) {
            throw AccountSandboxException(
                "request_confirmation requires non-empty recipient and content describing the exact action.",
                code = "invalid_args",
            )
        }
        val result = withContext(Dispatchers.IO) {
            AskUserCoordinator.requestAccountConfirmation(recipient, content) { token ->
                approvedTokens[token] =
                    System.currentTimeMillis() + AskUserCoordinator.ACCOUNT_TOKEN_TTL_MS
            }
        }
        val token = result.getOrElse { error ->
            throw AccountSandboxException(
                error.message ?: "User did not confirm the action.",
                code = "confirmation_not_granted",
            )
        }
        return mapOf(
            "confirmed" to true,
            "confirmation_token" to token,
            "recipient" to recipient,
            "content" to content,
            "expires_in_seconds" to (AskUserCoordinator.ACCOUNT_TOKEN_TTL_MS / 1000),
            "message" to "User confirmed. Retry the same click/press with confirmed=true and this confirmation_token. The token is single-use and expires shortly.",
        )
    }

    /** Returns the current browser status, starting the supervisor if needed. */
    suspend fun currentStatus(): Map<String, Any> {
        val action = JSONObject().put("action", "status")
        return if (_state.value is AccountSandboxState.Running) {
            sendRequest(action, trackActivity = false).toMap()
        } else {
            statusMap()
        }
    }

    /** Navigates the account browser to [url]. */
    suspend fun openUrl(url: String) {
        dispatchBrowser(JSONObject().put("action", "navigate").put("url", url))
    }

    /** Takes a JPEG screenshot for the in-app virtual desktop. */
    suspend fun screenshotBytes(): ByteArray? {
        if (_state.value !is AccountSandboxState.Running) return null
        // UI polling must not keep the idle session alive.
        val result = sendRequest(JSONObject().put("action", "screenshot"), trackActivity = false).toMap()
        val base64 = result["base64"] as? String ?: return null
        return runCatching { Base64.decode(base64, Base64.DEFAULT) }.getOrNull()
    }

    /** Sends a tap at screenshot coordinates. */
    suspend fun tap(x: Int, y: Int) {
        dispatchDesktopInternal(
            JSONObject()
                .put("action", "desktop_click")
                .put("x", x)
                .put("y", y),
            fromVirtualDesktop = true,
        )
    }

    /** Types text into the focused browser control. */
    suspend fun typeText(text: String) {
        dispatchDesktopInternal(
            JSONObject().put("action", "desktop_type").put("text", text),
            fromVirtualDesktop = true,
        )
    }

    /** Sends a key to the focused browser control. */
    suspend fun pressKey(key: String) {
        // The user pressed this key in Virtual Desktop, so it is user-confirmed.
        dispatchDesktopInternal(
            JSONObject()
                .put("action", "desktop_key")
                .put("key", key),
            fromVirtualDesktop = true,
        )
    }

    /** Scrolls the browser viewport. */
    suspend fun scroll(deltaY: Int) {
        dispatchDesktopInternal(
            JSONObject()
                .put("action", "desktop_scroll")
                .put("delta_y", deltaY),
            fromVirtualDesktop = true,
        )
    }

    private suspend fun ensureStarted() {
        refreshInstallState()
        when (_state.value) {
            is AccountSandboxState.Running -> return
            is AccountSandboxState.Installing ->
                throw AccountSandboxException(
                    "Account Sandbox is still installing. Wait for installation to finish.",
                    code = "installing",
                )
            is AccountSandboxState.Starting -> start()
            else -> start()
        }
    }

    private suspend fun startInternal() {
        if (_state.value is AccountSandboxState.Running && helper?.isAlive() == true) return
        if (!isGuiStackInstalled()) {
            throw AccountSandboxException(
                "Account sandbox is not installed. Install the GUI/browser stack in Plugins -> Account Sandbox.",
                code = "not_installed",
            )
        }

        _state.value = AccountSandboxState.Starting
        profileDir.mkdirs()
        accountTmpDir.mkdirs()
        File(linuxSandboxManager.rootfsPath, "account").mkdirs()
        File(linuxSandboxManager.rootfsPath, "opt/zeroclaw-account").mkdirs()
        cleanupStaleProcesses()
        // Remove a stale X socket (cleanup just terminated any previous Xvfb).
        runCatching {
            File(accountTmpDir, ".X11-unix/X1").delete()
            File(accountTmpDir, ".X1-lock").delete()
        }

        val ready = CompletableDeferred<Unit>()
        val executor = linuxSandboxManager.createAccountProotExecutor(
            profileDir = profileDir,
            helperDir = helperDir,
            accountTmpDir = accountTmpDir,
        )
        val handle = try {
            kotlinx.coroutines.withContext(Dispatchers.IO) {
                executor.executeStreaming(
                    command = "exec /usr/bin/node $HELPER_GUEST_PATH",
                    workingDir = "/root",
                    extraEnv = mapOf(
                        "DISPLAY" to DISPLAY,
                        "ZC_ACCOUNT_DISPLAY" to DISPLAY,
                        "ZC_ACCOUNT_PROFILE" to PROFILE_GUEST_PATH,
                        "ZC_ACCOUNT_ALLOWED_DOMAINS" to allowedDomains,
                    ),
                    onStdout = { line -> handleHelperLine(line, ready) },
                    onStderr = { line ->
                        if (line.isNotBlank()) Log.d(TAG, "helper: $line")
                    },
                )
            }
        } catch (e: Exception) {
            _state.value = AccountSandboxState.Error(
                "Could not start the account browser: ${e.message}",
            )
            throw e
        }

        helper = handle
        helperExitJob = scope.launch {
            val exitCode = handle.awaitExit()
            if (helper === handle) {
                helper = null
                failPending("Browser supervisor exited (code $exitCode).")
                if (_state.value is AccountSandboxState.Running ||
                    _state.value is AccountSandboxState.Starting
                ) {
                    _state.value = AccountSandboxState.Error(
                        "Browser supervisor exited unexpectedly (code $exitCode).",
                    )
                    AccountSandboxForegroundService.stop(context)
                }
            }
        }

        try {
            withTimeout(75_000) { ready.await() }
        } catch (e: Exception) {
            stopInternal()
            _state.value = AccountSandboxState.Error(
                "Browser did not become ready: ${e.message}",
            )
            throw AccountSandboxException(
                "Browser did not become ready: ${e.message}",
                code = "startup_failed",
            )
        }

        _state.value = AccountSandboxState.Running
        AccountSandboxForegroundService.start(context)
        touch()
    }

    private suspend fun stopInternal() {
        idleJob?.cancel()
        idleJob = null
        val current = helper
        helper = null
        helperExitJob?.cancel()
        helperExitJob = null

        if (current != null) {
            runCatching { current.writeInput("""{"action":"close"}""") }
            // Give Browser.close time to flush cookies/profile state.
            var waitedMs = 0
            while (current.isAlive() && waitedMs < 3000) {
                delay(100)
                waitedMs += 100
            }
            if (current.isAlive()) current.cancel()
        }
        cleanupStaleProcesses()
        approvedTokens.clear()
        failPending("Browser supervisor stopped.")
        AccountSandboxForegroundService.stop(context)
        _state.value = if (isGuiStackInstalled()) {
            AccountSandboxState.Stopped
        } else {
            AccountSandboxState.NotInstalled
        }
    }

    private fun handleHelperLine(line: String, ready: CompletableDeferred<Unit>) {
        val obj = runCatching { JSONObject(line) }.getOrNull() ?: return
        when (obj.optString("event")) {
            "ready" -> {
                if (!ready.isCompleted) ready.complete(Unit)
                return
            }
            "fatal" -> {
                val message = obj.optString("error", "Browser helper failed")
                if (!ready.isCompleted) ready.completeExceptionally(IllegalStateException(message))
                if (_state.value is AccountSandboxState.Running ||
                    _state.value is AccountSandboxState.Starting
                ) {
                    _state.value = AccountSandboxState.Error(message)
                }
                failPending(message)
                return
            }
        }
        val id = obj.optString("id", "")
        if (id.isNotEmpty()) {
            pending.remove(id)?.complete(obj)
        }
    }

    private suspend fun sendRequest(
        args: JSONObject,
        timeoutMs: Long = 30_000,
        trackActivity: Boolean = true,
    ): JSONObject {
        val handle = helper
        if (_state.value !is AccountSandboxState.Running || handle == null || !handle.isAlive()) {
            throw AccountSandboxException(
                "Account browser is not running.",
                code = "not_running",
            )
        }
        if (trackActivity) touch()
        val id = "r${requestCounter.incrementAndGet()}"
        val deferred = CompletableDeferred<JSONObject>()
        pending[id] = deferred
        val payload = JSONObject(args.toString()).put("id", id)
        payload.put("allowed_domains", allowedDomains)
        try {
            synchronized(writeLock) {
                handle.writeInput(payload.toString())
            }
            val response = withTimeout(timeoutMs) { deferred.await() }
            if (!response.optBoolean("ok", false)) {
                throw AccountSandboxException(
                    response.optString("error", "Account browser action failed"),
                    code = response.optString("code", "action_failed"),
                )
            }
            return response.optJSONObject("data") ?: JSONObject()
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } finally {
            pending.remove(id)
        }
    }

    private fun failPending(message: String) {
        val snapshot = pending.values.toList()
        pending.clear()
        snapshot.forEach { it.completeExceptionally(AccountSandboxException(message)) }
    }

    private fun touch() {
        lastActivityMs = System.currentTimeMillis()
        idleJob?.cancel()
        idleJob = scope.launch {
            delay(IDLE_STOP_MS)
            val idleFor = System.currentTimeMillis() - lastActivityMs
            if (idleFor >= IDLE_STOP_MS && _state.value is AccountSandboxState.Running) {
                Log.i(TAG, "Stopping idle account browser after 10 minutes.")
                runCatching { stop() }
            }
        }
    }

    private fun enforceRateLimit(action: String) {
        val now = System.currentTimeMillis()
        synchronized(actionTimes) {
            while (actionTimes.isNotEmpty() && now - actionTimes.first() > 60 * 60 * 1000L) {
                actionTimes.removeFirst()
            }
            if (actionTimes.size >= maxActionsPerHour) {
                throw AccountSandboxException(
                    "Account sandbox action limit reached ($maxActionsPerHour/hour). Wait before performing more actions.",
                    code = "rate_limited",
                )
            }
            actionTimes.addLast(now)
        }
        Log.d(TAG, "Account action allowed: $action")
    }

    private fun validateNavigationUrl(raw: String) {
        if (raw.isBlank()) {
            throw AccountSandboxException("A URL is required.", code = "invalid_url")
        }
        val uri = runCatching { Uri.parse(raw) }.getOrNull()
        val scheme = uri?.scheme?.lowercase()
        if (scheme != "http" && scheme != "https") {
            throw AccountSandboxException(
                "Only http(s) URLs are allowed in the account sandbox.",
                code = "invalid_url",
            )
        }
        val host = uri.host?.lowercase()
        if (host.isNullOrBlank()) {
            throw AccountSandboxException("The URL has no host.", code = "invalid_url")
        }
        val allowedList = allowedDomains
            .split(',', '\n')
            .map { it.trim().trimStart('.').lowercase() }
            .filter { it.isNotEmpty() }
        if (allowedList.isEmpty()) {
            throw AccountSandboxException(
                "The account sandbox allowlist is empty. Add at least one allowed domain in Account Sandbox settings.",
                code = "domain_blocked",
            )
        }
        if (allowedList.none { host == it || host.endsWith(".$it") }) {
            throw AccountSandboxException(
                "Navigation blocked by the account sandbox allowlist: $host. Add the domain in Account Sandbox settings.",
                code = "domain_blocked",
            )
        }
    }

    private fun statusMap(): Map<String, Any> = buildMap {
        put("installed", isGuiStackInstalled())
        put("running", _state.value is AccountSandboxState.Running)
        put("state", _state.value::class.simpleName ?: "unknown")
        put("profile_exists", hasAccountProfile())
        put("display", DISPLAY)
        put("viewport_width", 1440)
        put("viewport_height", 900)
        put("allowed_domains", allowedDomains)
        put("max_actions_per_hour", maxActionsPerHour)
        put("disk_usage_mb", getDiskUsageMB())
        put("message", "Account sandbox is stopped. Start it to open the virtual desktop.")
    }

    private suspend fun ensureLinuxSandboxReady() {
        if (linuxSandboxManager.state.value is SandboxState.Ready) return
        linuxSandboxManager.setup()
        withTimeout(20 * 60 * 1000L) {
            val terminal = linuxSandboxManager.state.first { state ->
                state is SandboxState.Ready || state is SandboxState.Error
            }
            if (terminal is SandboxState.Error) {
                throw AccountSandboxException("Linux sandbox setup failed: ${terminal.message}")
            }
        }
    }

    private fun copyHelperAsset() {
        helperDir.mkdirs()
        val destination = helperFile
        context.assets.open(HELPER_ASSET_PATH).use { input ->
            FileOutputStream(destination).use { output -> input.copyTo(output) }
        }
        destination.setReadable(true, true)
    }

    private fun cleanupStaleProcesses() {
        // Bracket the first character so pkill -f does not match the cleanup
        // command's own proot argv (which contains the pattern text).
        val command = buildString {
            append("(command -v pkill >/dev/null 2>&1 && pkill -f '[c]dp_bridge.js' || true); ")
            append("(command -v pkill >/dev/null 2>&1 && pkill -f '[c]hromium.*--user-data-dir=/account/chromium' || true); ")
            append("(command -v pkill >/dev/null 2>&1 && pkill -f '[X]vfb :1' || true); true")
        }
        runCatching {
            linuxSandboxManager.createProotExecutor().execute(command, timeoutSeconds = 15)
        }.onFailure { Log.w(TAG, "Stale browser cleanup failed: ${it.message}") }
    }

    private fun JSONObject.toMap(): Map<String, Any> {
        val result = mutableMapOf<String, Any>()
        val keys = keys()
        while (keys.hasNext()) {
            val key = keys.next()
            result[key] = jsonValueToKotlin(opt(key))
        }
        return result
    }

    private fun jsonValueToKotlin(value: Any?): Any = when (value) {
        null, JSONObject.NULL -> ""
        is JSONObject -> value.toMap()
        is JSONArray -> (0 until value.length()).map { jsonValueToKotlin(value.opt(it)) }
        else -> value
    }
}
