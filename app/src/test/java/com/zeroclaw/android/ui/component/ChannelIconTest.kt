/*
 * Copyright 2026 Zero-Assist Community
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 */

package com.zeroclaw.android.ui.component

import com.zeroclaw.android.R
import com.zeroclaw.android.model.ChannelType
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test

/**
 * Unit tests for channel logo resolution in [ChannelIcon.kt].
 */
@DisplayName("ChannelIcon resource mapping")
class ChannelIconTest {
    @Test
    @DisplayName("maps channel type names to branded drawables")
    fun `maps channel type names to branded drawables`() {
        assertEquals(R.drawable.ic_channel_telegram, channelIconRes("telegram"))
        assertEquals(R.drawable.ic_channel_discord, channelIconRes("Discord"))
        assertEquals(R.drawable.ic_channel_slack, channelIconRes("slack"))
        assertEquals(R.drawable.ic_channel_whatsapp, channelIconRes("whatsapp"))
        assertEquals(R.drawable.ic_channel_email, channelIconRes("email"))
        assertEquals(R.drawable.ic_channel_signal, channelIconRes("signal"))
        assertEquals(R.drawable.ic_channel_matrix, channelIconRes("matrix"))
        assertEquals(R.drawable.ic_channel_local, channelIconRes("local_discovery"))
    }

    @Test
    @DisplayName("accepts common channel aliases and normalized display names")
    fun `accepts common channel aliases and normalized display names`() {
        assertEquals(R.drawable.ic_channel_whatsapp, channelIconRes("wati"))
        assertEquals(R.drawable.ic_channel_lark, channelIconRes("feishu"))
        assertEquals(R.drawable.ic_channel_nextcloud_talk, channelIconRes("Nextcloud Talk"))
        assertEquals(R.drawable.ic_channel_nextcloud_talk, channelIconRes("nextcloud-talk"))
        assertEquals(R.drawable.ic_channel_email, channelIconRes("mail"))
        assertEquals(R.drawable.ic_channel_email, channelIconRes("smtp"))
    }

    @Test
    @DisplayName("provides a logo for every active channel type")
    fun `provides a logo for every active channel type`() {
        @Suppress("DEPRECATION")
        val activeTypes = ChannelType.entries.filter { it != ChannelType.WEBHOOK }
        activeTypes.forEach { type ->
            assertNotNull(
                channelIconRes(type.tomlKey),
                "Missing channel logo mapping for ${type.name} (${type.tomlKey})",
            )
        }
    }

    @Test
    @DisplayName("returns null for unknown channels so the letter fallback is used")
    fun `returns null for unknown channels so the letter fallback is used`() {
        assertNull(channelIconRes("webhook"))
        assertNull(channelIconRes("made-up-channel"))
        assertNull(channelIconRes(""))
    }
}
