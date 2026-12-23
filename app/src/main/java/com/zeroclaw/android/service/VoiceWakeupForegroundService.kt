/*
 * Copyright 2026 Zero-Assist Community
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 */

package com.zeroclaw.android.service

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.zeroclaw.android.R
import com.zeroclaw.android.VoiceAssistantActivity
import com.zeroclaw.android.ZeroClawApplication
import com.zeroclaw.android.service.wake.PersonalWakeDetector
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** Decision for whether the foreground wake-up service may start the detector. */
sealed interface VoiceWakeupForegroundStartDecision {
    data object Ready : VoiceWakeupForegroundStartDecision

    data class Blocked(
        val message: String,
    ) : VoiceWakeupForegroundStartDecision
}

/** Shared guard that keeps foreground wake-up fail-closed until local support exists. */
object VoiceWakeupForegroundStartGuard {
    suspend fun currentStatusOrUnavailable(
        detector: VoiceWakeupDetector,
        timeoutMs: Long = STATUS_TIMEOUT_MS,
    ): VoiceWakeupDetectorStatus =
        withTimeoutOrNull(timeoutMs) {
            runCatching { detector.status.first() }.getOrNull()
        } ?: VoiceWakeupDetectorStatus.Unavailable.copy(
            message = DETECTOR_STATUS_UNAVAILABLE_MESSAGE,
        )

    fun evaluate(
        status: VoiceWakeupDetectorStatus,
        hasRecordAudioPermission: Boolean,
        notificationsAllowed: Boolean = true,
    ): VoiceWakeupForegroundStartDecision {
        if (!status.available || !status.foregroundServiceReady) {
            return VoiceWakeupForegroundStartDecision.Blocked(status.message)
        }
        if (status.requiresRecordAudioPermission && !hasRecordAudioPermission) {
            return VoiceWakeupForegroundStartDecision.Blocked(RECORD_AUDIO_REQUIRED_MESSAGE)
        }
        if (!notificationsAllowed) {
            return VoiceWakeupForegroundStartDecision.Blocked(WAKE_NOTIFICATION_REQUIRED_MESSAGE)
        }
        return VoiceWakeupForegroundStartDecision.Ready
    }
}

/** Owns the microphone job through wake, command capture, review and re-arming. */
class VoiceWakeupForegroundService : Service() {
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private lateinit var detector: PersonalWakeDetector
    private lateinit var notifications: VoiceWakeupNotificationManager
    private var overlay: VoiceOverlayController? = null
    private var listener: Job? = null
    private var stopping = false

    override fun onCreate() {
        super.onCreate()
        val app = application as ZeroClawApplication
        detector = app.voiceWakeupDetector
        notifications = VoiceWakeupNotificationManager(this)
        notifications.createChannel()
    }

    override fun onStartCommand(
        intent: Intent?,
        flags: Int,
        startId: Int,
    ): Int {
        when (intent?.action) {
            ACTION_START -> handleStart()
            ACTION_STOP -> {
                if (stopping) return START_NOT_STICKY
                stopping = true
                listener?.cancel()
                detector.inbox.discard()
                detector.activity.value = null
                serviceScope.launch {
                    try {
                        (application as ZeroClawApplication).settingsRepository.setVoiceWakeupRequested(false)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        detector.reportStartFailure("Listening stopped. Turn off wake-up in settings to save this change.")
                    } finally {
                        stopForeground(STOP_FOREGROUND_REMOVE)
                        stopSelf()
                    }
                }
            }
            else -> stopSelf(startId)
        }
        return START_NOT_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        overlay?.close()
        overlay = null
        serviceScope.cancel()
        detector.inbox.discard()
        super.onDestroy()
    }

