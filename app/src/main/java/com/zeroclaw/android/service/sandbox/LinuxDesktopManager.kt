/*
 * Copyright 2026 Zero-Assist Community
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 */

package com.zeroclaw.android.service.sandbox

import android.content.Context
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
import org.json.JSONArray
import org.json.JSONObject

private const val TAG = "LinuxDesktopManager"
private const val HELPER_GUEST_PATH = "/opt/zeroclaw-desktop/desktop_bridge.js"
private const val HELPER_ASSET_PATH = "linux_desktop/desktop_bridge.js"
private const val WORKSPACE_GUEST_PATH = "/desktop"
private const val DISPLAY = ":2"
private const val IDLE_STOP_MS = 10 * 60 * 1000L
private const val VIEWPORT_WIDTH = 1440
private const val VIEWPORT_HEIGHT = 900

/**
 * Manages the optional XFCE Linux desktop.
 *
 * The desktop reuses the Alpine rootfs of the regular Linux sandbox but runs
 * its own Xvfb display (`:2`), D-Bus session, and XFCE session inside a
 * dedicated PRoot invocation. Only the desktop workspace and helper directory
 * are bind-mounted, and the regular `sandbox_execute` path never receives the
 * desktop-only tmp bind. The desktop is therefore a GUI front-end to the same
 * sandbox, not a separate privileged environment.
 */
