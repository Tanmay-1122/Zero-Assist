# Proactive Routines & Triggers — Implementation Plan

> Chat-driven creation and management of routines (proposal cards in Agent Group Chat and Terminal chat) is planned in [chat-routine-creation.md](chat-routine-creation.md).

## Goal

Let the user create routines like:

> "When I get home on weekdays, summarize my unread messages."
> "Every weekday at 8:00, give me a morning briefing."
> "When I start charging after 22:00, run my nightly backup summary."

A routine is: **Trigger + Constraints + Action + Result handling**.

Example mapping:

| Part | Example |
| --- | --- |
| Trigger | Enter geofence "Home" |
| Constraints | Monday–Friday, 08:00–22:00, max once per 60 min |
| Action | Run master agent with prompt "Summarize unread messages since this morning" |
| Result | Notification with summary; stored run record |

---

## Current-state check (important)

Before planning, these facts from the codebase shape the design:

1. **`GoalScheduler` is not wired into production yet.**
   - `goal/schedule/GoalScheduler.kt`, `Goal.kt`, `GoalMemory.kt`, `GoalUi.kt` exist and are tested.
   - The only non-test consumer is `DeveloperInspectorDashboard.kt` (`GoalExecutionPanel`).
   - There is no app-level `GoalScheduler` instance, no production `TaskExecutor`, and no real `GoalStore` connected.
   - **Conclusion:** do not block triggers on wiring `GoalScheduler`. Build routines behind a `RoutineActionExecutor`
     interface; v1 executes agent prompts through `AgentConversationEngine`. Add a
     `GoalSchedulerActionExecutor` adapter later (Phase 7).

2. **Existing Android building blocks to reuse:**
   - `HardwareScheduledCommandWorker.kt` + `AppStartupTasks.kt` show the WorkManager + cold-start/repository-ready pattern.
   - `BootReceiver.kt` already receives `BOOT_COMPLETED`.
   - `DeviceControlAccessibilityService.kt` already tracks foreground package changes on `TYPE_WINDOW_STATE_CHANGED`
     and exposes `instance()` / `connected`.
   - `DaemonNotificationManager.kt` shows notification-channel/pending-intent patterns.
   - Room is at `ZeroClawDatabase` version 28 with schema export and manual migrations.
   - `AgentConversationEngine` is currently constructed inside `AgentGroupChatViewModel` (line ~99), not app-wide.

3. **Not present yet:**
   - No notification listener service.
   - No `play-services-location` dependency (only `play-services-auth` exists).
   - No routine/trigger/automation UI or persistence.

4. **Two pre-existing unit-test compile failures block full test runs:**
   - `DeviceControlOverlayServiceTest.kt` — missing `import io.mockk.every`.
   - `DeviceControlExecutorTest.kt:682` — `waitForUiChange` is `suspend`; use `coEvery`/`coAnswers`.
   - Fix these in Phase 0 so every phase can rely on `:app:testDebugUnitTest`.

---

## Recommended architecture

```
Trigger sources                         Scheduling / execution                     Action
────────────────                       ──────────────────────                     ──────
Time (WorkManager one-shot)  ─┐
Charging/Unplugged receiver   ─┤
App opened (Accessibility)    ─┼─► RoutineDispatcher ─► WorkManager ─► RoutineExecutionWorker ─► RoutineActionExecutor
Notification posted (Listener)─┤       (guard/claim)    (unique work)          │
Location geofence (Play Svcs) ─┘                                               ├─► AgentPromptExecutor (v1)
                                                                               └─► GoalSchedulerExecutor (v2)

                                              RoutineRepository (Room)  ◄── routines + run history
                                              RoutineResultNotifier     ◄── result notification
```

### Key design rules

1. **Triggers only enqueue; they never execute an agent directly.**
   - Receivers/services must return quickly (`goAsync()` for receivers).
   - All heavy work happens in `RoutineExecutionWorker`.

2. **OS-backed triggers, not a long-running polling service.**
   - WorkManager + manifest receivers + `NotificationListenerService` + Play Services geofences.
   - No new always-on foreground service.

