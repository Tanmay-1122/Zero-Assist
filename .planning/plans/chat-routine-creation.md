# Chat-Driven Routine Creation & Management

## Goal

Let the user create and manage proactive routines through ordinary chat prompts in both:

- **Agent Group Chat** (`AgentGroupChatScreen`)
- **Terminal chat** (`TerminalScreen`)

Example prompts:

> "Remind me to drink water every night at 11pm."
> "Every weekday at 8, give me a morning briefing."
> "When my charger connects, summarize what changed today."
> "Change my water reminder to 10pm."
> "Disable my morning briefing."
> "Delete the charger routine."

The AI must:

1. Understand the request and ask a clarifying question in normal conversation when critical details are missing.
2. Call an app tool to create a **pending proposal** (never silently save a routine).
3. Show a native **Routine Proposal Card** in the chat with the proposed routine details.
4. Let the user **Add / Edit / Dismiss** for new routines, and confirm/edit/dismiss updates, deletes, enable, and disable proposals.
5. After confirmation, save the change through the existing repository and trigger scheduler, then update the card to its resolved state.

The AI must also be able to inspect existing routines (`list`/`get`) before proposing updates or deletions.

---

## Decisions (confirmed with user)

- **Surfaces:** Agent Group Chat + Terminal chat in v1.
- **Master switch off:** Confirming a new routine turns the global `proactiveRoutinesEnabled` switch on automatically, with a clear warning on the card. Same behavior for an explicit "Enable routine" confirmation.
- **V1 scope:** Create + manage existing routines (list, get, update, delete, enable, disable).
- **Card actions:** Add / Edit / Dismiss pattern:
  - Create: **Add routine** / **Edit** / **Dismiss**
  - Update: **Apply changes** / **Edit** / **Dismiss**
  - Delete: **Delete routine** / **Dismiss**
  - Enable/Disable: **Enable** / **Disable** / **Dismiss**
- **No auto-save:** Every mutating tool action only creates a pending proposal. Confirmation, editor save, or explicit dismiss resolves it.

---

## Current State (relevant facts)

- Proactive routine core, Room v29 persistence, UI, execution pipeline, and time/charging triggers are implemented.
- Routines and runs live in `routines` / `routine_runs` tables; `RoutineRepository` already handles validation-compatible persistence and next-run calculation.
- `RoutineEditorValidator` + `RoutineDraft` already contain the complete validation and draft conversion rules for every trigger, constraint, and action field.
- `RoutineSummaryFormatter` can summarize trigger, constraints, action, and run status.
- `RoutineAgentExecutor` renders prompt placeholders and runs agents in an isolated engine.
- `RoutineTriggerCoordinator` observes `routineRepository.routines` and the master switch, so saving/deleting/toggling a routine automatically arms/disarms time work.
- Agent Group Chat persists messages through `ConversationSessionManager` (`agent_chat_messages` table) and displays via `AgentGroupChatMessageList` / `AgentMessageBubble`.
- Terminal persists entries through `TerminalEntryRepository` (`terminal_entries` table) and renders via `TerminalBlockItem` / `TerminalOutputRenderer`.
- The actual model tool loop is in the Rust FFI session (`zeroclaw-android/zeroclaw-ffi/src/session.rs`); Kotlin-side app tools execute through UniFFI callback interfaces. `device_control` is the existing pattern (`device_control_dispatch.rs` + `DeviceControlCallbackHandler` + `registerDeviceControlHandler` in `ZeroClawDaemonService`).
- `tools_browse.rs` supplies the tool list used by the Kotlin prompt builder and tool browser.
- Native session tool count is capped at 20; `device_control` is pinned in `PINNED_SESSION_TOOLS` so it cannot be truncated.
- `ConversationSessionListener.onToolOutput(name, output)` receives raw tool output; this is not currently parsed for structured UI.
- The Kotlin and Rust sides both need awareness of an active chat scope so proposals are attached to the right conversation.
- No Room schema migration beyond v29 exists yet for proposals.

---

## Architecture Overview

```
User chat prompt
      |
      v
Model calls `routine_manager` tool
      |
      v
Rust FFI RoutineTool -> RoutineHandler callback
      |
      v
Kotlin RoutineToolCallbackHandler
      |
      v
RoutineChatToolService (validation + proposal creation)
      |
      +--> read-only actions (list/get) return JSON directly to model
      |
      +--> mutating actions (create/update/delete/enable/disable)
              persist RoutineProposal(status=PENDING) in Room
              return JSON "pending confirmation" to model
      |
      v
Chat screen observes proposals for its scope
      |
      v
RoutineProposalCard rendered inline
      |
      +--> Add/Apply/Delete/Enable -> RoutineProposalManager.confirmProposal()
      |        -> repository.saveRoutine / deleteRoutine
      |        -> enable master switch when required
      |        -> status becomes ADDED/APPLIED/DELETED/ENABLED/DISABLED
      |        -> RoutineTriggerCoordinator observes repository and re-arms
      |
      +--> Edit -> RoutineEditorScreen (prefilled)
      |        -> on Save -> manager marks proposal resolved
      |
      +--> Dismiss -> status DISMISSED
```

