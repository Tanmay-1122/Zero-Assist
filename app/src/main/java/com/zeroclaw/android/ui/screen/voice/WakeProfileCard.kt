/* Copyright 2026 Zero-Assist Community. MIT License. */
package com.zeroclaw.android.ui.screen.voice

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.zeroclaw.android.service.WAKE_NOTIFICATION_REQUIRED_MESSAGE
import com.zeroclaw.android.service.canShowWakeNotifications
import com.zeroclaw.android.service.wake.ENROLLMENT_COUNT
import com.zeroclaw.android.service.wake.PersonalWakeDetector
import com.zeroclaw.android.service.wake.SampleRejected
import com.zeroclaw.android.service.wake.WakeMatch
import com.zeroclaw.android.service.wake.WakeProfile
import com.zeroclaw.android.service.wake.WakeSample
import com.zeroclaw.android.ui.theme.ZeroAssistSpacing
import kotlin.math.roundToInt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

private enum class WakeAction { Record, Test, Enable }

@Composable
internal fun WakeProfileCard(
    detector: PersonalWakeDetector,
    enabled: Boolean,
    onEnabled: (Boolean) -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val state by detector.profiles.state.collectAsStateWithLifecycle()
    val activity by detector.activity.collectAsStateWithLifecycle()
    val profile = state.profile
    var editing by remember { mutableStateOf(false) }
    var managing by remember { mutableStateOf(false) }
    var name by remember { mutableStateOf("") }
    var samples by remember { mutableStateOf(emptyList<WakeSample>()) }
    var message by remember { mutableStateOf("") }
    var permissionHelp by remember { mutableStateOf(false) }
    var pending by remember { mutableStateOf<WakeAction?>(null) }
    var job by remember { mutableStateOf<Job?>(null) }
    var deleting by remember { mutableStateOf(false) }
    val busy = job != null || pending != null

    LifecycleResumeEffect(detector) {
        if (enabled && (context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED ||
                !context.canShowWakeNotifications())
        ) {
            permissionHelp = true
        }
        onPauseOrDispose {
            job?.cancel()
            message = ""
        }
    }

    fun runStep(block: suspend () -> Unit) {
        if (job != null) return
        job = scope.launch(start = CoroutineStart.LAZY) {
            try {
                block()
            } catch (e: CancellationException) {
                throw e
            } catch (e: SampleRejected) {
                message = e.message.orEmpty()
            } catch (_: LinkageError) {
                message = "This phone cannot load the bundled voice models."
            } catch (_: Exception) {
                message = "Couldn't complete this step. Check the microphone and available storage, then retry."
            } finally {
                job = null
            }
        }
        job?.start()
    }

    fun perform(action: WakeAction) {
        permissionHelp = false
        if (action == WakeAction.Enable) {
            if (!context.canShowWakeNotifications()) {
                permissionHelp = true
                message = WAKE_NOTIFICATION_REQUIRED_MESSAGE
                return
            }
            if (profile != null) {
                message = ""
                detector.activity.value = null
                onEnabled(true)
            }
            return
        }
        runStep {
            message = "Measuring room noise. Wait for “Say”…"
            if (action == WakeAction.Test && profile != null) {
                val match = detector.test(profile) { message = "Say “${profile.name}” now." }
                message = when (match) {
                    WakeMatch.Accepted -> "Name and voice matched. No command was recorded."
                    WakeMatch.WrongName -> "Name didn’t match. Say it alone, then pause."
                    WakeMatch.WrongSpeaker -> "Name matched, but the voice didn’t."
                }
            } else if (action == WakeAction.Record) {
                if (enabled) onEnabled(false)
                val sample = detector.sample(samples) { message = "Say “${name.trim()}” now, then pause." }
                val accepted = samples + sample
                if (accepted.size == ENROLLMENT_COUNT) {
                    detector.profiles.save(WakeProfile(name.trim(), accepted, profile?.sensitivity ?: 50))
                    editing = false
                    managing = false
                    samples = emptyList()
                    message = "Profile saved. Try a test, then turn on hands-free wake-up."
                } else {
                    samples = accepted
                    message = "Sample accepted. Repeat the same name."
                }
            }
        }
    }

    val permissions = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { grants ->
        val action = pending
        pending = null
        if (grants.isEmpty() || grants.values.any { !it } ||
            context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED
        ) {
            permissionHelp = true
            message = "Allow microphone access for recording and notifications for hands-free wake-up."
        } else if (action != null) {
            perform(action)
        }
    }
    fun request(action: WakeAction) {
        val required = buildList {
            add(Manifest.permission.RECORD_AUDIO)
            if (action == WakeAction.Enable && Build.VERSION.SDK_INT >= 33) add(Manifest.permission.POST_NOTIFICATIONS)
        }.filter { context.checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }
        if (required.isEmpty()) {
            perform(action)
        } else {
            pending = action
            permissions.launch(required.toTypedArray())
        }
    }

    Card(
        shape = RoundedCornerShape(12.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            Modifier.padding(ZeroAssistSpacing.Large),
            verticalArrangement = Arrangement.spacedBy(ZeroAssistSpacing.Medium),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Hands-free wake-up", Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                Switch(
                    checked = enabled && profile != null,
                    enabled = profile != null && !editing && !busy,
                    onCheckedChange = { checked ->
                        if (checked) request(WakeAction.Enable) else {
                            message = ""
                            permissionHelp = false
                            onEnabled(false)
                        }
                    },
                    modifier = Modifier.semantics { contentDescription = "Hands-free wake-up" },
                )
            }
            when {
                state.loading -> LinearProgressIndicator(Modifier.fillMaxWidth())
                state.unreadable -> {
                    Text("The saved profile can’t be opened. Delete it before recording again.")
                    TextButton(onClick = { deleting = true }) { Text("Delete profile") }
                }
                editing || profile == null -> {
                    Text(
                        "Record a name with at least two syllables four times in a quiet room. " +
                            "Your pronunciation and voice profile stay encrypted on this phone.",
                        style = MaterialTheme.typography.bodySmall,
                    )
                    OutlinedTextField(
                        value = name,
                        onValueChange = { if (it.length <= 48) name = it },
                        label = { Text("Assistant name") },
                        placeholder = { Text("Nova") },
                        singleLine = true,
                        enabled = !busy && samples.isEmpty(),
                        modifier = Modifier.fillMaxWidth(),
                    )
                    if (samples.isNotEmpty()) {
                        LinearProgressIndicator(
                            progress = { samples.size.toFloat() / ENROLLMENT_COUNT },
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Button(
                            enabled = !busy && name.any { it.isLetterOrDigit() },
                            onClick = { request(WakeAction.Record) },
                        ) { Text("Record ${samples.size + 1} of $ENROLLMENT_COUNT") }
                        if (editing || samples.isNotEmpty() || busy) {
                            TextButton(onClick = {
                                job?.cancel()
                                samples = emptyList()
                                editing = false
                                message = ""
                            }) { Text(if (profile == null) "Start over" else "Cancel") }
                        }
                    }
                }
                else -> {
                    Text("Say “${profile.name}”", style = MaterialTheme.typography.titleLarge)
                    Text(
                        "After both notes, speak in English. Commands send while the panel stays visible and unlocked. " +
                            "If hidden or locked, tap the notification within a minute to review.",
                        style = MaterialTheme.typography.bodySmall,
                    )
                    if (enabled) Text(activity ?: "Starting wake-up…", style = MaterialTheme.typography.bodyMedium)
                    OutlinedButton(
                        enabled = !busy,
                        onClick = { request(WakeAction.Test) },
                        modifier = Modifier.fillMaxWidth(),
                    ) { Text("Test name and voice") }
                    TextButton(enabled = !busy, onClick = { managing = !managing }) {
                        Text(if (managing) "Hide profile options" else "Sensitivity and profile")
                    }
                    if (managing) {
                        var sensitivity by remember(profile) { mutableStateOf(profile.sensitivity.toFloat()) }
                        Text("Sensitivity · ${sensitivity.roundToInt()}%", style = MaterialTheme.typography.labelLarge)
                        Slider(
                            value = sensitivity,
                            onValueChange = { sensitivity = it },
                            valueRange = 0f..100f,
                            enabled = !busy,
                            onValueChangeFinished = {
                                runStep {
                                    detector.profiles.save(profile.copy(sensitivity = sensitivity.roundToInt()))
                                    message = "Sensitivity saved."
                                }
                            },
                            modifier = Modifier.semantics { contentDescription = "Wake name and voice sensitivity" },
                        )
                        Text(
                            "Lower for fewer false wakes. Higher settings may accept similar names or voices.",
                            style = MaterialTheme.typography.bodySmall,
                        )
                        TextButton(
                            enabled = !busy,
                            onClick = {
                                if (enabled) onEnabled(false)
                                name = profile.name
                                editing = true
                                message = "Wake-up is off during setup. Your saved profile stays until all four samples pass."
                            },
                        ) { Text("Rename or record again") }
                        TextButton(enabled = !busy, onClick = { deleting = true }) { Text("Delete profile") }
                    }
                }
            }
            TextButton(
                enabled = !busy,
                onClick = {
                    runStep {
                        val audio = context.getSystemService(AudioManager::class.java)
                        val volume = audio?.getStreamVolume(AudioManager.STREAM_MUSIC)
                        val max = audio?.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
                        message = when {
                            !detector.previewChime() -> "Couldn’t play the chime. Check your audio output."
                            volume == 0 -> "Media is muted. Raise media volume to hear the chime."
                            volume != null && max != null && max > 0 -> "Media volume: ${volume * 100 / max}%. Adjust with the volume buttons."
                            else -> "The chime follows your media volume."
                        }
                    }
                },
            ) {
                Icon(Icons.AutoMirrored.Filled.VolumeUp, contentDescription = null)
                Text("Preview wake chime", modifier = Modifier.padding(start = 8.dp))
            }
            if (message.isNotBlank()) Text(message, style = MaterialTheme.typography.bodyMedium)
            if (permissionHelp) {
                TextButton(onClick = {
                    context.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${context.packageName}")))
                }) { Text("Open app settings") }
            }
        }
    }
    if (deleting) {
        AlertDialog(
            onDismissRequest = { deleting = false },
            title = { Text("Delete wake profile?") },
            text = { Text("This stops listening and removes your saved name and voice profile from this phone.") },
            confirmButton = {
                TextButton(onClick = {
                    deleting = false
                    onEnabled(false)
                    runStep {
                        detector.profiles.delete()
                        name = ""
                        message = "Wake profile deleted."
                    }
                }) { Text("Delete") }
            },
            dismissButton = { TextButton(onClick = { deleting = false }) { Text("Cancel") } },
        )
    }
}
