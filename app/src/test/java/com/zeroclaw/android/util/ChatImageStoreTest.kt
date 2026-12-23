/*
 * Copyright 2026 Zero-Assist Community
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 */

package com.zeroclaw.android.util

import java.io.File
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class ChatImageStoreTest {
    @Test
    fun `writeImageFile writes bytes and returns created file`(
        @TempDir directory: File,
    ) {
        val bytes = byteArrayOf(1, 2, 3, 4)
        val file = ChatImageStore.writeImageFile(bytes, "photo.jpg", directory)

        assertNotNull(file)
        assertTrue(file!!.exists())
        assertEquals("photo.jpg", file.name)
        assertArrayEquals(bytes, file.readBytes())
    }

    @Test
    fun `writeImageFile refuses empty payload`(
        @TempDir directory: File,
    ) {
        val file = ChatImageStore.writeImageFile(ByteArray(0), "photo.jpg", directory)

        assertNull(file)
    }

    @Test
    fun `uniqueFileName avoids collisions and keeps extension`(
        @TempDir directory: File,
    ) {
        assertEquals("photo.jpg", ChatImageStore.uniqueFileName("photo.jpg", directory))
        File(directory, "photo.jpg").writeBytes(byteArrayOf(1))
        assertEquals("photo_2.jpg", ChatImageStore.uniqueFileName("photo.jpg", directory))
        File(directory, "photo_2.jpg").writeBytes(byteArrayOf(1))
        assertEquals("photo_3.jpg", ChatImageStore.uniqueFileName("photo.jpg", directory))
    }

    @Test
    fun `uniqueFileName adds jpeg extension when display name has none`(
        @TempDir directory: File,
    ) {
        assertEquals("image.jpg", ChatImageStore.uniqueFileName("", directory))
        assertEquals("capture.jpg", ChatImageStore.uniqueFileName("capture", directory))
    }

    @Test
    fun `sanitizeFileName strips path components and unsafe characters`() {
        assertEquals("photo.jpg", ChatImageStore.sanitizeFileName("content://media/photo.jpg"))
        assertEquals("photo.jpg", ChatImageStore.sanitizeFileName("..\\..\\photo.jpg"))
        assertEquals("my_photo.jpg", ChatImageStore.sanitizeFileName("my photo.jpg"))
        assertEquals("image.jpg", ChatImageStore.sanitizeFileName(".."))
        assertFalse(ChatImageStore.sanitizeFileName("../../etc/passwd").contains(".."))
    }
}
