# Personal wake name on Android

**Status: experimental.** The phone learns how you pronounce the name. The spelling is a display label, so you can use a name from another language or an invented word. The bundled command recognizer understands **English**. Accuracy varies by speaker and recording conditions. A recording or imitation of the enrolled speaker can trigger it. Keep the device and app locks enabled for sensitive tasks.

## Set up and use

1. Open **Settings → Voice Assistant → Hands-free wake-up**. Enter a distinctive name with two or more syllables. Avoid common words, close sound-alikes, or a name people often say around you.
2. Grant microphone access. In a quiet room, tap **Record**, wait for the “Say” prompt, say only the name, then pause. Repeat until **four** takes pass. Use a natural voice at your usual distance. If a take is rejected, correct the reported problem and repeat it. Use **Start over** if the first take was a mistake.
3. Use **Test name and voice**. It reports a name match and speaker check without recording a command. Test several times, including with a different speaker. Under **Sensitivity and profile**, start at 50%. Lower it for unwanted wakes or raise it for missed wakes. This changes both checks.
4. Enable the switch while the app is visible and allow notifications. Check for **Listening locally for your wake name**. Use **Preview wake chime** to check the two rising notes. The chime follows your audio route and media volume. Use the volume buttons to adjust it.
5. To use the assistant over other apps, tap **Display over other apps**, choose **Zero-Assist** in Android settings and allow it. This access is optional. Revoke it from the same place. Some apps, especially permission and payment screens, block overlays. The notification remains available.
6. Say the name alone, wait for both notes, then give a brief English command and pause. The assistant opens in the same dimmed, compact bottom panel used by Android Assist, with the same bottom margins and outside-tap dismissal. When unlocked, a complete command can send automatically in the foreground or when the over-app panel has focus before speech capture and keeps it. A late or interrupted panel, hidden command, lock or cut-off recording requires review. Tap the notification if needed, unlock the phone and app, check the text and choose **Send** or **Discard**. The review window lasts 60 seconds after capture. One pending command pauses wake detection.
7. Close the panel with **×** or Back. **Stop** in the notification turns the preference off and drops pending audio. The switch also stops listening. Under **Sensitivity and profile**, **Rename or record again** turns listening off and replaces the old profile after four approved takes. **Delete profile** removes the encrypted file and its key.

**Manual use:** choose **Open assistant** in Voice Assistant settings or use Android Assist. Tap the microphone for Android dictation, or type a message. Expand **Assistant voice** for spoken replies. If an offline English voice is installed on Android, you can preview and select **Phone voice** without downloading a model. The app prefers your region, then the highest rated voice quality and lower latency. You can also download or import a Piper voice. Discovering a phone voice leaves your selection alone. **Use text only** silences spoken answers while keeping dictation and the wake chime available.

**Animation:** the listening waveform uses actual microphone levels. For verified wakes, the level comes from the command recorder after the chime. The app does not send standby audio to the interface. Moving dots indicate transcription or thinking; the playback animation follows the speaking state and does not measure speaker output. Battery saver and Android's Remove animations setting turn off continuous motion.

[View the floating assistant](../../docs/screenshots/voice-states.png) rendered with simulated commands in light and dark mode.

If the microphone is muted, another app has recording priority, or Android has stopped the service, check the privacy controls and notification channel, reopen the app, and toggle wake-up off and on. An enabled preference expresses the user's choice; the service notification and status show actual activity. After a restart or force-stop, open the app again.

## Why the previous listener missed wakes

The previous implementation repeatedly ran Android's one-shot speech recognizer. It searched transcripts for hard-coded variants of “hey zero”, “hey zero assist” and “zero assist”. Retry delays of about 1.5–8 seconds left gaps. Substring matches could trigger on ordinary conversation, with no enrollment or speaker check. Offline preference is advisory on the configured recognizer. Detection tore down the listener and tried to open an activity; Android can block that launch, and opening the popup alone didn't start command capture.

The manifest also removed the entire AndroidX Startup provider. That prevented normal initialization of `ProcessLifecycleOwner`, which the startup coordinator and app lock use. The manifest now removes only the automatic WorkManager initializer because the application initializes WorkManager itself.

## Audio, identity and command flow

```text
Visible opt-in + valid profile + microphone + notifications
  → non-exported microphone foreground service
  → AudioRecord → silence gate → Silero VAD → utterance quality
  → pronunciation matching → WeSpeaker comparison
  → release wake recorder → fresh recorder + chime → capture one command
  → in-memory inbox → unlocked assistant panel → local English transcription
  → automatic submission if continuously visible, otherwise review and Send
  → existing assistant text pipeline
```

