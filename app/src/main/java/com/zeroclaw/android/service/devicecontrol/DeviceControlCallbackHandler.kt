package com.zeroclaw.android.service.devicecontrol

import android.util.Log
import com.zeroclaw.android.service.DaemonServiceBridge
import com.zeroclaw.ffi.DeviceControlHandler
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.json.JSONObject

/**
 * Implements the UniFFI [DeviceControlHandler] callback interface so the
 * Rust daemon can dispatch device_control tool calls directly into Kotlin
 * without an HTTP bridge.
 *
 * Phase 9: Top-level exception containment ensures no recoverable planner
 * error crosses the FFI boundary as an uncaught exception. All exceptions
 * are converted to structured JSON error results.
 *
 * Phase 10: Structured error codes for the outer agent to inspect and
 * make informed retry/fallback decisions.
 */
class DeviceControlCallbackHandler(
    private val context: android.content.Context,
    private val daemonBridge: DaemonServiceBridge,
) : DeviceControlHandler {

    override fun executeDeviceControl(paramsJson: String): String {
        val json = runCatching { JSONObject(paramsJson) }.getOrElse {
            return failJson("Invalid JSON arguments: ${it.message}", DeviceControlResult.ErrorCode.INTERNAL_ERROR)
        }
        val goal = extractGoal(json).ifEmpty {
            return failJson("Missing required field: goal", DeviceControlResult.ErrorCode.INTERNAL_ERROR)
        }
        val maxSteps = json.optInt("max_steps", 30).coerceIn(1, 60)

        val requestId = java.util.UUID.randomUUID().toString().take(8)
        Log.i(TAG, "[$requestId] executeDeviceControl goal='$goal' maxSteps=$maxSteps thread=${Thread.currentThread().name}")

        return try {
            val planner = ModelBackedDeviceControlPlanner(daemonBridge)
            val executor = DeviceControlExecutor(context, planner, maxSteps = maxSteps)

            // Planner latency can exceed the phone's screen timeout. Keep the
            // display awake for the whole session so window roots stay
            // retrievable between steps.
            val wakeLock = DeviceControlScreenWakeLock.acquire(context)
            val result = try {
                runBlocking(Dispatchers.IO) {
                    executor.execute(goal)
                }
            } finally {
                DeviceControlScreenWakeLock.release(wakeLock)
            }

            Log.i(TAG, "[$requestId] executeDeviceControl result=${result::class.simpleName}")

            when (result) {
                is DeviceControlResult.Success -> JSONObject().apply {
                    put("success", true)
                    put("message", result.message)
                    put("steps", result.steps)
                }.toString()

                is DeviceControlResult.Failure -> JSONObject().apply {
                    put("success", false)
                    put("error", result.message)
                    put("steps", result.steps)
                    val code = result.errorCode ?: DeviceControlResult.ErrorCode.INTERNAL_ERROR
                    put("error_code", code.name)
                    put("retryable", result.retryable || code in RETRYABLE_CODES)
                    // Include diagnostics when present on app-launch failures.
                    val diagnostics = extractDiagnostics(result)
                    if (diagnostics != null) {
                        put("diagnostics", diagnostics)
                    }
                }.toString()

                is DeviceControlResult.Cancelled -> JSONObject().apply {
                    put("success", false)
                    put("error", "Cancelled")
                    put("steps", result.steps)
                    put("error_code", DeviceControlResult.ErrorCode.CANCELLED.name)
                    put("retryable", true)
                }.toString()
            }
        } catch (e: CancellationException) {
            Log.w(TAG, "[$requestId] cancelled", e)
            failJson("Device control cancelled", DeviceControlResult.ErrorCode.CANCELLED)
        } catch (e: Exception) {
            Log.e(TAG, "[$requestId] unhandled exception in device_control callback: " +
                "${e::class.simpleName}: ${e.message}\n" +
                "thread=${Thread.currentThread().name}\n" +
                "stackTrace=${e.stackTraceToString().take(2000)}", e)
            failJson(
                "Device control internal error: ${e::class.simpleName}: ${e.message}",
                DeviceControlResult.ErrorCode.INTERNAL_ERROR,
            )
        }
    }

    private fun extractDiagnostics(result: DeviceControlResult.Failure): JSONObject? {
        val errorCode = result.errorCode ?: return null
        if (errorCode != DeviceControlResult.ErrorCode.APP_NOT_FOUND &&
            errorCode != DeviceControlResult.ErrorCode.APP_NOT_LAUNCHABLE &&
            errorCode != DeviceControlResult.ErrorCode.APP_LAUNCH_FAILED &&
            errorCode != DeviceControlResult.ErrorCode.APP_LAUNCH_FOREGROUND_MISMATCH
        ) {
            return null
        }
        return JSONObject().apply {
            put("error_code", errorCode.name)
            put("message", result.message)
            result.cause?.let { cause ->
                put("cause_type", cause::class.simpleName ?: "Throwable")
                put("cause_message", cause.message ?: "")
            }
        }
    }

    private fun extractGoal(json: JSONObject): String =
        GOAL_KEYS
            .asSequence()
            .map { key -> json.optString(key, "").trim() }
            .firstOrNull { it.isNotEmpty() }
            .orEmpty()

    private fun failJson(error: String, errorCode: DeviceControlResult.ErrorCode? = null): String =
        JSONObject().apply {
            put("success", false)
            put("error", error)
            put("steps", 0)
            if (errorCode != null) {
                put("error_code", errorCode.name)
                put("retryable", errorCode in RETRYABLE_CODES)
            }
        }.toString()

    companion object {
        private const val TAG = "DeviceControlCB"
        private val GOAL_KEYS = listOf("goal", "instruction", "command", "task", "request", "query", "text")
        private val RETRYABLE_CODES = setOf(
            DeviceControlResult.ErrorCode.ACCESSIBILITY_DISABLED,
            DeviceControlResult.ErrorCode.ACCESSIBILITY_NOT_CONNECTED,
            DeviceControlResult.ErrorCode.NO_ACTIVE_WINDOW,
            DeviceControlResult.ErrorCode.APP_LAUNCH_FAILED,
            DeviceControlResult.ErrorCode.APP_LAUNCH_FOREGROUND_MISMATCH,
            DeviceControlResult.ErrorCode.PLANNER_FAILED,
        )
    }
}
