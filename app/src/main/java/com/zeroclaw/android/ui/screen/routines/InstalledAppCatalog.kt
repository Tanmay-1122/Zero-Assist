/*
 * Copyright 2026 Zero-Assist Community
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 */

package com.zeroclaw.android.ui.screen.routines

import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.core.graphics.drawable.toBitmap

/** One launchable application shown in the routine app picker. */
data class InstalledAppOption(
    val packageName: String,
    val label: String,
    val icon: ImageBitmap? = null,
)

/**
 * Loads launchable applications for the app-open routine trigger picker.
 *
 * Uses the `ACTION_MAIN` / `CATEGORY_LAUNCHER` query backed by the manifest
 * `<queries>` entry so it works on Android 11+ package visibility rules.
 */
object InstalledAppCatalog {
    private const val ICON_SIZE_PX = 96

    /**
     * Returns one entry per launchable package, sorted by display label.
     *
     * @param packageManager Package manager used to resolve launcher activities.
     */
    fun loadLauncherApps(packageManager: PackageManager): List<InstalledAppOption> {
        val intent =
            Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val resolved =
            runCatching { packageManager.queryIntentActivities(intent, 0) }
                .getOrDefault(emptyList())
        return resolved
            .mapNotNull { info ->
                val appInfo = info.activityInfo?.applicationInfo ?: return@mapNotNull null
                toOption(packageManager, appInfo)
            }
            .distinctBy { it.packageName }
            .sortedBy { it.label.lowercase() }
    }

    private fun toOption(
        packageManager: PackageManager,
        appInfo: ApplicationInfo,
    ): InstalledAppOption? {
        val packageName = appInfo.packageName ?: return null
        val label =
            runCatching { appInfo.loadLabel(packageManager).toString() }
                .getOrNull()
                ?.takeIf { it.isNotBlank() }
                ?: packageName
        val icon =
            runCatching {
                appInfo
                    .loadIcon(packageManager)
                    .toBitmap(ICON_SIZE_PX, ICON_SIZE_PX)
                    .asImageBitmap()
            }.getOrNull()
        return InstalledAppOption(packageName = packageName, label = label, icon = icon)
    }
}
