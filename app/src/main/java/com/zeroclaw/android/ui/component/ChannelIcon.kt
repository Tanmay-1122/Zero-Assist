/*
 * Copyright 2026 Zero-Assist Community
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 */

package com.zeroclaw.android.ui.component

import androidx.annotation.DrawableRes
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.zeroclaw.android.R
import com.zeroclaw.android.model.ChannelType

/** Default size for channel logos shown next to channel names. */
private val ChannelIconSize = 28.dp

/**
 * Resolves the drawable logo for a channel type, name, or TOML key.
 *
 * Matching is case-insensitive and accepts common aliases (for example
 * `"email"`, `"mail"`, `"imap"`, and `"smtp"` all map to the email icon).
 *
 * @param channel Channel type name, TOML key, or display name.
 * @return Drawable resource ID, or null when no logo is mapped.
 */
@DrawableRes
fun channelIconRes(channel: String): Int? =
    when (channel.trim().lowercase().replace(' ', '_').replace('-', '_')) {
        "telegram" -> R.drawable.ic_channel_telegram
        "discord" -> R.drawable.ic_channel_discord
        "slack" -> R.drawable.ic_channel_slack
        "whatsapp", "wati" -> R.drawable.ic_channel_whatsapp
        "email", "mail", "imap", "smtp" -> R.drawable.ic_channel_email
        "signal" -> R.drawable.ic_channel_signal
        "matrix" -> R.drawable.ic_channel_matrix
        "irc" -> R.drawable.ic_channel_irc
        "lark", "feishu" -> R.drawable.ic_channel_lark
        "mattermost" -> R.drawable.ic_channel_mattermost
        "linq" -> R.drawable.ic_channel_linq
        "nextcloud_talk", "nextcloudtalk" -> R.drawable.ic_channel_nextcloud_talk
        "dingtalk" -> R.drawable.ic_channel_dingtalk
        "qq" -> R.drawable.ic_channel_qq
        "nostr" -> R.drawable.ic_channel_nostr
        "mqtt" -> R.drawable.ic_channel_mqtt
        "clawdtalk" -> R.drawable.ic_channel_clawdtalk
        "local_discovery" -> R.drawable.ic_channel_local
        else -> null
    }

/**
 * Channel logo badge with a themed initial-letter fallback for unknown types.
 *
 * @param channel Channel type name, TOML key, or display name.
 * @param modifier Modifier applied to the icon root.
 * @param size Width and height of the icon.
 * @param label Human-readable label used for the fallback initial.
 */
@Composable
fun ChannelIcon(
    channel: String,
    modifier: Modifier = Modifier,
    size: Dp = ChannelIconSize,
    label: String = channel,
) {
    val iconRes = channelIconRes(channel)
    if (iconRes != null) {
        Image(
            painter = painterResource(id = iconRes),
            contentDescription = null,
            modifier = modifier.size(size),
        )
        return
    }

    LogoBadge(
        label = label,
        modifier = modifier,
        size = size,
        shape = CircleShape,
        backgroundColor = MaterialTheme.colorScheme.secondaryContainer,
        contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
        textStyle = MaterialTheme.typography.labelMedium,
    )
}

/**
 * Convenience overload rendering the logo for a [ChannelType].
 *
 * @param type Channel type to display.
 * @param modifier Modifier applied to the icon root.
 * @param size Width and height of the icon.
 */
@Composable
fun ChannelIcon(
    type: ChannelType,
    modifier: Modifier = Modifier,
    size: Dp = ChannelIconSize,
) {
    ChannelIcon(
        channel = type.tomlKey,
        modifier = modifier,
        size = size,
        label = type.displayName,
    )
}