The [wake package](../../app/src/main/java/com/zeroclaw/android/service/wake) contains the following stages:

- `PersonalWakeDetector` and `WakeMicrophone` give enrollment, testing and manual dictation priority. Foreground work waits for the prior recorder to release. The service resumes listening when the mic is free. Setup samples about half a second of room noise before prompting.
- `SpeechSegments` consumes 16 kHz mono PCM16 in 512-sample blocks (32 ms). A six-block pre-roll covers speech onset. Five low-probability blocks end a wake candidate. The verified command detector uses 2× input gain for VAD, keeps the original audio for transcription and waits 28 blocks (about 0.9 s) for a pause. The wake name must be an isolated utterance, roughly 0.25–2.4 seconds. Quality checks reject quiet, clipped, low signal-to-noise, overly long or short, and mutually inconsistent examples.
- `WakeFeatures` uses 80 log mel bands, 25 ms windows and 10 ms hops. The wake profile and WeSpeaker use Kaldi features. The command recognizer has a separate [NeMo front end](https://github.com/NVIDIA/NeMo/blob/main/nemo/collections/asr/parts/preprocessing/features.py) with continuous pre-emphasis, centered Hann frames, area-normalized Slaney filters and per-band standardization. Changes to command processing preserve existing wake profiles.
- `WakeMatcher` compares a sequence of cepstral features and their changes using banded dynamic time warping. At least two enrollment examples must match. It then compares a normalized 256-dimensional WeSpeaker embedding against the enrolled centroid. A borderline pronunciation requires a stronger voice match. The thresholds depend on similarity among enrollment examples and the slider. Enrollment stores reference features; it does not train a neural network.
- `WakeProfileStore` atomically writes the name, sensitivity, acoustic templates and speaker vectors under `noBackupFilesDir` using AES-256-GCM and an Android Keystore key. Treat these features as sensitive biometric data. Raw enrollment and listening audio stay in transient memory. An unreadable profile blocks listening until removed and re-recorded.
- `WakeModels` uses the app's existing ONNX Runtime Android 1.25.1. The models are uncompressed APK assets mapped from the APK. Single-threaded inference, reusable VAD tensors, a sustained-silence bypass, and running speaker verification only after a pronunciation match limit background work. The command model loads only for an unlocked turn. Continuous microphone capture still costs power.
- The [service](../../app/src/main/java/com/zeroclaw/android/service/VoiceWakeupForegroundService.kt) owns cancellation and re-arming. After verification, a fresh recorder excludes buffered wake audio. The service requests temporary audio focus and drains microphone input during a 240 ms two-note chime and short tail. It allows 16 seconds for a command with about 10 seconds of audio capacity, then waits 0.9 seconds after the turn before re-arming. Spoken replies request that competing media lower its volume temporarily. Android TTS prefers an installed, offline voice matching the selected accent and ranks candidates by quality.
- `VoiceAssistantLayer` draws above the current app destination. Android Assist and the notification use a translucent activity. With [special overlay access](https://developer.android.com/reference/android/provider/Settings#canDrawOverlays(android.content.Context)), `VoiceOverlayController` attaches a `TYPE_APPLICATION_OVERLAY` window to the microphone service after verification. The activity and the over-app window both render the same `VoiceAssistantScreen`: a full-screen 18% scrim, safe-drawing insets, outside-tap dismissal and the same compact animated panel. The overlay window has full-screen bounds with no window-manager fitting so the scrim also covers the status and navigation bar regions; Compose still applies the real safe-drawing and IME insets. It uses `FLAG_SECURE`, has no access to other apps’ screen contents and does not watch outside touches. It closes on focus loss, screen-off, service shutdown, permission loss or return to the app. PIN entry is restricted to the app’s activity. Android uses two hosts because the Assist gesture launches an activity, while a background wake cannot assume the OEM will allow an activity launch; the user-granted overlay keeps that path reliable without changing the screen the user sees.
- `WakeInbox` retains one recording in process memory. It rechecks device lock, screen state, app lock including background timeout, host visibility, ID and expiry before handing out audio or accepting a submission. A background turn can become hands-free only at the end of the chime if the overlay already has focus. Losing focus revokes automatic submission for that turn. `rememberWakeCommand` keeps the transcript in memory. The notification carries no audio or transcript. Discard, timeout, consumption, service shutdown or process death invalidate the turn. Work already submitted can have lasting effects.

**Wake sound:** the app synthesizes two rising notes (784 Hz and 1,175 Hz) at 24 kHz. The generated PCM measured −5.6 dBFS RMS and −1.3 dBFS peak with FFmpeg `volumedetect`. These digital levels leave headroom for peaks. Loudness at the ear depends on the phone, headphones and current volume. The app never turns up system volume.

**Privacy boundary:** wake detection, speaker comparison and wake-command transcription have no network dependency. The assistant receives text after submission. Its configured provider, tools, conversation history and normal logging rules still apply. The separate manual mic button uses Android dictation and can use network recognition. Speaker verification covers the wake utterance only. It offers no liveness check or guarantee about who speaks after the chime.

## Platform limits

**Android (min API 26, target 35).** `RECORD_AUDIO` is a while-in-use permission. The service declares the `microphone` type, `FOREGROUND_SERVICE` and `FOREGROUND_SERVICE_MICROPHONE`. Android 12+ restricts background service starts; Android 14+ checks while-in-use permissions when creating the service. Start from a visible activity. An already-running service can keep recording in the background or with the screen locked where permitted. The app requires visible notifications for review and Stop, including `POST_NOTIFICATIONS` on Android 13+, even though the OS can allow an FGS with notification permission denied. Revoking permissions or blocking the channel stops listening. Android, the OEM, microphone privacy controls, calls and other recorders can interrupt or silence capture. There is no guarantee of indefinite execution or access to a system assistant's low-power hotword DSP. The service uses `START_NOT_STICKY`, no boot-time mic start, and no forced activity or lock-screen bypass.

References: [microphone service type](https://developer.android.com/develop/background-work/services/fgs/service-types#microphone), [service start restrictions](https://developer.android.com/develop/background-work/services/fgs/restrictions-bg-start), [background activity restrictions](https://developer.android.com/guide/components/activities/background-starts), [notification permission](https://developer.android.com/develop/ui/views/notifications/notification-permission), [audio capture sharing](https://developer.android.com/media/platform/sharing-audio-input), [SpeechRecognizer](https://developer.android.com/reference/android/speech/SpeechRecognizer) and [offline preference](https://developer.android.com/reference/android/speech/RecognizerIntent#EXTRA_PREFER_OFFLINE).

**iOS (comparison only).** An app can request microphone permission, configure an appropriate audio session and use background audio for legitimate user-initiated recording that continues after locking. Interruptions, suspension or termination can end that session. iOS provides no public API for an arbitrary third-party panel over other apps or a general system-wide wake guarantee equivalent to Siri. Apps can expose specific actions to Siri and Shortcuts with [App Intents](https://developer.apple.com/documentation/appintents). Apple's [audio session documentation](https://developer.apple.com/documentation/avfaudio/avaudiosession/category-swift.struct/record) and [App Review Guidelines 2.5.4 and 2.5.14](https://developer.apple.com/app-store/review/guidelines/) cover background use, consent and recording indicators. This implementation is Android-only.

## Libraries and licensing

| Option | Custom name and voice | Distribution and trade-offs |
| --- | --- | --- |
| **Bundled pipeline** | Four local examples establish pronunciation and speaker references. No account, keyword download or language-specific name vocabulary. | [ONNX Runtime](https://github.com/microsoft/onnxruntime) and [Silero VAD](https://github.com/snakers4/silero-vad) are MIT. [WeSpeaker ResNet34-LM](https://huggingface.co/Wespeaker/wespeaker-voxceleb-resnet34-LM) and [NeMo English Conformer CTC Small](https://huggingface.co/nvidia/stt_en_conformer_ctc_small) model cards specify CC BY 4.0. Retain attribution and conversion details. There is no per-user engine fee. Matching thresholds require device testing. |
| [sherpa-onnx](https://k2-fsa.github.io/sherpa/onnx/kws/index.html) | Its keyword spotter accepts tokenized keywords without retraining; [speaker verification](https://k2-fsa.github.io/sherpa/onnx/speaker-identification/index.html) is separate. | Apache-2.0 code, model-specific licenses. Keyword coverage depends on tokenization and language models. This app uses its WeSpeaker and NeMo exports via the existing runtime. |
| [openWakeWord](https://github.com/dscripka/openWakeWord) | Good fit for predefined English wake phrases. A new phrase typically requires training a classifier. A speaker-specific verifier can further filter detections. | Apache-2.0 code. Included pretrained models are CC BY-NC-SA 4.0, with noncommercial and share-alike restrictions. |
| [Porcupine](https://picovoice.ai/docs/quick-start/porcupine-android/) + [Eagle](https://picovoice.ai/docs/quick-start/eagle-android/) | Dedicated keyword spotting and separate speaker recognition. Custom models use the Console or model API. | Proprietary engines and models; AccessKey required. The [vendor FAQ](https://picovoice.ai/docs/faq/general/) describes an enterprise trial, subscriptions, Porcupine by monthly active users and Eagle by audio seconds. Obtain a quote for commercial terms; there is no verified fixed price here. |
| [Vosk](https://alphacephei.com/vosk/) | Offline streaming speech recognition with configurable vocabulary and optional speaker identification. | Apache-2.0 API; [model licenses vary](https://alphacephei.com/vosk/models). A continuous language decoder adds vocabulary, model and energy considerations for wake detection. |

The three model files total **75,277,967 bytes** (about 71.8 MiB), plus a small token file and licenses. The [bundled notices](../../app/src/main/assets/wake/NOTICE.txt) identify the exports and SHA-256 digests. Keep the notices when redistributing. Check upstream model and training-data terms before a commercial release.

## Verification

### Build and automated checks

From the Android project root in PowerShell:

```powershell
.\gradlew.bat :app:testDebugUnitTest --tests '*Wake*' --tests '*wakeup*' --tests '*VoiceMicSessionCoordinator*' --tests '*VoiceTaskHandoffTest' --tests '*AndroidOnDeviceSpeechRecognizer*' --tests '*SessionLockManager*' --tests '*VoiceStageTest' --tests '*VoiceAssistantLaunchRequestsTest' --tests '*VoiceAssistantIntentRouterTest' --tests '*VoiceAssistantViewModelTest.floating*' --tests '*VoiceAssistantManifestTest.floating*' --tests '*LocalSpeechOutputAdapterTest' --tests '*LocalVoiceCatalogRepositoryTest' --tests '*VoicePreviewControllerTest' --tests '*VoiceOutputRoutingPolicyTest' :app:assembleDebug
```

These tests cover threshold behavior, poor samples, inconsistent enrollment, segmentation, profile serialization, CTC decoding, mic handoff, startup decisions, lock transitions, stale callbacks and expiry. They do not exercise the phone microphone. The debug APKs are under `app/build/outputs/apk/debug/`. Debug and release use the same app ID. Use a test phone or isolated test profile; do not uninstall a personal installation to work around a signature mismatch.

`WakeModelAssetsTest` checks mapped APK assets, the native ONNX runtime and all three graphs using a generated signal. `VoiceAssistantScreenTest` checks the shared scrim and compact panel, controls, focused capture and interrupted review. `VoiceAssistantNavigationTest` checks that the current destination stays in place, review is secure and submission happens once. `VoiceOverlayAndroidTest` checks the Android window flags and offline voice selection. These tests use simulated commands and never request overlay permission. The Gradle task below installs a test build on connected devices; use a dedicated test device.

```powershell
.\gradlew.bat :app:connectedDebugAndroidTest "-Pandroid.testInstrumentationRunnerArguments.class=com.zeroclaw.android.service.wake.WakeModelAssetsTest,com.zeroclaw.android.ui.screen.voice.VoiceAssistantScreenTest,com.zeroclaw.android.ui.screen.voice.VoiceAssistantNavigationTest,com.zeroclaw.android.ui.screen.voice.VoiceOverlayAndroidTest"
```

### Local replay

Use a Windows x64 JDK 17+ on `PATH` and the project Gradle distribution (`.\gradlew.bat --version`). `replay.ps1` compiles the same Kotlin feature, segmentation, matching and inference code with the Gradle Kotlin compiler. On first use it downloads the checksum-pinned **desktop** ONNX Runtime JAR from Maven Central. No recordings are uploaded. Use a standard JDK if a bundled IDE runtime fails to load the Windows native library.

Supply a directory **outside the repository** with consented WAVs, preferably 16 kHz mono PCM16. Do not recycle enrollment takes as tests.

| Path | Contents |
| --- | --- |
| `enroll/*.wav` | One name per file. The first four valid examples in filename order are used. |
| `positive/*.wav` | New takes of the name by the owner, one trial per file. |
| `other-speaker/*.wav` | Other people saying the same name. |
| `other-word/*.wav` | The owner saying different words, including near-rhymes and longer phrases. |
| `ambient/*.wav` | Long negative recordings with no intentional activations. Streamed in bounded memory. |
| `command.wav` or `commands/*.wav` | Optional English transcription checks, first ten seconds per file. Also checks command segmentation at original, quarter and sixteenth amplitude. Filenames and recognized text are printed locally. |

```powershell
powershell -NoProfile -ExecutionPolicy Bypass -File .\tools\wake\replay.ps1 -Corpus 'C:\wake-tests\owner-a' -Sensitivity 50 -Scores
```

The replay counts at most one hit per trial file and every accepted segment in `ambient`. A VAD miss or unusable positive still counts toward misses. `-Scores` additionally evaluates the speaker model on usable isolated clips for diagnostics: smaller sound distance and larger voice similarity indicate closer matches. It does extra work and is unsuitable for timing. Replay skips phone audio routing, service lifecycle, chime, review time and cooldown.

### Desktop results at 50% sensitivity

The [Free Spoken Digit Dataset v1.0.10](https://github.com/Jakobovski/free-spoken-digit-dataset/tree/v1.0.10) (CC BY-SA 4.0) contains short, trimmed 8 kHz recordings. These were resampled to 16 kHz. For each speaker and digit, takes 0–9 supplied enrollment candidates; takes 10–49 were positive trials. Negatives per profile were the first ten examples of the target from each other speaker and the first ten of each other digit from the owner. Counts are **accepted / attempted**. A negative hit is an error.

To reproduce one profile, download the tagged dataset ZIP from the link above and use a new output directory. The helper requires Python 3.9+ and uses only the standard library.

```powershell
python .\tools\wake\prepare_fsdd.py 'C:\wake-tests\fsdd.zip' 'C:\wake-tests\zero-george' george 0
powershell -NoProfile -ExecutionPolicy Bypass -File .\tools\wake\replay.ps1 -Corpus 'C:\wake-tests\zero-george'
```

| Enrolled utterance | Owner | Same name, other speakers | Other words, owner |
| --- | ---: | ---: | ---: |
| “seven” (used during development) | 150/200 | 0/250 | 0/450 |
| “zero” (additional check after tuning) | 175/200 | 2/250 | 1/450 |
| Synthetic “Nova”, “Saturn”, “Amelia” | 15/15 | 0/15 | 0/350 |

Five of six human speakers could enroll for each digit. The sixth speaker's takes were too short or quiet. Individual results ranged from 8/40 to 40/40 for “seven” and from 31/40 to 40/40 for “zero”. The synthetic examples used Microsoft David at different speaking rates, Microsoft Zira as the other voice, and a word list including similar pronunciations. They were used to tune the matcher. No test audio is shipped with the app.

The real-voice miss rates here are **25% and 12.5%**. They exceed the desired quiet-room rate. These short, narrow-band clips do not establish phone performance, and same-name speaker errors show why this must never be used as authentication.

**Sensitivity example.** For the Jackson “zero” profile at 0%, 50% and 100%, the owner matched 39, 40 and 40 times out of 40. Other speakers matched 0, 2 and 3 times out of 50. A minimum speaker threshold applies even at 100%. Choose the lowest setting that works consistently for your own voice.

**Extended negative replay.** Using the Nicolas “zero” profile at 50%, the harness processed both test sets from [LibriSpeech](https://www.openslr.org/12/) (Vassil Panayotov, CC BY 4.0). For each set the 16 kHz mono FLACs were concatenated in archive order into a WAV with no extra gaps. The results were:

| Set | Recordings | Audio duration | VAD segments | Unintended wakes |
| --- | ---: | ---: | ---: | ---: |
| `test-clean` | 2,620 | 19,452.48 s | 5,140 | 0 |
| `test-other` | 2,939 | 19,229.57 s | 6,474 | 0 |

There were **zero wakes over 10.75 hours** of read speech. The one-sided 95% Poisson upper bound is still about 0.28 wakes/hour, above the target of 0.125. This test covered one profile, different speakers and continuous narration. It does not measure everyday household noise, similar names spoken by the owner, microphone behavior, latency or battery use.

### Phone test plan and acceptance criteria

Record device, Android version, audio route, app build, sensitivity, name, distance, room conditions and power mode for every run. Use consented trials. Keep test audio and transcripts out of telemetry. Separate threshold tuning and final evaluation by day, speaker or recording set.

| Measure | Procedure | Target or report |
| --- | --- | --- |
| Quiet-room misses | For each enrolled speaker, make at least 100 new attempts over multiple sessions, with natural variations of volume, pace, orientation and distance. Test at 0.5, 1 and 2 m. Separate unarmed attempts and service downtime. Record failed enrollments too. | `misses / valid attempts < 10%`. Report per speaker and in aggregate. |
| Wake latency | Use an external recorder or video with synchronized audio. Measure from the acoustic end of the name to the first audible chime on every successful attempt. Include cold and warm starts, unlocked, background and screen-off. | Report median, p95, maximum and fraction over 1 s. Aim for a chime within 1 s. Track command transcription and assistant response time separately. |
| Unintended wakes | Log every unsolicited chime, even when no command follows. Run multiple 8-hour sessions with quiet, television, music, conversation, and the owner using similar words. Exclude time spent stopped, in a call, recording commands or awaiting review from armed time. | `false chimes / armed hours < 0.125`. Report downtime separately. Zero in 8 hours is weak evidence. Under a stationary Poisson assumption, zero in 24 hours gives a one-sided 95% upper bound of about `3/24` per hour; use longer, varied runs. |
| Speaker errors | Have several other consenting speakers say the exact name at least 20 times each. Also try the owner's voice played from a speaker. Test the owner saying near-matches separately. | Report percentages accepted for each category. A trial percentage and a false-wake rate per hour measure different risks. |
| Battery and CPU | Pair equal-length screen-off tests, switch **off** vs **on**, with the same charge range, phone position, connectivity, temperature, power mode, daemon state and sound track. Unplug the phone. Alternate test order and repeat at least three times for quiet and noisy rooms. | Report the difference in percentage points/hour or mAh/hour, plus memory, temperature and service uptime. Use Android Studio Power Profiler or Perfetto on supported devices. No fixed battery claim until measured. |

For battery runs, record the start/end charge and elapsed time; the extra drain is `(on loss / on hours) − (off loss / off hours)`. Read-only snapshots on an authorized test device can help diagnose discrepancies:

```powershell
adb shell dumpsys battery
adb shell dumpsys batterystats com.zeroclaw.android
adb shell dumpsys meminfo com.zeroclaw.android
adb shell dumpsys activity services com.zeroclaw.android
```

Avoid charging over USB during discharge measurements. Battery stats can include older sessions, so compare snapshots and isolate unrelated app work. Record the microphone indicator and service state before and after each run.

### Release checks on a test phone

- Start in airplane mode. Enroll, test, reopen and verify the saved profile. Reject silence, whispers, clipping, loud noise, a different word and a different speaker. Cancel a re-recording and check that the old profile survives. Replace and delete it, then restart.
- Check **Open assistant** and Android Assist in both themes. Confirm a compact bottom panel above the previous screen, no extra microphone request on open, one mic/send button and that Back closes the panel. Test a short display, large text, keyboard entry, a long reply, speaker interruption, power saver and disabled animations.
- At a comfortable media volume, compare **Preview wake chime** and a live activation on the speaker and headphones. Check both notes, the return of other media, and the first word of commands spoken immediately after the second note. Test a quiet voice and a brief pause midway through a sentence. Check **Assistant voice → Phone voice** in airplane mode, switch back to a downloaded voice, then try **Use text only**.
- Say the wake name, pause for the chime, then ask “what time is it?” Verify one command and re-arming. Repeat with no command, a mid-sentence pause, manual dictation, an interruption and a failed transcription. Check a blocked notification channel, denied microphone, privacy toggle, a call, screen-off, battery saver, force-stop and reboot.
- With overlay access enabled, switch to another app and wake the assistant. Check that the panel has the same dim scrim, bottom margins and styling as Android Assist, the app remains behind it, the panel shows during the chime, and a complete command submits once. Test tapping the scrim, keyboard input, Back, display rotation and revoking access. Repeat with access disabled or on a screen that blocks overlays.
- Hide the panel or lock the phone before speaking, during capture and during transcription. Check that no command is submitted, no activity is forced onto the screen, no transcript appears in a notification, and review requires unlock and **Send**. Try **Discard**, a second tap, an app PIN including its background timeout, process death and a wait longer than 60 seconds.
- In an isolated debug environment, verify that wake audio creates no audio files, log entries containing speech or network payloads. Distinguish ordinary app traffic, explicit manual dictation and submitted assistant text. Verify that disabling wake-up or pressing **Stop** releases the mic, clears the pending command and stays off after reopening.
