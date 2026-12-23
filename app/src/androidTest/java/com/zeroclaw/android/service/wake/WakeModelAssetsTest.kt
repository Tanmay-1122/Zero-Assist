/* Copyright 2026 Zero-Assist Community. MIT License. */
package com.zeroclaw.android.service.wake

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.io.FileInputStream
import java.nio.channels.FileChannel
import kotlin.math.PI
import kotlin.math.sin
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Exercise the packaged Android JNI runtime without opening a mic or using the owner's profile. */
@RunWith(AndroidJUnit4::class)
class WakeModelAssetsTest {
    @Test
    fun bundledModelsExecuteOffline() {
        val assets = ApplicationProvider.getApplicationContext<Context>().assets
        val tokens = assets.open("wake/tokens.txt").bufferedReader().useLines { lines ->
            lines.map { it.substringBeforeLast(' ') }.toList()
        }
        val signal = ShortArray(SAMPLE_RATE) { i ->
            (4000 * sin(2 * PI * (200 + i / 30) * i / SAMPLE_RATE)).toInt().toShort()
        }
        WakeModels { name ->
            assets.openFd("wake/$name.onnx").use { asset ->
                FileInputStream(asset.fileDescriptor).use {
                    it.channel.map(FileChannel.MapMode.READ_ONLY, asset.startOffset, asset.length)
                }
            }
        }.use { models ->
            models.prepareListening()
            repeat(4) { i ->
                val block = signal.copyOfRange(i * BLOCK, (i + 1) * BLOCK)
                assertTrue(models.speechProbability(block) in 0f..1f)
            }
            val embedding = models.embedding(WakeFeatures.banks(signal))
            assertEquals(SPEAKER_SIZE, embedding.size)
            assertEquals(1f, dot(embedding, embedding), .001f)
            // The output of a chirp has no linguistic ground truth. Exercise the graph and decoder.
            models.transcribe(signal, tokens)
        }
    }
}
