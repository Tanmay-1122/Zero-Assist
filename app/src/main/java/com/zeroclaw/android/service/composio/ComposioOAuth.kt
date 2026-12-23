/* Copyright 2026 Zero-Assist Community. MIT License. */
package com.zeroclaw.android.service.composio

import android.content.Context
import com.zeroclaw.android.data.SecurePrefsProvider
import com.zeroclaw.android.data.StorageHealth
import com.zeroclaw.android.data.oauth.OAuthCallbackServer
import com.zeroclaw.android.data.oauth.PkceState
import java.io.IOException
import java.util.UUID
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import okhttp3.FormBody
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject

internal const val COMPOSIO_RESOURCE = "https://connect.composio.dev/mcp"
internal val JSON_MEDIA = "application/json".toMediaType()

/** Safe to display. Never include HTTP bodies, browser parameters, or raw exception messages. */
internal class ComposioFailure(message: String, val status: Int = 0) : IOException(message)

/** One atomic encrypted record. The local id survives token rotation but changes on reauthorization. */
@Serializable
internal class ComposioGrant(
    val clientId: String,
    val accessToken: String,
    val refreshToken: String?,
    val expiresAtMs: Long,
    val id: String = UUID.randomUUID().toString(),
)

internal interface ComposioGrantStore {
    fun read(): ComposioGrant?
    fun write(grant: ComposioGrant?)
}

/** Separate from API-key preferences and the Drive sync allowlist. Access only on IO threads. */
internal class EncryptedComposioStore(context: Context) : ComposioGrantStore {
    private val prefs by lazy {
        val (encrypted, health) = SecurePrefsProvider.create(context, "composio_oauth")
        if (health == StorageHealth.Degraded) throw ComposioFailure("Secure storage is unavailable on this device.")
        encrypted
    }

    override fun read(): ComposioGrant? =
        prefs.getString("grant", null)?.let { Json.decodeFromString<ComposioGrant>(it) }

    override fun write(grant: ComposioGrant?) {
        val editor = prefs.edit()
        if (grant == null) editor.remove("grant") else editor.putString("grant", Json.encodeToString(grant))
        if (!editor.commit()) throw ComposioFailure("Couldn’t update secure storage. Please try again.")
    }
}

/**
 * Public-client endpoints from https://connect.composio.dev/.well-known/oauth-authorization-server.
 * The browser handles Google sign-in and Composio consent. The loopback port is reserved before
 * registration and is only open for this attempt. The app never receives a Google credential.
 */
