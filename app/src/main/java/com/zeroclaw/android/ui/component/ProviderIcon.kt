/*
 * Copyright 2026 Zero-Assist Community
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 */

package com.zeroclaw.android.ui.component

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.zeroclaw.android.data.ProviderRegistry

/** Minimum badge size at which the fallback initial uses the larger title style. */
private val LargeProviderIconSize = 32.dp

/**
 * Rounded provider avatar showing the provider's logo with an initial-letter fallback.
 *
 * Resolves the provider via [ProviderRegistry] so its registered brand icon is
 * loaded when available. Unknown providers or failed image loads fall back to a
 * themed initial badge.
 *
 * @param provider Provider ID or name (e.g. "anthropic", "OpenAI").
 * @param modifier Modifier applied to the root layout.
 * @param size Width and height of the avatar.
 * @param shape Clip shape applied to the avatar.
 * @param iconUrl Optional explicit icon URL overriding the registry value.
 */
@Composable
fun ProviderIcon(
    provider: String,
    modifier: Modifier = Modifier,
    size: Dp = 40.dp,
    shape: Shape = MaterialTheme.shapes.medium,
    iconUrl: String? = null,
) {
    val info = ProviderRegistry.findById(provider)
    val resolvedUrl = iconUrl ?: info?.iconUrl.orEmpty()
    val label = info?.displayName ?: provider

    LogoBadge(
        label = label,
        imageUrl = resolvedUrl,
        modifier = modifier,
        size = size,
        shape = shape,
        backgroundColor = MaterialTheme.colorScheme.primary,
        contentColor = MaterialTheme.colorScheme.onPrimary,
        textStyle =
            if (size >= LargeProviderIconSize) {
                MaterialTheme.typography.titleMedium
            } else {
                MaterialTheme.typography.labelSmall
            },
    )
}
