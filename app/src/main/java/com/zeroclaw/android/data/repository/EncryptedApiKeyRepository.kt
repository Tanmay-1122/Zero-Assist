/*
 * Copyright 2026 Zero-Assist Community
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 */

package com.zeroclaw.android.data.repository

import android.content.Context
import android.content.SharedPreferences
import android.util.Log
import com.zeroclaw.android.data.SecurePrefsProvider
import com.zeroclaw.android.data.StorageHealth
import com.zeroclaw.android.model.ApiKey
import com.zeroclaw.android.model.KeyStatus
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject

/**
 * [ApiKeyRepository] implementation backed by encrypted [SharedPreferences].
 *
 * Keys are stored as JSON objects in encrypted preferences, indexed by
 * their unique identifier. The [keys] flow is updated after every
 * mutation to keep observers in sync.
 *
 * Uses [SecurePrefsProvider] for resilient keystore access with automatic
 * recovery from corruption. The [storageHealth] property indicates whether
 * the underlying storage is fully functional, was recovered, or fell back
 * to volatile in-memory storage.
 *
 * @param context Application context for EncryptedSharedPreferences initialization.
 * @param ioScope Background [CoroutineScope] for deferring the initial key load off
 *   the main thread. When null (e.g. in tests), keys are loaded synchronously
 *   in the constructor.
 * @param prefsOverride Optional pre-built [SharedPreferences] for testing.
 *   When provided, [storageHealth] defaults to [StorageHealth.Healthy].
 */
