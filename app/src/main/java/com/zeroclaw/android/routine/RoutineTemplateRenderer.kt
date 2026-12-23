/*
 * Copyright 2026 Zero-Assist Community
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 */

package com.zeroclaw.android.routine

/**
 * Renders `{{variable}}` placeholders in routine prompt templates.
 *
 * Supported syntax uses double braces with optional whitespace around the
 * variable name (for example `{{date}}` or `{{ trigger.package }}`). Unknown
 * placeholders are left untouched so misconfigured prompts stay visible.
 */
object RoutineTemplateRenderer {
    private val TOKEN_REGEX = Regex("\\{\\{\\s*([A-Za-z0-9_.-]+)\\s*\\}\\}")

    /** Replaces known placeholders in [template] with values from [values]. */
    fun render(
        template: String,
        values: Map<String, String>,
    ): String =
        TOKEN_REGEX.replace(template) { match ->
            val key = match.groupValues[1]
            values[key] ?: match.value
        }

    /** Returns the distinct placeholder names referenced by [template]. */
    fun variablesUsed(template: String): Set<String> =
        TOKEN_REGEX
            .findAll(template)
            .map { it.groupValues[1] }
            .toSet()
}
