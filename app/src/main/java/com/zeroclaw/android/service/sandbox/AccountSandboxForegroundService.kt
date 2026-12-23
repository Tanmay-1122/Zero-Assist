/*
 * Copyright 2026 Zero-Assist Community
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 */

package com.zeroclaw.android.service.sandbox

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.zeroclaw.android.R
import com.zeroclaw.android.ZeroClawApplication
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/**
 * Foreground notification shown while the optional account sandbox browser is
 * running, so Android keeps the session alive and the user can always see and
 * stop it.
 */
class AccountSandboxForegroundService : Service() {
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onStartCommand(
        intent: Intent?,
        flags: Int,
        startId: Int,
    ): Int {
        if (intent?.action == ACTION_STOP) {
            val app = applicationContext as? ZeroClawApplication
            serviceScope.launch {
                runCatching { app?.accountSandboxManager?.stop() }
                stopForegroundCompat()
                stopSelf()
            }
            return START_NOT_STICKY
        }
        startForegroundCompat(buildNotification())
        return START_NOT_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        serviceScope.cancel()
        stopForegroundCompat()
        super.onDestroy()
    }

    private fun startForegroundCompat(notification: Notification) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE,
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    private fun stopForegroundCompat() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            stopForeground(STOP_FOREGROUND_REMOVE)
        } else {
            @Suppress("DEPRECATION")
            stopForeground(true)
        }
    }

    private fun buildNotification(): Notification {
        val manager = getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && manager != null) {
            val channel =
                NotificationChannel(
                    CHANNEL_ID,
                    "Account Sandbox",
                    NotificationManager.IMPORTANCE_LOW,
                ).apply {
                    description = "Shown while the logged-in account browser is running"
                }
            manager.createNotificationChannel(channel)
        }
        val launchIntent = packageManager.getLaunchIntentForPackage(packageName)
        val openPendingIntent =
            if (launchIntent != null) {
                PendingIntent.getActivity(
                    this,
                    0,
                    launchIntent,
                    PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
                )
            } else {
                null
            }
        val stopIntent =
            Intent(this, AccountSandboxForegroundService::class.java).setAction(ACTION_STOP)
        val stopPendingIntent =
            PendingIntent.getService(
                this,
                1,
                stopIntent,
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
        return NotificationCompat
            .Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle("Account Sandbox is running")
            .setContentText("Chromium is active on the virtual display. Tap Stop to end the session.")
            .setOngoing(true)
            .apply { if (openPendingIntent != null) setContentIntent(openPendingIntent) }
            .addAction(0, "Stop", stopPendingIntent)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .build()
    }

    companion object {
        /** Intent action that stops the account browser and the service. */
        const val ACTION_STOP = "com.zeroclaw.android.action.STOP_ACCOUNT_SANDBOX"

        private const val CHANNEL_ID = "zero_assist_account_sandbox"
        private const val NOTIFICATION_ID = 8043

        /** Starts the foreground service, ignoring background-start restrictions. */
        fun start(context: Context) {
            runCatching {
                ContextCompat.startForegroundService(
                    context,
                    Intent(context, AccountSandboxForegroundService::class.java),
                )
            }
        }

        /** Stops the foreground service. */
        fun stop(context: Context) {
            runCatching {
                context.stopService(Intent(context, AccountSandboxForegroundService::class.java))
            }
        }
    }
}