Key design rule: **the model's tool only proposes; the user confirms through native UI**. The card state is persisted, so it survives recomposition, navigation, and app restarts.

---

## 1. Data Model & Persistence (Room v30)

### Domain models

Create `app/src/main/java/com/zeroclaw/android/routine/RoutineProposal.kt`:

```kotlin
enum class RoutineProposalAction {
    CREATE,
    UPDATE,
    DELETE,
    ENABLE,
    DISABLE,
}

enum class RoutineProposalStatus {
    PENDING,
    ADDED,
    APPLIED,
    DELETED,
    ENABLED,
    DISABLED,
    DISMISSED,
    FAILED,
    STALE,
}

@Serializable
data class RoutineProposalPayload(
    val proposedRoutine: Routine? = null,       // CREATE, UPDATE
    val targetRoutineId: String? = null,        // UPDATE, DELETE, ENABLE, DISABLE
    val targetRoutineSnapshot: Routine? = null, // display for UPDATE/DELETE/ENABLE/DISABLE
    val expectedUpdatedAtEpochMs: Long? = null, // UPDATE optimistic concurrency
)

data class RoutineProposal(
    val id: String,
    val scopeId: String,
    val action: RoutineProposalAction,
    val status: RoutineProposalStatus,
    val payload: RoutineProposalPayload,
    val createdAtEpochMs: Long,
    val updatedAtEpochMs: Long,
    val resolvedRoutineId: String? = null,
    val errorMessage: String? = null,
)
```

- Reuse the existing `Routine` model (already `@Serializable`) for proposed/snapshot routines.
- Use `RoutineJson.json` for payload JSON encode/decode.

### Room

Add:

- `data/local/entity/RoutineProposalEntity.kt`
  - `id` PK
  - `scopeId`
  - `action`
  - `status`
  - `payloadJson`
  - `createdAtEpochMs`
  - `updatedAtEpochMs`
  - `resolvedRoutineId` nullable
  - `errorMessage` nullable
  - Index on `(scopeId, createdAtEpochMs)`
- `data/local/dao/RoutineProposalDao.kt`
  - `observeForScope(scopeId): Flow<List<RoutineProposalEntity>>` ordered by `createdAtEpochMs ASC`
  - `getById(id): RoutineProposalEntity?`
  - `insert(entity)` (`REPLACE`)
  - `update(entity)`
  - `deleteForScope(scopeId)` (used when clearing terminal scrollback)
  - optional trim helper if proposal history grows
- `data/repository/RoutineProposalRepository.kt`
  - Flow/suspend API mapping JSON, gracefully skipping malformed payload rows with log warnings (match `RoutineRepository` pattern)
  - `observeForScope`, `get`, `save`, `update`, `deleteForScope`
- Bump `ZeroClawDatabase` from version 29 to **30**, register entity + DAO, add manual `MIGRATION_29_30`, generate `30.json`, and verify schema SQL against the migration SQL.
- Register `routineProposalRepository` in `ZeroClawApplication` during repository initialization.

### Scopes

A proposal belongs to one chat surface/conversation:

- Agent Group Chat: `scopeId = "agent:<familyId>"`
- Terminal: `scopeId = "terminal"`
- Background/routine execution: `"background"` (mutating routine tool calls are rejected)

Add `service/routine/RoutineChatScope.kt`:

- App-global `Mutex` + active scope holder.
- `suspend fun <T> withScope(scopeId: String, block: suspend () -> T): T`
  - Serializes tool-capable turns and sets/clears the active scope.
- Wrap actual model sends:
  - Agent Group Chat: wrap `conversationEngine.sendMessage(...)` with `"agent:${_familyId.value}"`.
  - Terminal: wrap `sessionBridge.send(...)` / agent turn path with `"terminal"`.
  - Routine executor: `AgentConversationPromptInvoker` wraps its isolated engine send with `"background"`.
- The Rust callback handler reads the active scope through this holder.

---

## 2. Tool Contract (`routine_manager`)

Expose one tool to reduce token/tool-budget overhead: `routine_manager`.

### Actions

| Action | Type | Result |
| --- | --- | --- |
| `list` | read-only | JSON of routines + agents + master-switch state |
| `get` | read-only | Full routine JSON for `routine_id` |
| `create` | mutating proposal | Pending CREATE card |
| `update` | mutating proposal | Pending UPDATE card |
| `delete` | mutating proposal | Pending DELETE card |
| `enable` | mutating proposal | Pending ENABLE card |
| `disable` | mutating proposal | Pending DISABLE card |

