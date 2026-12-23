/* Copyright 2026 Zero-Assist Community. MIT License. */
package com.zeroclaw.android.service.wake

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.AtomicFile
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

internal data class ProfileState(
    val profile: WakeProfile? = null,
    val loading: Boolean = false,
    val unreadable: Boolean = false,
)

/** Stores acoustic templates and speaker vectors only. An incomplete re-enrollment never replaces a profile. */
internal class WakeProfileStore(context: Context, scope: CoroutineScope) {
    private val file = AtomicFile(context.noBackupFilesDir.resolve("personal-wake.bin"))
    private val lock = Mutex()
    private val current = MutableStateFlow(ProfileState(loading = true))
    val state = current.asStateFlow()

    init {
        scope.launch(Dispatchers.IO) {
            lock.withLock {
                current.value = try {
                    ProfileState(read())
                } catch (_: Exception) {
                    ProfileState(unreadable = true)
                }
            }
        }
    }

    suspend fun save(profile: WakeProfile) = withContext(Dispatchers.IO) {
        lock.withLock {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, key())
            require(cipher.iv.size == IV_SIZE)
            val encrypted = cipher.doFinal(WakeProfileCodec.encode(profile))
            val output = file.startWrite()
            try {
                output.write(cipher.iv)
                output.write(encrypted)
                file.finishWrite(output)
            } catch (e: Exception) {
                file.failWrite(output)
                throw e
            }
            current.value = ProfileState(profile)
        }
    }

    suspend fun delete() = withContext(Dispatchers.IO) {
        lock.withLock {
            file.delete()
            keyStore().deleteEntry(KEY_ALIAS)
            current.value = ProfileState()
        }
    }

    private fun read(): WakeProfile? {
        if (!file.baseFile.exists()) return null
        require(file.baseFile.length() in 1..100_000L)
        val bytes = file.readFully()
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, bytes, 0, IV_SIZE))
        return WakeProfileCodec.decode(cipher.doFinal(bytes, IV_SIZE, bytes.size - IV_SIZE))
    }

    private fun keyStore() = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }

    private fun key(): SecretKey {
        val existing = keyStore().getKey(KEY_ALIAS, null) as? SecretKey
        if (existing != null) return existing
        val spec = KeyGenParameterSpec.Builder(KEY_ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .build()
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").run {
            init(spec)
            generateKey()
        }
    }

    private companion object {
        const val KEY_ALIAS = "zero.personal.wake.v1"
        const val IV_SIZE = 12
    }
}

internal object WakeProfileCodec {
    // Bump when changing the speaker model or acoustic feature representation.
    private const val VERSION = 1

    fun encode(profile: WakeProfile): ByteArray {
        val bytes = ByteArrayOutputStream()
        DataOutputStream(bytes).use { out ->
            out.writeInt(VERSION)
            out.writeUTF(profile.name)
            out.writeInt(profile.sensitivity)
            for (sample in profile.samples) {
                out.writeInt(sample.sound.size)
                for (frame in sample.sound) frame.forEach(out::writeFloat)
                sample.speaker.forEach(out::writeFloat)
            }
        }
        return bytes.toByteArray()
    }

    fun decode(bytes: ByteArray): WakeProfile = DataInputStream(bytes.inputStream()).use { input ->
        require(input.readInt() == VERSION)
        val name = input.readUTF()
        val sensitivity = input.readInt()
        fun vector(size: Int) = FloatArray(size) { input.readFloat() }.also {
            require(dot(it, it) in .99f..1.01f)
        }
        val samples = List(ENROLLMENT_COUNT) {
            val count = input.readInt()
            require(count in 12..121)
            WakeSample(Array(count) { vector(FRAME_SIZE) }, vector(SPEAKER_SIZE))
        }
        require(input.read() == -1)
        WakeProfile(name, samples, sensitivity)
    }
}
