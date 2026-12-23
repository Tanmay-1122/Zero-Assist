/*
 * Copyright 2026 Zero-Assist Community
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 */

package com.zeroclaw.android.service.routine

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.zeroclaw.android.MainActivity
import com.zeroclaw.android.R
import com.zeroclaw.android.routine.Routine
import com.zeroclaw.android.routine.RoutineAction
import com.zeroclaw.android.routine.RoutineRun

/** Posts routine result notifications respecting permission and policy. */
interface RoutineResultNotifier {
    /** Posts a result notification for [run] if policy and permissions allow. */
    suspend fun notifyResult(
        routine: Routine,
        run: RoutineRun,
    )
}

/**
 * Manages the routines notification channel and result notifications.
 *
 * @param context Application context used for system services and intents.
 */
class RoutineNotificationManager(
    private val context: Context,
) : RoutineResultNotifier {
    private val notificationManager =
        context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager

    /**
     * Creates the routines notification channel if it does not already exist.
     */
    fun ensureChannel() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        if (notificationManager.getNotificationChannel(CHANNEL_ID) != null) return
        val channel =
            NotificationChannel(
                CHANNEL_ID,
                context.getString(R.string.routine_notification_channel_name),
                NotificationManager.IMPORTANCE_DEFAULT,
            ).apply {
                description = context.getString(R.string.routine_notification_channel_description)
            }
        notificationManager.createNotificationChannel(channel)
    }

    override suspend fun notifyResult(
        routine: Routine,
        run: RoutineRun,
    ) {
        val agentAction = routine.action as? RoutineAction.AgentPrompt ?: return
        val content =
            RoutineResultFormatter.buildNotification(
                routineName = routine.name,
                status = run.status,
                resultSummary = run.resultSummary,
                errorMessage = run.errorMessage,
                policy = agentAction.notifyPolicy,
            ) ?: return
        if (!canPostNotifications()) return
        ensureChannel()

        val notificationId = notificationIdFor(routine.id)
        val openIntent = openRoutinesIntent()
        val contentIntent =
            PendingIntent.getActivity(
                context,
                notificationId,
                openIntent,
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
        val disableIntent =
            PendingIntent.getBroadcast(
                context,
                notificationId + REQUEST_CODE_DISABLE_OFFSET,
                Intent(context, RoutineNotificationActionReceiver::class.java).apply {
                    action = ACTION_DISABLE_ROUTINE
                    putExtra(EXTRA_ROUTINE_ID, routine.id)
                },
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )

        val builder =
            NotificationCompat
                .Builder(context, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_notification)
                .setContentTitle(content.title)
                .setContentText(content.text)
                .setStyle(
                    if (content.expandedText != null) {
                        NotificationCompat.BigTextStyle().bigText(content.expandedText)
                    } else {
                        NotificationCompat.BigTextStyle().bigText(content.text)
                    },
                ).setContentIntent(contentIntent)
                .setAutoCancel(true)
                .setOnlyAlertOnce(true)
                .addAction(
                    R.drawable.ic_notification,
                    context.getString(R.string.routine_notification_action_view),
                    contentIntent,
                ).addAction(
                    R.drawable.ic_stop,
                    context.getString(R.string.routine_notification_action_disable),
                    disableIntent,
                )
        NotificationManagerCompat.from(context).notify(notificationId, builder.build())
    }

    /** Cancels the result notification for [routineId]. */
    fun cancel(routineId: String) {
        NotificationManagerCompat.from(context).cancel(notificationIdFor(routineId))
    }

    /** Returns true when runtime notification permission is granted. */
    fun canPostNotifications(): Boolean {
        val permissionGranted =
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                ContextCompat.checkSelfPermission(
                    context,
                    Manifest.permission.POST_NOTIFICATIONS,
                ) == PackageManager.PERMISSION_GRANTED
            } else {
                true
            }
        return permissionGranted && NotificationManagerCompat.from(context).areNotificationsEnabled()
    }

    private fun openRoutinesIntent(): Intent =
        Intent(context, MainActivity::class.java).apply {
            action = Intent.ACTION_MAIN
            addCategory(Intent.CATEGORY_LAUNCHER)
            addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            putExtra(EXTRA_OPEN_ROUTINES, true)
        }

    companion object {
        /** Notification channel identifier for routine results. */
        const val CHANNEL_ID = "routines"

        /** Intent extra instructing [MainActivity] to open the routines screen. */
        const val EXTRA_OPEN_ROUTINES = "com.zeroclaw.android.extra.OPEN_ROUTINES"

        /** Intent extra carrying the routine id for notification actions. */
        const val EXTRA_ROUTINE_ID = "com.zeroclaw.android.extra.ROUTINE_ID"

        /** Broadcast action to disable a routine from a notification. */
        const val ACTION_DISABLE_ROUTINE = "com.zeroclaw.android.routine.ACTION_DISABLE_ROUTINE"

        private const val NOTIFICATION_ID_BASE = 2_000
        private const val NOTIFICATION_ID_RANGE = 100_000
        private const val REQUEST_CODE_DISABLE_OFFSET = 1

        /** Returns a stable notification id for [routineId]. */
        fun notificationIdFor(routineId: String): Int =
            NOTIFICATION_ID_BASE + ((routineId.hashCode() and Int.MAX_VALUE) % NOTIFICATION_ID_RANGE)
    }
}
