/*
 * Copyright 2026 Zero-Assist Community
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 */

package com.zeroclaw.android.service.sandbox

import com.zeroclaw.android.model.ToolSpec
import com.zeroclaw.android.service.AppOwnedToolCatalog

private const val LINUX_DESKTOP_DESCRIPTION =
    "Control the optional XFCE Linux desktop running in the Linux sandbox on a private 1440x900 virtual " +
        "display. Use it to open and operate desktop GUI applications (file manager, text editor, image viewer, " +
        "terminal, archiver) with mouse and keyboard input. Actions: status, screenshot, click, type, key, scroll, " +
        "drag, launch. Coordinates use the 1440x900 screenshot space. Start with a screenshot or status, then click " +
        "or type into the focused window. Screenshots are returned as images. The desktop only shares the sandbox " +
        "rootfs; it has no access to the user's real files or the logged-in Account Sandbox browser."

private const val LINUX_DESKTOP_PARAMS_JSON = """{
  "type": "object",
  "properties": {
    "action": {"type": "string", "enum": ["status", "screenshot", "click", "type", "key", "scroll", "drag", "launch"], "description": "Linux desktop action to perform."},
    "x": {"type": "integer", "minimum": 0, "maximum": 1440, "description": "X coordinate in the 1440x900 desktop screenshot."},
    "y": {"type": "integer", "minimum": 0, "maximum": 900, "description": "Y coordinate in the 1440x900 desktop screenshot."},
    "x1": {"type": "integer", "minimum": 0, "maximum": 1440, "description": "Drag start X coordinate."},
    "y1": {"type": "integer", "minimum": 0, "maximum": 900, "description": "Drag start Y coordinate."},
    "x2": {"type": "integer", "minimum": 0, "maximum": 1440, "description": "Drag end X coordinate."},
    "y2": {"type": "integer", "minimum": 0, "maximum": 900, "description": "Drag end Y coordinate."},
    "button": {"type": "string", "enum": ["left", "right", "middle"], "description": "Mouse button for click (default left)."},
    "double": {"type": "boolean", "description": "Set true to double-click at x,y."},
    "text": {"type": "string", "description": "Text to type into the focused window."},
    "key": {"type": "string", "description": "Key to press (Enter, Tab, Escape, Backspace, Delete, arrows, Space, Home, End, PageUp, PageDown, or one character)."},
    "delta_y": {"type": "integer", "description": "Vertical scroll delta (negative up, positive down, range -3000..3000)."},
    "command": {"type": "string", "description": "Command or application to launch inside the desktop (for example xfce4-terminal, thunar, mousepad, ristretto, xarchiver)."}
  },
  "required": ["action"],
  "additionalProperties": false
}"""

/**
 * [AppOwnedToolCatalog] for the optional Linux Desktop (XFCE) plugin.
 *
 * Advertises `linux_desktop` to the daemon tool browser. The Rust session
 * layer registers the same tool only when `ZERO_ASSIST_LINUX_DESKTOP_ENABLED`
 * is published from settings.
 */
class LinuxDesktopToolCatalog(
    private val linuxDesktopManager: LinuxDesktopManager,
) : AppOwnedToolCatalog {
    @Volatile private var pluginEnabled: Boolean = false

    fun setPluginEnabled(enabled: Boolean) {
        pluginEnabled = enabled
    }

    override suspend fun listTools(): List<ToolSpec> {
        val installed = linuxDesktopManager.isGuiStackInstalled()
        val active = pluginEnabled && installed
        val inactiveReason = when {
            !pluginEnabled -> "Linux Desktop plugin is disabled. Enable it in Plugins."
            !installed -> "Linux Desktop GUI stack is not installed. Tap Install in Linux Desktop settings."
            else -> ""
        }
        return listOf(
            ToolSpec(
                name = "linux_desktop",
                description = LINUX_DESKTOP_DESCRIPTION,
                source = "linux-desktop",
                parametersJson = LINUX_DESKTOP_PARAMS_JSON,
                isActive = active,
                inactiveReason = inactiveReason,
            ),
        )
    }
}
