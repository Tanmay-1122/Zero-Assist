/*
 * Copyright 2026 Zero-Assist Community
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 */

package com.zeroclaw.android.service.routine

import android.util.Log
import java.util.concurrent.CopyOnWriteArrayList

/**
 * In-process bridge that forwards foreground app changes from the accessibility
 * service to routine app-open triggers.
 *
 * [com.zeroclaw.android.service.devicecontrol.DeviceControlAccessibilityService]
 * reports package changes on the main thread. Listeners must return quickly and
 * do persistence or WorkManager scheduling asynchronously.
 */
object AppOpenTriggerHub {
    /** Receives foreground package transitions. */
    fun interface Listener {
        /**
         * Called when [packageName] becomes the foreground app.
         *
         * @param packageName Foreground application package name.
         */
        fun onForegroundPackage(packageName: String)
    }

    private const val TAG = "AppOpenTriggerHub"

    private val listeners = CopyOnWriteArrayList<Listener>()

    /**
     * Registers [listener] for foreground package transitions.
     *
     * Duplicate registrations of the same listener instance are ignored.
     */
    fun register(listener: Listener) {
        listeners.addIfAbsent(listener)
    }

    /** Unregisters [listener] if previously registered. */
    fun unregister(listener: Listener) {
        listeners.remove(listener)
    }

    /**
     * Notifies all listeners that [packageName] moved to the foreground.
     *
     * Blank packages are ignored. Listener failures are logged and isolated so
     * one faulty listener cannot block the others or the accessibility service.
     */
    fun onForegroundPackage(packageName: String) {
        if (packageName.isBlank()) return
        listeners.forEach { listener ->
            try {
                listener.onForegroundPackage(packageName)
            } catch (error: RuntimeException) {
                Log.w(TAG, "App-open listener failed for $packageName", error)
            }
        }
    }
}