3. **One routine execution path.**
   - Manual "Run now" and every trigger go through `RoutineDispatcher` → `RoutineExecutionWorker`.
   - This guarantees constraints, dedupe, rate limits, logging and notifications behave the same everywhere.

4. **Safe by default.**
   - Global master switch (default off until user creates/enables routines).
   - Per-routine `enabled`, cooldown, `maxRunsPerDay`, optional active hours/days.
   - Routines use the selected agent's existing provider/credentials and tool/approval policies.
   - Do not store full notification text in run logs; redact what is sent for notifications.
   - No destructive actions from routines without the existing approval mechanism (v1 should only
     allow prompts/read-only summaries; mark this explicitly in the action executor).

---

## Data model

Create `app/src/main/java/com/zeroclaw/android/routine/RoutineModels.kt`:

```kotlin
@Serializable
data class Routine(
    val id: String,
    val name: String,
    val enabled: Boolean = true,
    val trigger: RoutineTrigger,
    val constraints: RoutineConstraints = RoutineConstraints(),
    val action: RoutineAction,
    val createdAtEpochMs: Long,
    val updatedAtEpochMs: Long,
)

@Serializable
sealed interface RoutineTrigger {
    @Serializable
    data class Time(
        val minuteOfDay: Int,                 // 0..1439
        val daysOfWeek: Set<Int> = (1..7).toSet(), // ISO-1..7, Mon..Sun
    ) : RoutineTrigger

    @Serializable
    data class AppOpened(val packageName: String) : RoutineTrigger

    @Serializable
    data class NotificationPosted(
        val packageNames: Set<String> = emptySet(),
        val keyword: String? = null,
    ) : RoutineTrigger

    @Serializable
    data class Charging(val onConnect: Boolean = true) : RoutineTrigger // connect / disconnect

    @Serializable
    data class Location(
        val place: RoutinePlace,
        val enter: Boolean = true,
    ) : RoutineTrigger
}

@Serializable
data class RoutinePlace(
    val label: String,
    val latitude: Double,
    val longitude: Double,
    val radiusMeters: Float = 150f,
)

@Serializable
data class RoutineConstraints(
    val activeDays: Set<Int> = (1..7).toSet(),
    val activeHoursStart: Int? = null,        // 0..23
    val activeHoursEnd: Int? = null,          // 0..23
    val minIntervalMinutes: Int = 5,
    val maxRunsPerDay: Int = 20,
    val requireCharging: Boolean = false,
    val requireNetwork: Boolean = true,
    val requiresNotificationAccess: Boolean = false,
)

@Serializable
sealed interface RoutineAction {
    @Serializable
    data class AgentPrompt(
        val agentId: String? = null,          // null = Master/default agent
        val promptTemplate: String,
        val notifyPolicy: RoutineNotifyPolicy = RoutineNotifyPolicy.SUMMARY,
    ) : RoutineAction
}

@Serializable
enum class RoutineNotifyPolicy { SUMMARY, FULL, SILENT }

enum class RoutineRunStatus { QUEUED, RUNNING, SUCCESS, FAILED, SKIPPED }
```

Use `Json { classDiscriminator = "type"; ignoreUnknownKeys = true; encodeDefaults = true }`.

### Persistence (Room)

- Bump `ZeroClawDatabase` to version **29**, add `MIGRATION_28_29`, add schema
  `app/schemas/com.zeroclaw.android.data.local.ZeroClawDatabase/29.json` (generated by KSP on build).
- New entities/DAO:
  - `data/local/entity/RoutineEntity.kt`
    - `id`, `name`, `enabled`, `triggerJson`, `constraintsJson`, `actionJson`,
      `createdAtEpochMs`, `updatedAtEpochMs`, `nextRunAtEpochMs`, `lastRunAtEpochMs`
  - `data/local/entity/RoutineRunEntity.kt`
    - `id`, `routineId`, `triggerType`, `status`, `startedAtEpochMs`, `finishedAtEpochMs`,
      `durationMs`, `resultSummary`, `errorMessage`, `triggerPayloadRedacted`
  - `data/local/dao/RoutineDao.kt`
    - `observeAll()`, `observeEnabled()`, `getById()`, `insert()`, `update()`, `delete()`,
      `observeRuns(routineId, limit)`, `insertRun()`, `trimRuns()` (keep last ~50 per routine).
