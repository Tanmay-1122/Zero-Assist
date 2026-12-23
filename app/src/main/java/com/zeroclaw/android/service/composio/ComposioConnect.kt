/* Copyright 2026 Zero-Assist Community. MIT License. */
package com.zeroclaw.android.service.composio

import com.zeroclaw.android.data.repository.SettingsRepository
import com.zeroclaw.android.model.AppSettings
import com.zeroclaw.android.model.ComposioKeyMode
import com.zeroclaw.android.model.ComposioReadiness
import com.zeroclaw.ffi.ComposioHandler
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import org.json.JSONArray
import org.json.JSONObject

/**
 * Application-scoped Connect client. OAuth and ck_ use the same MCP endpoint.
 * A suspended or expired account never silently selects another saved credential.
 */
internal class ComposioConnect(
    private val client: OkHttpClient,
    private val store: ComposioGrantStore,
    private val settings: SettingsRepository,
    private val now: () -> Long = System::currentTimeMillis,
    private val onToolsChanged: () -> Unit = {},
) : ComposioHandler {
    private val oauth = ComposioOAuth(client, now)
    private val lock = Mutex()
    private val issue = MutableStateFlow<String?>(null)
    val connectionIssue = issue.asStateFlow()

    private class Connection(
        val mcp: ComposioMcp,
        val accountId: String?,
        val manualKey: String?,
        val created: Long,
    ) {
        val id = UUID.randomUUID().toString()
        val catalog = mcp.catalog(id)

        fun matches(prefs: AppSettings, grant: ComposioGrant?): Boolean =
            prefs.composioEnabled && if (prefs.composioAccountSelected) {
                accountId != null && accountId == grant?.id
            } else {
                manualKey != null && manualKey == prefs.composioApiKey.trim()
            }
    }

    // Mutations are serialized by lock. Disabling the plugin can also cancel a
    // long-running tools/call before waiting to acquire the lock.
    @Volatile private var active: Connection? = null

    suspend fun signIn(openBrowser: suspend (String) -> Unit, verifying: () -> Unit) = withContext(Dispatchers.IO) {
        val grant = oauth.authorize(openBrowser)
        var committed = false
        var previous: ComposioGrant? = null
        try {
            ensureActive()
            verifying()
            // Verify the candidate in isolation. A rejected token must never refresh
            // or clear an existing account, even when the server returns a 401.
            val mcp = ComposioMcp(client)
            mcp.discover(ComposioAccess(grant.accessToken, account = true))
            ensureActive()
            lock.withLock {
                ensureActive()
                withContext(NonCancellable) {
                    previous = store.read()
                    store.write(grant)
                    try {
                        settings.setComposioAccountConnected(true)
                    } catch (error: Exception) {
                        store.write(previous)
                        throw error
                    }
                    committed = true
                    active = Connection(mcp, grant.id, null, now())
                    issue.value = null
                    onToolsChanged()
                }
            }
        } finally {
            if (!committed) oauth.revoke(grant) else previous?.let { oauth.revoke(it) }
        }
    }

    /** Forget the grant locally even when Composio's revocation endpoint is offline. */
    suspend fun disconnect(): Boolean = withContext(Dispatchers.IO) {
        val old = withContext(NonCancellable) {
            settings.setComposioAccountConnected(false)
            active?.mcp?.cancel()
            lock.withLock {
                val grant = store.read()
                store.write(null)
                active = null
                issue.value = null
                onToolsChanged()
                grant
            }
        }
        old == null || oauth.revoke(old)
    }

    /** Invalidate old tool handles on plugin changes, even when no chat is open. */
    suspend fun settingsChanged(settingsSnapshot: AppSettings) {
        if (!settingsSnapshot.composioEnabled) active?.mcp?.cancel()
        lock.withLock {
            val current = settings.settings.first()
            if (current.composioEnabled != settingsSnapshot.composioEnabled ||
                current.composioAccountSelected != settingsSnapshot.composioAccountSelected ||
                current.composioApiKey != settingsSnapshot.composioApiKey
            ) return@withLock
            try {
                val grant = selectedGrant(current)
                if (active?.matches(current, grant) != true) {
                    active = null
                    issue.value = null
                }
            } catch (error: Exception) {
                active = null
                issue.value = safeMessage(error)
            }
        }
    }

    // UniFFI invokes these blocking callbacks off the UI thread. No lock is held by Rust.
    override fun composioCatalog(discover: Boolean): String = runBlocking {
        lock.withLock {
            try {
                val prefs = settings.settings.first()
                val readiness = ComposioReadiness.from(
                    prefs.composioEnabled, prefs.composioApiKey, prefs.composioAccountSelected,
                )
                when (readiness.mode) {
                    ComposioKeyMode.Account, ComposioKeyMode.Sessions -> {
                        val grant = selectedGrant(prefs)
                        val cached = active?.takeIf {
                            it.matches(prefs, grant) && now() - it.created in 0..CATALOG_TTL &&
                                (grant?.refreshToken == null || grant.expiresAtMs > now() + REFRESH_MARGIN)
                        }
                        if (cached != null) return@withLock cached.catalog
                        if (!discover) return@withLock UNAVAILABLE
                        active = null
                        val key = if (grant == null) prefs.composioApiKey.trim() else null
                        val connection = authorized(grant, key) { access ->
                            val mcp = ComposioMcp(client)
                            mcp.discover(access)
                            Connection(mcp, grant?.id, key, now())
                        }
                        if (!connection.matches(settings.settings.first(), grant)) return@withLock DISABLED
                        active = connection
                        issue.value = null
                        onToolsChanged()
                        connection.catalog
                    }
                    else -> {
                        active = null
                        if (readiness.usesLegacyRestKey) LEGACY else DISABLED
                    }
                }
            } catch (error: Exception) {
                val wasActive = active != null
                active = null
                issue.value = safeMessage(error)
                if (wasActive || discover) onToolsChanged()
                UNAVAILABLE
            }
        }
    }

    override fun executeComposioTool(connectionId: String, name: String, argumentsJson: String): String = runBlocking {
        lock.withLock {
            try {
                val prefs = settings.settings.first()
                if (!prefs.composioEnabled) throw ComposioFailure("Composio is disabled.")
                val grant = selectedGrant(prefs)
                val connection = active?.takeIf { it.id == connectionId && it.matches(prefs, grant) }
                    ?: throw ComposioFailure("Composio was disabled or changed. Start a new request.")
                val args = JSONObject(argumentsJson)
                val result = authorized(grant, connection.manualKey) { access ->
                    if (!connection.matches(settings.settings.first(), grant)) {
                        throw ComposioFailure("Composio was disabled or changed.")
                    }
                    connection.mcp.execute(access, name, args)
                }
                if (!connection.matches(settings.settings.first(), grant)) {
                    throw ComposioFailure("Composio access changed. Check the result before retrying.")
                }
                result
            } catch (error: Exception) {
                if (error is ComposioFailure && error.status in listOf(401, 403, 404)) {
                    active = null
                    issue.value = safeMessage(error)
                    onToolsChanged()
                }
                JSONObject()
                    .put("isError", true)
                    .put("content", JSONArray().put(JSONObject().put("type", "text").put("text", safeMessage(error))))
                    .toString()
            }
        }
    }

    private suspend fun selectedGrant(prefs: AppSettings): ComposioGrant? {
        if (!prefs.composioAccountSelected) return null
        val grant = store.read()
        if (grant == null || (grant.expiresAtMs <= now() && grant.refreshToken == null)) {
            if (prefs.composioEnabled) settings.setComposioEnabled(false)
            if (grant != null) store.write(null)
            throw ComposioFailure(ComposioOAuth.SIGN_IN_AGAIN, 401)
        }
        return grant
    }

    /** Serialize refresh-token rotation. Only an explicit HTTP 401 permits one auth retry. */
    private suspend fun <T> authorized(
        grant: ComposioGrant?,
        key: String?,
        request: suspend (ComposioAccess) -> T,
    ): T {
        if (grant == null) return request(ComposioAccess(checkNotNull(key), account = false))
        val expiring = grant.expiresAtMs <= now() + REFRESH_MARGIN && grant.refreshToken != null
        if (!expiring) {
            try {
                return request(ComposioAccess(grant.accessToken, account = true))
            } catch (error: ComposioFailure) {
                if (error.status != 401) throw error
            }
        }
        try {
            val renewed = oauth.refresh(grant).also(store::write)
            return request(ComposioAccess(renewed.accessToken, account = true))
        } catch (error: ComposioFailure) {
            if (error.status != 401) throw error
            store.write(null)
            settings.setComposioEnabled(false)
            throw ComposioFailure(ComposioOAuth.SIGN_IN_AGAIN, 401)
        }
    }

    private companion object {
        const val REFRESH_MARGIN = 60_000L
        const val CATALOG_TTL = 30 * 60_000L
        const val DISABLED = """{"mode":"disabled"}"""
        const val LEGACY = """{"mode":"legacy"}"""
        const val UNAVAILABLE = """{"mode":"unavailable"}"""

        fun safeMessage(error: Exception): String =
            (error as? ComposioFailure)?.message
                ?: "Couldn’t verify the Composio request. Check your connection and confirm the result before retrying."
    }
}