class LinuxDesktopManager(
    private val context: Context,
    private val linuxSandboxManager: LinuxSandboxManager,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val lifecycleLock = Mutex()

    private val _state = MutableStateFlow<LinuxDesktopState>(LinuxDesktopState.NotInstalled)
    val state: StateFlow<LinuxDesktopState> = _state.asStateFlow()

    private val desktopDir: File
        get() = File(context.filesDir, "linux-desktop")

    /** Persistent XFCE home/workspace, mounted at `/desktop`. */
    private val workspaceDir: File
        get() = File(desktopDir, "profile")

    private val helperDir: File
        get() = File(desktopDir, "helper")

    private val helperFile: File
        get() = File(helperDir, "desktop_bridge.js")

    private val desktopTmpDir: File
        get() = File(desktopDir, "tmp")

    private var helper: ProotHandle? = null
    private var helperExitJob: Job? = null
    private var installJob: Job? = null
    private var idleJob: Job? = null

    private val pending = ConcurrentHashMap<String, CompletableDeferred<JSONObject>>()
    private val requestCounter = AtomicLong(0)
    private val writeLock = Any()
    @Volatile private var lastActivityMs: Long = 0L

    init {
        _state.value = if (isGuiStackInstalled()) {
            LinuxDesktopState.Stopped
        } else {
            LinuxDesktopState.NotInstalled
        }
    }

    /** True when the XFCE packages and helper are present on disk. */
    fun isGuiStackInstalled(): Boolean {
        val rootfs = File(linuxSandboxManager.rootfsPath)
        val hasXvfb = File(rootfs, "usr/bin/Xvfb").exists()
        val hasNode = File(rootfs, "usr/bin/node").exists()
        val hasXfce =
            File(rootfs, "usr/bin/xfce4-session").exists() ||
                File(rootfs, "usr/bin/startxfce4").exists()
        val hasXdotool = File(rootfs, "usr/bin/xdotool").exists()
        val hasScrot = File(rootfs, "usr/bin/scrot").exists()
        val hasDbus = File(rootfs, "usr/bin/dbus-daemon").exists()
        val hasHelper = helperFile.isFile && helperFile.length() > 0
        return hasXvfb && hasNode && hasXfce && hasXdotool && hasScrot && hasDbus && hasHelper
    }

    /** True when the desktop workspace already contains files. */
    fun hasWorkspace(): Boolean =
        workspaceDir.isDirectory && !workspaceDir.listFiles().isNullOrEmpty()

    /** Returns the desktop's disk usage in MB (workspace + helper). */
    fun getDiskUsageMB(): Long {
        var total = 0L
        val stack = ArrayDeque<File>()
        if (desktopDir.isDirectory) stack.addLast(desktopDir)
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
     * Installs XFCE, Xvfb, xdotool, scrot, D-Bus, and the desktop helper.
     *
     * The regular Linux sandbox must be installed first; this method installs
     * it automatically when needed.
     */
    fun installGuiStack() {
        if (installJob?.isActive == true) return
        installJob = scope.launch {
            try {
                _state.value = LinuxDesktopState.Installing("Preparing Linux sandbox...")
                ensureLinuxSandboxReady()

                _state.value = LinuxDesktopState.Installing("Installing XFCE and desktop tools...")
                val executor = linuxSandboxManager.createProotExecutor()
                val packages = listOf(
                    "xfce4",
                    "xfce4-terminal",
                    "xfce4-whiskermenu-plugin",
                    "xfce4-notifyd",
                    "xfce4-clipman-plugin",
                    "greybird-themes",
                    "gtk-murrine-engine",
                    "adwaita-icon-theme",
                    "mousepad",
                    "ristretto",
                    "xarchiver",
                    "dbus",
                    "dbus-x11",
                    "xvfb",
                    "xdotool",
                    "scrot",
                    "nodejs",
                    "font-dejavu",
                )
                var lastError = ""
                for (pkg in packages) {
                    _state.value = LinuxDesktopState.Installing("Installing desktop package: $pkg...")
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
                        // font-dejavu only improves glyph coverage and is not
                        // required to run XFCE, xdotool, or scrot.
                        if (pkg == "font-dejavu") {
                            Log.w(
                                TAG,
                                "Optional font package install failed: ${stderr.ifBlank { stdout }.take(200)}",
                            )
                            continue
                        }
                        lastError = stderr.ifBlank { stdout }.take(400).ifBlank { "exit code $exitCode" }
                        break
                    }
                }
                if (lastError.isNotEmpty()) {
                    throw LinuxDesktopException("Desktop package install failed: $lastError")
                }

                _state.value = LinuxDesktopState.Installing("Installing desktop bridge helper...")
                copyHelperAsset()
                workspaceDir.mkdirs()
                desktopTmpDir.mkdirs()
                // Ensure the desktop-only bind targets exist in the rootfs.
                File(linuxSandboxManager.rootfsPath, "desktop").mkdirs()
                File(linuxSandboxManager.rootfsPath, "opt/zeroclaw-desktop").mkdirs()
                if (!isGuiStackInstalled()) {
                    throw LinuxDesktopException(
                        "Desktop stack verification failed. Expected Xvfb, XFCE, xdotool, scrot, D-Bus, Node.js, and the private bridge helper.",
                    )
                }
                _state.value = LinuxDesktopState.Stopped
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "Linux desktop install failed", e)
                _state.value = LinuxDesktopState.Error(
                    e.message ?: "Linux desktop install failed",
                )
            }
        }
    }

    /** Starts the desktop supervisor and waits until XFCE is ready. */
    suspend fun start() {
        lifecycleLock.withLock { startInternal() }
    }

    /** Installs the GUI stack (if needed) and suspends until it succeeds or fails. */
    suspend fun installAndAwait() {
        installGuiStack()
        installJob?.join()
        val state = _state.value
        if (state is LinuxDesktopState.Error) {
            throw LinuxDesktopException(state.message)
        }
    }

    /** Stops the desktop supervisor and flushes the XFCE session. */
    suspend fun stop() {
        lifecycleLock.withLock { stopInternal() }
    }

    /** Stops the supervisor and deletes the persistent desktop workspace. */
    suspend fun reset() {
        lifecycleLock.withLock {
            stopInternal()
            workspaceDir.deleteRecursively()
            workspaceDir.mkdirs()
            desktopTmpDir.mkdirs()
            _state.value = if (isGuiStackInstalled()) {
                LinuxDesktopState.Stopped
            } else {
                LinuxDesktopState.NotInstalled
            }
        }
    }

    /**
     * Reconciles the cached lifecycle state with the rootfs on disk.
     *
     * Called when the Linux Desktop UI or a tool dispatch runs, so resetting
     * or reinstalling the regular Linux sandbox is reflected without an app
     * restart. If the GUI stack disappeared while the desktop was active, the
     * supervisor is stopped (the workspace itself is preserved).
     */
    fun refreshInstallState() {
        if (_state.value is LinuxDesktopState.Installing) return
        val installed = isGuiStackInstalled()
        when {
            !installed && (_state.value is LinuxDesktopState.Running ||
                _state.value is LinuxDesktopState.Starting) -> {
                scope.launch { runCatching { stop() } }
            }
            !installed && _state.value !is LinuxDesktopState.Error -> {
                _state.value = LinuxDesktopState.NotInstalled
            }
            installed && _state.value is LinuxDesktopState.NotInstalled -> {
                _state.value = LinuxDesktopState.Stopped
            }
        }
    }

    /** Stops the supervisor if it is currently running or starting. */
    suspend fun stopIfActive() {
        if (_state.value is LinuxDesktopState.Running || _state.value is LinuxDesktopState.Starting) {
            stop()
        }
    }

    /** Dispatches a `linux_desktop` tool request. */
    suspend fun dispatch(args: JSONObject): Map<String, Any> {
        val action = args.optString("action", "status").trim().lowercase()
        if (action == "status") {
            if (_state.value is LinuxDesktopState.Running) {
                return sendRequest(args, trackActivity = false).toMap()
            }
            return statusMap()
        }
        ensureStarted()
        // Normalize the tool-schema action names to the helper's stable
        // desktop_* protocol names.
        val normalizedAction = when (action) {
            "screenshot" -> "desktop_screenshot"
            "click" -> "desktop_click"
            "type" -> "desktop_type"
            "key" -> "desktop_key"
            "scroll" -> "desktop_scroll"
            "drag" -> "desktop_drag"
            "launch" -> "desktop_launch"
            else -> action
        }
        args.put("action", normalizedAction)
        return sendRequest(args).toMap()
    }

    /** Returns the current desktop status, starting the supervisor if needed. */
    suspend fun currentStatus(): Map<String, Any> {
        val action = JSONObject().put("action", "status")
        return if (_state.value is LinuxDesktopState.Running) {
            sendRequest(action, trackActivity = false).toMap()
        } else {
            statusMap()
        }
    }

    /** Takes a PNG screenshot for the in-app virtual desktop. */
    suspend fun screenshotBytes(): ByteArray? {
        if (_state.value !is LinuxDesktopState.Running) return null
        // UI polling must not keep the idle session alive.
        val result = sendRequest(JSONObject().put("action", "screenshot"), trackActivity = false).toMap()
        val base64 = result["base64"] as? String ?: return null
        return runCatching { Base64.decode(base64, Base64.DEFAULT) }.getOrNull()
    }

    /** Sends a left click at screenshot coordinates. */
    suspend fun tap(x: Int, y: Int) {
        dispatch(
            JSONObject()
                .put("action", "click")
                .put("x", x)
                .put("y", y),
        )
    }

    /** Sends a right click at screenshot coordinates. */
    suspend fun rightClick(x: Int, y: Int) {
        dispatch(
            JSONObject()
                .put("action", "click")
                .put("x", x)
                .put("y", y)
                .put("button", "right"),
        )
    }

    /** Sends a double click at screenshot coordinates. */
    suspend fun doubleClick(x: Int, y: Int) {
        dispatch(
            JSONObject()
                .put("action", "click")
                .put("x", x)
                .put("y", y)
                .put("double", true),
        )
    }

    /** Drags from one screenshot coordinate to another. */
    suspend fun drag(x1: Int, y1: Int, x2: Int, y2: Int) {
        dispatch(
            JSONObject()
                .put("action", "drag")
                .put("x1", x1)
                .put("y1", y1)
                .put("x2", x2)
                .put("y2", y2),
        )
    }

    /** Types text into the focused desktop control. */
    suspend fun typeText(text: String) {
        dispatch(JSONObject().put("action", "type").put("text", text))
    }

    /** Sends a key to the focused desktop control. */
    suspend fun pressKey(key: String) {
        dispatch(JSONObject().put("action", "key").put("key", key))
    }

    /** Scrolls the desktop viewport. */
    suspend fun scroll(deltaY: Int) {
        dispatch(JSONObject().put("action", "scroll").put("delta_y", deltaY))
    }

    /** Launches an app or command inside the desktop session. */
    suspend fun launchApp(command: String) {
        dispatch(JSONObject().put("action", "launch").put("command", command))
    }

    private suspend fun ensureStarted() {
        refreshInstallState()
        when (_state.value) {
            is LinuxDesktopState.Running -> return
            is LinuxDesktopState.Installing ->
                throw LinuxDesktopException(
                    "Linux Desktop is still installing. Wait for installation to finish.",
                    code = "installing",
                )
            else -> start()
        }
    }

    private suspend fun startInternal() {
        if (_state.value is LinuxDesktopState.Running && helper?.isAlive() == true) return
        if (!isGuiStackInstalled()) {
            throw LinuxDesktopException(
                "Linux Desktop is not installed. Install the XFCE stack in Plugins -> Linux Desktop.",
                code = "not_installed",
            )
        }

        _state.value = LinuxDesktopState.Starting
        workspaceDir.mkdirs()
        desktopTmpDir.mkdirs()
        File(linuxSandboxManager.rootfsPath, "desktop").mkdirs()
        File(linuxSandboxManager.rootfsPath, "opt/zeroclaw-desktop").mkdirs()
        cleanupStaleProcesses()
        // Remove a stale X socket (cleanup just terminated any previous Xvfb).
        runCatching {
            File(desktopTmpDir, ".X11-unix/X2").delete()
            File(desktopTmpDir, ".X2-lock").delete()
        }

        val ready = CompletableDeferred<Unit>()
        val executor = linuxSandboxManager.createLinuxDesktopProotExecutor(
            workspaceDir = workspaceDir,
            helperDir = helperDir,
            desktopTmpDir = desktopTmpDir,
        )
        val handle = try {
            withContext(Dispatchers.IO) {
                executor.executeStreaming(
                    command = "exec /usr/bin/node $HELPER_GUEST_PATH",
                    workingDir = "/root",
                    extraEnv = mapOf(
                        "DISPLAY" to DISPLAY,
                        "ZC_DESKTOP_DISPLAY" to DISPLAY,
                        "ZC_DESKTOP_WORKSPACE" to WORKSPACE_GUEST_PATH,
                    ),
                    onStdout = { line -> handleHelperLine(line, ready) },
                    onStderr = { line ->
                        if (line.isNotBlank()) Log.d(TAG, "helper: $line")
                    },
                )
            }
        } catch (e: Exception) {
            _state.value = LinuxDesktopState.Error(
                "Could not start the Linux desktop: ${e.message}",
            )
            throw e
        }

        helper = handle
        helperExitJob = scope.launch {
            val exitCode = handle.awaitExit()
            if (helper === handle) {
                helper = null
                failPending("Desktop supervisor exited (code $exitCode).")
                if (!ready.isCompleted) {
                    ready.completeExceptionally(
                        LinuxDesktopException(
                            "Desktop supervisor exited (code $exitCode).",
                            code = "startup_failed",
                        ),
                    )
                }
                if (_state.value is LinuxDesktopState.Running ||
                    _state.value is LinuxDesktopState.Starting
                ) {
                    _state.value = LinuxDesktopState.Error(
                        "Desktop supervisor exited unexpectedly (code $exitCode).",
                    )
                }
                LinuxDesktopForegroundService.stop(context)
                runCatching { cleanupStaleProcesses() }
            }
        }

        try {
            withTimeout(75_000) { ready.await() }
        } catch (e: Exception) {
            stopInternal()
            _state.value = LinuxDesktopState.Error(
                "Desktop did not become ready: ${e.message}",
            )
            throw LinuxDesktopException(
                "Desktop did not become ready: ${e.message}",
                code = "startup_failed",
            )
        }

        _state.value = LinuxDesktopState.Running
        LinuxDesktopForegroundService.start(context)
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
            // Give XFCE and D-Bus time to flush their session state.
            var waitedMs = 0
            while (current.isAlive() && waitedMs < 3000) {
                delay(100)
                waitedMs += 100
            }
            if (current.isAlive()) current.cancel()
        }
        cleanupStaleProcesses()
        failPending("Desktop supervisor stopped.")
        LinuxDesktopForegroundService.stop(context)
        _state.value = if (isGuiStackInstalled()) {
            LinuxDesktopState.Stopped
        } else {
            LinuxDesktopState.NotInstalled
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
                val message = obj.optString("error", "Desktop helper failed")
                if (!ready.isCompleted) {
                    ready.completeExceptionally(IllegalStateException(message))
                }
                if (_state.value is LinuxDesktopState.Running ||
                    _state.value is LinuxDesktopState.Starting
                ) {
                    _state.value = LinuxDesktopState.Error(message)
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
        timeoutMs: Long = 45_000,
        trackActivity: Boolean = true,
    ): JSONObject {
        val handle = helper
        if (_state.value !is LinuxDesktopState.Running || handle == null || !handle.isAlive()) {
            throw LinuxDesktopException(
                "Linux desktop is not running.",
                code = "not_running",
            )
        }
        if (trackActivity) touch()
        val id = "r${requestCounter.incrementAndGet()}"
        val deferred = CompletableDeferred<JSONObject>()
        pending[id] = deferred
        val payload = JSONObject(args.toString()).put("id", id)
        try {
            synchronized(writeLock) {
                handle.writeInput(payload.toString())
            }
            val response = withTimeout(timeoutMs) { deferred.await() }
            if (!response.optBoolean("ok", false)) {
                throw LinuxDesktopException(
                    response.optString("error", "Linux desktop action failed"),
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
        snapshot.forEach { it.completeExceptionally(LinuxDesktopException(message)) }
    }

    private fun touch() {
        lastActivityMs = System.currentTimeMillis()
        idleJob?.cancel()
        idleJob = scope.launch {
            delay(IDLE_STOP_MS)
            val idleFor = System.currentTimeMillis() - lastActivityMs
            if (idleFor >= IDLE_STOP_MS && _state.value is LinuxDesktopState.Running) {
                Log.i(TAG, "Stopping idle Linux desktop after 10 minutes.")
                runCatching { stop() }
            }
        }
    }

    private fun statusMap(): Map<String, Any> = buildMap {
        put("installed", isGuiStackInstalled())
        put("running", _state.value is LinuxDesktopState.Running)
        put("state", _state.value::class.simpleName ?: "unknown")
        put("display", DISPLAY)
        put("desktop_environment", "xfce4")
        put("viewport_width", VIEWPORT_WIDTH)
        put("viewport_height", VIEWPORT_HEIGHT)
        put("workspace_exists", hasWorkspace())
        put("disk_usage_mb", getDiskUsageMB())
        put(
            "message",
            when (val current = _state.value) {
                is LinuxDesktopState.NotInstalled ->
                    "Linux Desktop is not installed. Install the XFCE stack in Plugins -> Linux Desktop."
                is LinuxDesktopState.Installing -> current.message
                is LinuxDesktopState.Error -> current.message
                is LinuxDesktopState.Running -> "Linux Desktop is running."
                else -> "Linux Desktop is stopped. Start it to open the virtual desktop."
            },
        )
    }

    private suspend fun ensureLinuxSandboxReady() {
        if (linuxSandboxManager.state.value is SandboxState.Ready) return
        linuxSandboxManager.setup()
        withTimeout(20 * 60 * 1000L) {
            val terminal = linuxSandboxManager.state.first { state ->
                state is SandboxState.Ready || state is SandboxState.Error
            }
            if (terminal is SandboxState.Error) {
                throw LinuxDesktopException("Linux sandbox setup failed: ${terminal.message}")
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
        // Only target the desktop display (:2), the desktop helper, and the
        // desktop Xvfb. Account Sandbox processes run on :1 with their own
        // helper and are deliberately left untouched. The bracketed pkill
        // patterns avoid matching the cleanup command's own argv, and the
        // /proc scan matches the DISPLAY variable instead of process names.
        val displayEnv = "DISPLAY=$DISPLAY"
        val command = buildString {
            append("for p in /proc/[0-9]*; do ")
            append("pid=\${p#/proc/}; ")
            append("if [ \"\$pid\" = \"\$\$\" ] || [ \"\$pid\" = \"\$PPID\" ]; then continue; fi; ")
            append("if tr '\\0' '\\n' < \"\$p/environ\" 2>/dev/null | grep -qx ")
            append(shellSingleQuote(displayEnv))
            append("; then kill \"\$pid\" 2>/dev/null || true; fi; done 2>/dev/null; ")
            append("(command -v pkill >/dev/null 2>&1 && pkill -f '[d]esktop_bridge.js' || true); ")
            append("(command -v pkill >/dev/null 2>&1 && pkill -f '[X]vfb :2' || true); true")
        }
        runCatching {
            linuxSandboxManager.createProotExecutor().execute(command, timeoutSeconds = 15)
        }.onFailure { Log.w(TAG, "Stale desktop cleanup failed: ${it.message}") }
    }

    private fun shellSingleQuote(value: String): String = "'" + value.replace("'", "'\\''") + "'"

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