internal class ComposioOAuth(
    client: OkHttpClient,
    private val now: () -> Long = System::currentTimeMillis,
) {
    private val http = client.newBuilder()
        .followRedirects(false)
        .followSslRedirects(false)
        .retryOnConnectionFailure(false)
        .callTimeout(20, TimeUnit.SECONDS)
        .build()

    suspend fun authorize(openBrowser: suspend (String) -> Unit): ComposioGrant = withContext(Dispatchers.IO) {
        val pkce = PkceState.generate()
        val server = OAuthCallbackServer(port = 0, timeoutMs = 300_000, expectedState = pkce.state)
        try {
            server.start()
            val redirect = "http://127.0.0.1:${server.boundPort}/auth/callback"
            val clientId = register(redirect)
            val url = "https://connect.composio.dev/oauth/authorize".toHttpUrl().newBuilder()
                .addQueryParameter("response_type", "code")
                .addQueryParameter("client_id", clientId)
                .addQueryParameter("redirect_uri", redirect)
                .addQueryParameter("resource", COMPOSIO_RESOURCE)
                .addQueryParameter("scope", SCOPE)
                .addQueryParameter("prompt", "consent")
                .addQueryParameter("state", pkce.state)
                .addQueryParameter("code_challenge_method", "S256")
                .addQueryParameter("code_challenge", pkce.codeChallenge)
                .build()
            ensureActive()
            openBrowser(url.toString())
            val result = server.awaitCallback() ?: throw ComposioFailure("Sign-in timed out. Please try again.")
            if (result.denied || result.state != pkce.state) throw ComposioFailure("Composio sign-in was canceled.")
            val form = FormBody.Builder()
                .add("grant_type", "authorization_code")
                .add("redirect_uri", redirect)
                .add("code", result.code)
                .add("code_verifier", pkce.codeVerifier)
            requestGrant(clientId, form, null)
        } finally {
            server.stop()
        }
    }

    private fun register(redirect: String): String {
        val registration = JSONObject()
            .put("client_name", "Zero-Assist")
            .put("redirect_uris", JSONArray().put(redirect))
            .put("grant_types", JSONArray().put("authorization_code").put("refresh_token"))
            .put("response_types", JSONArray().put("code"))
            .put("token_endpoint_auth_method", "none")
            .put("scope", SCOPE)
        val result = post("register", registration.toString().toRequestBody(JSON_MEDIA))
        if (result.optString("token_endpoint_auth_method", "none") != "none") {
            throw ComposioFailure("Composio didn’t accept a mobile sign-in. Please try again.")
        }
        return result.nonBlank("client_id") ?: throw ComposioFailure("Composio couldn’t start sign-in.")
    }

    fun refresh(grant: ComposioGrant): ComposioGrant {
        val refresh = grant.refreshToken ?: throw ComposioFailure(SIGN_IN_AGAIN, 401)
        val form = FormBody.Builder().add("grant_type", "refresh_token").add("refresh_token", refresh)
        return requestGrant(grant.clientId, form, grant)
    }

    private fun requestGrant(clientId: String, form: FormBody.Builder, prior: ComposioGrant?): ComposioGrant {
        val response = post("token", form.add("client_id", clientId).add("resource", COMPOSIO_RESOURCE).build())
        val access = response.nonBlank("access_token")
        if (access == null || !response.optString("token_type").equals("Bearer", ignoreCase = true) ||
            access.any { it.code !in 33..126 }
        ) {
            throw ComposioFailure("Composio returned an invalid authorization. Try signing in again.")
        }
        val lifetime = response.optLong("expires_in", 3600).coerceIn(1, 31_536_000)
        return ComposioGrant(
            clientId, access, response.nonBlank("refresh_token") ?: prior?.refreshToken,
            now() + lifetime * 1000, prior?.id ?: UUID.randomUUID().toString(),
        )
    }

    /** Best effort after local disconnect. Public-client revocation is advertised by login.composio.dev. */
    fun revoke(grant: ComposioGrant): Boolean {
        val form = FormBody.Builder()
            .add("client_id", grant.clientId)
            .add("token", grant.refreshToken ?: grant.accessToken)
            .add("token_type_hint", if (grant.refreshToken == null) "access_token" else "refresh_token")
            .build()
        return runCatching { post("revoke", form) }.isSuccess
    }

    private fun post(operation: String, body: RequestBody): JSONObject {
        val request = Request.Builder().url("https://login.composio.dev/oauth2/$operation")
            .header("Accept", "application/json").post(body).build()
        return http.newCall(request).execute().use { response ->
            if (!response.isSuccessful) {
                if (operation == "token" && response.code in listOf(400, 401) &&
                    runCatching { JSONObject(response.peekBody(8192).string()).optString("error") }
                        .getOrNull() in setOf("invalid_grant", "invalid_client")
                ) {
                    throw ComposioFailure(SIGN_IN_AGAIN, 401)
                }
                throw ComposioFailure("Composio couldn’t complete sign-in (HTTP ${response.code}).")
            }
            if (operation == "revoke") JSONObject() else JSONObject(response.body?.string().orEmpty())
        }
    }

    companion object {
        const val SIGN_IN_AGAIN = "Your Composio authorization expired. Sign in again in Plugins → Composio."
        private const val SCOPE = "openid offline_access"
    }
}

internal fun JSONObject.nonBlank(key: String): String? = (opt(key) as? String)?.takeIf { it.isNotBlank() }
