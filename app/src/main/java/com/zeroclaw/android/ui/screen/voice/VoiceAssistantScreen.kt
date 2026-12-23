/* Copyright 2026 Zero-Assist Community. MIT License. */
package com.zeroclaw.android.ui.screen.voice

import android.Manifest
import android.animation.ValueAnimator
import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.pm.PackageManager
import android.view.WindowManager.LayoutParams
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.compose.currentStateAsState
import com.zeroclaw.android.model.VoiceAssistantSessionState
import com.zeroclaw.android.model.VoiceAssistantUiState
import com.zeroclaw.android.service.wake.WakeCommandSource
import com.zeroclaw.android.ui.component.LinkifiedText
import com.zeroclaw.android.ui.component.MarkdownText
import com.zeroclaw.android.ui.component.UserQuestionCard
import com.zeroclaw.android.util.LocalPowerSaveMode
import kotlinx.coroutines.flow.StateFlow

internal enum class VoiceStage { Ready, Listening, Transcribing, Review, Thinking, Speaking }

internal fun voiceStage(state: VoiceAssistantUiState, wake: WakeCommandUi?): VoiceStage = when {
    wake != null && !wake.turn.recorded -> VoiceStage.Listening
    wake != null && wake.transcript == null -> VoiceStage.Transcribing
    wake != null -> VoiceStage.Review
    state.sessionState == VoiceAssistantSessionState.Listening -> VoiceStage.Listening
    state.sessionState == VoiceAssistantSessionState.Processing -> VoiceStage.Thinking
    state.sessionState == VoiceAssistantSessionState.Speaking -> VoiceStage.Speaking
    else -> VoiceStage.Ready
}

@Composable
internal fun VoiceAssistantHost(
    viewModel: VoiceAssistantViewModel,
    onOpenVoiceSettings: () -> Unit,
    detector: WakeCommandSource,
    modifier: Modifier = Modifier,
    systemOverlay: Boolean = false,
) {
    val context = LocalContext.current
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val pending by viewModel.pendingQuestion.collectAsStateWithLifecycle()
    val wake = rememberWakeCommand(detector, viewModel)
    LaunchedEffect(wake?.turn?.id) {
        if (wake != null) viewModel.onWakeCapture()
    }
    LifecycleResumeEffect(viewModel) {
        onPauseOrDispose { viewModel.stopManualDictation() }
    }
    val close = {
        if (wake != null) detector.inbox.discard(wake.turn.id)
        viewModel.closeAssistant()
    }
    // Service windows have neither an ActivityResultRegistry nor an activity Back dispatcher.
    var startAfterPermission by remember { mutableStateOf(false) }
    val lifecycle by LocalLifecycleOwner.current.lifecycle.currentStateAsState()
    LaunchedEffect(startAfterPermission, lifecycle) {
        if (startAfterPermission && lifecycle == androidx.lifecycle.Lifecycle.State.RESUMED) {
            startAfterPermission = false
            if (viewModel.assistantVisible.value && detector.inbox.turn.value == null) viewModel.startListening()
        }
    }
    val micPermission = if (systemOverlay) null else {
        AssistantWindow(protectRecording = wake != null)
        BackHandler(onBack = close)
        rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            if (viewModel.assistantVisible.value && detector.inbox.turn.value == null) {
                if (granted) startAfterPermission = true else viewModel.microphonePermissionDenied()
            }
        }
    }
    val contactsPermission = if (systemOverlay) null else {
        rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission(), viewModel::contactsPermissionResult)
    }
    LaunchedEffect(viewModel) {
        viewModel.contactPermissionRequests.collect {
            when {
                context.checkSelfPermission(Manifest.permission.READ_CONTACTS) == PackageManager.PERMISSION_GRANTED ->
                    viewModel.contactsPermissionResult(true)
                contactsPermission != null -> contactsPermission.launch(Manifest.permission.READ_CONTACTS)
                else -> viewModel.contactsPermissionResult(false)
            }
        }
    }
    VoiceAssistantScreen(
        state = state,
        wake = wake,
        commandLevel = detector.commandLevel,
        onClose = close,
        onSettings = {
            close()
            onOpenVoiceSettings()
        },
        onListen = {
            when {
                context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED ->
                    viewModel.startListening()
                micPermission != null -> micPermission.launch(Manifest.permission.RECORD_AUDIO)
                else -> viewModel.microphonePermissionDenied()
            }
        },
        onStop = {
            when {
                wake != null -> detector.inbox.discard(wake.turn.id)
                state.sessionState == VoiceAssistantSessionState.Listening -> viewModel.finishListening()
                else -> viewModel.cancelAssistantTurn()
            }
        },
        onSubmit = { text ->
            if (wake != null) {
                if (detector.inbox.consume(wake.turn.id, confirmed = true)) {
                    viewModel.openAssistant()
                    viewModel.submitTextPrompt(text)
                }
            } else if (detector.inbox.turn.value == null) {
                viewModel.submitTextPrompt(text)
            }
        },
        question = pending?.let { question ->
            @Composable {
                UserQuestionCard(
                    question = question,
                    onSelectOption = { viewModel.submitQuestionOption(question.id, it) },
                    onSubmitCustom = { viewModel.submitQuestionCustom(question.id, it) },
                    onSkip = { viewModel.skipQuestion(question.id) },
                )
            }
        },
        modifier = modifier,
    )
}

