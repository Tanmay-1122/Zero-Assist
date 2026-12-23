package com.zeroclaw.android.service.devicecontrol

import android.util.Log
import com.zeroclaw.android.model.ServiceState
import com.zeroclaw.android.service.DaemonServiceBridge
import java.util.Locale
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull

/** Planner that calls the daemon's LLM for each device-control step. */
class ModelBackedDeviceControlPlanner(
    private val daemonBridge: DaemonServiceBridge,
    private val json: Json = PlannerJson.decisionJson,
    private val maxRetries: Int = 3,
) : DeviceControlPlanner {

    override suspend fun nextAction(request: PlannerRequest): PlannerDecision {
        val state = daemonBridge.serviceState.value
        if (state != ServiceState.RUNNING) {
            return abort(
                "Zero-Assist daemon is ${state.name.lowercase(Locale.US)}; device-control planning is unavailable.",
            )
        }

        val userPrompt = DeviceControlPrompt.buildUserPrompt(request)
        Log.d(
            TAG,
            "[${request.requestId}] step=${request.step} system_len=${DeviceControlPrompt.SYSTEM_PROMPT.length} prompt_len=${userPrompt.length}",
        )

        var lastError: String? = null
        var correctiveContext: String? = null
        var lastAttemptWasParseFailure = false

        repeat(maxRetries) { attempt ->
            // Exponential backoff only on parse failure (the model is still
            // generating; a short pause gives it a fresh chance). Timeout
            // failures retry immediately — the native call already enforced
            // its own timeout and freed the calling thread.
            if (attempt > 0 && lastAttemptWasParseFailure) {
                delay(RETRY_BACKOFF_BASE_MS shl (attempt - 1))
            }

            val promptToSend = if (correctiveContext != null) {
                userPrompt + "\n\nPREVIOUS RESPONSE WAS INVALID:\n$correctiveContext\n\n" +
                    "You MUST respond with ONLY a valid JSON object using one of these action types:\n" +
                    "${SUPPORTED_ACTIONS_DOCUMENTATION}\n\n" +
                    "Respond with ONLY the JSON object. No markdown fences, no explanation."
            } else {
                userPrompt
            }

            val timeoutMs = if (attempt == 0) FIRST_ATTEMPT_TIMEOUT_MS else RETRY_TIMEOUT_MS
            val rawResponse =
                try {
                    // Pass the timeout into the native call so a hung provider
                    // cannot pin an IO thread past the planner deadline. The
                    // outer withTimeoutOrNull bounds callers even if the FFI
                    // layer or a test double ignores the native timeout.
                    withTimeoutOrNull(timeoutMs) {
                        daemonBridge.sendPlannerCompletion(
                            systemPrompt = DeviceControlPrompt.SYSTEM_PROMPT,
                            prompt = promptToSend,
                            timeoutMs = timeoutMs,
                        )
                    } ?: run {
                        lastError = "LLM planner call timed out after ${timeoutMs / 1_000}s"
                        lastAttemptWasParseFailure = false
                        Log.w(TAG, "[${request.requestId}] LLM call timed out after ${timeoutMs / 1_000}s (attempt ${attempt + 1}/$maxRetries)")
                        return@repeat
                    }
                } catch (e: kotlin.coroutines.cancellation.CancellationException) {
                    throw e
                } catch (e: Exception) {
                    val detail = e.message.orEmpty()
                    lastError = if (detail.contains("timed out", ignoreCase = true)) {
                        "LLM planner call timed out after ${timeoutMs / 1_000}s"
                    } else {
                        "LLM planner call failed: $detail"
                    }
                    lastAttemptWasParseFailure = false
                    Log.w(TAG, "[${request.requestId}] LLM call failed (attempt ${attempt + 1}/$maxRetries): ${e.message}")
                    return@repeat
                }

            Log.d(TAG, "[${request.requestId}] raw response: ${rawResponse.take(500)}")

            val parsed = parseDecisionResponse(rawResponse)
            if (parsed != null) {
                Log.d(TAG, "[${request.requestId}] parsed action=${parsed.action::class.simpleName} complete=${parsed.isComplete} followUps=${parsed.followUpActions.size}")
                return parsed
            }

            lastError = "Failed to parse LLM response: ${rawResponse.take(120)}"
            lastAttemptWasParseFailure = true
            correctiveContext = "Invalid raw response:\n${rawResponse.take(220)}"
            Log.w(TAG, "[${request.requestId}] Failed to parse LLM response (attempt ${attempt + 1}/$maxRetries)")
        }

        return PlannerDecision(
            action = DeviceAction.Failed("Planner failed after $maxRetries attempts: ${lastError ?: "unknown error"}"),
            isComplete = true,
        )
    }

    @Serializable
    data class PlannerResponse(
        val action: JsonObject? = null,
        val reasoning: String = "",
        val is_complete: Boolean = false,
        val follow_up_actions: List<JsonElement>? = null,
    )

    /**
     * Parses a raw model response into a [PlannerDecision]. Exposed for tests
     * and diagnostics; returns null when the response is not a valid action.
     */
    internal fun parseDecisionResponse(raw: String): PlannerDecision? {
        val jsonText = extractJsonObject(raw) ?: run {
            Log.w(TAG, "No JSON object found in LLM response")
            return null
        }
        return try {
            val parsed = json.decodeFromString<PlannerResponse>(jsonText)
            val actionObject = parsed.action
            if (actionObject == null || actionObject.isEmpty()) {
                Log.w(TAG, "Response JSON is missing the 'action' object")
                return null
            }

            val actionType = actionObject.stringField("type") ?: run {
                Log.w(TAG, "Action object missing 'type' field: $actionObject")
                return null
            }
            val action = mapAction(actionType, actionObject)
                ?: return null.also { Log.w(TAG, "Unknown or incomplete action type: $actionType ($actionObject)") }

            val followUps = parsed.follow_up_actions.orEmpty().mapNotNull { fuElement ->
                val fuJson = fuElement as? JsonObject ?: return@mapNotNull null
                val fuType = fuJson.stringField("type") ?: return@mapNotNull null
                // open_app is never valid as a follow-up: launching an app
                // resets the UI tree and must be re-planned from a fresh
                // snapshot rather than batched blindly.
                if (fuType.trim().lowercase(Locale.US) == "open_app") return@mapNotNull null
                mapAction(fuType, fuJson)
            }.take(MAX_FOLLOW_UP_ACTIONS)

            PlannerDecision(
                action = action,
                reasoning = parsed.reasoning,
                isComplete = parsed.is_complete || action is DeviceAction.Done || action is DeviceAction.Failed,
                followUpActions = followUps,
            )
        } catch (e: Exception) {
            Log.w(TAG, "Failed to parse planner JSON: ${e.message}")
            null
        }
    }

    private fun extractJsonObject(raw: String): String? {
        var trimmed = raw.trim()
        if (trimmed.isEmpty()) return null

        // Strip markdown code fences if present.
        if (trimmed.startsWith("```")) {
            val newline = trimmed.indexOf('\n')
            if (newline != -1) {
                trimmed = trimmed.substring(newline + 1)
            } else {
                trimmed = trimmed.removePrefix("```json").removePrefix("```")
            }
            val closingFence = trimmed.lastIndexOf("```")
            if (closingFence != -1) {
                trimmed = trimmed.substring(0, closingFence)
            }
            trimmed = trimmed.trim()
        }

        val start = trimmed.indexOf('{')
        if (start == -1) return null

        var depth = 0
        var inString = false
        var isEscaped = false
        var end = -1

        for (i in start until trimmed.length) {
            val char = trimmed[i]
            if (isEscaped) {
                isEscaped = false
                continue
            }
            if (char == '\\') {
                isEscaped = true
                continue
            }
            if (char == '"') {
                inString = !inString
                continue
            }
            if (!inString) {
                if (char == '{') {
                    depth++
                } else if (char == '}') {
                    depth--
                    if (depth == 0) {
                        end = i
                        break
                    }
                }
            }
        }

        if (end != -1) {
            return trimmed.substring(start, end + 1)
        }
        return null
    }

    private fun JsonObject.stringField(key: String): String? {
        val element = this[key] as? JsonPrimitive ?: return null
        if (element.isString && element.content.isBlank()) return null
        if (!element.isString && element.content == "null") return null
        return element.content.takeIf { it.isNotBlank() }
    }

    private fun JsonObject.floatField(key: String): Float? {
        val element = this[key] as? JsonPrimitive ?: return null
        // Reject non-numeric strings explicitly; JsonPrimitive.doubleOrNull
        // handles both JSON numbers and numeric strings.
        return element.doubleOrNull?.toFloat()
    }

    private fun JsonObject.intField(key: String): Int? {
        val element = this[key] as? JsonPrimitive ?: return null
        return element.intOrNull ?: element.doubleOrNull?.toInt()
    }

    private fun JsonObject.longField(key: String): Long? {
        val element = this[key] as? JsonPrimitive ?: return null
        return element.longOrNull ?: element.doubleOrNull?.toLong()
    }

    internal fun mapAction(type: String, action: JsonObject): DeviceAction? = when (type.trim().lowercase(Locale.US)) {
        "click_text" -> action.stringField("text")?.let { DeviceAction.ClickText(it) }
        "click_index" -> action.intField("index")?.let { DeviceAction.ClickIndex(it) }
        "click_at" -> {
            val x = action.floatField("x")
            val y = action.floatField("y")
            if (x != null && y != null) DeviceAction.ClickAt(x, y) else null
        }
        "type_text" -> action.stringField("text")?.let {
            DeviceAction.TypeText(it, action.stringField("field_hint"))
        }
        "press_enter", "enter" -> DeviceAction.PressEnter
        "scroll" -> when (action.stringField("direction")?.uppercase(Locale.US)) {
            "UP" -> DeviceAction.Scroll(DeviceAction.Direction.UP)
            "DOWN" -> DeviceAction.Scroll(DeviceAction.Direction.DOWN)
            else -> {
                Log.w(TAG, "scroll action missing/invalid direction, defaulting to DOWN")
                DeviceAction.Scroll(DeviceAction.Direction.DOWN)
            }
        }
        "swipe" -> {
            val sx = action.floatField("startX")
            val sy = action.floatField("startY")
            val ex = action.floatField("endX")
            val ey = action.floatField("endY")
            if (sx != null && sy != null && ex != null && ey != null) {
                DeviceAction.Swipe(
                    sx,
                    sy,
                    ex,
                    ey,
                    action.longField("durationMs")?.coerceIn(50L, 5_000L) ?: 350L,
                )
            } else {
                null
            }
        }
        "back", "press_back" -> DeviceAction.Back
        "home", "press_home" -> DeviceAction.Home
        "recents", "press_recents" -> DeviceAction.Recents
        "notifications", "open_notifications" -> DeviceAction.Notifications
        "open_app" -> {
            val name = action.stringField("app_name") ?: "unknown"
            val pkg = action.stringField("package_name")
            DeviceAction.OpenApp(name, pkg)
        }
        "wait" -> DeviceAction.Wait(action.longField("millis")?.coerceIn(100L, 10_000L) ?: 1_000L)
        "share_file" -> action.stringField("uri")?.let {
            DeviceAction.ShareFile(
                it,
                action.stringField("mime_type"),
                action.stringField("target_package"),
            )
        }
        "done" -> DeviceAction.Done(action.stringField("message") ?: "Done")
        else -> null
    }

    private fun abort(reason: String): PlannerDecision =
        PlannerDecision(action = DeviceAction.Failed(reason), isComplete = true)

    companion object {
        private const val TAG = "ModelDevicePlanner"

        /**
         * First-attempt LLM timeout passed to the native call. Live provider
         * latency commonly reaches 8–21s for the full system + screen prompt,
         * so the timeout must comfortably cover that tail instead of aborting
         * healthy calls and starving the action loop.
         */
        const val FIRST_ATTEMPT_TIMEOUT_MS = 30_000L

        /**
         * Retry timeout. Retries are corrective re-asks or timeout retries and
         * can hit the same provider latency; they must never be cut shorter
         * than the first attempt.
         */
        const val RETRY_TIMEOUT_MS = 30_000L

        /** Base delay for parse-failure backoff; doubled per retry attempt. */
        private const val RETRY_BACKOFF_BASE_MS = 200L

        const val SUPPORTED_ACTION_TYPES =
            "click_text, click_index, click_at, type_text, press_enter, " +
                "scroll, swipe, back, home, recents, notifications, open_app, wait, share_file, done"

        const val SUPPORTED_ACTIONS_DOCUMENTATION = """
  click_text: {"type":"click_text","text":"<visible label>"}
  click_index: {"type":"click_index","index":<0-based integer>}
  click_at: {"type":"click_at","x":<float>,"y":<float>}
  type_text: {"type":"type_text","text":"<text>","field_hint":"<optional>"}
  press_enter: {"type":"press_enter"}
  scroll: {"type":"scroll","direction":"UP"|"DOWN"}
  swipe: {"type":"swipe","startX":<f>,"startY":<f>,"endX":<f>,"endY":<f>,"durationMs":<optional long>}
  back: {"type":"back"}
  home: {"type":"home"}
  recents: {"type":"recents"}
  notifications: {"type":"notifications"}
  open_app: {"type":"open_app","app_name":"<name>","package_name":"<optional>"}
  wait: {"type":"wait","millis":<long>}
  share_file: {"type":"share_file","uri":"content://...","mime_type":"<optional>","target_package":"<optional>"}
  done: {"type":"done","message":"<what was achieved>"}
"""

        /** Maximum follow-ups accepted per planner response (matches executor). */
        const val MAX_FOLLOW_UP_ACTIONS = 4
    }

    object PlannerJson {
        val decisionJson = Json {
            ignoreUnknownKeys = true
            coerceInputValues = true
            isLenient = true
        }
    }
}
