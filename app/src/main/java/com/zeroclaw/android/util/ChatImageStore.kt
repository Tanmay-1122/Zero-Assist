/*
 * Copyright 2026 Zero-Assist Community
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 */

package com.zeroclaw.android.util

import android.content.Context
import android.net.Uri
import android.util.Base64
import com.zeroclaw.android.model.ProcessedImage
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Persists processed chat images as app-private files so they remain
 * displayable across navigation and app restarts.
 *
 * Photo-picker/content URIs are only readable while their temporary grant
 * lives, and camera/screen captures use non-fetchable custom schemes
 * (`camera://capture`, `screen://capture`). Writing the already-processed
 * JPEG bytes to `filesDir/chat_images` yields a stable `file://` URI that
 * Coil can always decode.
 */
object ChatImageStore {
    private const val IMAGE_DIR_NAME = "chat_images"
    private const val FALLBACK_FILE_NAME = "image.jpg"
    private const val MAX_NAME_LENGTH = 80
    private val DISALLOWED_CHARS = Regex("[^A-Za-z0-9._-]")
    private val KNOWN_EXTENSIONS = listOf(
        ".jpg",
        ".jpeg",
        ".png",
        ".webp",
        ".gif",
        ".bmp",
        ".heic",
        ".avif",
    )

    /**
     * A chat image persisted to app-private storage.
     *
     * @property uri `file://` URI suitable for Coil and for Room persistence.
     * @property filePath Absolute path of the saved file.
     * @property displayName Human-readable name shown in attachment labels.
     * @property mimeType MIME type of the stored bytes.
     */
    data class SavedChatImage(
        val uri: String,
        val filePath: String,
        val displayName: String,
        val mimeType: String,
    )

    /**
     * Saves a single [image] under the app's private files directory.
     *
     * @return Saved image metadata, or null if decoding/writing failed.
     */
    suspend fun save(
        context: Context,
        image: ProcessedImage,
    ): SavedChatImage? =
        withContext(Dispatchers.IO) {
            saveBlocking(context, image)
        }

    /**
     * Saves all [images] in order, skipping any that cannot be written.
     */
    suspend fun saveAll(
        context: Context,
        images: List<ProcessedImage>,
    ): List<SavedChatImage> =
        withContext(Dispatchers.IO) {
            images.mapNotNull { image -> saveBlocking(context, image) }
        }

    private fun saveBlocking(
        context: Context,
        image: ProcessedImage,
    ): SavedChatImage? {
        val bytes =
            runCatching {
                Base64.decode(image.base64Data, Base64.DEFAULT)
            }.getOrNull() ?: return null
        if (bytes.isEmpty()) return null

        val directory = File(context.filesDir, IMAGE_DIR_NAME)
        val file = writeImageFile(bytes, image.displayName, directory) ?: return null
        return SavedChatImage(
            uri = Uri.fromFile(file).toString(),
            filePath = file.absolutePath,
            displayName = image.displayName.ifBlank { file.name },
            mimeType = image.mimeType.ifBlank { "image/jpeg" },
        )
    }

    /**
     * Writes [bytes] to a uniquely named file in [directory].
     *
     * Kept free of Android framework dependencies so it can be unit tested
     * on the JVM.
     */
    internal fun writeImageFile(
        bytes: ByteArray,
        displayName: String,
        directory: File,
    ): File? {
        if (bytes.isEmpty()) return null
        return runCatching {
            if (!directory.exists() && !directory.mkdirs()) return null
            val file = File(directory, uniqueFileName(displayName, directory))
            file.writeBytes(bytes)
            file
        }.getOrNull()
    }

    internal fun uniqueFileName(
        displayName: String,
        directory: File,
    ): String {
        val baseName = sanitizeFileName(displayName)
        val extension =
            KNOWN_EXTENSIONS.firstOrNull { ext -> baseName.endsWith(ext, ignoreCase = true) }
                ?: ".jpg"
        val stem =
            if (baseName.endsWith(extension, ignoreCase = true)) {
                baseName.dropLast(extension.length)
            } else {
                baseName
            }.ifBlank { "image" }

        var candidate = "$stem$extension"
        var counter = 2
        while (File(directory, candidate).exists()) {
            candidate = "${stem}_$counter$extension"
            counter += 1
        }
        return candidate
    }

    internal fun sanitizeFileName(displayName: String): String {
        val leaf = displayName.substringAfterLast('/').substringAfterLast('\\')
        val cleaned =
            leaf.replace(DISALLOWED_CHARS, "_")
                .trim('.', '_')
                .take(MAX_NAME_LENGTH)
        if (cleaned.isBlank() || cleaned == "." || cleaned == "..") {
            return FALLBACK_FILE_NAME
        }
        return cleaned
    }
}
