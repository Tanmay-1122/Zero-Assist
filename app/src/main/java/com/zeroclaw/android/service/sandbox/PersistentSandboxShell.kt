/*
 * Copyright 2026 Zero-Assist Community
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 */

package com.zeroclaw.android.service.sandbox

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.util.concurrent.atomic.AtomicReference
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

private const val MAX_OUTPUT_LENGTH = 15_000

// Sentinel uses ASCII Record Separator (0x1e) and Unit Separator (0x1f),
// emitted to stderr so user redirects of stdout don't swallow it.
private const val RS = "\u001e"
private const val US = "\u001f"

// Marker emitted once at shell startup so we know bash's pid before any user
// command has finished.
private const val PID_PROBE_PREFIX = "${RS}ZEROBASHPID$US"

/**
 * Maintains a long-lived bash session inside the proot sandbox.
 *
 * Commands are serialized through an internal mutex. State (cwd, exports,
 * in-shell variables) persists between calls exactly like a real terminal.
 */
class PersistentSandboxShell(
    private val executor: ProotExecutor,
    private val tmpPath: String,
) {
    private val mutex = Mutex()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    @Volatile private var handle: ProotHandle? = null

    @Volatile private var bashPid: Int? = null
    @Volatile private var lastCwd: String = "/root"
    private var watchdog: Job? = null
    private val currentSink = AtomicReference<CommandSink?>(null)

    private class CommandSink(
        val nonce: String,
        val stdoutBuf: StringBuilder = StringBuilder(),
        val stderrBuf: StringBuilder = StringBuilder(),
        val onStdout: ((String) -> Unit)? = null,
        val onStderr: ((String) -> Unit)? = null,
        val done: CompletableDeferred<Result> = CompletableDeferred(),
    )

    data class Result(
        val exitCode: Int,
        val cwd: String,
        val bashPid: Int,
        val shellDied: Boolean = false,
    )

    /**
     * Run a single command in the persistent shell. Suspends until the
     * sentinel is observed, the timeout fires, or the shell dies.
     * Concurrent calls are serialized by an internal mutex.
     *
     * [timeoutSeconds] is the total budget for both waiting for the shell to
     * become free and running the command. If the shell is still busy with a
     * previous command when the budget runs out, a busy result is returned
     * instead of queueing until the HTTP client times out.
     */
    suspend fun run(
        command: String,
        timeoutSeconds: Long,
        onStdout: ((String) -> Unit)? = null,
        onStderr: ((String) -> Unit)? = null,
    ): Map<String, Any> {
        val budgetMs = timeoutSeconds.coerceAtLeast(1L) * 1000L
        val startedAtMs = System.nanoTime() / 1_000_000L
        val locked = withTimeoutOrNull(budgetMs.milliseconds) {
            mutex.lock()
            true
        } ?: false
        if (!locked) {
            return busyMap(timeoutSeconds)
        }
        try {
            ensureShell()
            // Wait for PID probe — if it doesn't arrive, shell is broken; retry once.
            if (bashPid == null) {
                withTimeoutOrNull(2.seconds) { while (bashPid == null && handle != null) delay(50.milliseconds) }
                if (bashPid == null) {
                    reset()
                    ensureShell()
                    withTimeoutOrNull(2.seconds) { while (bashPid == null && handle != null) delay(50.milliseconds) }
                }
            }
            val remainingMs = budgetMs - (System.nanoTime() / 1_000_000L - startedAtMs)
            if (remainingMs <= 0L) {
                return busyMap(timeoutSeconds)
            }
            val nonce = randomNonce()
            val sink = CommandSink(nonce = nonce, onStdout = onStdout, onStderr = onStderr)
            currentSink.set(sink)

            val cmdFile = File(tmpPath, ".zero_cmd_$nonce")
            try {
                cmdFile.writeText(command)
            } catch (e: Exception) {
                currentSink.set(null)
                return errorMap(stderr = "Failed to stage command: ${e.message}")
            }

            // Source the user command (preserves cwd/env), capture exit, emit sentinel.
            val line = ". /tmp/.zero_cmd_$nonce; __zero_st=\$?; rm -f /tmp/.zero_cmd_$nonce; " +
                "printf '\\n\\036%s\\037%d\\037%d\\037%s\\036\\n' '$nonce' \"\$__zero_st\" \"\$\$\" \"\$PWD\" >&2"
            handle?.writeInput(line)

            val result = withTimeoutOrNull(remainingMs.milliseconds) { sink.done.await() }
            if (result == null) {
                cancelForeground()
                val recovered = withTimeoutOrNull(2.seconds) { sink.done.await() }
                currentSink.set(null)
                if (recovered == null) {
                    reset()
                    return timeoutMap(sink, stderr = "Command timed out and shell was reset")
                }
                return buildResult(sink, recovered, timedOut = true)
            }
            currentSink.set(null)
            if (result.shellDied) {
                return buildResult(sink, result, shellDied = true)
            }
            bashPid = result.bashPid
            return buildResult(sink, result)
        } finally {
            mutex.unlock()
        }
    }

    /**
     * Forward a stdin line to the running command (interactive input).
     */
    fun writeInput(line: String) {
        handle?.writeInput(line)
    }

    /**
     * Best-effort interrupt of the foreground command without killing the
     * shell itself. Signals bash's children; falls back to a full shell reset.
     */
    fun cancelForeground() {
        val pid = bashPid
        if (pid == null) {
            reset()
            return
        }
        scope.launch {
            for (signal in listOf("INT", "TERM", "KILL")) {
                sendSignalToChildren(pid, signal)
                delay(500.milliseconds)
                val done = currentSink.get()?.done?.isCompleted
                if (done == null || done == true) return@launch
            }
            reset()
        }
    }

    /** Tear down the shell. Next [run] will lazily restart it. */
    fun reset() {
        watchdog?.cancel()
        watchdog = null
        handle?.cancel()
        handle = null
        bashPid = null
        currentSink.getAndSet(null)?.done?.complete(
            Result(exitCode = -1, cwd = "/root", bashPid = 0, shellDied = true),
        )
    }

    private fun ensureShell() {
        if (handle != null) return
        val h = executor.executeStreaming(
            command = "exec bash --noprofile --norc",
            onStdout = { line -> dispatchStdout(line) },
            onStderr = { line -> dispatchStderr(line) },
        )
        handle = h
        h.writeInput("printf '\\n\\036ZEROBASHPID\\037%d\\036\\n' \"\$\$\" >&2")
        watchdog = scope.launch {
            h.awaitExit()
            currentSink.getAndSet(null)?.done?.complete(
                Result(exitCode = -1, cwd = "/root", bashPid = bashPid ?: 0, shellDied = true),
            )
            handle = null
            bashPid = null
        }
    }

    private fun dispatchStdout(line: String) {
        val sink = currentSink.get() ?: return
        appendBounded(sink.stdoutBuf, line)
        sink.onStdout?.invoke(line)
    }

    private fun dispatchStderr(line: String) {
        if (line.isEmpty()) return
        // Startup pid probe — handled regardless of whether a sink is active.
        if (line.startsWith(PID_PROBE_PREFIX) && line.endsWith(RS)) {
            val pidText = line.substring(PID_PROBE_PREFIX.length, line.length - 1)
            pidText.toIntOrNull()?.let { bashPid = it }
            return
        }
        val sink = currentSink.get() ?: return
        // Sentinel format: \x1e<nonce>\x1f<exit>\x1f<pid>\x1f<pwd>\x1e
        if (line.length >= 2 && line.startsWith(RS) && line.endsWith(RS)) {
            val payload = line.substring(1, line.length - 1)
            val parts = payload.split(US)
            if (parts.size == 4 && parts[0] == sink.nonce) {
                val exit = parts[1].toIntOrNull() ?: -1
                val pid = parts[2].toIntOrNull() ?: 0
                val cwd = parts[3]
                sink.done.complete(Result(exitCode = exit, cwd = cwd, bashPid = pid))
                return
            }
        }
        appendBounded(sink.stderrBuf, line)
        sink.onStderr?.invoke(line)
    }

    private fun sendSignalToChildren(parentPid: Int, signal: String) {
        runCatching {
            executor.execute(
                command = "kids=\$(pgrep -P $parentPid); [ -n \"\$kids\" ] && kill -$signal \$kids",
                timeoutSeconds = 5,
            )
        }
    }

    private fun buildResult(
        sink: CommandSink,
        result: Result,
        timedOut: Boolean = false,
        shellDied: Boolean = false,
    ): Map<String, Any> {
        if (result.cwd.isNotEmpty()) lastCwd = result.cwd
        val stderr = if (shellDied || result.shellDied) {
            val tail = sink.stderrBuf.toString()
            if (tail.isEmpty()) "Shell session ended" else "$tail\nShell session ended"
        } else {
            sink.stderrBuf.toString()
        }
        return mapOf(
            "success" to (!timedOut && !shellDied && !result.shellDied && result.exitCode == 0),
            "stdout" to sink.stdoutBuf.toString().take(MAX_OUTPUT_LENGTH),
            "stderr" to stderr.take(MAX_OUTPUT_LENGTH),
            "exit_code" to if (timedOut) -1 else result.exitCode,
            "timed_out" to timedOut,
            "cwd" to result.cwd,
            "shell_died" to (shellDied || result.shellDied),
        )
    }

    private fun timeoutMap(sink: CommandSink, stderr: String): Map<String, Any> = mapOf(
        "success" to false,
        "stdout" to sink.stdoutBuf.toString().take(MAX_OUTPUT_LENGTH),
        "stderr" to (sink.stderrBuf.toString() + "\n" + stderr).take(MAX_OUTPUT_LENGTH),
        "exit_code" to -1,
        "timed_out" to true,
        "cwd" to "/root",
        "shell_died" to true,
    )

    private fun busyMap(timeoutSeconds: Long): Map<String, Any> = mapOf(
        "success" to false,
        "stdout" to "",
        "stderr" to "Sandbox shell is busy running another command; waited ${timeoutSeconds}s " +
            "without starting. The command was NOT run. Retry when the previous command " +
            "completes, or use background=true for long-running work.",
        "exit_code" to -1,
        "timed_out" to false,
        "cwd" to lastCwd,
        "shell_died" to false,
        "busy" to true,
    )

    private fun errorMap(stderr: String): Map<String, Any> = mapOf(
        "success" to false,
        "stdout" to "",
        "stderr" to stderr,
        "exit_code" to -1,
        "timed_out" to false,
        "cwd" to "/root",
        "shell_died" to false,
    )
}

private fun appendBounded(buf: StringBuilder, line: String) {
    if (buf.length >= MAX_OUTPUT_LENGTH) return
    if (buf.isNotEmpty()) buf.append('\n')
    buf.append(line)
}

private fun randomNonce(): String = (0 until 16).map { "0123456789abcdef".random() }.joinToString("")
