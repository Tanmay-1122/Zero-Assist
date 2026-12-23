package com.zeroclaw.android.service.devicecontrol

import android.content.Context
import android.os.PowerManager
import android.util.Log

/**
 * Keeps the display awake for the duration of a device-control session.
 *
 * Planner calls can legitimately take 10–30 seconds. During that time the
 * phone's normal screen timeout can dim/doze the display, which makes
 * accessibility window roots disappear and produces zero-node snapshots.
 * A session-scoped wake lock prevents that without drawing any overlay.
 */
internal object DeviceControlScreenWakeLock {
    private const val TAG = "DeviceControlWakeLock"
    private const val WAKE_LOCK_TAG = "ZeroAssist:DeviceControl"
    private const val WAKE_LOCK_TIMEOUT_MS = 15 * 60 * 1000L

    @Suppress("DEPRECATION")
    fun acquire(context: Context): PowerManager.WakeLock? {
        val powerManager = context.getSystemService(Context.POWER_SERVICE) as? PowerManager
            ?: return null
        return try {
            val flags = PowerManager.SCREEN_BRIGHT_WAKE_LOCK or
                PowerManager.ACQUIRE_CAUSES_WAKEUP or
                PowerManager.ON_AFTER_RELEASE
            powerManager.newWakeLock(flags, WAKE_LOCK_TAG).apply {
                setReferenceCounted(false)
                acquire(WAKE_LOCK_TIMEOUT_MS)
            }.also {
                Log.d(TAG, "screen wake lock acquired (timeout=${WAKE_LOCK_TIMEOUT_MS}ms)")
            }
        } catch (t: Throwable) {
            Log.w(TAG, "screen wake lock unavailable: ${t::class.simpleName}: ${t.message}")
            null
        }
    }

    fun release(wakeLock: PowerManager.WakeLock?) {
        if (wakeLock == null) return
        try {
            if (wakeLock.isHeld) {
                wakeLock.release()
                Log.d(TAG, "screen wake lock released")
            }
        } catch (t: Throwable) {
            Log.w(TAG, "screen wake lock release failed: ${t.message}")
        }
    }
}
