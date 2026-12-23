/*
 * Copyright 2026 Zero-Assist Community
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 */

package com.zeroclaw.android.ui.component

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test

/**
 * Unit tests for model-to-provider logo inference in [ModelIcon.kt].
 */
@DisplayName("ModelIcon provider inference")
class ModelIconTest {
    @Test
    @DisplayName("infers vendor families from model name prefixes")
    fun `infers vendor families from model name prefixes`() {
        assertEquals("openai", inferProviderIdForModel("gpt-5.2"))
        assertEquals("openai", inferProviderIdForModel("openai/o3-mini"))
        assertEquals("anthropic", inferProviderIdForModel("claude-sonnet-4-6"))
        assertEquals("anthropic", inferProviderIdForModel("anthropic/claude-opus-4-1"))
        assertEquals("google-gemini", inferProviderIdForModel("gemini-2.5-pro"))
        assertEquals("mistral", inferProviderIdForModel("mistral-large-latest"))
        assertEquals("xai", inferProviderIdForModel("grok-4"))
        assertEquals("qwen", inferProviderIdForModel("qwen3-235b"))
        assertEquals("deepseek", inferProviderIdForModel("deepseek-r1"))
        assertEquals("perplexity", inferProviderIdForModel("sonar-pro"))
        assertEquals("cohere", inferProviderIdForModel("command-r-plus"))
        assertEquals("moonshot", inferProviderIdForModel("kimi-k2"))
        assertEquals("minimax", inferProviderIdForModel("minimax-m2"))
        assertEquals("glm", inferProviderIdForModel("glm-4.6"))
        assertEquals("qianfan", inferProviderIdForModel("ernie-4.5"))
    }

    @Test
    @DisplayName("ignores casing, vendor prefixes, and surrounding whitespace")
    fun `ignores casing, vendor prefixes, and surrounding whitespace`() {
        assertEquals("anthropic", inferProviderIdForModel("  Anthropic/Claude-3.7-Sonnet  "))
        assertEquals("openai", inferProviderIdForModel("GPT-4.1-mini"))
    }

    @Test
    @DisplayName("returns null for unknown or blank model names")
    fun `returns null for unknown or blank model names`() {
        assertNull(inferProviderIdForModel("llama3.2"))
        assertNull(inferProviderIdForModel("phi-4"))
        assertNull(inferProviderIdForModel(""))
        assertNull(inferProviderIdForModel("   "))
        assertNull(inferProviderIdForModel("openai/"))
    }

    @Test
    @DisplayName("prefers inferred model family over selected aggregator provider")
    fun `prefers inferred model family over selected aggregator provider`() {
        assertEquals(
            "anthropic",
            providerForModel("anthropic/claude-sonnet-4-6", providerId = "openrouter")?.id,
        )
        assertEquals(
            "openai",
            providerForModel("openai/gpt-5.2", providerId = "openrouter")?.id,
        )
    }

    @Test
    @DisplayName("falls back to selected provider for unknown model families")
    fun `falls back to selected provider for unknown model families`() {
        assertEquals("ollama", providerForModel("llama3.2", providerId = "ollama")?.id)
        assertEquals("on-device", providerForModel("", providerId = "on-device")?.id)
        assertNull(providerForModel("llama3.2", providerId = ""))
        assertNull(providerForModel("llama3.2", providerId = "unknown-provider"))
    }
}
