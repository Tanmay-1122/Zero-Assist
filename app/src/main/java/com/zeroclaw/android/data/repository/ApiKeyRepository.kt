/*
 * Copyright 2026 Zero-Assist Community
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 */

package com.zeroclaw.android.data.repository

import android.util.Log
import com.zeroclaw.android.data.OAuthRefreshException
import com.zeroclaw.android.data.OAuthTokenRefresher
import com.zeroclaw.android.data.ProviderRegistry
import com.zeroclaw.android.data.StorageHealth
import com.zeroclaw.android.model.ApiKey
import com.zeroclaw.android.model.KeyStatus
import com.zeroclaw.android.model.isExpired
import com.zeroclaw.android.model.isOAuthToken
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first

/**
 * Repository interface for API key CRUD operations.
 *
 * Implementations must store keys securely (e.g. via
 * [EncryptedSharedPreferences][androidx.security.crypto.EncryptedSharedPreferences]).
 */
interface ApiKeyRepository {
    /** Observable stream of all stored API keys. */
    val keys: Flow<List<ApiKey>>

    /**
     * Health state of the underlying encrypted storage backend.
     *
     * Defaults to [StorageHealth.Healthy] for implementations that do not
     * use the Android Keystore (e.g. in-memory test doubles).
     */
    val storageHealth: StorageHealth
        get() = StorageHealth.Healthy

    /**
     * Number of stored entries that could not be deserialized on the last load.
     *
     * A non-zero value indicates data corruption. Defaults to a constant zero
     * flow for implementations that do not track corruption.
     */
    val corruptKeyCount: StateFlow<Int>
        get() = MutableStateFlow(0)

    /**
     * Retrieves a single key by its identifier.
     *
     * @param id Key identifier.
     * @return The matching [ApiKey] or null if not found.
     */
    suspend fun getById(id: String): ApiKey?

    /**
     * Adds or updates an API key.
     *
     * If a key with the same [ApiKey.id] exists, it is replaced.
     *
     * @param apiKey The key to save.
     */
    suspend fun save(apiKey: ApiKey)

    /**
     * Deletes an API key by its identifier.
     *
     * @param id Key identifier to delete.
     */
    suspend fun delete(id: String)

    /**
     * Exports all stored keys as an encrypted JSON string.
     *
     * The JSON is encrypted with AES-256-GCM using a key derived from
     * [passphrase] via PBKDF2WithHmacSHA256 (600,000 iterations). The
     * output format is Base64-encoded: `salt(16) || iv(12) || ciphertext || tag(16)`.
     *
     * Safe to call from the main thread; performs blocking crypto on the
     * calling dispatcher.
     *
     * @param passphrase User-provided encryption passphrase.
     * @return Base64-encoded encrypted payload.
     * @throws java.security.GeneralSecurityException if encryption fails.
     */
    suspend fun exportAll(passphrase: String): String

    /**
     * Imports keys from an encrypted JSON string.
     *
     * Decrypts the [encryptedPayload] using [passphrase], then upserts
     * each key into the store. Generates fresh UUIDs for imported keys
     * to prevent ID collision attacks.
     *
     * @param encryptedPayload Base64-encoded encrypted data from [exportAll].
     * @param passphrase The passphrase used during export.
     * @return Number of keys successfully imported.
     * @throws java.security.GeneralSecurityException if decryption or MAC
     *   verification fails.
     * @throws IllegalArgumentException if the payload format is invalid.
     */
    suspend fun importFrom(
        encryptedPayload: String,
        passphrase: String,
    ): Int

    /**
     * Retrieves the key the daemon should use for the given provider.
     *
     * When multiple keys are stored for the same provider, the active key
     * ([ApiKey.isActive]) is returned. If no key is flagged active (legacy
     * data), the most recently created matching key is used.
     *
     * Resolves aliases via [ProviderRegistry][com.zeroclaw.android.data.ProviderRegistry]
     * so that e.g. "grok" finds a key stored under "xai".
     *
     * @param provider Provider ID or alias to search for.
     * @return The matching [ApiKey] or null if none exists.
     */
    suspend fun getByProvider(provider: String): ApiKey? {
        val matches = getAllByProvider(provider)
        return matches.firstOrNull { it.isActive } ?: matches.firstOrNull()
    }

