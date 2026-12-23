/*
 * Copyright 2026 Zero-Assist Community
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 */

package com.zeroclaw.android.network

import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import java.util.concurrent.TimeUnit
import okhttp3.Interceptor
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class AppHttpClientFactoryTest {
    @Test
    fun createUsesConfiguredTimeouts() {
        val client = AppHttpClientFactory.create()

        assertEquals(
            TimeUnit.SECONDS.toMillis(AppHttpClientFactory.CONNECT_TIMEOUT_SECONDS).toInt(),
            client.connectTimeoutMillis,
        )
        assertEquals(
            TimeUnit.SECONDS.toMillis(AppHttpClientFactory.READ_TIMEOUT_SECONDS).toInt(),
            client.readTimeoutMillis,
        )
    }

    @Test
    fun createAddsDefaultUserAgentWhenMissing() {
        val request = Request.Builder().url("https://upload.wikimedia.org/example.jpg").build()
        val captured = slot<Request>()
        val chain = fakeChain(request, captured)
        val client = AppHttpClientFactory.create()

        client.interceptors.forEach { interceptor -> interceptor.intercept(chain) }

        assertEquals(AppHttpClientFactory.DEFAULT_USER_AGENT, captured.captured.header("User-Agent"))
        assertEquals("Zero-Assist/1.0 (Android)", AppHttpClientFactory.DEFAULT_USER_AGENT)
    }

    @Test
    fun createPreservesExplicitUserAgent() {
        val request =
            Request
                .Builder()
                .url("https://upload.wikimedia.org/example.jpg")
                .header("User-Agent", "CustomAgent/2.0")
                .build()
        val captured = slot<Request>()
        val chain = fakeChain(request, captured)
        val client = AppHttpClientFactory.create()

        client.interceptors.forEach { interceptor -> interceptor.intercept(chain) }

        assertEquals("CustomAgent/2.0", captured.captured.header("User-Agent"))
    }

    private fun fakeChain(
        request: Request,
        captured: io.mockk.CapturingSlot<Request>,
    ): Interceptor.Chain {
        val chain = mockk<Interceptor.Chain>()
        every { chain.request() } returns request
        every { chain.proceed(capture(captured)) } answers {
            Response
                .Builder()
                .request(captured.captured)
                .protocol(Protocol.HTTP_1_1)
                .code(200)
                .message("OK")
                .build()
        }
        return chain
    }
}