- `data/repository/RoutineRepository.kt` — domain-facing suspend/Flow API + mapping to/from JSON.
- Register in `ZeroClawApplication` as lazy `routineRepository` (same pattern as other repos),
  expose DAO from `ZeroClawDatabase`.

---

## Android permissions / manifest matrix

| Trigger | Manifest / API changes | User consent |
| --- | --- | --- |
| Time | WorkManager only (no new permission) | None |
| Charging | `ACTION_POWER_CONNECTED` / `ACTION_POWER_DISCONNECTED` receiver | None |
| App opened | Reuse existing AccessibilityService; package picker needs `<queries>` MAIN/LAUNCHER intent for Android 11+ | Accessibility service enabled |
| Notification posted | New `NotificationListenerService` with `BIND_NOTIFICATION_LISTENER_SERVICE` | Special "Notification access" in system settings |
| Location | Add `play-services-location`; add `ACCESS_COARSE_LOCATION`, `ACCESS_FINE_LOCATION`, `ACCESS_BACKGROUND_LOCATION` (replace existing fine-location entry capped at SDK 30) | Foreground location + "Allow all the time" (background) in app settings |
| Result notification | Existing `POST_NOTIFICATIONS`, add routine channel | Runtime notification permission if not granted |

Do **not** add `SCHEDULE_EXACT_ALARM` in v1. WorkManager one-shot scheduling is inexact by
minutes; add an optional "Run at exact time" later if users need it.

---

## Phases

Recommended deliverable order: **Phase 0 → 1 → 2 → 3**, then **4 → 5 → 6 → 7**.
Time + charging routines ship first because they need no special permissions.

### Phase 0 — Prep & unblock tests (small)

1. Fix the two broken test files:
   - `DeviceControlOverlayServiceTest.kt`: add `import io.mockk.every`.
   - `DeviceControlExecutorTest.kt`: make the suspend mock use `coEvery`/`coAnswers`.
2. Run `./gradlew :app:testDebugUnitTest --offline --console=plain` and confirm the suite passes
   (or record any unrelated failures as baseline).
3. Add `<queries>` MAIN/LAUNCHER intent in `AndroidManifest.xml` for the app picker.
4. Confirm background execution preconditions:
   - Check if `AgentConversationEngine.sendMessage` works while `ZeroClawDaemonService` is stopped.
   - Document whether the worker must wait for / start the daemon, and what happens on API 31+
     (background foreground-service start restrictions).
5. Add a pure `RoutineScheduleCalculator` + tests skeleton (next occurrence, weekdays, DST).

**Done when:** full unit tests compile/pass, and background agent execution path is verified enough
to choose the worker strategy.

### Phase 1 — Core model, persistence, rudimentary UI, manual run (medium)

1. Add `RoutineModels.kt`, Room entities/DAO/migration 28→29, `RoutineRepository`, Application wiring.
   - Unit tests: JSON round-trip, repository mapping, `nextOccurrence()` for time triggers.
2. Navigation:
   - `Route.kt`: add `RoutinesRoute`, `RoutineEditorRoute(routineId: String?)`.
   - `SettingsNavAction.kt` + `SettingsScreen.kt`: add "Routines" entry with a short description.
   - `ZeroClawNavHost.kt`: route handlers and screens.
3. UI v0 (`ui/screen/routines/`):
   - `RoutinesScreen`: list cards (name, trigger summary, action summary, enabled switch, last run
     status), FAB add, empty-state templates.
   - `RoutineEditorScreen`: name, trigger picker, trigger config, constraints, action config
     (agent picker + prompt field), Save.
   - Initially show "Trigger not armed yet" for triggers not implemented in later phases.
4. `RoutinesViewModel`: observe repository, create/update/delete/toggle, run-now action.
5. "Run now" button calls a temporary `RoutineManualRunner` that just logs; replace in Phase 2.

**Done when:** a routine can be created, persisted, listed, edited, toggled, deleted; DB
migration works from a v28 database.

### Phase 2 — Execution pipeline (medium/large)

