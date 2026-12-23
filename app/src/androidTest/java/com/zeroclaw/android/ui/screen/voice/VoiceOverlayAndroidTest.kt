/* Copyright 2026 Zero-Assist Community. MIT License. */
package com.zeroclaw.android.ui.screen.voice

import android.os.Build
import android.speech.tts.TextToSpeech
import android.speech.tts.Voice
import android.view.Gravity
import android.view.WindowManager.LayoutParams
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.zeroclaw.android.service.bestOfflineVoice
import com.zeroclaw.android.service.voiceOverlayParams
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Checks the Android contracts without requesting overlay permission or starting a speech engine. */
@RunWith(AndroidJUnit4::class)
class VoiceOverlayAndroidTest {
    @Test
    fun windowMatchesTheFullScreenAssistScrimAndDoesNotWatchOtherApps() {
        val params = voiceOverlayParams()
        assertEquals(LayoutParams.TYPE_APPLICATION_OVERLAY, params.type)
        assertEquals(LayoutParams.MATCH_PARENT, params.height)
        assertEquals(LayoutParams.MATCH_PARENT, params.width)
        assertEquals(Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL, params.gravity)
        assertTrue(params.flags and LayoutParams.FLAG_SECURE != 0)
        assertEquals(0, params.flags and LayoutParams.FLAG_NOT_TOUCH_MODAL)
        assertEquals(0, params.flags and LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH)
        assertEquals(0, params.flags and LayoutParams.FLAG_NOT_FOCUSABLE)
        assertEquals(0, params.flags and LayoutParams.FLAG_DIM_BEHIND)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            assertEquals(0, params.fitInsetsTypes)
            assertEquals(LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS, params.layoutInDisplayCutoutMode)
        }
    }

    @Test
    fun prefersBestInstalledOfflineVoiceForTheRequestedAccent() {
        fun voice(name: String, quality: Int, locale: Locale = Locale.US, network: Boolean = false, missing: Boolean = false) =
            Voice(name, locale, quality, Voice.LATENCY_NORMAL, network,
                if (missing) setOf(TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED) else emptySet())
        val unusable = listOf(
            voice("cloud", Voice.QUALITY_VERY_HIGH, network = true),
            voice("uninstalled", Voice.QUALITY_VERY_HIGH, missing = true),
            voice("other language", Voice.QUALITY_HIGH, Locale.FRANCE),
        )
        assertNull(bestOfflineVoice(unusable, Locale.US))
        val available = unusable + listOf(
            voice("plain", Voice.QUALITY_NORMAL),
            voice("British", Voice.QUALITY_VERY_HIGH, Locale.UK),
            voice("natural", Voice.QUALITY_HIGH),
        )
        assertEquals("natural", bestOfflineVoice(available, Locale.US)?.name)
        assertEquals("British", bestOfflineVoice(available.reversed(), Locale.UK)?.name)
    }
}