`list` response shape (compact):

```json
{
  "ok": true,
  "master_switch_enabled": false,
  "agents": [{"id": "...", "name": "Master", "enabled": true, "is_master": true}],
  "routines": [
    {
      "id": "...",
      "name": "Drink water",
      "enabled": true,
      "trigger_summary": "Daily at 23:00",
      "action_summary": "Ask Master agent: ...",
      "next_run_at_epoch_ms": 1767...
    }
  ]
}
```

`get` returns the full routine definition needed for editing:
id, name, enabled, trigger fields, constraints fields, action fields (agent id/name, prompt template, notify policy), timestamps.
Unknown routine id/action or malformed JSON returns:
```json
{"ok": false, "error": "Routine not found", "field_errors": {...}}
```

### Create / update parameters

Use flat, explicit JSON fields matching `RoutineDraft`:

- Common:
  - `action` (required)
  - `routine_id` (required for get/update/delete/enable/disable)
  - `name`
  - `enabled`
  - `trigger_type`: `time` | `charging` | `app_opened` | `notification_posted` | `location`
  - `agent_id` / `agent_name` (omit or null = default agent: enabled master, else any enabled agent)
  - `prompt_template`
  - `notify_policy`: `summary` | `full` | `silent`
- Trigger fields:
  - time: `minute_of_day` (0..1439), `days_of_week` (array of ISO 1..7)
  - charging: `charging_on_connect` (bool)
  - app_opened: `app_package`
  - notification: `notification_packages` (array), `notification_keyword`
  - location: `place_label`, `latitude`, `longitude`, `radius_meters`, `location_enter`
- Constraints:
  - `active_days`
  - `active_hours_start`, `active_hours_end` (both supplied to enable hours; null/omitted = unrestricted)
  - `min_interval_minutes`, `max_runs_per_day`
  - `require_charging`, `require_network`, `requires_notification_access`

### Validation and update semantics

- **Create:** parse fields into a `RoutineDraft` (starting from `RoutineDraft()` defaults, applying supplied values), then validate with `RoutineEditorValidator.validate(...)`.
  - Resolve `agent_name` to an agent id if supplied; missing/duplicate/disabled agent returns readable validation error.
  - Use new UUID and current timestamps.
  - Reject invalid input with `ok:false` and field errors so the model can ask the user or retry.
- **Update:** load existing routine; start from `existing.toDraft()` and override **only fields explicitly present** in the tool JSON.
  - Presence must be tracked (`containsKey` / optional wrapper) so omitted fields preserve existing values, while explicit `agent_id: null` resets to master.
  - Validate with `RoutineEditorValidator`.
  - Store `targetRoutineId`, `targetRoutineSnapshot = existing`, `expectedUpdatedAtEpochMs = existing.updatedAtEpochMs`, and `proposedRoutine` (existing id/createdAt preserved, proposed config applied).
- **Delete / Enable / Disable:** require existing `routine_id`; store target snapshot and expected timestamp. No changes yet.
- **Background guard:** if active scope is `"background"` (or not a chat scope), all `routine_manager` actions fail with `"Routine tools are only available in user chat."` This prevents routine prompts from silently proposing/altering themselves.
- Mutating actions return:
```json
{
  "ok": true,
  "requires_confirmation": true,
  "proposal_id": "...",
  "action": "create",
  "summary": "Drink water - Daily at 23:00",
  "instructions": "Tell the user to review and confirm the routine card. Do not claim it is saved yet."
}
```

---

## 3. Rust FFI Tool & Callback (`zeroclaw-ffi`)

Add new callback plumbing mirroring `device_control_dispatch.rs`:

### `zeroclaw-android/zeroclaw-ffi/src/routine_dispatch.rs`

- `#[uniffi::export(callback_interface)] pub trait RoutineHandler: Send + Sync { fn execute_routine_tool(&self, params_json: String) -> Result<String, FfiError>; }`
- Global `Mutex<Option<Arc<dyn RoutineHandler>>>`.
- `#[uniffi::export] pub fn register_routine_handler(handler: Box<dyn RoutineHandler>)`
- `#[uniffi::export] pub fn unregister_routine_handler()`
- `dispatch_from` clones handler out of mutex before invoking callback (same deadlock-safe pattern as device control).
- Add `mod routine_dispatch;` in `lib.rs`.

### Rust tool `routine_manager`

