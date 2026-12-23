/*
 * Copyright 2026 Zero-Assist Community
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 */

package com.zeroclaw.android.service.sandbox

import com.zeroclaw.android.model.ToolSpec
import com.zeroclaw.android.service.AppOwnedToolCatalog

private const val ACCOUNT_BROWSER_DESCRIPTION =
    "Operate the logged-in browser in the isolated Account Sandbox (for example Instagram Web). " +
        "Only DOM-based browser actions are exposed; no shell access to the authenticated profile. " +
        "Call snapshot first to get URL, visible text, and element refs (e0, e1, ...); refs are ephemeral. " +
        "Navigate only to allowlisted http(s) URLs. Use click/fill/type/press/scroll with refs, and screenshot " +
        "when the page needs visual inspection (screenshots are returned as images). " +
        "When challenge=true (login, 2FA, captcha, checkpoint), stop and ask the user to complete it manually in " +
        "Plugins -> Account Sandbox -> Virtual Desktop; never ask for passwords or one-time codes in chat. " +
        "Before sending messages/comments/posts, first try the action; if the result has requires_confirmation=true, " +
        "call action=request_confirmation with the exact recipient and exact content. The app shows a confirmation " +
        "card to the user. Only after the user confirms do you receive a single-use confirmation_token; then retry " +
        "the same click/press with confirmed=true and confirmation_token. Never fabricate confirmation."

private const val ACCOUNT_DESKTOP_DESCRIPTION =
    "Low-level control of the Account Sandbox virtual desktop (1440x900). Use mainly for manual takeover flows " +
        "(login, 2FA, captcha) performed by the user in Virtual Desktop, or as a fallback when DOM actions cannot " +
        "reach a control. Actions: status, screenshot, click, type, key, scroll. Coordinates use the 1440x900 " +
        "screenshot space. Never ask for passwords, one-time codes, or captcha in chat; ask the user to complete " +
        "those manually. Confirm exact recipient and content before sending messages/comments/posts."

private const val ACCOUNT_BROWSER_PARAMS_JSON = """{
  "type": "object",
  "properties": {
    "action": {"type": "string", "enum": ["status", "navigate", "snapshot", "click", "fill", "type", "press", "scroll", "screenshot", "get_text", "back", "forward", "reload", "wait", "request_confirmation"], "description": "Browser action to perform. request_confirmation shows a confirmation card for the exact recipient and content."},
    "url": {"type": "string", "description": "Absolute http(s) URL for navigate. Must match the account sandbox domain allowlist."},
    "ref": {"type": "string", "description": "Element ref from the latest snapshot (e0, e1, ...)."},
    "selector": {"type": "string", "description": "Optional CSS selector fallback."},
    "text": {"type": "string", "description": "Text to enter for fill/type."},
    "key": {"type": "string", "description": "Key for press (Enter, Tab, Escape, Backspace, Delete, arrows, Space, or one character)."},
    "delta_y": {"type": "integer", "description": "Vertical scroll delta (default 600, range -3000..3000)."},
    "x": {"type": "integer", "description": "Optional viewport x coordinate for scroll."},
    "y": {"type": "integer", "description": "Optional viewport y coordinate for scroll."},
    "ms": {"type": "integer", "description": "Wait duration in milliseconds (max 15000)."},
    "confirmed": {"type": "boolean", "description": "Set true only together with a valid confirmation_token from request_confirmation."},
    "confirmation_token": {"type": "string", "description": "Single-use token returned by request_confirmation after the user approved the exact action."},
    "recipient": {"type": "string", "description": "For request_confirmation: exact recipient (handle/name/email/chat title)."},
    "content": {"type": "string", "description": "For request_confirmation: exact message/comment/post/action content."}
  },
  "required": ["action"],
  "additionalProperties": false
}"""

private const val ACCOUNT_DESKTOP_PARAMS_JSON = """{
  "type": "object",
  "properties": {
    "action": {"type": "string", "enum": ["status", "screenshot", "click", "type", "key", "scroll"], "description": "Virtual desktop action to perform"},
    "x": {"type": "integer", "minimum": 0, "maximum": 1440, "description": "Click x coordinate in the 1440x900 screenshot."},
    "y": {"type": "integer", "minimum": 0, "maximum": 900, "description": "Click y coordinate in the 1440x900 screenshot."},
    "text": {"type": "string", "description": "Text to type into the focused control."},
    "key": {"type": "string", "description": "Key to press."},
    "delta_y": {"type": "integer", "description": "Vertical scroll delta (default 600)."},
    "confirmed": {"type": "boolean", "description": "Set true only together with a valid confirmation_token from account_browser request_confirmation."},
    "confirmation_token": {"type": "string", "description": "Single-use token from account_browser request_confirmation."}
  },
  "required": ["action"],
  "additionalProperties": false
}"""

/**
 * [AppOwnedToolCatalog] for the optional account sandbox plugin.
 *
 * Advertises `account_browser` and `account_desktop` to the daemon tool
 * browser. The Rust session layer registers the same tools only when
 * `ZERO_ASSIST_ACCOUNT_SANDBOX_ENABLED` is published from settings.
 */
class AccountSandboxToolCatalog(
    private val accountSandboxManager: AccountSandboxManager,
) : AppOwnedToolCatalog {
    @Volatile private var pluginEnabled: Boolean = false

    fun setPluginEnabled(enabled: Boolean) {
        pluginEnabled = enabled
    }

    override suspend fun listTools(): List<ToolSpec> {
        val installed = accountSandboxManager.isGuiStackInstalled()
        val active = pluginEnabled && installed
        val inactiveReason = when {
            !pluginEnabled -> "Account Sandbox plugin is disabled. Enable it in Plugins."
            !installed -> "Account Sandbox GUI/browser stack is not installed. Tap Install in Account Sandbox settings."
            else -> ""
        }
        return listOf(
            ToolSpec(
                name = "account_browser",
                description = ACCOUNT_BROWSER_DESCRIPTION,
                source = "account-sandbox",
                parametersJson = ACCOUNT_BROWSER_PARAMS_JSON,
                isActive = active,
                inactiveReason = inactiveReason,
            ),
            ToolSpec(
                name = "account_desktop",
                description = ACCOUNT_DESKTOP_DESCRIPTION,
                source = "account-sandbox",
                parametersJson = ACCOUNT_DESKTOP_PARAMS_JSON,
                isActive = active,
                inactiveReason = inactiveReason,
            ),
        )
    }
}
