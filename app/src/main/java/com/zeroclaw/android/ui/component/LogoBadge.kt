/*
 * Copyright 2026 Zero-Assist Community
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 */

package com.zeroclaw.android.ui.component

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage

/** Default background used behind loaded logo images so transparent logos stay legible. */
private val LoadedLogoBackground = Color.White

/**
 * Circular or rounded badge showing a remote logo image with an initial-letter fallback.
 *
 * The fallback letter is rendered immediately while [imageUrl] loads, and remains
 * visible if the image is blank or fails to load. Loaded images are placed on a
 * white backing so transparent brand logos stay readable in both light and dark themes.
 *
 * @param label Text used to derive the fallback initial and accessibility label.
 * @param modifier Modifier applied to the badge root.
 * @param imageUrl Remote image URL to display, or empty string for a text-only badge.
 * @param size Width and height of the badge.
 * @param shape Clip shape applied to the badge and image.
 * @param backgroundColor Background color shown while using the fallback initial.
 * @param contentColor Color of the fallback initial.
 * @param textStyle Typography for the fallback initial.
 */
@Composable
internal fun LogoBadge(
    label: String,
    modifier: Modifier = Modifier,
    imageUrl: String = "",
    size: Dp = 40.dp,
    shape: Shape = CircleShape,
    backgroundColor: Color = MaterialTheme.colorScheme.primary,
    contentColor: Color = MaterialTheme.colorScheme.onPrimary,
    textStyle: TextStyle = MaterialTheme.typography.labelMedium,
) {
    val normalizedUrl = imageUrl.trim()
    var loaded by remember(normalizedUrl) { mutableStateOf(false) }
    var failed by remember(normalizedUrl) { mutableStateOf(normalizedUrl.isEmpty()) }
    val initial = label.trim().firstOrNull()?.uppercaseChar()?.toString() ?: "?"

    Box(
        modifier =
            modifier
                .size(size)
                .clip(shape)
                .background(backgroundColor),
        contentAlignment = Alignment.Center,
    ) {
        if (!loaded) {
            Text(
                text = initial,
                color = contentColor,
                style = textStyle,
                maxLines = 1,
            )
        }
        if (!failed) {
            AsyncImage(
                model = normalizedUrl,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                onSuccess = { loaded = true },
                onError = { failed = true },
                modifier =
                    Modifier
                        .matchParentSize()
                        .background(if (loaded) LoadedLogoBackground else Color.Transparent),
            )
        }
    }
}
