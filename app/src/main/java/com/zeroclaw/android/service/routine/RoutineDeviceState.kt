/*
 * Copyright 2026 Zero-Assist Community
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 */

package com.zeroclaw.android.service.routine

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.BatteryManager
import androidx.core.app.NotificationManagerCompat

/**
 * Snapshot of device state used to evaluate execution-time constraints.
 *
 * @property isCharging Whether the device is charging, or null when unknown.
 * @property isNetworkAvailable Whether an internet-capable network is active, or null when unknown.
 * @property hasNotificationAccess Whether notification-listener access is granted, or null when unknown.
 */
data class RoutineDeviceState(
    val isCharging: Boolean? = null,
    val isNetworkAvailable: Boolean? = null,
    val hasNotificationAccess: Boolean? = null,
)

/** Reads the current [RoutineDeviceState] from Android system services. */
object AndroidRoutineDeviceState {
    /**
     * Reads charging, network, and notification-listener access state.
     *
     * @param context Any application context.
     */
    @Suppress("TooGenericExceptionCaught")
    fun read(context: Context): RoutineDeviceState {
        val isCharging =
            runCatching {
                val batteryManager =
                    context.getSystemService(Context.BATTERY_SERVICE) as? BatteryManager
                batteryManager?.isCharging
            }.getOrNull()

        val isNetworkAvailable =
            runCatching {
                val connectivityManager =
                    context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
                val network = connectivityManager?.activeNetwork ?: return@runCatching false
                val capabilities = connectivityManager.getNetworkCapabilities(network)
                capabilities?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) == true
            }.getOrNull()

        val hasNotificationAccess =
            runCatching {
                NotificationManagerCompat
                    .getEnabledListenerPackages(context)
                    .contains(context.packageName)
            }.getOrNull()

        return RoutineDeviceState(
            isCharging = isCharging,
            isNetworkAvailable = isNetworkAvailable,
            hasNotificationAccess = hasNotificationAccess,
        )
    }
}