1. **Agent engine factory**
   - Extract construction of `AgentConversationEngine` out of `AgentGroupChatViewModel` into
     `service/AgentConversationEngineFactory.kt` (or an Application factory method).
   - ViewModel uses one instance; `RoutineExecutionWorker` creates its own isolated instance so
     routine prompts never pollute the user's chat history/session.
2. **Trigger-independent runner**
   - `service/routine/RoutineDispatcher.kt`
     - `fun enqueue(routineId: String, source: RoutineTriggerSource, payload: Map<String, String> = emptyMap())`
     - validates enabled + global switch + cooldown/rate limits (via `RoutineRunLedger`)
     - enqueues unique WorkManager work `routine_exec_<id>` with `ExistingWorkPolicy.KEEP`.
   - Define a small `RoutineWorkScheduler` interface so dispatcher logic is pure-testable.
3. **Worker**
   - `service/routine/RoutineExecutionWorker.kt : CoroutineWorker`
     - Follow `HardwareScheduledCommandWorker`: handle cold start, wait for
       `app.repositoriesReady` with timeout (e.g. 15s), return `Result.retry()` if deferred.
     - Input data: `routineId`, trigger type, redacted payload.
     - Re-check routine enabled + constraints in worker (race-safe).
     - Mark run `RUNNING`, execute via `RoutineActionExecutor`, record `SUCCESS`/`FAILED`/`SKIPPED`.
     - Apply WorkManager `Constraints` for network/charging requirements where possible.
   - Add `RoutineConstraintEvaluator` (pure): active days, active hours (handle overnight windows),
     min interval, max runs/day, requireCharging/requireNetwork.
4. **AgentPromptExecutor**
   - `service/routine/RoutineAgentExecutor.kt`
     - Resolve agent: explicit `agentId` → `agentRepository`; else enabled master agent; else highest-priority enabled agent; else fail clearly.
     - Verify agent enabled; credentials/API key resolution errors surface as readable run failure.
     - Collect final answer from `sendMessage` with a timeout (e.g. 120s configurable).
     - Support template variables: `{{date}}`, `{{time}}`, `{{trigger.type}}`,
       `{{trigger.package}}`, `{{trigger.title}}`, `{{trigger.text}}`, `{{notifications}}` (Phase 5).
     - Append guardrail: "Be concise. Your response will be shown as a notification."
     - Write run result; truncate stored/displayed result safely.
5. **Result notification**
   - `service/routine/RoutineNotificationManager.kt`
     - Channel `routines` (default importance), created lazily.
     - Content intent opens Routines screen; actions: "View run", "Disable routine" (broadcast
       receiver, not activity) for quick control.
     - Check `POST_NOTIFICATIONS` permission before notifying; respect `notifyPolicy`.
6. **Wire manual Run Now** through `RoutineDispatcher.enqueue(..., source = MANUAL)`; show run
   status in UI via `observeRuns`.
7. **Preflight checks** displayed in editor:
   - selected agent exists/enabled, provider key configured, daemon health, notification permission.
8. **Tests:**
   - Pure tests for constraint evaluator, template renderer, dispatcher rate limiting/dedupe
     (via fakes), agent executor (mock engine/factory), worker logic extracted into a testable
     `RoutineRunner` class.

**Done when:** "Run now" executes the selected agent, stores a run record, shows result
notification, handles failure/permission-denied gracefully, and duplicate triggers within
cooldown are suppressed.

### Phase 3 — Time + charging triggers (medium)

1. **Time trigger**
   - `RoutineTimeScheduler`:
     - On routine create/update/enable and on app start: schedule `OneTimeWorkRequest` for
       `nextOccurrence`, unique name `routine_time_<id>` (`ExistingWorkPolicy.REPLACE`).
     - Worker after running (or skipping for constraints) asks scheduler to arm the next occurrence.
     - Persist `nextRunAtEpochMs` for UI ("Next run: Mon 08:00").
   - `RoutineRescheduleReceiver`: handle `BOOT_COMPLETED`, `TIMEZONE_CHANGED`, `TIME_CHANGED`;
     re-arm enabled time routines. Register in manifest.
   - On app start after repositories ready, call `RoutineTriggerCoordinator.start()` to re-arm
     routines and register receivers/listeners (pattern: `AppStartupTasks.startDeferredWorkManagerTasks`).
   - `nextOccurrence` logic:
     - Evaluate in device `ZoneId.systemDefault()`.
     - Days-of-week + minute-of-day.
     - DST gap: move forward to next valid local minute; DST overlap: use first occurrence.
     - Unit tests cover Monday-only, Sunday→Monday rollover, DST spring forward/fall back.
   - UI: time picker + weekday chips; show computed next run.
