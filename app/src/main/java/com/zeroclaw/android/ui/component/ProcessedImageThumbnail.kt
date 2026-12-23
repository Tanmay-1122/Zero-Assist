/*
 * Copyright 2026 Zero-Assist Community
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 */

package com.zeroclaw.android.ui.component

import android.graphics.BitmapFactory
import android.util.Base64
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import com.zeroclaw.android.model.ProcessedImage

/**
 * Renders a small thumbnail for a pending [ProcessedImage] directly from its
 * base64 JPEG payload so users can see what they attached before sending.
 *
 * @param image The processed image to preview.
 * @param modifier Size/shape modifier applied to the thumbnail.
 * @param contentScale How the decoded bitmap fills the available bounds.
 */
@Composable
fun ProcessedImageThumbnail(
    image: ProcessedImage,
    modifier: Modifier = Modifier,
    contentScale: ContentScale = ContentScale.Crop,
) {
    val bitmap = remember(image.base64Data) { decodeThumbnail(image.base64Data) }
    val description = image.displayName.ifBlank { "Attached image" }
    if (bitmap != null) {
        Image(
            bitmap = bitmap,
            contentDescription = description,
            contentScale = contentScale,
            modifier = modifier,
        )
    } else {
        Box(
            modifier =
                modifier
                    .background(MaterialTheme.colorScheme.surfaceVariant)
                    .semantics { contentDescription = description },
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = Icons.Outlined.Image,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.fillMaxSize(0.55f),
            )
        }
    }
}

/**
 * Decodes [base64Data] into a subsampled [ImageBitmap] suitable for a small
 * preview. Returns null when the payload cannot be decoded.
 */
internal fun decodeThumbnail(
    base64Data: String,
    maxDimensionPx: Int = 256,
): ImageBitmap? =
    runCatching {
        val bytes = Base64.decode(base64Data, Base64.DEFAULT)
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        var sampleSize = 1
        while (
            bounds.outWidth > 0 &&
            bounds.outHeight > 0 &&
            (bounds.outWidth / sampleSize > maxDimensionPx ||
                bounds.outHeight / sampleSize > maxDimensionPx)
        ) {
            sampleSize *= 2
        }
        val options = BitmapFactory.Options().apply { inSampleSize = sampleSize }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)?.asImageBitmap()
    }.getOrNull()