class EncryptedApiKeyRepository(
    context: Context? = null,
    private val ioScope: CoroutineScope? = null,
    prefsOverride: SharedPreferences? = null,
) : ApiKeyRepository {
    @Volatile
    private var _storageHealth: StorageHealth = StorageHealth.Healthy
    override val storageHealth: StorageHealth
        get() = _storageHealth

    // Keystore-backed prefs creation must not run on the main thread during
    // Application.onCreate; with a background scope it is deferred and awaited
    // by the suspending read/write paths below.
    private val prefsDeferred = CompletableDeferred<SharedPreferences>()
    private val loaded = CompletableDeferred<Unit>()

    private suspend fun prefs(): SharedPreferences = prefsDeferred.await()

    init {
        if (prefsOverride != null) {
            prefsDeferred.complete(prefsOverride)
            _storageHealth = StorageHealth.Healthy
        } else {
            requireNotNull(context) { "context required when prefsOverride is null" }
            if (ioScope != null) {
                ioScope.launch {
                    val (created, health) =
                        runCatching { SecurePrefsProvider.create(context, PREFS_NAME) }
                            .getOrElse { error ->
                                Log.e(TAG, "Failed to create encrypted prefs", error)
                                com.zeroclaw.android.data.MapSharedPreferences() to StorageHealth.Degraded
                            }
                    _storageHealth = health
                    prefsDeferred.complete(created)
                }
            } else {
                val (created, health) = SecurePrefsProvider.create(context, PREFS_NAME)
                _storageHealth = health
                prefsDeferred.complete(created)
            }
        }
    }

    private val _corruptKeyCount = MutableStateFlow(0)
    override val corruptKeyCount: StateFlow<Int> = _corruptKeyCount.asStateFlow()

    private val _keys = MutableStateFlow<List<ApiKey>>(emptyList())

    init {
        if (ioScope != null) {
            ioScope.launch {
                runCatching { loadAll() }
                    .onSuccess { _keys.value = it }
                    .onFailure { Log.e(TAG, "Failed to load API keys", it) }
                loaded.complete(Unit)
            }
        } else {
            // Synchronous path (tests with prefsOverride / no background scope).
            // prefsDeferred is already completed in this branch of the constructor.
            runBlocking {
                _keys.value = loadAll()
                loaded.complete(Unit)
            }
        }
    }

    /**
     * Emits the loaded keys once initial decryption completes, then follows
     * subsequent mutations. Waiting avoids a transient empty emission that
     * could make one-shot readers (e.g. startup migrations) miss stored keys.
     */
    override val keys: Flow<List<ApiKey>> =
        flow {
            loaded.await()
            emitAll(_keys)
        }

    override suspend fun getById(id: String): ApiKey? = _keys.value.find { it.id == id }

    override suspend fun save(apiKey: ApiKey) {
        val current = _keys.value.toMutableList()
        val index = current.indexOfFirst { it.id == apiKey.id }
        if (index >= 0) {
            current[index] = apiKey
        } else {
            current.add(apiKey)
        }
        val siblings =
            current.filter { it.id != apiKey.id && it.matchesProvider(apiKey.provider) }
        val effective =
            if (apiKey.isActive || siblings.none { it.isActive }) {
                apiKey.copy(isActive = true)
            } else {
                apiKey
            }
        val effectiveIndex = current.indexOfFirst { it.id == effective.id }
        current[effectiveIndex] = effective
        if (effective.isActive) {
            current.forEachIndexed { i, existing ->
                if (
                    existing.id != effective.id &&
                    existing.isActive &&
                    existing.matchesProvider(effective.provider)
                ) {
                    val deactivated = existing.copy(isActive = false)
                    current[i] = deactivated
                    persistToPrefs(deactivated)
                }
            }
        }
        persistToPrefs(effective)
        _keys.value = current.sortedByDescending { it.createdAt }
    }

    override suspend fun delete(id: String) {
        val deleted = _keys.value.find { it.id == id } ?: return
        prefs().edit().remove(id).apply()
        _keys.value = _keys.value.filter { it.id != id }
        val siblings = _keys.value.filter { it.matchesProvider(deleted.provider) }
        if (siblings.isNotEmpty() && siblings.none { it.isActive }) {
            save(siblings.maxByOrNull { it.createdAt } ?: siblings.first())
        }
    }

    override suspend fun exportAll(passphrase: String): String {
        val array = JSONArray()
        _keys.value.forEach { key ->
            array.put(
                JSONObject().apply {
                    put(JSON_KEY_ID, key.id)
                    put(JSON_KEY_PROVIDER, key.provider)
                    put(JSON_KEY_KEY, key.key)
                    put(JSON_KEY_BASE_URL, key.baseUrl)
                    put(JSON_KEY_CREATED_AT, key.createdAt)
                    put(JSON_KEY_STATUS, key.status.name)
                    put(JSON_KEY_REFRESH_TOKEN, key.refreshToken)
                    put(JSON_KEY_EXPIRES_AT, key.expiresAt)
                    put(JSON_KEY_ACTIVE, key.isActive)
                },
            )
        }
        return KeyExportCrypto.encrypt(array.toString(), passphrase)
    }

    override suspend fun importFrom(
        encryptedPayload: String,
        passphrase: String,
    ): Int {
        val json = KeyExportCrypto.decrypt(encryptedPayload, passphrase)
        val array = JSONArray(json)
        require(array.length() <= MAX_IMPORT_KEYS) {
            "Import contains ${array.length()} keys, maximum is $MAX_IMPORT_KEYS"
        }
        var count = 0
        for (i in 0 until array.length()) {
            val obj = array.getJSONObject(i)
            val provider = obj.getString(JSON_KEY_PROVIDER)
            val key = obj.getString(JSON_KEY_KEY)
            val baseUrl = obj.optString(JSON_KEY_BASE_URL, "")
            if (
                provider.length > MAX_PROVIDER_LENGTH ||
                key.length > MAX_KEY_LENGTH ||
                baseUrl.length > MAX_BASE_URL_LENGTH
            ) {
                continue
            }
            val apiKey =
                ApiKey(
                    id =
                        java.util.UUID
                            .randomUUID()
                            .toString(),
                    provider = provider,
                    key = key,
                    baseUrl = baseUrl,
                    createdAt = obj.optLong(JSON_KEY_CREATED_AT, System.currentTimeMillis()),
                    status = parseKeyStatus(obj.optString(JSON_KEY_STATUS, KeyStatus.ACTIVE.name)),
                    refreshToken = obj.optString(JSON_KEY_REFRESH_TOKEN, ""),
                    expiresAt = obj.optLong(JSON_KEY_EXPIRES_AT, 0L),
                    isActive = obj.optBoolean(JSON_KEY_ACTIVE, false),
                )
            save(apiKey)
            count++
        }
        _keys.value = loadAll()
        return count
    }

    override suspend fun getAllByProvider(provider: String): List<ApiKey> =
        _keys.value.filter { it.matchesProvider(provider) }

    /**
     * Writes a single [ApiKey] to encrypted preferences as a JSON string.
     *
     * This is the low-level persistence operation extracted from [save] so
     * that batch callers like [importFrom] can write many keys without
     * triggering a full [loadAll] on each iteration.
     */
    private suspend fun persistToPrefs(apiKey: ApiKey) {
        val json =
            JSONObject().apply {
                put(JSON_KEY_ID, apiKey.id)
                put(JSON_KEY_PROVIDER, apiKey.provider)
                put(JSON_KEY_KEY, apiKey.key)
                put(JSON_KEY_BASE_URL, apiKey.baseUrl)
                put(JSON_KEY_CREATED_AT, apiKey.createdAt)
                put(JSON_KEY_STATUS, apiKey.status.name)
                put(JSON_KEY_REFRESH_TOKEN, apiKey.refreshToken)
                put(JSON_KEY_EXPIRES_AT, apiKey.expiresAt)
                put(JSON_KEY_ACTIVE, apiKey.isActive)
            }
        prefs().edit().putString(apiKey.id, json.toString()).apply()
    }

    private suspend fun loadAll(): List<ApiKey> = loadAllFromPrefs(prefs())

    @Suppress("TooGenericExceptionCaught")
    private fun loadAllFromPrefs(prefs: SharedPreferences): List<ApiKey> {
        var corrupt = 0
        val result =
            prefs.all
                .mapNotNull { (_, value) ->
                    try {
                        parseApiKey(value as String)
                    } catch (e: Exception) {
                        corrupt++
                        Log.w(TAG, "Skipping corrupt key entry: ${e.message}")
                        null
                    }
                }.sortedByDescending { it.createdAt }
        _corruptKeyCount.value = corrupt
        return result
    }

    /** Constants for [EncryptedApiKeyRepository]. */
    companion object {
        private const val TAG = "EncryptedApiKeyRepo"
        private const val PREFS_NAME = "zeroclaw_api_keys"
        private const val MAX_IMPORT_KEYS = 100
        private const val MAX_PROVIDER_LENGTH = 100
        private const val MAX_KEY_LENGTH = 1000
        private const val MAX_BASE_URL_LENGTH = 2000
        private const val JSON_KEY_ID = "id"
        private const val JSON_KEY_PROVIDER = "provider"
        private const val JSON_KEY_KEY = "key"
        private const val JSON_KEY_BASE_URL = "base_url"
        private const val JSON_KEY_CREATED_AT = "created_at"
        private const val JSON_KEY_STATUS = "status"
        private const val JSON_KEY_REFRESH_TOKEN = "refresh_token"
        private const val JSON_KEY_EXPIRES_AT = "expires_at"
        private const val JSON_KEY_ACTIVE = "active"

        private fun parseApiKey(json: String): ApiKey {
            val obj = JSONObject(json)
            return ApiKey(
                id = obj.getString(JSON_KEY_ID),
                provider = obj.getString(JSON_KEY_PROVIDER),
                key = obj.getString(JSON_KEY_KEY),
                baseUrl = obj.optString(JSON_KEY_BASE_URL, ""),
                createdAt = obj.optLong(JSON_KEY_CREATED_AT, 0L),
                status = parseKeyStatus(obj.optString(JSON_KEY_STATUS, KeyStatus.ACTIVE.name)),
                refreshToken = obj.optString(JSON_KEY_REFRESH_TOKEN, ""),
                expiresAt = obj.optLong(JSON_KEY_EXPIRES_AT, 0L),
                isActive = obj.optBoolean(JSON_KEY_ACTIVE, false),
            )
        }

        private fun parseKeyStatus(value: String): KeyStatus =
            try {
                KeyStatus.valueOf(value)
            } catch (
                @Suppress("SwallowedException") e: IllegalArgumentException,
            ) {
                KeyStatus.UNKNOWN
            }
    }
}