2. **Charging trigger**
   - `service/routine/RoutinePowerReceiver.kt` (manifest receiver for
     `ACTION_POWER_CONNECTED`, `ACTION_POWER_DISCONNECTED`; `exported=false`).
   - On broadcast: `goAsync()`, load enabled routines with matching `Charging(onConnect)`, call
     `RoutineDispatcher.enqueue`, finish pending result.
   - On app start, also reconcile: nothing needed for event; but for a "while charging" state
     constraint, WorkManager `setRequiresCharging(true)` covers execution-time check.
   - UI: toggle "When charger connects" / "When charger disconnects".
3. **Global master switch / quiet safety**
   - Add `proactiveRoutinesEnabled` to `AppSettings` + Settings repository (DataStore) with toggle
     in Routines screen (and optionally Settings).
   - Dispatcher refuses to run when master switch is off.
   - Respect existing autonomy/cost settings where applicable; show a notice if autonomous tool
     execution is restricted.
4. **Tests + manual checklist**
   - Unit tests: trigger matching, unique scheduling, constraint skipping reschedules next day.
   - Manual: create time routine 2 min ahead; background app; lock screen; reboot; change timezone;
     verify single run and next run; charger connect/disconnect triggers once; killed process
     still triggers (WorkManager/receiver).

**Done when:** weekday 08:00 and charging routines work with app foregrounded/backgrounded/killed,
survive reboot, and show next-run/run-status in UI. This is the first shippable milestone.

### Phase 4 — App-open trigger (small/medium)

1. Add `AppOpenTriggerHub` (or `RoutineAppOpenBridge`) with a callback registry; keep it in
   `service/routine/`.
2. In `DeviceControlAccessibilityService.onAccessibilityEvent`:
   - For `TYPE_WINDOW_STATE_CHANGED`, compare `eventPkg` with `lastWindowPackage` before updating.
   - If it changed and non-null, call `AppOpenTriggerHub.onForegroundPackage(eventPkg)`.
   - Keep this call non-blocking; it only inspects cached enabled triggers and enqueues work.
3. `RoutineTriggerCoordinator` caches enabled `AppOpened` routines in memory/repo flow and matches
   package; debounce repeated window changes within e.g. 5 seconds.
4. UI:
   - Package picker using `PackageManager.queryIntentActivities(ACTION_MAIN/CATEGORY_LAUNCHER)`.
   - Show app icon/name; require manifest `<queries>` entry (Phase 0).
   - Permission card: "Requires Accessibility service" with button to system accessibility
     settings; listen to `DeviceControlAccessibilityService.connected`.
5. Tests: matching/dedupe pure test; manual test with switching apps, dialog windows, and
   service disabled.

**Done when:** opening a chosen app while service is enabled runs the routine once per
foreground transition and respects constraints.

### Phase 5 — Notification trigger + unread summary context (medium/large)

1. **Listener service**
   - `service/routine/RoutineNotificationListenerService : NotificationListenerService`
     manifest declaration with `BIND_NOTIFICATION_LISTENER_SERVICE` (follow official Android
     template for exported/permission).
   - `onNotificationPosted(sbn)`:
     - Ignore own package, ongoing notifications, group summaries, and empty text.
     - Extract package, title, text/bigText, category, posted time.
     - Match active `NotificationPosted` routines in memory (package allowlist + optional
       case-insensitive keyword against title/text).
     - Deduplicate by notification key/content hash with ~60s window.
     - Enqueue via `RoutineDispatcher` with payload fields (package/title/text) capped in size.
   - `NotificationSnapshotStore` (in-memory ring buffer of last ~30–50 notifications, populated
     only when listener connected and user has a notification routine). Expose snapshot to
     `RoutineAgentExecutor` only when the routine has notification access; do not persist raw
     notification content to Room/logs.