- Add `session/routine_tools.rs` implementing `Tool`:
  - `name = "routine_manager"`
  - Detailed description covering:
    - when to use it (create/update/delete/enable/disable/list/get proactive routines from natural language),
    - how to map "every night at 11pm" -> `time` + minute 1380 + all days,
    - weekday/weekend mapping,
    - default agent when omitted: the enabled master agent, falling back to the highest-priority enabled agent,
    - prompt should tell the agent what to say so the result notification is useful,
    - ask a concise clarifying question if a critical detail is missing/ambiguous,
    - call `list` before updating/deleting/enabling/disabling existing routines,
    - never say a routine is saved until the tool result says pending confirmation and the user confirms the card,
    - note that time/charging triggers are armed now; other triggers can be proposed but show "not armed yet".
  - `parameters_schema()` JSON matching all fields above (`additionalProperties: false` where practical, required `action`).
  - `execute(args)` serializes args JSON and dispatches via `spawn_blocking` into `routine_dispatch::dispatch`, converts response `ok`/`success` into `ToolResult { success, output, error }` like `DeviceControlTool`.
- Register `Box::new(FfiRoutineTool)` in `build_tools_registry` in `session.rs`.
- Add `"routine_manager"` to `PINNED_SESSION_TOOLS` so truncation can never drop it.
- Add a `## Proactive Routines` system prompt section in `session.rs` instructing the model to use the tool and never claim unsaved changes are complete. Keep it concise.
- Add `routine_manager` to `tools_browse.rs` as an always-active session tool with schema JSON so:
  - Kotlin `ToolsBridge.listTools()` includes it in `AgentConversationEngine` prompt tools section,
  - tool browser UI can show it,
  - prompt-guided models can call it.
- Update Rust tests for tool listings/pinning/schema/dispatch lock safety.

### Kotlin callback bridge

- Add `service/routine/RoutineToolCallbackHandler.kt` implementing generated `RoutineHandler`:
  - Reads active scope from `RoutineChatScope`.
  - Gets `ZeroClawApplication` repositories, awaits `repositoriesReady` with timeout (15s) similarly to receivers if needed.
  - Runs `RoutineChatToolService.handle(paramsJson, scopeId)` under `runBlocking(Dispatchers.IO)` (match `DeviceControlCallbackHandler`).
  - Contains all exceptions and returns structured JSON errors (never lets raw exceptions cross FFI).
- Add `RoutineChatToolService.kt` as the pure-suspend, unit-testable core:
  - `handle(paramsJson: String, scopeId: String): String`
  - Parses request with pure parser; routes read-only vs proposals.
  - Uses `RoutineEditorValidator` for validation, `AgentRepository` for agent name resolution, `RoutineRepository` for existing routines, `RoutineProposalRepository` for persistence, `SettingsRepository` for master-switch state in list response.
- Register the callback in `ZeroClawDaemonService.attemptStart(...)` alongside shared-folder and device-control handlers:
  - `com.zeroclaw.ffi.registerRoutineHandler(RoutineToolCallbackHandler(context = this@ZeroClawDaemonService, ...))`
- Unregister in `handleStop` / cleanup alongside `unregisterDeviceControlHandler()`.
- Run `:lib:buildUniffiBindings` to generate Kotlin bindings for `RoutineHandler`; compile app.

---

## 4. Proposal Manager (Confirm / Edit / Dismiss)

Create `service/routine/RoutineProposalManager.kt`, constructed by `ZeroClawApplication` with repository, proposal repository, settings repository, work scheduler, clock, id generator.

### Methods

- `proposeCreate(scopeId, draft): ProposalCreationResult`
- `proposeUpdate(scopeId, routineId, draftOverride): ProposalCreationResult`
- `proposeDelete(scopeId, routineId): ProposalCreationResult`
- `proposeSetEnabled(scopeId, routineId, enabled): ProposalCreationResult`
- `confirmProposal(proposalId): ProposalConfirmResult`
- `dismissProposal(proposalId): Boolean`
- `resolveProposalFromEditor(proposalId, savedRoutine): Boolean`

Use a `Mutex` around confirm/dismiss/resolve to make double taps safe.

### Confirm behavior by action

All confirm operations:

- Load proposal; if not `PENDING`, return current status (idempotent).
- Perform operation; on success update proposal status, `resolvedRoutineId`, clear error, update timestamp.
- On recoverable failure (missing target, stale, validation/persistence error) set `status = FAILED` or `STALE` with readable `errorMessage` and keep card visible.

Specific behavior:

- **CREATE**
  - If `proactiveRoutinesEnabled` is false, call `settingsRepository.setProactiveRoutinesEnabled(true)` (card warned user).
  - Save `proposedRoutine` via `routineRepository.saveRoutine(...)`.
  - For time triggers, repository computes `nextRunAtEpochMs`; `RoutineTriggerCoordinator` flow observes the new routine and arms WorkManager.
  - Status -> `ADDED`, `resolvedRoutineId = routine.id`.
