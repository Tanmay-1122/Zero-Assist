/* Copyright 2026 Zero-Assist Community. MIT License. */
package com.zeroclaw.android.service.wake

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

internal const val REVIEW_MS = 60_000L

/** The assistant can consume a verified turn, but has no access to standby audio. */
internal interface WakeCommandSource {
    val inbox: WakeInbox
    val commandLevel: StateFlow<Float>
    suspend fun transcribe(id: Long): String?
}

/** A notification carries no audio, text or authority to send a command. */
internal data class WakeTurn(
    val id: Long,
    val recorded: Boolean,
    val needsReview: Boolean,
    val truncated: Boolean = false,
)

/** Single-use, in-memory handoff. Only an unlocked, visible assistant may read a command. */
internal class WakeInbox(
    private val unlocked: () -> Boolean,
    private val clock: () -> Long,
    private val overlayAllowed: () -> Boolean = { true },
) {
    private val hosts = mutableSetOf<Any>()
    private val foreground = MutableStateFlow(false)
    val hasForegroundHost = foreground.asStateFlow()
    private var overlayFocused = false
    private var overlayCandidate: Long? = null
    private var overlayRecording: Long? = null
    private var sequence = 0L
    private var expiresAt = 0L
    private var audio: ShortArray? = null
    private val current = MutableStateFlow<WakeTurn?>(null)
    val turn = current.asStateFlow()

    @Synchronized
    fun setResumed(value: Boolean, owner: Any = this) {
        if (value) hosts.add(owner) else hosts.remove(owner)
        if (foreground.value != hosts.isNotEmpty()) requireReview()
        foreground.value = hosts.isNotEmpty()
        if (clock() >= expiresAt) discard()
    }

    /** An overlay can appear only for a fresh, unlocked wake, never on a later unlock. */
    @Synchronized
    fun canPresentOverlay(id: Long): Boolean =
        overlayCandidate == id && !foreground.value && unlocked() && clock() < expiresAt

    @Synchronized
    fun setOverlayFocused(focused: Boolean) {
        if (overlayFocused && !focused && !foreground.value) requireReview()
        overlayFocused = focused
    }

    @Synchronized
    fun requireReview() {
        overlayCandidate = null
        overlayRecording = null
        current.value = current.value?.copy(needsReview = true)
    }

    @Synchronized
    fun begin(): Long {
        discard()
        expiresAt = clock() + REVIEW_MS
        val open = unlocked()
        sequence++
        if (open && !foreground.value) overlayCandidate = sequence
        current.value = WakeTurn(sequence, recorded = false, needsReview = !foreground.value || !open)
        return sequence
    }

    /** Called once after the chime, before accepting any command audio. A late panel gets review. */
    @Synchronized
    fun startCommand(id: Long) {
        if (current.value?.id != id || current.value?.recorded != false) return
        if (!unlocked()) {
            requireReview()
        } else if (overlayCandidate == id && !foreground.value && overlayVisible()) {
            overlayRecording = id
            current.value = current.value?.copy(needsReview = false)
        }
        overlayCandidate = null
    }

    @Synchronized
    fun record(id: Long, pcm: ShortArray, truncated: Boolean = false) {
        if (clock() >= expiresAt) discard()
        val active = current.value
        if (active == null || active.id != id || active.recorded) {
            pcm.fill(0)
            return
        }
        audio = pcm
        expiresAt = clock() + REVIEW_MS
        current.value = active.copy(
            recorded = true,
            needsReview = truncated || active.needsReview || !continuouslyVisible(id) || !unlocked(),
            truncated = truncated,
        )
    }

    @Synchronized
    fun forTranscription(id: Long): ShortArray? = if (canRead(id)) audio?.copyOf() else null

    @Synchronized
    fun canInteract(): Boolean = (foreground.value || overlayVisible()) && unlocked()

    @Synchronized
    fun consume(id: Long, confirmed: Boolean): Boolean {
        if (!canRead(id)) return false
        if (!confirmed && (current.value?.needsReview != false || !continuouslyVisible(id))) return false
        discard(id)
        return true
    }

    private fun canRead(id: Long): Boolean {
        if (clock() >= expiresAt) discard()
        val active = current.value ?: return false
        if (active.id != id || !active.recorded) return false
        if (canInteract()) return true
        requireReview()
        return false
    }

    private fun overlayVisible() = overlayFocused && overlayAllowed()

    private fun continuouslyVisible(id: Long) = foreground.value || (overlayRecording == id && overlayVisible())

    @Synchronized
    fun discard(id: Long? = null) {
        if (id != null && current.value?.id != id) return
        audio?.fill(0)
        audio = null
        overlayCandidate = null
        overlayRecording = null
        current.value = null
    }
}