2. **Permission card/flow**
   - Check `NotificationManagerCompat.getEnabledListenerPackages(context)`.
   - Button opens `Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS`; refresh on resume
     (`LifecycleResumeEffect` or `ON_RESUME` observer).
   - Explain privacy: which packages/keyword are allowed; avoid sending all notifications unless
     the prompt explicitly asks and user confirms.
3. **"Summarize unread messages" template**
   - Editor template card: trigger Notification (any messaging app, optional keyword) or
     Time/Location + prompt "Summarize unread notifications from the last 4 hours using
     {{notifications}}"; requires notification access.
   - Template renderer includes `{{notifications}}` from `NotificationSnapshotStore`.
4. Tests: matcher/debounce/caps pure tests; manual tests: re-post updates don't double-fire;
   grouped notifications; listener disconnected; reboot listener binding; privacy check that
   prompt/run logs don't contain raw notification text unless intended summary says so.

**Done when:** notification-triggered routines work with listener permission, and "summarize
unread messages" can consume the recent notification buffer.

### Phase 6 — Location trigger (medium, opt-in)

This has the highest permission friction; do it after the triggers above are solid.

1. Add `play-services-location` to `gradle/libs.versions.toml` + `app/build.gradle.kts`.
2. Manifest permissions:
   - Replace `ACCESS_FINE_LOCATION` entry (currently capped `maxSdkVersion="30"`) with uncapped
     `ACCESS_FINE_LOCATION` + `ACCESS_COARSE_LOCATION`.
   - Add `ACCESS_BACKGROUND_LOCATION` (needed for geofence triggers while app is backgrounded).
3. `RoutineGeofenceManager`:
   - Uses `GeofencingClient`.
   - `syncAll()` after repository changes/startup/boot: add/remove geofences per enabled location
     routine; one `PendingIntent` to explicit `RoutineGeofenceReceiver` per routine with
     `requestId = routineId` and `FLAG_MUTABLE` where required for Play Services to populate
     transition extras (verify against current Play Services docs).
   - `Geofence.Builder`: circular region, `ENTER`/`EXIT`, `NEVER_EXPIRE`, loitering delay ~60s.
4. `RoutineGeofenceReceiver`: `goAsync()`, extract `GeofencingEvent`, map geofence IDs to
   routines, call dispatcher with transition payload, finish.
5. Place picker UI:
   - "Use current location" button requests fine/coarse location, fetches current location via
     `FusedLocationProviderClient`, asks user for label ("Home") and radius (default 150m).
   - Background location flow: explain why needed; on Android 10+ background permission is a
     separate flow (open app details settings where required); if denied, show status and disable
     arming the routine (or offer "only while app is open" later).
   - Availability card: Google Play Services available, location enabled, permissions granted.
6. Constraints: weekday filter + active hours + cooldown already apply, yielding "when I get home
   on weekdays".
7. Tests/manual: verify Play Services availability on target device; simulate/mock geofence
   receiver emits; test enter/exit, background/terminated app, reboot re-registration, permission
   denied/revoked, approximate vs precise location.

**Done when:** location routines trigger on geofence entry/exit while app is backgrounded (with
background location granted), survive reboot, and clearly degrade when permissions are missing.

### Phase 7 — GoalScheduler integration + hardening (optional/later)

1. **GoalScheduler adapter**
   - Add `RoutineAction.GoalSpecAction(goalSpecJson, ...)` or `RoutineAction.Goal(goal: GoalSpec)`.
   - `GoalSchedulerActionExecutor`:
     - Construct `Goal` + `TaskGraph` via planner (existing `DeterministicGoalPlanner` or an LLM
       planning strategy wired to the daemon/engine).
     - Provide a real `CapabilityTaskExecutor`/`TaskExecutor` implementation that maps
       capabilities to existing tools/agents and existing security context.
     - Integrate a production `GoalStore` (e.g. Room-backed or `JsonGoalStore`) and
       persistence listener.
     - Forward `GoalScheduler.events` to `RoutineRunEntity` progress/result.
   - Keep execution behind the same `RoutineActionExecutor` interface; no trigger changes needed.