- **UPDATE**
  - Reload current routine. If missing -> `FAILED("Routine no longer exists")`.
  - If `current.updatedAtEpochMs != payload.expectedUpdatedAtEpochMs` -> `STALE("Routine changed since this proposal was created")` (card shows stale message; user can Dismiss or Edit).
  - Otherwise save proposed routine with `updatedAtEpochMs = now`, preserving original `createdAtEpochMs`/`lastRunAtEpochMs` (repository already preserves existing fields). Status -> `APPLIED`.
- **DELETE**
  - If routine missing -> treat as already deleted, mark `DELETED`.
  - Cancel execution work and time work for routine id, then `routineRepository.deleteRoutine(id)` (also deletes runs). Status -> `DELETED`.
  - Coordinator flow will also reconcile; explicit cancel prevents stale work between delete and flow emission.
- **ENABLE / DISABLE**
  - If missing -> `FAILED("Routine no longer exists")`.
  - Save copy with `enabled = true/false`, `updatedAtEpochMs = now`.
  - For ENABLE, if master switch off, enable master switch (same explicit warning behavior).
  - Status -> `ENABLED` / `DISABLED`.
  - Coordinator flow arms/disarms time work; disabling also cancels pending execution work? At minimum disabled state rejects work; optionally cancel execution work.

### Edit resolution

When the editor saves a proposal-prefilled routine:

- `resolveProposalFromEditor(proposalId, savedRoutine)`:
  - Load proposal; if not pending, return.
  - CREATE: if master switch off enable it; ensure saved routine exists; mark `ADDED`, `resolvedRoutineId = savedRoutine.id`.
  - UPDATE: mark `APPLIED`, `resolvedRoutineId = savedRoutine.id`.
  - Other actions do not expose Edit.
- Editor itself persists the routine via existing save path first; manager only updates proposal state / master switch. On create editor save, if the editor generated a new id, resolved routine id uses saved id.

### Dismiss behavior

- Only `PENDING` -> `DISMISSED`; no repository changes. Idempotent.

---

## 5. Chat UI Integration

### Shared composable

Create `ui/component/RoutineProposalCard.kt` (or `ui/screen/routines/`):

Inputs:
- `proposal: RoutineProposal`
- `masterSwitchEnabled: Boolean`
- optional `agents: List<Agent>` for agent display / preflight hints
- `isProcessing: Boolean`
- callbacks `onConfirm`, `onEdit`, `onDismiss`

Display:

- Header badge/icon by action:
  - Create: "New routine"
  - Update: "Update routine"
  - Delete: "Delete routine"
  - Enable/Disable: "Enable routine" / "Disable routine"
