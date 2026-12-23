/*
 * Copyright 2026 Zero-Assist Community
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 */

package com.zeroclaw.android.data.oauth

import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64

/**
 * PKCE (Proof Key for Code Exchange) state container for the OAuth 2.0
 * authorization code flow.
 *
 * Generated once per browser login. Only the challenge and state travel
 * through the browser; the verifier is reserved for token exchange.
 *
 * @property codeVerifier Cryptographically random base64url-encoded string
 *   (64 random bytes). Sent to the token endpoint to prove possession.
 * @property codeChallenge SHA-256 hash of [codeVerifier], base64url-encoded
 *   without padding. Included in the authorization URL.
 * @property state Random nonce for CSRF protection. Verified when the
 *   authorization server redirects back to the callback URI.
 */
data class PkceState(
    val codeVerifier: String,
    val codeChallenge: String,
    val state: String,
) {
    override fun toString(): String = "PkceState(REDACTED)"

    internal companion object {
        fun generate(): PkceState {
            val random = SecureRandom()
            val encoder = Base64.getUrlEncoder().withoutPadding()
            val verifier = encoder.encodeToString(ByteArray(64).also(random::nextBytes))
            val challenge = MessageDigest.getInstance("SHA-256").digest(verifier.toByteArray())
            val nonce = encoder.encodeToString(ByteArray(24).also(random::nextBytes))
            return PkceState(verifier, encoder.encodeToString(challenge), nonce)
        }
    }
}