    /**
     * Retrieves every key stored for the given provider.
     *
     * Resolves aliases via [ProviderRegistry][com.zeroclaw.android.data.ProviderRegistry].
     * The returned list is ordered the same way as [keys].
     *
     * The default implementation filters [keys], so implementations only
     * need to override it when they can answer more efficiently.
     *
     * @param provider Provider ID or alias to search for.
     * @return All matching keys, or an empty list if none exist.
     */
    suspend fun getAllByProvider(provider: String): List<ApiKey> =
        keys.first().filter { it.matchesProvider(provider) }

    /**
     * Marks [id] as the active key for [provider], deactivating any other
     * active key belonging to the same provider.
     *
     * The target key is activated before its siblings are deactivated so
     * implementations that auto-activate the first key for a provider never
     * leave the provider without an active credential.
     *
     * @param provider Provider ID or alias the key belongs to.
     * @param id Identifier of the key to activate.
     */
    suspend fun setActiveKey(
        provider: String,
        id: String,
    ) {
        val providerKeys = getAllByProvider(provider)
        val target = providerKeys.find { it.id == id } ?: return
        if (!target.isActive) save(target.copy(isActive = true))
        providerKeys
            .filter { it.id != id && it.isActive }
            .forEach { save(it.copy(isActive = false)) }
    }

    /**
     * Updates the [KeyStatus] of a stored key.
     *
     * Default implementation loads the key, copies with the new status, and
     * saves. Implementations may override for more efficient updates.
     *
     * @param id Key identifier.
     * @param status New status to set.
     */
    suspend fun markKeyStatus(
        id: String,
        status: KeyStatus,
    ) {
        getById(id)?.copy(status = status)?.let { save(it) }
    }

    /**
     * Retrieves the key for [provider], refreshing the access token first
     * if it is an OAuth token nearing expiry.
     *
     * On successful refresh, the updated tokens and expiry are persisted
     * immediately. On failure, the key is marked [KeyStatus.INVALID] and
     * `null` is returned so the daemon starts without credentials. This
     * surfaces a clear "credentials not set" error at daemon startup
     * rather than a silent 500 on the first webhook call.
     *
     * @param provider Provider ID or alias to search for.
     * @return The matching [ApiKey] (possibly refreshed), or `null` if not found
     *   or if token refresh failed.
     */
    @Suppress("TooGenericExceptionCaught")
    suspend fun getByProviderFresh(provider: String): ApiKey? {
        val key = getByProvider(provider) ?: return null
        if (!key.isOAuthToken || !key.isExpired()) return key
        return try {
            val result = OAuthTokenRefresher().refresh(key.refreshToken, key.provider)
            val refreshed =
                key.copy(
                    key = result.accessToken,
                    refreshToken = result.refreshToken,
                    expiresAt = result.expiresAt,
                    status = KeyStatus.ACTIVE,
                )
            save(refreshed)
            refreshed
        } catch (e: OAuthRefreshException) {
            Log.w(TAG, "OAuth refresh failed, marking key invalid: ${e.message}")
            markKeyStatus(key.id, KeyStatus.INVALID)
            null
        } catch (e: Exception) {
            Log.w(TAG, "OAuth refresh failed, marking key invalid: ${e.message}")
            markKeyStatus(key.id, KeyStatus.INVALID)
            null
        }
    }

    /** Constants for [ApiKeyRepository]. */
    companion object {
        private const val TAG = "ApiKeyRepository"
    }
}

/**
 * Resolves [provider] to its canonical registry ID.
 *
 * Unknown providers fall back to a lowercased version of the input so that
 * custom endpoints still match case-insensitively.
 *
 * @param provider Provider ID or alias.
 * @return Canonical provider identifier.
 */
internal fun canonicalProviderId(provider: String): String =
    ProviderRegistry.findById(provider)?.id ?: provider.lowercase()

/**
 * Returns whether this key belongs to [provider], resolving aliases.
 *
 * @param provider Provider ID or alias to compare against.
 * @return True when the key's canonical provider matches [provider].
 */
internal fun ApiKey.matchesProvider(provider: String): Boolean {
    val resolved = ProviderRegistry.findById(provider)
    val targetIds =
        resolved
            ?.aliases
            .orEmpty()
            .map { it.lowercase() }
            .toSet() + canonicalProviderId(provider)
    return canonicalProviderId(this.provider) in targetIds
}