2. **Advanced controls**
   - Quiet hours, global max runs/day, cost ceiling / budget guard via existing cost settings,
     per-routine approval for tool actions, routine-level retry/backoff.
   - Exact-time option via `AlarmManager` + `SCHEDULE_EXACT_ALARM` special access (only if needed).
   - Battery threshold triggers (e.g. battery >= 80%) via periodic battery sweep or charging
     receiver + battery check.
3. **Diagnostics**
   - Routines run history UI (filter failures/skips), logs with redaction, "why didn't it run?"
     explanation (permission missing, cooldown, constraints, daemon not running, quota).
   - Record trigger delivery → enqueue → execution trace for debugging.

---

## Testing strategy

### Unit tests (JUnit 5 + mockk + coroutines-test)

- `RoutineScheduleCalculatorTest`: daily/weekday next run, rollover, DST, timezone.
- `RoutineConstraintEvaluatorTest`: days/hours, overnight windows, cooldown, max/day, charging/api.
- `RoutineNotificationMatcherTest`: package filters, keywords, skip ongoing/group/own, debounce.
- `RoutineTemplateRendererTest`: variable substitution and unknown variable handling.
- `RoutineDispatcherTest`: disabled routine, master switch off, cooldown, unique enqueue (fake
  `RoutineWorkScheduler`).
- `RoutineAgentExecutorTest`: agent resolution/fallback to Master, failure mapping, timeout,
  notification policy/truncation.
- Repository/DAO mapping tests (fake DAO or in-memory); Room migration test in `androidTest` if
  practical.

### Manual/device matrix (required for OS triggers)

Test on at least one Android 12+ and one Android 14/15 device/emulator:

- Foreground, background, app swiped away, device locked, reboot.
- Permission granted / denied / revoked after creation.
- Duplicate suppression: rapid app switches, repeated notification updates, charger plugged twice.
- Doze: time routine may run late; verify next occurrence still correct.
- Notification result: tap opens correct screen; disable action; permission denied.
- Processor: routine execution while daemon started vs not started; API 34 foreground restriction.

---

## Key risks & mitigations

| Risk | Mitigation |
| --- | --- |
| `GoalScheduler` production wiring is large/unproven | Do not block v1 on it; use `RoutineActionExecutor` abstraction and add adapter in Phase 7 |
| WorkManager timing inexact | Accept minute-level drift; show "runs around 08:00"; add exact-alarm opt-in later |
| Background execution restricted on Android 12+/14 | Test worker behavior; use expedited WorkManager constraints; if daemon is stopped, fail gracefully with actionable notification instead of crashing |
| Notification privacy | In-memory snapshot only; package/keyword allowlists; redact logs; require explicit prompt variable use |
| Background location permission friction / Play policy | Keep opt-in and isolated; show clear permission status; fail disabled rather than polling location |
| Accidentally running destructive actions automatically | v1 prompt action read-only/summary-first; rely on existing approval policies; add explicit tool/action allowlist before permitting device-control actions |
| Runaway cost | Max runs/day + cooldown; use existing budget/cost checks; show run history and estimate warning |
| WorkManager duplicate jobs | Unique work names (`routine_time_<id>` REPLACE, `routine_exec_<id>` KEEP) + worker re-checks |

---

## Suggested PR breakdown

1. **PR 1:** Phase 0 + Phase 1 (tests unblocked, models, Room v29, repository, UI list/editor shell).
2. **PR 2:** Phase 2 (engine factory, dispatcher, worker, agent executor, result notifications,
   Run Now, tests).
3. **PR 3:** Phase 3 (time trigger + charging receiver + boot/reschedule + master switch; first
   shippable proactive routines).
4. **PR 4:** Phase 4 (app-open trigger via Accessibility service + package picker).
5. **PR 5:** Phase 5 (notification listener, matching, notification snapshot + template).
6. **PR 6:** Phase 6 (Play Services geofencing + permission flow + place picker).
7. **PR 7:** Phase 7 (GoalScheduler adapter, diagnostics/advanced controls).

**Start here:** PR 1 → PR 2 → PR 3. That gives working timed/charging routines without waiting
for notification/location permission work or GoalScheduler integration.