    private fun handleStart() {
        if (stopping) return
        val decision = startDecision()
        if (decision is VoiceWakeupForegroundStartDecision.Blocked) {
            fail(decision.message)
            return
        }
        if (listener?.isActive == true) return
        val starting = "Starting on-device wake-up…"
        try {
            ServiceCompat.startForeground(
                this,
                NOTIFICATION_ID,
                notifications.buildNotification(starting),
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE,
            )
        } catch (_: RuntimeException) {
            return fail(MICROPHONE_FOREGROUND_UNAVAILABLE_MESSAGE)
        }
        detector.activity.value = starting
        if (overlay == null) overlay = VoiceOverlayController(application as ZeroClawApplication, serviceScope)
        listener = serviceScope.launch {
            val updates = launch {
                detector.activity.filterNotNull().collect { message ->
                    if (message != starting) notifications.update(NOTIFICATION_ID, message)
                }
            }
            // The channel can be disabled while Android keeps the microphone service alive.
            val permissions = launch {
                while (isActive) {
                    delay(5_000)
                    val check = startDecision()
                    if (check is VoiceWakeupForegroundStartDecision.Blocked) {
                        fail(check.message)
                        break
                    }
                }
            }
            try {
                detector.listen()
            } catch (e: CancellationException) {
                throw e
            } catch (_: LinkageError) {
                fail("This phone cannot load the bundled voice models.")
            } catch (_: Exception) {
                fail("Wake-up stopped. Check microphone access, then switch wake-up off and on.")
            } finally {
                updates.cancel()
                permissions.cancel()
            }
        }
    }

    private fun fail(message: String) {
        listener?.cancel()
        detector.inbox.discard()
        detector.reportStartFailure(message)
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun startDecision() = VoiceWakeupForegroundStartGuard.evaluate(
        detector.status.value,
        ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED,
        canShowWakeNotifications(),
    )

    companion object {
        const val ACTION_START = "com.zeroclaw.android.action.START_VOICE_WAKEUP"
        const val ACTION_STOP = "com.zeroclaw.android.action.STOP_VOICE_WAKEUP"

        private const val NOTIFICATION_ID = 2
    }
}

internal fun Context.canShowWakeNotifications(): Boolean {
    val manager = getSystemService(NotificationManager::class.java) ?: return false
    return manager.areNotificationsEnabled() &&
        manager.getNotificationChannel(CHANNEL_ID)?.importance != NotificationManager.IMPORTANCE_NONE
}

private class VoiceWakeupNotificationManager(
    private val context: Context,
) {
    private val notificationManager =
        context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager

    fun createChannel() {
        val channel =
            NotificationChannel(
                CHANNEL_ID,
                "Voice wake-up",
                NotificationManager.IMPORTANCE_LOW,
            ).apply {
                description = "Local wake-word foreground service"
                setShowBadge(false)
                setSound(null, null)
                enableVibration(false)
                enableLights(false)
            }
        notificationManager.createNotificationChannel(channel)
    }

    fun update(id: Int, text: String) {
        if (notificationManager.areNotificationsEnabled()) {
            runCatching { notificationManager.notify(id, buildNotification(text)) }
        }
    }

    fun buildNotification(contentText: String): Notification {
        val contentIntent =
            PendingIntent.getActivity(
                context,
                REQUEST_CODE_OPEN,
                Intent(context, VoiceAssistantActivity::class.java)
                    .setAction(VoiceAssistantIntentRouter.ACTION_OPEN_VOICE_ASSISTANT)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
        val stopIntent =
            PendingIntent.getService(
                context,
                REQUEST_CODE_STOP,
                Intent(context, VoiceWakeupForegroundService::class.java).apply {
                    action = VoiceWakeupForegroundService.ACTION_STOP
                },
                PendingIntent.FLAG_IMMUTABLE,
            )
        return NotificationCompat
            .Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle("Zero-Assist wake-up")
            .setContentText(contentText)
            .setStyle(NotificationCompat.BigTextStyle().bigText(contentText))
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setContentIntent(contentIntent)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .addAction(R.drawable.ic_stop, "Stop", stopIntent)
            .build()
    }

    private companion object {
        const val REQUEST_CODE_OPEN = 200
        const val REQUEST_CODE_STOP = 201
    }
}

private const val CHANNEL_ID = "zeroclaw_voice_wakeup"
internal const val WAKE_NOTIFICATION_REQUIRED_MESSAGE =
    "Allow wake-up notifications so you can review commands and stop listening."
private const val RECORD_AUDIO_REQUIRED_MESSAGE =
    "Microphone permission is required for wake-up mode."
private const val MICROPHONE_FOREGROUND_UNAVAILABLE_MESSAGE =
    "Android blocked microphone foreground wake-up startup."
private const val DETECTOR_STATUS_UNAVAILABLE_MESSAGE =
    "Wake-up detector status is unavailable."
private const val STATUS_TIMEOUT_MS = 1_000L