- Populated fields from proposed routine (CREATE/UPDATE) or target snapshot (DELETE/ENABLE/DISABLE):
  - Name
  - Trigger: `RoutineSummaryFormatter.triggerSummary`
  - Constraints: `RoutineSummaryFormatter.constraintsSummary`
  - Action: agent name or "Master agent" (or the fallback agent's name when the master is unavailable), prompt preview/full text, notification policy label
  - Current status/next-run metadata for updates/management where helpful
- Warning chips/note:
  - Master switch off + action CREATE or ENABLE -> "Proactive routines are off. Confirming will turn them on."
  - Trigger not armed yet (AppOpened / NotificationPosted / Location) -> "This trigger type is not armed yet."
  - Missing/disabled target agent -> preflight warning.
  - Status badge for resolved states and error message for FAILED/STALE.
- Buttons:
  - CREATE PENDING: `Add routine` (primary), `Edit`, `Dismiss`
  - UPDATE PENDING: `Apply changes` (primary), `Edit`, `Dismiss`
  - DELETE PENDING: `Delete routine` (error color), `Dismiss`
  - ENABLE/DISABLE PENDING: `Enable`/`Disable`, `Dismiss`
  - Disable buttons while `isProcessing`.
  - Resolved: show status text and hide/disable action buttons.
- Follow existing Material 3 card styles (`CardDefaults.cardColors(surfaceContainerLow)`, typography, theme colors).

### Agent Group Chat

- `RoutineProposalRepository` observes `"agent:<familyId>"` proposals.
- `AgentGroupChatViewModel`:
  - collect proposals for current `_familyId` (`flatMapLatest` on family id).
  - expose `proposals: StateFlow<List<RoutineProposal>>`.
  - `confirmProposal(id)`, `dismissProposal(id)`: launch `proposalManager`; expose `processingProposalIds: StateFlow<Set<String>>` so card disables buttons; errors are reflected in proposal row.
  - `refresh` automatically through Room flow.
- `AgentGroupChatScreen`:
  - collect proposals and pass to `AgentGroupChatMessageList`.
  - add callback `onOpenProposalEditor: (String) -> Unit` (default empty for previews/callers).
  - `AgentGroupChatMessageList` renders merged timeline: existing messages + proposal cards sorted by timestamp, each with stable key; proposal cards use shared composable.
  - keep typing indicator/streaming behavior unchanged.
- `ZeroClawNavHost` passes `onOpenProposalEditor = { proposalId -> navController.navigate(RoutineEditorRoute(proposalId = proposalId)) }` to both `AgentGroupChatScreen` and `TerminalScreen`.
- Wrap the model send in group chat with `RoutineChatScope.withScope("agent:${_familyId.value}")` so the tool callback creates proposals under the right conversation scope.

### Terminal

- `TerminalViewModel`:
  - observe `routineProposalRepository.observeForScope("terminal")` into `proposals: StateFlow<List<RoutineProposal>>` (or add to `TerminalState`).
  - `confirmProposal`, `dismissProposal`, `processingProposalIds`.
  - existing scrollback clear (`repository.clear()`) also clears terminal proposals (`deleteForScope("terminal")`).
- `TerminalScreen`:
  - pass proposals and callbacks to terminal content; render merged timeline of terminal blocks + `RoutineProposalCard` items ordered by timestamp (consider reverseLayout ordering carefully; ensure newest card appears in chronological position).
  - add `onOpenProposalEditor` callback.
- Wrap Terminal model send with `RoutineChatScope.withScope("terminal")`.
- Add `"routine_manager" to "routine"` style display label in `ToolDisplayFormatter` so thinking card tool entry is readable.

### Editor prefill from proposal

- Extend `Route.kt`:
```kotlin
@Serializable
data class RoutineEditorRoute(
    val routineId: String? = null,
    val proposalId: String? = null,
)
```
- Extend `RoutineEditorScreen`/`RoutineEditorViewModel` load logic:
  - `loadRoutine(routineId, proposalId)`; idempotency key includes both.
  - If `proposalId != null`: load proposal via `routineProposalRepository`; if missing emit NotFound / back.
    - CREATE: prefill draft from `proposal.proposedRoutine.toDraft()`, remember proposal id; save creates routine.
    - UPDATE: prefill from `proposal.proposedRoutine.toDraft()`, load target existing routine metadata; save updates target (using existing id/createdAt), preserve update semantics; mark proposal applied.
  - After successful save with `proposalId`: call `routineProposalManager.resolveProposalFromEditor(proposalId, savedRoutine)` (enable master switch for create when off).
  - If user backs out without saving, proposal remains pending.
- NavHost routine editor screen passes `proposalId` through; onSaved pops back to chat where the card now shows resolved state.
- `RoutineEditorScreen` top bar in shell shows "Routine" as before; optionally "Routine proposal" when proposalId non-null.

---

## 6. Prompting & Model Behavior Details

- Tool description + system prompt guidance must instruct the model:
  - Use `routine_manager` for automatic/proactive routines, reminders, schedules, charging actions, and managing them.
  - Do not use `device_control` or other tools for routine management.
  - Infer natural language times:
    - "every night at 11pm" -> time trigger, `minute_of_day=1380`, all 7 days.
    - "weekdays at 8am" -> days [1..5], `minute_of_day=480`.
    - "weekends at 9" -> days [6,7], `minute_of_day=540`.
    - "when charger connects/disconnects" -> charging trigger with `charging_on_connect` true/false.
  - For a reminder, write a prompt that makes the agent produce a short reminder message (e.g. "Remind me to drink water. Reply with a short, friendly reminder."), default `notify_policy=summary`, default agent (enabled master agent, else any enabled agent), default constraints.
  - Ask a short follow-up question in normal chat if the request is too ambiguous (e.g. no trigger/time and user did not say "whenever", or unclear target routine when managing).
  - For update/delete/enable/disable: call `routine_manager action=list` first to find routine ids/names; if ambiguous multiple matches ask user which one. Use `get` when full prompt/constraints needed.
  - Never say "I added/changed/deleted your routine" until the tool returned `requires_confirmation`; instead explain the card is ready and ask user to confirm Add/Apply/Delete.
  - After user confirmation, the UI card itself confirms; no need for model to re-call tool (unless user asks in chat). Optionally when chat continues, model can call `list` to report actual state.
- Model should not invent destructive actions; only update/delete/enable/disable with explicit user request.

---

## 7. Edge Cases & Safety

- **No auto-save from model output:** only card confirmation / editor save persists.
- **Double confirm:** mutex + status check -> idempotent.
- **Proposal created while app background / screen rotated:** persisted in Room; UI re-observes.
- **Routine updated or deleted elsewhere before confirm:** update returns `STALE`/`FAILED`; delete handles missing as done; enable/disable returns `FAILED` with clear error.
- **Master switch off:** card warns before confirm; CREATE/ENABLE confirm turns it on automatically; other actions leave it off.
- **Background routine execution:** routine agent tool loop uses `"background"` scope; `routine_manager` refuses all actions, so a routine cannot propose or mutate routines.
- **Trigger not armed yet (AppOpened / NotificationPosted / Location):** allowed to propose (editor supports them) but card shows clear "not armed yet" warning; tool description recommends time/charging for working routines.
- **Agent missing/disabled or no credentials:** validation blocks proposal creation when explicit agent id/name is invalid/disabled. For a default-target routine, execution/preflight/card warnings use `RoutineAgentResolver`: enabled master agent first, otherwise the highest-priority enabled agent; only when no enabled agent exists does the card warn and execution fail readably. Keep consistent with editor.
- **LLM sends malformed/unknown args:** service returns structured error JSON; model can self-correct/ask user; no proposal created.
- **Long prompt/name:** `RoutineEditorValidator` limits enforced; tool errors return field messages.
- **Scope leakage:** callback rejects unknown/background scopes; active scope protected by `RoutineChatScope` mutex.
- **Chat history / terminal clear:** proposals remain tied to old chat family; terminal clear clears terminal proposals.
- **Daemon restart:** routine handler registered in `attemptStart`, unregistered in stop; if unregistered, Rust tool returns clear "routine handler not registered" error.

---

## 8. Phased Implementation Plan

### Phase A — Proposal domain, Room v30, manager core

1. Add `RoutineProposal` models + repository + entity/DAO + migration 29→30 + schema 30 + app wiring.
2. Add `RoutineProposalManager` confirm/dismiss/edit-resolution logic including master-switch auto-enable, stale handling, cancel work on delete.
3. Unit tests: fake DAO/repo mapping & ordering, manager create/update/delete/enable/disable/confirm/dismiss/idempotency/stale/master switch.

**Done when:** proposals can be persisted, observed, confirmed/dismissed in pure tests; routine repository changes work as expected.

### Phase B — Tool service, parser, FFI callback & Rust tool

1. Add `RoutineToolRequestParser` + `RoutineChatToolService` with validation/reuse `RoutineEditorValidator`, list/get JSON, proposal creation, background scope guard.
2. Add `RoutineChatScope` and wrap group chat, terminal, and routine invoker sends.
3. Add Rust `routine_dispatch.rs`, `session/routine_tools.rs`, `FfiRoutineTool`, `tools_browse` entry, session pin/prompt guidance, register in `session.rs`; update `ZeroClawDaemonService` register/unregister.
4. Add Kotlin `RoutineToolCallbackHandler`, app wiring using `RoutineProposalManager` + `RoutineChatToolService`.
5. Build UniFFI bindings; compile app + Rust tests; Kotlin unit tests parser/service/callback.

**Done when:** model calls `routine_manager` in both chat surfaces, creates pending proposals in Room, list/get work, background scope rejected; no UI card yet needed to verify via DB/logs/tests.

### Phase C — Chat UI cards & editor integration

1. Build shared `RoutineProposalCard` composable + pure presenter/warning logic.
2. Integrate into Agent Group Chat (`proposals` flow, merged timeline, confirm/dismiss callbacks, editor nav callback).
3. Integrate into Terminal (proposals flow, merged timeline, confirm/dismiss, editor nav callback, clear scope).
4. Extend `RoutineEditorRoute`/ViewModel/Screen/NavHost for proposal prefill + save resolution.
5. Add ViewModel/presenter unit tests where feasible; compile + targeted tests.

**Done when:** prompt in Agent Group Chat/Terminal shows filled card; Add saves routine + turns on master if needed + arm trigger; Edit opens prefilled editor and resolves card; Dismiss dismisses; card persists across navigation/recreation.

### Phase D — Management flows, polish, QA

1. Verify list/get/update/delete/enable/disable prompts end-to-end; handle stale conflicts and ambiguous names in prompt guidance/tests.
2. Tune tool description/system prompt; add snapshots/manual QA checklist.
3. Run full targeted prose tests:
   - Existing routine tests (107 currently passing) + new proposal/parser/manager tests
   - Rust `zeroclaw-ffi` tests if runnable offline; `:app:compileDebugKotlin` / `:app:compileDebugUnitTestKotlin`
   - Manual device/emulator checklist (below)
4. Update `.planning/plans/proactive-routines.md` cross-reference or add this plan link.

---

## 9. Test Plan

### Unit tests (Kotlin)

- `RoutineProposalRepositoryTest`: JSON round-trip, malformed payload skip, scope ordering/limits.
- `RoutineToolRequestParserTest`:
  - create time "11pm" -> minute 1380/all days
  - weekday/weekend mapping
  - charging connect/disconnect
  - create defaults (default agent, notify summary, default constraints)
  - update partial override preserves unspecified fields; explicit null agent resets master
  - invalid time/package/notify/action returns field errors
- `RoutineChatToolServiceTest`:
  - create persists pending proposal, does not save routine yet
  - update checks existing/expected version, creates pending proposal
  - delete/enable/disable create proposals with target snapshot
  - list/get response includes routines, agents, master switch
  - unknown routine/malformed JSON returns structured error
  - background scope rejected for all actions
- `RoutineProposalManagerTest`:
  - confirm CREATE saves routine, enables master when off, status ADDED, resolved id set
  - confirm twice is idempotent (one routine)
  - confirm CREATE with master already on leaves setting
  - confirm UPDATE applies changes, preserves createdAt/lastRun, status APPLIED
  - confirm stale UPDATE -> STALE; missing target -> FAILED
  - confirm DELETE removes routine/runs, cancels work/time, status DELETED
  - confirm ENABLE/DISABLE updates enabled and master switch for enable only
  - dismiss -> DISMISSED no changes; resolved dismiss no-op
  - resolveProposalFromEditor marks added/applied and enables master for create
- `RoutineProposalCard` presenter tests: warning text for master switch off, unarmed triggers, preflight agent errors; action button labels per action/status.
- Existing test suites must remain green (routine tests: currently 107 across 14 suites).

### Rust tests

- `routine_dispatch.rs`: handler lock released across blocking callback; error when handler not registered.
- `tools_browse.rs`: `routine_manager` active/schema present; session tool classification test updated.
- `session.rs`: pinned truncation test includes `routine_manager`; system prompt contains routine guidance; `routine_manager` present in tool specs.
- Optionally `routine_tools.rs` unit test response parsing/success mapping.

### Manual QA checklist

1. Agent Group Chat: "Remind me to drink water every night at 11pm." -> model calls tool -> card shows name, Daily at 23:00, constraints, master agent prompt, Summary notification -> Add -> routine appears in Routines screen, next run 23:00, card shows Added, master switch on if it was off.
2. Same prompt in Terminal chat -> card renders/works; proposal persists after navigation/app restart.
3. Dismiss card -> no routine created; card shows Dismissed.
4. Edit create card -> editor prefilled -> save -> routine created, card resolved; back without save leaves card pending.
5. Master switch off warning -> Add turns switch on automatically; verify Routines screen toggle reflects it.
6. Management: "Pause my water reminder" -> list resolves id -> card Enable/Disable -> Disable -> routine disabled and time work disarmed; "Change it to 10pm" -> Update card -> Apply -> time re-armed; "Delete it" -> Delete card -> removed from list/run history; editing stale routine between proposal and confirm shows stale error.
7. Trigger warning: propose AppOpened/Notification/Location trigger -> card shows "not armed yet".
8. Background guard: routine prompt that tries to call routine_manager cannot create/alter routines (tool error).
9. Cooldown / existing Reuse: Existing manual Run now, time trigger, charging trigger still work after routine created via chat.
10. Malformed / ambiguous prompt: "remind me later" -> model asks clarifying question instead of guessing; duplicate routine names -> asks which one.

---

## Implementation status (2026-12-19)

- Phases A–C implemented (uncommitted): Room v30 persistence + migration, proposal manager, parser/tool service/scope guard, Rust `routine_manager` tool + UniFFI callback, shared proposal card, Agent Group Chat + Terminal timelines, editor prefill/resolution.
- Default-target routines prefer the enabled master agent and fall back to the highest-priority enabled agent (shared `RoutineAgentResolver`) in execution, preflight, cards, summaries, editor, and Routines list.
- Automated verification:
  - Kotlin targeted suite: 22 suites, 170 tests, 0 failures (`:app:testDebugUnitTest --offline` filters: routine/repository/service.routine/`RoutineProposalCardPresenterTest`/`ChatTimelineTest`/`TerminalTimelineTest`/`ToolDisplayFormatterTest.routineManagerUsesRoutinePrefix`).
  - Rust: `cargo test --offline routine` in `zeroclaw-android/zeroclaw-ffi` -> 5 passed, 0 failed.
  - `:app:compileDebugKotlin --offline` succeeds.
- Known pre-existing failures (not touched): `ToolDisplayFormatterTest.authorizationBasicRedactedBearerPreserved` and `bearerTokenPreservesLabel` expect `Bearer [REDACTED]`; `DISPLAY_AUTH_HEADER_PATTERN` currently rewrites it to `Authorization: [REDACTED]`. Full unit suite also has unrelated `devicecontrol` baseline failures.
- Manual device QA (items 1–10 above) still pending: no emulator/device attached in this environment.
