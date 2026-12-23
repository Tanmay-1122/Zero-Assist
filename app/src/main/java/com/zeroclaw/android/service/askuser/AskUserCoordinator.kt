/*
 * Copyright 2026 Zero-Assist Community
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 */

package com.zeroclaw.android.service.askuser

import java.util.UUID
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Coordinates interactive `ask_user` questions between the Rust agent tool
 * (which blocks until the question is resolved) and the Compose UI (which
 * renders the question card and reports the user's choice).
 *
 * Only one question can be pending at a time because the native agent session
 * executes one tool at a time. The coordinator is deliberately free of Android
 * dependencies so it can be unit tested on the JVM.
 */
object AskUserCoordinator {
    /** Maximum time the agent waits for a user answer. */
    const val DEFAULT_WAIT_TIMEOUT_MS: Long = 5 * 60 * 1000L

    /** How long an approved account-sandbox confirmation token stays valid. */
    const val ACCOUNT_TOKEN_TTL_MS: Long = 2 * 60 * 1000L

    /** Maximum wait for the account-sandbox confirmation card. */
    const val ACCOUNT_CONFIRM_WAIT_MS: Long = 90 * 1000L

    private const val MAX_QUESTION_CHARS = 500
    private const val MAX_CONFIRMATION_QUESTION_CHARS = 4_500
    private const val MAX_OPTIONS = 6
    private const val MAX_LABEL_CHARS = 120
    private const val MAX_DESCRIPTION_CHARS = 240
    private const val MAX_CUSTOM_ANSWER_CHARS = 2_000

    private data class ActiveQuestion(
        val question: PendingUserQuestion,
        val result: CompletableDeferred<AskUserResult>,
    )

    private val lock = Any()
    private var active: ActiveQuestion? = null
    private var turnCounter = 0L
    private var activeTurnId = 0L
    private var turnCancelled = false
    private val sequence = AtomicLong(0L)

    private val _pending = MutableStateFlow<PendingUserQuestion?>(null)

    /** The question currently waiting for a user answer, if any. */
    val pending: StateFlow<PendingUserQuestion?> = _pending.asStateFlow()

    /** Maximum time [ask] waits before resolving as `timeout`. Overridable in tests. */
    @Volatile
    internal var waitTimeoutMs: Long = DEFAULT_WAIT_TIMEOUT_MS

    /**
     * Marks the start of a model turn that may ask the user questions.
     *
     * @return Opaque turn identifier to pass to [endTurn].
     */
    fun beginTurn(): Long =
        synchronized(lock) {
            turnCounter += 1
            activeTurnId = turnCounter
            turnCancelled = false
            activeTurnId
        }

    /**
     * Marks the end of a model turn, resolving any still-pending question so
     * the blocked native callback cannot outlive its turn.
     */
    fun endTurn(turnId: Long) {
        val toResolve =
            synchronized(lock) {
                if (turnId != activeTurnId) return
                turnCancelled = true
                takeActiveLocked()
            }
        toResolve?.result?.complete(
            AskUserResult.notAnswered(
                reason = AskUserResult.REASON_CANCELLED,
                message = "The agent turn ended before the question was answered.",
            ),
        )
    }

    /**
     * Cancels any pending question and marks the current turn cancelled so a
     * late-arriving `ask_user` call returns immediately instead of blocking.
     */
    fun cancelPending(reason: String = AskUserResult.REASON_CANCELLED) {
        val toResolve =
            synchronized(lock) {
                turnCancelled = true
                takeActiveLocked()
            }
        toResolve?.result?.complete(
            AskUserResult.notAnswered(
                reason = reason,
                message = "The request was cancelled before the user answered.",
            ),
        )
    }

    /** Answers the pending question by choosing one of its suggested options. */
    fun submitOption(
        questionId: String,
        optionIndex: Int,
    ): Boolean {
        val resolved =
            synchronized(lock) {
                val current = active ?: return false
                if (current.question.id != questionId) return false
                val option = current.question.options.getOrNull(optionIndex) ?: return false
                takeActiveLocked()
                current to
                    AskUserResult.answered(
                        answer = option.label,
                        selectedOption = optionIndex,
                        source = AskUserResult.SOURCE_OPTION,
                    )
            } ?: return false
        resolved.first.result.complete(resolved.second)
        return true
    }

    /** Answers the pending question with free-form text typed by the user. */
    fun submitCustom(
        questionId: String,
        text: String,
    ): Boolean {
        val answer = text.trim().take(MAX_CUSTOM_ANSWER_CHARS)
        if (answer.isEmpty()) return false
        val resolved =
            synchronized(lock) {
                val current = active ?: return false
                if (current.question.id != questionId) return false
                takeActiveLocked()
                current to
                    AskUserResult.answered(
                        answer = answer,
                        selectedOption = null,
                        source = AskUserResult.SOURCE_CUSTOM,
                    )
            } ?: return false
        resolved.first.result.complete(resolved.second)
        return true
    }

    /** Skips the pending question so the agent can continue with its best judgment. */
    fun skip(questionId: String): Boolean {
        val resolved =
            synchronized(lock) {
                val current = active ?: return false
                if (current.question.id != questionId) return false
                takeActiveLocked()
                current to
                    AskUserResult.notAnswered(
                        reason = AskUserResult.REASON_SKIPPED,
                        message =
                            "The user skipped the question. Do not call ask_user again in " +
                                "this turn; continue using your best judgment or explain what " +
                                "you need in your reply.",
                    )
            } ?: return false
        resolved.first.result.complete(resolved.second)
        return true
    }

    /**
     * Entry point used by the UniFFI callback. Blocks until the question is
     * answered, skipped, cancelled, times out, or the scope is non-interactive.
     *
     * @param requestJson Normalized tool arguments (`question`, optional `options`).
     * @return JSON string matching the `ask_user` tool result contract.
     */
    @Suppress("ReturnCount")
    suspend fun ask(
        requestJson: String,
        waitTimeoutOverrideMs: Long? = null,
    ): String {
        val effectiveWaitTimeoutMs =
            waitTimeoutOverrideMs?.coerceAtMost(waitTimeoutMs) ?: waitTimeoutMs
        val parsed =
            runCatching { parseRequest(requestJson) }.getOrElse { error ->
                return AskUserResult.notAnswered(
                    reason = AskUserResult.REASON_ERROR,
                    message = "Invalid ask_user request: ${error.message ?: "malformed JSON"}",
                ).toJson()
            }

        val scopeId = AskUserScope.currentScope()
        val surface = AskUserScope.surfaceFor(scopeId)
        if (scopeId == null || surface == null) {
            return AskUserResult.notAnswered(
                reason = AskUserResult.REASON_UNAVAILABLE,
                message =
                    "Interactive questions cannot be shown in this context. Ask the user " +
                        "your question in plain reply text instead.",
            ).toJson()
        }

        val activeQuestion =
            synchronized(lock) {
                if (turnCancelled) {
                    return AskUserResult.notAnswered(
                        reason = AskUserResult.REASON_CANCELLED,
                        message = "The request was cancelled.",
                    ).toJson()
                }
                if (active != null) {
                    return AskUserResult.notAnswered(
                        reason = AskUserResult.REASON_BUSY,
                        message =
                            "Another question is already waiting for the user. Wait for its " +
                                "answer instead of asking again.",
                    ).toJson()
                }
                val now = System.currentTimeMillis()
                val sequenceNumber = sequence.incrementAndGet()
                val question =
                    PendingUserQuestion(
                        id = "ask-$sequenceNumber-${UUID.randomUUID()}",
                        surface = surface,
                        scopeId = scopeId,
                        question = parsed.question,
                        options = parsed.options,
                        askedAtMillis = now,
                        expiresAtMillis = now + effectiveWaitTimeoutMs,
                    )
                ActiveQuestion(
                    question = question,
                    result = CompletableDeferred(),
                ).also {
                    active = it
                    _pending.value = question
                }
            }

        val outcome =
            try {
                withTimeoutOrNull(effectiveWaitTimeoutMs) { activeQuestion.result.await() }
            } catch (@Suppress("TooGenericExceptionCaught") error: Exception) {
                AskUserResult.notAnswered(
                    reason = AskUserResult.REASON_ERROR,
                    message = "Waiting for the user failed: ${error.message ?: "unknown error"}",
                )
            }

        // On timeout or an unexpected wait failure, make sure a dead card is
        // cleared. Answer/skip/cancel paths already clear `active` before
        // completing the deferred, so this is a no-op for them.
        synchronized(lock) {
            if (active === activeQuestion) {
                active = null
                _pending.value = null
            }
        }

        return (
            outcome
                ?: AskUserResult.notAnswered(
                    reason = AskUserResult.REASON_TIMEOUT,
                    message =
                        "The user did not answer in time. Do not call ask_user again for " +
                            "this; continue with a reasonable assumption or ask your " +
                            "question in plain reply text.",
                )
        ).toJson()
    }

    private fun takeActiveLocked(): ActiveQuestion? {
        val current = active ?: return null
        active = null
        _pending.value = null
        return current
    }

    private val confirmationTokens = java.util.concurrent.ConcurrentHashMap<String, Long>()

    /**
     * Shows a confirmation card for an exact account-sandbox action and
     * returns a single-use token only if the user approves.
     *
     * @param recipient Exact recipient/target shown on the card.
     * @param content Exact message/comment/action content shown on the card.
     * @param onIssued Invoked synchronously after the user confirms, before the
     *   token is returned to the caller, so the token can be bound to the
     *   account sandbox manager that requested it.
     * @return Approved token, or an error message when unavailable/skipped.
     */
    fun requestAccountConfirmation(
        recipient: String,
        content: String,
        onIssued: (token: String) -> Unit,
    ): Result<String> {
        val cleanRecipient = recipient.trim().take(300)
        val cleanContent = content.trim().take(4_000)
        if (cleanRecipient.isEmpty() || cleanContent.isEmpty()) {
            return Result.failure(
                IllegalArgumentException("recipient and content are required for confirmation"),
            )
        }
        val request =
            org.json.JSONObject()
                .put("question", "Confirm account sandbox action")
                .put("confirmation_recipient", cleanRecipient)
                .put("confirmation_content", cleanContent)
                .put("question_type", "choice")
                .put(
                    "options",
                    org.json.JSONArray()
                        .put(
                            org.json.JSONObject()
                                .put("label", "Confirm")
                                .put("description", "Send as: $cleanRecipient"),
                        )
                        .put(
                            org.json.JSONObject()
                                .put("label", "Cancel")
                                .put("description", "Do not perform this action"),
                        ),
                )
        // This helper is called from the sandbox bridge / tool path which is
        // synchronous; bridge into the coroutine-based wait without changing
        // the caller contract.
        val responseJson =
            kotlinx.coroutines.runBlocking {
                ask(request.toString(), ACCOUNT_CONFIRM_WAIT_MS)
            }
        val response = runCatching { org.json.JSONObject(responseJson) }.getOrNull()
            ?: return Result.failure(IllegalStateException("Invalid confirmation response"))
        val answered = response.optBoolean("answered", false)
        val answer = response.optString("answer", "")
        val approved =
            answered &&
                (answer.contains("Confirm", ignoreCase = true) || answer.equals("yes", ignoreCase = true))
        if (!approved) {
            val reason = response.optString("reason", "declined")
            val message = response.optString("message", "").ifBlank { "User did not confirm the action." }
            return Result.failure(IllegalStateException("Confirmation not granted ($reason): $message"))
        }
        val token = "acct-confirm-${UUID.randomUUID()}"
        confirmationTokens[token] = System.currentTimeMillis() + ACCOUNT_TOKEN_TTL_MS
        runCatching { onIssued(token) }
            .onFailure {
                confirmationTokens.remove(token)
                return Result.failure(it)
            }
        return Result.success(token)
    }

    /**
     * Consumes an account-sandbox confirmation token. Tokens are single-use and
     * expire after [ACCOUNT_TOKEN_TTL_MS].
     */
    fun consumeAccountConfirmation(token: String): Boolean {
        if (token.isBlank()) return false
        val expiresAt = confirmationTokens.remove(token) ?: return false
        return expiresAt >= System.currentTimeMillis()
    }

    /** Clears confirmation tokens; intended for tests. */
    internal fun clearAccountConfirmationsForTest() {
        confirmationTokens.clear()
    }

    private data class ParsedRequest(
        val question: String,
        val options: List<UserQuestionOption>,
    )

    private fun parseRequest(requestJson: String): ParsedRequest {
        val json = org.json.JSONObject(requestJson)
        val question =
            json.optString("question").trim().take(MAX_QUESTION_CHARS).ifEmpty {
                throw IllegalArgumentException("missing question")
            }
        val options = mutableListOf<UserQuestionOption>()
        val rawOptions = json.optJSONArray("options")
        if (rawOptions != null) {
            for (index in 0 until rawOptions.length()) {
                if (options.size >= MAX_OPTIONS) break
                val item = rawOptions.opt(index)
                val label: String
                val description: String?
                when (item) {
                    is String -> {
                        label = item
                        description = null
                    }
                    is org.json.JSONObject -> {
                        label = item.optString("label")
                        description = item.optString("description").takeIf { it.isNotBlank() }
                    }
                    else -> continue
                }
                val cleanLabel = label.trim().take(MAX_LABEL_CHARS)
                if (cleanLabel.isEmpty()) continue
                options +=
                    UserQuestionOption(
                        label = cleanLabel,
                        description = description?.trim()?.take(MAX_DESCRIPTION_CHARS),
                    )
            }
        }
        val confirmationRecipient = json.optString("confirmation_recipient", "").trim()
        val confirmationContent = json.optString("confirmation_content", "").trim()
        if (confirmationRecipient.isNotEmpty() && confirmationContent.isNotEmpty()) {
            val questionText =
                "Confirm account action\n\nRecipient: $confirmationRecipient\n\n" +
                    "Content:\n$confirmationContent"
            return ParsedRequest(
                question = questionText.take(MAX_CONFIRMATION_QUESTION_CHARS),
                options = options,
            )
        }
        return ParsedRequest(question = question, options = options)
    }

    /** Clears all coordinator state; intended for unit tests. */
    @Synchronized
    internal fun resetForTest() {
        active = null
        _pending.value = null
        turnCounter = 0L
        activeTurnId = 0L
        turnCancelled = false
        sequence.set(0L)
        waitTimeoutMs = DEFAULT_WAIT_TIMEOUT_MS
        confirmationTokens.clear()
        AskUserScope.resetForTest()
    }
}

/** Outcome of an `ask_user` call, serialized to JSON for the Rust tool. */
internal sealed interface AskUserResult {
    data class Answered(
        val answer: String,
        val selectedOption: Int?,
        val source: String,
    ) : AskUserResult

    data class NotAnswered(
        val reason: String,
        val message: String,
    ) : AskUserResult

    fun toJson(): String {
        val json = org.json.JSONObject()
        when (this) {
            is Answered -> {
                json.put("answered", true)
                json.put("answer", answer)
                if (selectedOption != null) {
                    json.put("selected_option", selectedOption)
                } else {
                    json.put("selected_option", org.json.JSONObject.NULL)
                }
                json.put("source", source)
            }
            is NotAnswered -> {
                json.put("answered", false)
                json.put("reason", reason)
                json.put("message", message)
            }
        }
        return json.toString()
    }

    companion object {
        const val SOURCE_OPTION = "option"
        const val SOURCE_CUSTOM = "custom"
        const val REASON_SKIPPED = "skipped"
        const val REASON_CANCELLED = "cancelled"
        const val REASON_TIMEOUT = "timeout"
        const val REASON_UNAVAILABLE = "unavailable"
        const val REASON_BUSY = "busy"
        const val REASON_ERROR = "error"

        fun answered(
            answer: String,
            selectedOption: Int?,
            source: String,
        ): AskUserResult = Answered(answer, selectedOption, source)

        fun notAnswered(
            reason: String,
            message: String,
        ): AskUserResult = NotAnswered(reason, message)
    }
}