/** Keep the composer above the keyboard, and prevent screenshots of unsubmitted recordings. */
@Suppress("DEPRECATION")
@Composable
private fun AssistantWindow(protectRecording: Boolean) {
    val context = LocalContext.current
    val window = remember(context) {
        generateSequence<Context>(context) { (it as? ContextWrapper)?.baseContext }
            .filterIsInstance<Activity>().firstOrNull()?.window
    } ?: return
    DisposableEffect(window) {
        val previous = window.attributes.softInputMode
        val resize = (previous and LayoutParams.SOFT_INPUT_MASK_ADJUST.inv()) or LayoutParams.SOFT_INPUT_ADJUST_RESIZE
        if (resize != previous) window.setSoftInputMode(resize)
        onDispose { if (resize != previous) window.setSoftInputMode(previous) }
    }
    if (protectRecording) {
        DisposableEffect(window) {
            val addFlag = window.attributes.flags and LayoutParams.FLAG_SECURE == 0
            if (addFlag) window.addFlags(LayoutParams.FLAG_SECURE)
            onDispose { if (addFlag) window.clearFlags(LayoutParams.FLAG_SECURE) }
        }
    }
}

/** One compact presentation for Android Assist, the in-app layer and the over-app wake window. */
@Composable
internal fun VoiceAssistantScreen(
    state: VoiceAssistantUiState,
    onClose: () -> Unit,
    onSettings: () -> Unit,
    onListen: () -> Unit,
    onStop: () -> Unit,
    onSubmit: (String) -> Unit,
    modifier: Modifier = Modifier,
    wake: WakeCommandUi? = null,
    commandLevel: StateFlow<Float>? = null,
    question: (@Composable () -> Unit)? = null,
) {
    val stage = voiceStage(state, wake)
    val asking = question != null && wake == null
    val transcript = when {
        wake != null || asking -> ""
        stage == VoiceStage.Listening -> state.partialTranscript
        else -> state.lastTranscript
    }
    val reply = if (wake == null && !asking) state.statusMessage.orEmpty() else ""
    val focus = LocalFocusManager.current
    LaunchedEffect(stage, wake?.turn?.id) { focus.clearFocus() }
    var review by remember(wake?.turn?.id, wake?.transcript) { mutableStateOf(wake?.transcript.orEmpty()) }
    val colors = MaterialTheme.colorScheme
    val foreground = if (colors.primary.luminance() > .4f) Color.Black else Color.White
    val motion = !LocalPowerSaveMode.current && ValueAnimator.areAnimatorsEnabled()
    val appear = remember { Animatable(if (motion) 0f else 1f) }
    LaunchedEffect(motion) { appear.animateTo(1f, tween(if (motion) 220 else 0)) }
    val maxHeight = (LocalConfiguration.current.screenHeightDp.dp * .62f).coerceIn(244.dp, 512.dp)
    val scroll = rememberScrollState()
    LaunchedEffect(wake?.turn?.id, asking, state.lastTranscript) { scroll.scrollTo(0) }
    Box(
        modifier = modifier.fillMaxSize(),
        contentAlignment = Alignment.BottomCenter,
    ) {
        Box(
            Modifier.matchParentSize()
                .background(Color.Black.copy(alpha = .18f))
                .testTag("assistant-scrim")
                .clickable(remember { MutableInteractionSource() }, indication = null, onClick = onClose),
        )
        Surface(
            modifier = Modifier.windowInsetsPadding(WindowInsets.safeDrawing)
                .widthIn(max = 536.dp).fillMaxWidth().padding(12.dp)
                .heightIn(max = maxHeight)
                .graphicsLayer {
                    alpha = appear.value
                    translationY = (1f - appear.value) * 22.dp.toPx()
                }
                .testTag("voice-assistant-panel")
                .semantics { paneTitle = "Voice assistant" },
            shape = RoundedCornerShape(30.dp),
            border = BorderStroke(1.dp, colors.primary.copy(alpha = .2f)),
            shadowElevation = 9.dp,
            color = colors.surface,
            contentColor = colors.onSurface,
        ) {
            Column(
                Modifier.background(
                    Brush.horizontalGradient(
                        listOf(colors.primary.copy(alpha = .08f), Color.Transparent, colors.secondary.copy(alpha = .04f)),
                    ),
                ).padding(horizontal = 14.dp, vertical = 10.dp),
            ) {
                val title = when {
                    asking -> "One more thing"
                    stage == VoiceStage.Listening -> "Listening"
                    stage == VoiceStage.Transcribing -> "Transcribing"
                    stage == VoiceStage.Review && wake?.transcript.isNullOrBlank() -> "I didn’t catch that"
                    stage == VoiceStage.Review -> "Review your command"
                    stage == VoiceStage.Thinking -> "Thinking"
                    stage == VoiceStage.Speaking -> "Speaking"
                    reply.isNotBlank() -> "Reply"
                    else -> "How can I help?"
                }
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    VoiceAnimation(
                        stage = stage,
                        micLevel = state.soundLevel,
                        commandLevel = if (wake != null) commandLevel else null,
                        modifier = Modifier.size(68.dp),
                    )
                    Column(Modifier.weight(1f).padding(start = 6.dp)) {
                        Text("Zero-Assist", style = MaterialTheme.typography.labelMedium, color = colors.primary)
                        Text(
                            title,
                            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                    if (stage == VoiceStage.Ready && !asking) {
                        IconButton(onClick = onSettings) {
                            Icon(Icons.Outlined.Settings, contentDescription = "Voice settings")
                        }
                    } else if (wake == null) {
                        val label = when (stage) {
                            VoiceStage.Listening -> "Finish listening"
                            VoiceStage.Speaking -> "Stop speaking"
                            else -> "Cancel"
                        }
                        FilledIconButton(
                            onClick = onStop,
                            colors = IconButtonDefaults.filledIconButtonColors(contentColor = foreground),
                        ) { Icon(Icons.Default.Stop, contentDescription = label) }
                    }
                    IconButton(onClick = onClose) {
                        Icon(Icons.Default.Close, contentDescription = "Close assistant")
                    }
                }
                Column(
                    Modifier.weight(1f, fill = false).fillMaxWidth().verticalScroll(scroll)
                        .padding(horizontal = 6.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    when {
                        asking -> question?.invoke()
                        stage == VoiceStage.Review -> {
                            OutlinedTextField(
                                value = review,
                                onValueChange = { review = it },
                                label = { Text("Command") },
                                supportingText = {
                                    Text(
                                        when {
                                            wake?.turn?.truncated == true -> "Recording cut short. Check the end before sending."
                                            wake?.transcript.isNullOrBlank() -> "Type your command or discard the recording."
                                            else -> "Only the text will be sent."
                                        },
                                    )
                                },
                                modifier = Modifier.fillMaxWidth(),
                                maxLines = 4,
                                shape = RoundedCornerShape(16.dp),
                            )
                        }
                        transcript.isNotBlank() || reply.isNotBlank() -> {
                            if (transcript.isNotBlank()) {
                                LinkifiedText(
                                    text = transcript,
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = colors.onSurfaceVariant,
                                )
                            }
                            if (reply.isNotBlank()) {
                                MarkdownText(markdown = reply, style = MaterialTheme.typography.bodyLarge, color = colors.onSurface)
                            }
                            Spacer(Modifier.height(2.dp))
                        }
                        stage == VoiceStage.Ready && !state.canListen -> Text(
                            state.speechRecognitionStatusMessage ?: "Type a message to get started.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = colors.onSurfaceVariant,
                        )
                    }
                }
                when {
                    stage == VoiceStage.Review -> Row(
                        Modifier.fillMaxWidth().padding(top = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp, Alignment.End),
                    ) {
                        TextButton(onClick = onStop) { Text("Discard") }
                        Button(
                            onClick = { onSubmit(review.trim()) },
                            enabled = review.isNotBlank(),
                            colors = ButtonDefaults.buttonColors(contentColor = foreground),
                        ) { Text("Send") }
                    }
                    stage == VoiceStage.Ready && !asking -> VoiceComposer(state.canListen, onListen, onSubmit, foreground)
                    stage == VoiceStage.Listening -> ListeningWave(
                        state.soundLevel,
                        if (wake != null) commandLevel else null,
                        Modifier.fillMaxWidth().height(36.dp).padding(horizontal = 10.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun VoiceComposer(canListen: Boolean, onListen: () -> Unit, onSubmit: (String) -> Unit, foreground: Color) {
    var text by remember { mutableStateOf("") }
    val focus = LocalFocusManager.current
    val submit = {
        if (text.isNotBlank()) {
            val prompt = text.trim()
            text = ""
            focus.clearFocus()
            onSubmit(prompt)
        }
    }
    Row(
        Modifier.fillMaxWidth().padding(top = 6.dp, bottom = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        OutlinedTextField(
            value = text,
            onValueChange = { text = it },
            placeholder = { Text("Type a message") },
            modifier = Modifier.weight(1f),
            shape = CircleShape,
            singleLine = true,
            keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences, imeAction = ImeAction.Send),
            keyboardActions = KeyboardActions(onSend = { submit() }),
        )
        val send = text.isNotBlank()
        FilledIconButton(
            onClick = if (send) submit else onListen,
            enabled = send || canListen,
            modifier = Modifier.size(54.dp),
            colors = IconButtonDefaults.filledIconButtonColors(contentColor = foreground),
        ) {
            Icon(
                imageVector = if (send) Icons.AutoMirrored.Filled.Send else Icons.Default.Mic,
                contentDescription = if (send) "Send text request" else "Start listening",
                modifier = Modifier.size(24.dp),
            )
        }
    }
}
