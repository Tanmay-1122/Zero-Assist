/*
 * Copyright 2026 Zero-Assist Community
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 */

package com.zeroclaw.android.ui.component

import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.zeroclaw.android.data.ProviderRegistry
import com.zeroclaw.android.model.ProviderInfo

/** Default size for model badges shown alongside model names. */
private val ModelIconSize = 24.dp

/**
 * Badge showing the logo of the model family (or its provider) next to a model name.
 *
 * Model names are matched to their vendor family first (for example
 * `anthropic/claude-sonnet-4-6` resolves to Anthropic), then fall back to
 * [providerId]. Unknown models display an initial-letter badge so every entry
 * still has a visible visual marker.
 *
 * @param model Model name or identifier (e.g. "gpt-5.2", "claude-sonnet-4-6").
 * @param modifier Modifier applied to the badge root.
 * @param providerId Currently selected provider ID used as a fallback.
 * @param size Width and height of the badge.
 * @param shape Clip shape applied to the badge.
 */
@Composable
fun ModelIcon(
    model: String,
    modifier: Modifier = Modifier,
    providerId: String = "",
    size: Dp = ModelIconSize,
    shape: Shape = CircleShape,
) {
    val provider = providerForModel(model, providerId)
    val imageUrl = provider?.iconUrl.orEmpty()
    val label =
        if (provider == null) {
            model.ifBlank { providerId }
        } else if (imageUrl.isNotBlank()) {
            provider.displayName
        } else {
            model.ifBlank { provider.displayName }
        }

    LogoBadge(
        label = label,
        imageUrl = imageUrl,
        modifier = modifier,
        size = size,
        shape = shape,
        backgroundColor = MaterialTheme.colorScheme.secondaryContainer,
        contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
        textStyle = MaterialTheme.typography.labelSmall,
    )
}

/**
 * Resolves the provider used to render a logo for [model].
 *
 * Model-family keywords take precedence over the selected provider so that
 * multi-vendor aggregators (such as OpenRouter) show the matching vendor logo
 * for each suggestion. If the model family is unknown, [providerId] is used.
 *
 * @param model Model name or identifier.
 * @param providerId Fallback provider ID.
 * @return Matching [ProviderInfo], or null if neither resolves.
 */
internal fun providerForModel(
    model: String,
    providerId: String = "",
): ProviderInfo? {
    inferProviderIdForModel(model)?.let { inferredId ->
        ProviderRegistry.findById(inferredId)?.let { return it }
    }
    return ProviderRegistry.findById(providerId)
}

/**
 * Infers a [ProviderRegistry] provider ID from a model name's family keywords.
 *
 * Handles vendor-prefixed identifiers such as `openai/gpt-4o` or
 * `anthropic/claude-sonnet-4-6` by inspecting the segment after the last slash.
 *
 * @param model Model name or identifier.
 * @return Provider ID, or null when the family is unknown.
 */
internal fun inferProviderIdForModel(model: String): String? {
    val normalized = model.trim().lowercase().substringAfterLast('/')
    if (normalized.isEmpty()) return null

    return when {
        normalized.hasAnyPrefix(
            "gpt",
            "chatgpt",
            "codex",
            "o1",
            "o3",
            "o4",
            "dall-e",
            "whisper",
            "text-embedding",
        ) -> "openai"
        normalized.startsWith("claude") -> "anthropic"
        normalized.hasAnyPrefix(
            "gemini",
            "gemma",
            "palm",
            "imagen",
            "veo",
        ) -> "google-gemini"
        normalized.hasAnyPrefix(
            "mistral",
            "mixtral",
            "codestral",
            "devstral",
            "magistral",
            "pixtral",
            "ministral",
        ) -> "mistral"
        normalized.startsWith("grok") -> "xai"
        normalized.hasAnyPrefix("qwen", "qwq", "qvq") -> "qwen"
        normalized.startsWith("deepseek") -> "deepseek"
        normalized.startsWith("sonar") -> "perplexity"
        normalized.hasAnyPrefix("command") -> "cohere"
        normalized.hasAnyPrefix("kimi", "moonshot") -> "moonshot"
        normalized.hasAnyPrefix("minimax", "abab") -> "minimax"
        normalized.hasAnyPrefix("glm", "chatglm") -> "glm"
        normalized.hasAnyPrefix("ernie") -> "qianfan"
        else -> null
    }
}

/**
 * Returns true when this string starts with any of the supplied [prefixes].
 *
 * @param prefixes Candidate prefixes.
 */
private fun String.hasAnyPrefix(vararg prefixes: String): Boolean =
    prefixes.any { startsWith(it) }
