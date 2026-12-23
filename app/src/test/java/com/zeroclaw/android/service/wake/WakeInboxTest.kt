/* Copyright 2026 Zero-Assist Community. MIT License. */
package com.zeroclaw.android.service.wake

import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class WakeInboxTest {
    private var unlocked = true
    private var now = 100L
    private val inbox = WakeInbox({ unlocked }, { now })

    @Test
    fun `revocation during transcription blocks even before Android sends a visibility change`() {
        var allowed = true
        val panel = WakeInbox({ true }, { now }, { allowed })
        val id = panel.begin()
        panel.setOverlayFocused(true)
        panel.startCommand(id)
        panel.record(id, shortArrayOf(42))
        assertArrayEquals(shortArrayOf(42), panel.forTranscription(id))
        allowed = false
        assertFalse(panel.consume(id, confirmed = false))
        assertFalse(panel.consume(id, confirmed = true))
        assertNull(panel.forTranscription(id))
        panel.setResumed(true)
        assertFalse(panel.consume(id, confirmed = false))
        assertTrue(panel.consume(id, confirmed = true))
    }

    @Test
    fun `a focused panel before the end of the cue permits one unlocked hands-free turn`() {
        val id = inbox.begin()
        assertTrue(inbox.canPresentOverlay(id))
        inbox.setOverlayFocused(true)
        inbox.startCommand(id)
        inbox.record(id, shortArrayOf(7))
        assertFalse(inbox.hasForegroundHost.value)
        assertArrayEquals(shortArrayOf(7), inbox.forTranscription(id))
        assertTrue(inbox.consume(id, confirmed = false))
        assertFalse(inbox.consume(id, confirmed = true))
    }

    @Test
    fun `an overlay that appears after capture starts can only show review`() {
        val id = inbox.begin()
        inbox.startCommand(id)
        inbox.setOverlayFocused(true)
        inbox.startCommand(id)
        inbox.record(id, shortArrayOf(7))
        assertFalse(inbox.consume(id, confirmed = false))
        assertTrue(inbox.consume(id, confirmed = true))
    }

    @Test
    fun `a hidden panel loses access and returning cannot silently submit`() {
        val id = inbox.begin()
        inbox.setOverlayFocused(true)
        inbox.startCommand(id)
        inbox.record(id, shortArrayOf(7))
        inbox.setOverlayFocused(false)
        assertNull(inbox.forTranscription(id))
        assertFalse(inbox.consume(id, confirmed = true))
        inbox.setOverlayFocused(true)
        assertFalse(inbox.consume(id, confirmed = false))
        assertTrue(inbox.consume(id, confirmed = true))
    }

    @Test
    fun `locked wake and screen off during the cue never qualify for hands-free submission`() {
        unlocked = false
        var id = inbox.begin()
        unlocked = true
        assertFalse(inbox.canPresentOverlay(id))
        inbox.setOverlayFocused(true)
        inbox.startCommand(id)
        inbox.record(id, shortArrayOf(7))
        assertFalse(inbox.consume(id, confirmed = false))
        id = inbox.begin()
        inbox.requireReview()
        inbox.startCommand(id)
        inbox.record(id, shortArrayOf(7))
        assertFalse(inbox.consume(id, confirmed = false))
    }

    @Test
    fun `transfer from overlay to activity requires review and tracks overlapping activity lifetimes`() {
        val id = inbox.begin()
        inbox.setOverlayFocused(true)
        inbox.startCommand(id)
        inbox.record(id, shortArrayOf(7))
        inbox.setResumed(true, "main")
        inbox.setOverlayFocused(false)
        inbox.setResumed(true, "assist")
        inbox.setResumed(false, "main")
        assertTrue(inbox.hasForegroundHost.value)
        assertFalse(inbox.consume(id, confirmed = false))
        assertTrue(inbox.consume(id, confirmed = true))
        inbox.setResumed(false, "assist")
        assertFalse(inbox.hasForegroundHost.value)
    }

    @Test
    fun `resumed unlocked turn submits once and clears PCM`() {
        inbox.setResumed(true)
        val id = inbox.begin()
        val pcm = shortArrayOf(1, 2, 3)
        assertFalse(inbox.consume(id, confirmed = true))
        inbox.record(id, pcm)
        assertArrayEquals(pcm, inbox.forTranscription(id))
        assertTrue(inbox.consume(id, confirmed = false))
        assertArrayEquals(ShortArray(3), pcm)
        assertFalse(inbox.consume(id, confirmed = true))
    }

    @Test
    fun `an incomplete foreground command must be reviewed before sending`() {
        inbox.setResumed(true)
        val id = inbox.begin()
        inbox.record(id, shortArrayOf(123), truncated = true)
        assertTrue(inbox.turn.value!!.truncated)
        assertFalse(inbox.consume(id, confirmed = false))
        assertTrue(inbox.consume(id, confirmed = true))
    }

    @Test
    fun `background cannot read or submit and resuming still needs confirmation`() {
        val id = inbox.begin()
        inbox.record(id, shortArrayOf(1))
        assertNull(inbox.forTranscription(id))
        assertFalse(inbox.consume(id, confirmed = true))
        inbox.setResumed(true)
        assertFalse(inbox.consume(id, confirmed = false))
        assertTrue(inbox.consume(id, confirmed = true))
    }

    @Test
    fun `lock during capture cannot be bypassed by notification or late transcription`() {
        inbox.setResumed(true)
        val id = inbox.begin()
        unlocked = false
        inbox.record(id, shortArrayOf(42))
        assertNull(inbox.forTranscription(id))
        assertFalse(inbox.consume(id, confirmed = true))
        unlocked = true
        assertFalse(inbox.consume(id, confirmed = false))
        assertTrue(inbox.consume(id, confirmed = true))
    }

    @Test
    fun `locking after recording revokes automatic submission even without lifecycle callback`() {
        inbox.setResumed(true)
        val id = inbox.begin()
        inbox.record(id, shortArrayOf(123))
        unlocked = false
        assertNull(inbox.forTranscription(id))
        unlocked = true
        assertFalse(inbox.consume(id, confirmed = false))
        assertTrue(inbox.consume(id, confirmed = true))
    }

    @Test
    fun `an expired recording cannot be revived by a delayed callback`() {
        inbox.setResumed(true)
        val id = inbox.begin()
        val pcm = shortArrayOf(42)
        now += REVIEW_MS
        inbox.record(id, pcm)
        assertArrayEquals(shortArrayOf(0), pcm)
        assertNull(inbox.turn.value)
    }

    @Test
    fun `leaving the activity permanently revokes auto submit for that turn`() {
        inbox.setResumed(true)
        val id = inbox.begin()
        inbox.record(id, shortArrayOf(1))
        inbox.setResumed(false)
        inbox.setResumed(true)
        assertFalse(inbox.consume(id, confirmed = false))
        now += REVIEW_MS
        assertFalse(inbox.consume(id, confirmed = true))
        assertNull(inbox.turn.value)
    }

    @Test
    fun `discard invalidates capture and stale callbacks cannot affect the next turn`() {
        inbox.setResumed(true)
        val old = inbox.begin()
        inbox.discard(old)
        val next = inbox.begin()
        val late = shortArrayOf(123)
        inbox.record(old, late)
        assertArrayEquals(shortArrayOf(0), late)
        inbox.record(next, shortArrayOf(10))
        inbox.discard(old)
        assertFalse(inbox.consume(old, confirmed = true))
        assertTrue(inbox.consume(next, confirmed = false))
    }
}
