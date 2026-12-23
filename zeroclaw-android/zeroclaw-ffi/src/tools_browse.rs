/*
 * Copyright 2026 ZeroClaw Community
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 */

//! Tool inventory browsing for the Android dashboard.
//!
//! Enumerates all available tools from the daemon config and installed
//! skills without instantiating the actual tool objects (which require
//! runtime dependencies like security policies and memory backends).

use crate::config_compat;
use crate::error::FfiError;

/// A tool specification suitable for display in the Android tools browser.
///
/// Contains metadata about a tool without the actual tool instance, making
/// it safe and lightweight for FFI transfer.
#[derive(Debug, Clone, serde::Serialize, uniffi::Record)]
pub struct FfiToolSpec {
    /// Unique tool name (e.g. `"shell"`, `"file_read"`).
    pub name: String,
    /// Human-readable description of the tool.
    pub description: String,
    /// Origin of the tool: `"built-in"` or the skill name.
    pub source: String,
    /// JSON schema for the tool parameters, or `"{}"` if unavailable.
    pub parameters_json: String,
    /// Whether the tool is usable in the current Android session.
    ///
    /// Session-available tools (memory, web tools) are active.
    /// Tools requiring a `SecurityPolicy` (shell, file I/O, git) are
    /// inactive because they can only execute through daemon-channel routing.
    pub is_active: bool,
    /// Human-readable reason the tool is inactive, or empty string when active.
    ///
    /// Common values:
    /// - `""` -- tool is active
    /// - `"Requires daemon-channel security policy"` -- requires `SecurityPolicy`
    /// - `"Disabled in settings"` -- config flag is off
    pub inactive_reason: String,
}

/// Describes a built-in tool with a static name and description.
struct BuiltInTool {
    /// Tool name as registered in the tool registry.
    name: &'static str,
    /// Brief description of what the tool does.
    description: &'static str,
}

/// Static list of all core built-in tools.
///
/// These tools are always available when the daemon is running.
const CORE_TOOLS: &[BuiltInTool] = &[
    BuiltInTool {
        name: "shell",
        description: "Execute shell commands through daemon-channel security policy. Shell = sandbox: on Android, shell commands are routed through sandbox_execute inside the isolated Alpine environment.",
    },
    BuiltInTool {
        name: "file_read",
        description: "Read file contents with path validation",
    },
    BuiltInTool {
        name: "file_write",
        description: "Write content to files with path validation",
    },
    BuiltInTool {
        name: "memory_store",
        description: "Store a key-value pair in the memory backend",
    },
    BuiltInTool {
        name: "memory_recall",
        description: "Recall memories matching a keyword query",
    },
    BuiltInTool {
        name: "memory_forget",
        description: "Remove a memory entry by key",
    },
    BuiltInTool {
        name: "git_operations",
        description: "Perform git operations in the workspace directory",
    },
    BuiltInTool {
        name: "screenshot",
        description: "Capture screenshots with security policy enforcement",
    },
    BuiltInTool {
        name: "image_info",
        description: "Extract metadata and dimensions from image files",
    },
    BuiltInTool {
        name: "shared_folder_list",
        description: "List files and directories in a shared folder selected via Android file picker",
    },
    BuiltInTool {
        name: "shared_folder_read",
        description: "Read a file from the shared folder. Text files return raw content; binary files return base64",
    },
    BuiltInTool {
        name: "shared_folder_write",
        description: "Write a file or create a directory in the shared folder. Overwrites existing files",
    },
    BuiltInTool {
        name: "workflow_folder_list",
        description: "List files and directories in the default or selected workflow folder",
    },
    BuiltInTool {
        name: "workflow_folder_read",
        description: "Read a file from the workflow folder. Text files return raw content; binary files return base64",
    },
    BuiltInTool {
        name: "workflow_folder_write",
        description: "Write a file or create a directory in the workflow folder. Overwrites existing files",
    },
];

/// Optional tools that depend on config flags.
const BROWSER_TOOLS: &[BuiltInTool] = &[
    BuiltInTool {
        name: "browser_open",
        description: "Open a URL in a headless or remote browser",
    },
    BuiltInTool {
        name: "browser",
        description: "Full browser automation (navigation, clicks, screenshots)",
    },
];

/// HTTP request tool (available when HTTP is enabled).
const HTTP_TOOL: BuiltInTool = BuiltInTool {
    name: "http_request",
    description: "Make HTTP requests with domain allowlist enforcement",
};

/// First-party Termux capability discovery tool backed by Zero-Assist's bridge.
const TERMUX_CAPABILITIES_TOOL: BuiltInTool = BuiltInTool {
    name: "termux_get_capabilities",
    description: "LEGACY / OPT-IN ONLY. Inspect the user's local Termux runtime through Zero Assist's authenticated bridge. Returns installed commands, Python version, workspace paths, proot status, and execution limits. Only registered when the user explicitly enables the Termux plugin; the Linux sandbox (sandbox_execute) is the default shell backend.",
};

/// First-party low-risk Termux execution tool backed by Zero-Assist's bridge.
const TERMUX_RUN_TOOL: BuiltInTool = BuiltInTool {
    name: "termux_run",
    description: "LEGACY / OPT-IN ONLY. Execute commands directly in the user's existing Termux environment on the Android device. Only registered when the user explicitly enables the Termux plugin. Use only when the user explicitly asks to interact with their Termux installation, its files, or Android host tools. For general Linux commands, packages, and scripting, use sandbox_execute instead.",
};

/// First-party Linux sandbox shell execution tool backed by Zero-Assist's bridge.
const SANDBOX_EXECUTE_TOOL: BuiltInTool = BuiltInTool {
    name: "sandbox_execute",
    description: "Execute commands inside an isolated Alpine Linux sandbox (PRoot). Use this for Linux packages (apk add), filesystem operations, compilation, scripts, Python, Node.js, git, and any work that should not affect the user's Termux environment. Pre-installed: bash, python3, nodejs, git, curl, wget, jq, openssh, rsync.",
};

/// First-party Linux sandbox process manager backed by Zero-Assist's bridge.
const SANDBOX_MANAGE_PROCESS_TOOL: BuiltInTool = BuiltInTool {
    name: "sandbox_manage_process",
    description: "Manage background shell processes started with sandbox_execute (background=true). Supports list, log, kill, and remove actions.",
};

/// Optional account sandbox browser tool (logged-in web apps, DOM actions).
const ACCOUNT_BROWSER_TOOL: BuiltInTool = BuiltInTool {
    name: "account_browser",
    description: crate::sandbox_bridge_client::ACCOUNT_BROWSER_DESCRIPTION,
};

/// Optional account sandbox virtual desktop fallback tool.
const ACCOUNT_DESKTOP_TOOL: BuiltInTool = BuiltInTool {
    name: "account_desktop",
    description: crate::sandbox_bridge_client::ACCOUNT_DESKTOP_DESCRIPTION,
};

/// Optional Linux Desktop (XFCE) GUI tool backed by Zero-Assist's bridge.
const LINUX_DESKTOP_TOOL: BuiltInTool = BuiltInTool {
    name: "linux_desktop",
    description: crate::sandbox_bridge_client::LINUX_DESKTOP_DESCRIPTION,
};

/// First-party device control tool backed by Zero-Assist's bridge.
const DEVICE_CONTROL_TOOL: BuiltInTool = BuiltInTool {
    name: "device_control",
    description: "Control the Android device's screen through accessibility gestures. Provide a SINGLE, COMPLETE goal — the internal planner handles multi-step UI execution. Do NOT decompose compound goals into separate calls.",
};

/// Parameters schema for the device_control tool.
pub(crate) const DEVICE_CONTROL_PARAMETERS_JSON: &str = r#"{
  "type": "object",
  "properties": {
    "goal": {
      "type": "string",
      "description": "A clear description of what the phone should do."
    },
    "max_steps": {
      "type": "integer",
      "description": "Maximum steps (default 30, range 1\u201360)."
    }
  },
  "required": ["goal"],
  "additionalProperties": false
}"#;

/// First-party interactive question tool backed by Kotlin question cards.
const ASK_USER_TOOL: BuiltInTool = BuiltInTool {
    name: "ask_user",
    description: ASK_USER_DESCRIPTION,
};

/// Detailed description shared by the `ask_user` tool, tool browser, and
/// system prompt guidance.
pub(crate) const ASK_USER_DESCRIPTION: &str = "\
Ask the user a question and wait for their answer before continuing. The app shows \
your question as an interactive card where the user can either tap one of your \
suggested options or type their own answer; there is always a custom free-text \
answer field, plus a Skip button.\n\n\
Use ask_user when you genuinely need a decision, preference, missing detail, or \
confirmation from the user before you can do the right thing. Examples: choosing \
between two approaches, asking which app/account/file the user means, confirming \
a destructive or irreversible action that is not covered by a dedicated approval \
card, or resolving real ambiguity that would change what you build or run.\n\n\
Do NOT use ask_user for things you can find out yourself with tools, for \
information already in the conversation, for trivial small talk, or when a clear \
best-effort default exists and the task can proceed. Prefer doing the work and \
stating reasonable assumptions only when the choice is low-stakes. Never use it \
to ask for tool approvals, and never call it repeatedly after the user skips or \
cancels — proceed with your best judgment instead.\n\n\
Guidelines:\n\
- Keep the question short, specific, and self-contained.\n\
- Provide 2 to 5 concrete options when there are natural choices. Each option has \
a short label and an optional one-line description.\n\
- Put your recommended option first when there is one, and the free-text field \
lets the user type anything else.\n\
- Include options only when they help; a free-text-only question is fine.\n\
- Do not bundle multiple unrelated questions into one call; ask them one at a time.\n\n\
Returns JSON: {\"answered\":true,\"answer\":\"...\",\"selected_option\":0,\"source\":\"option\"|\"custom\"} \
when the user responds, or {\"answered\":false,\"reason\":\"skipped\"|\"cancelled\"|\"timeout\"|\"unavailable\"|\"busy\",\"message\":\"...\"} \
otherwise. If answered is false, do not retry ask_user in the same turn; continue \
with a sensible assumption or explain what you need.\n\
The tool may be unavailable in background/automated runs; in that case ask in \
plain reply text instead.";

/// Parameters schema for the ask_user tool.
pub(crate) const ASK_USER_PARAMETERS_JSON: &str = r##"{
  "type": "object",
  "properties": {
    "question": {
      "type": "string",
      "description": "The question to show the user. Keep it short, specific, and self-contained."
    },
    "options": {
      "type": "array",
      "maxItems": 6,
      "description": "Optional suggested answers (2-6). Put the recommended option first. The user can always type their own answer instead of picking an option.",
      "items": {
        "type": "object",
        "properties": {
          "label": {
            "type": "string",
            "description": "Short option label shown on the button."
          },
          "description": {
            "type": "string",
            "description": "Optional one-line explanation shown under the label."
          }
        },
        "required": ["label"],
        "additionalProperties": false
      }
    }
  },
  "required": ["question"],
  "additionalProperties": false
}"##;

/// First-party proactive routine management tool backed by Kotlin proposal cards.
const ROUTINE_MANAGER_TOOL: BuiltInTool = BuiltInTool {
    name: "routine_manager",
    description: ROUTINE_MANAGER_DESCRIPTION,
};

/// Detailed description shared by the routine_manager tool, tool browser, and
/// system prompt guidance.
pub(crate) const ROUTINE_MANAGER_DESCRIPTION: &str = "\
Create, inspect, and manage the user's proactive routines (reminders and scheduled actions). \
Use this for natural-language requests like \"Remind me to drink water every night at 11pm\", \
\"Every weekday at 8am give me a morning briefing\", \"When my charger connects, summarize today\", \
\"Change my water reminder to 10pm\", \"Disable my morning briefing\", or \"Delete the charger routine\".\n\n\
Actions:\n\
- list (read-only): returns routines with ids/names/trigger/action summaries, available agents, \
and whether the proactive routines master switch is enabled. Call this before update/delete/enable/disable \
to find the routine_id.\n\
- get (read-only): returns full fields for one routine_id.\n\
- create: propose a new routine. Requires name, trigger_type, and prompt_template; other fields have defaults \
(enabled=true, notify_policy=summary, default agent, default constraints). The default agent is the master \
agent when enabled, otherwise the highest-priority enabled agent.\n\
- update: propose changes to an existing routine_id. Provide only fields to change; omitted fields keep \
existing values. Pass agent_id=null to reset to the default agent (master, or any available agent).\n\
- delete / enable / disable: propose deleting or toggling an existing routine_id.\n\n\
Mutating actions NEVER save immediately: they create a PENDING proposal card. The result JSON has \
requires_confirmation=true and proposal_id. Tell the user to review and confirm the card, and do not claim \
the routine was saved/changed/deleted until confirmation happens. Ask a concise clarifying question when \
a critical detail is missing or ambiguous.\n\n\
Mapping natural language:\n\
- \"every night at 11pm\" -> trigger_type \"time\", minute_of_day 1380, days_of_week [1,2,3,4,5,6,7]\n\
- \"weekdays at 8am\" -> days_of_week [1,2,3,4,5], minute_of_day 480\n\
- \"weekends at 9am\" -> days_of_week [6,7], minute_of_day 540\n\
- \"when my charger connects/disconnects\" -> trigger_type \"charging\", charging_on_connect true/false\n\
- Other trigger types: app_opened (app_package), notification_posted (notification_packages, optional \
notification_keyword), location (place_label, latitude, longitude, radius_meters, location_enter).\n\n\
For reminders, write prompt_template so the agent produces the desired message \
(e.g. \"Remind me to drink water. Reply with a short, friendly reminder.\"). \
Time and charging triggers are armed immediately; app_opened, notification_posted, and location triggers \
can be proposed but are not armed yet (mention that limitation). Routine tools are unavailable in background \
routine execution. Malformed or unsatisfied requests return ok=false with error/field_errors so you can \
retry or ask the user.";

/// Parameters schema for the routine_manager tool.
pub(crate) const ROUTINE_MANAGER_PARAMETERS_JSON: &str = r#"{
  "type": "object",
  "properties": {
    "action": {
      "type": "string",
      "enum": ["list", "get", "create", "update", "delete", "enable", "disable"],
      "description": "Action to perform."
    },
    "routine_id": {
      "type": "string",
      "description": "Existing routine id. Required for get/update/delete/enable/disable."
    },
    "name": {
      "type": "string",
      "description": "Routine name (for create, or to rename on update)."
    },
    "enabled": {
      "type": "boolean",
      "description": "Whether the routine is enabled (create/update)."
    },
    "trigger_type": {
      "type": "string",
      "enum": ["time", "charging", "app_opened", "notification_posted", "location"],
      "description": "Trigger type. Defaults to time on create if a time field is supplied."
    },
    "agent_id": {
      "type": ["string", "null"],
      "description": "Agent id to run the routine. Omit to keep default/master; null resets to master on update."
    },
    "agent_name": {
      "type": ["string", "null"],
      "description": "Agent display name to resolve instead of agent_id."
    },
    "prompt_template": {
      "type": "string",
      "description": "Prompt sent to the agent when the routine fires."
    },
    "notify_policy": {
      "type": "string",
      "enum": ["summary", "full", "silent"],
      "description": "How the routine result is notified (default summary)."
    },
    "minute_of_day": {
      "type": "integer",
      "minimum": 0,
      "maximum": 1439,
      "description": "Time trigger: minutes since local midnight (e.g. 23:00 = 1380)."
    },
    "days_of_week": {
      "type": "array",
      "items": {"type": "integer", "minimum": 1, "maximum": 7},
      "description": "Time trigger: ISO days 1=Mon..7=Sun (default all days)."
    },
    "charging_on_connect": {
      "type": "boolean",
      "description": "Charging trigger: true fires when charger connects, false when it disconnects."
    },
    "app_package": {
      "type": "string",
      "description": "App-opened trigger: Android package name to watch."
    },
    "notification_packages": {
      "type": "array",
      "items": {"type": "string"},
      "description": "Notification trigger: package names to watch."
    },
    "notification_keyword": {
      "type": ["string", "null"],
      "description": "Notification trigger: optional keyword filter."
    },
    "place_label": {
      "type": "string",
      "description": "Location trigger: human-readable place label."
    },
    "latitude": {
      "type": "number",
      "minimum": -90,
      "maximum": 90,
      "description": "Location trigger: latitude."
    },
    "longitude": {
      "type": "number",
      "minimum": -180,
      "maximum": 180,
      "description": "Location trigger: longitude."
    },
    "radius_meters": {
      "type": "number",
      "description": "Location trigger: geofence radius in meters."
    },
    "location_enter": {
      "type": "boolean",
      "description": "Location trigger: true fires on enter, false on exit."
    },
    "active_days": {
      "type": "array",
      "items": {"type": "integer", "minimum": 1, "maximum": 7},
      "description": "Constraint: ISO days 1=Mon..7=Sun when the routine may run."
    },
    "active_hours_start": {
      "type": ["integer", "null"],
      "minimum": 0,
      "maximum": 1439,
      "description": "Constraint: active-hours window start (minutes since midnight). Supply with active_hours_end."
    },
    "active_hours_end": {
      "type": ["integer", "null"],
      "minimum": 0,
      "maximum": 1439,
      "description": "Constraint: active-hours window end (minutes since midnight). Null with start clears restriction."
    },
    "min_interval_minutes": {
      "type": "integer",
      "minimum": 0,
      "description": "Constraint: minimum minutes between runs (0 disables)."
    },
    "max_runs_per_day": {
      "type": "integer",
      "minimum": 0,
      "description": "Constraint: maximum runs per day (0 = unlimited)."
    },
    "require_charging": {
      "type": "boolean",
      "description": "Constraint: only run while charging."
    },
    "require_network": {
      "type": "boolean",
      "description": "Constraint: only run while network is available."
    },
    "requires_notification_access": {
      "type": "boolean",
      "description": "Constraint: requires notification-listener access."
    }
  },
  "required": ["action"],
  "additionalProperties": false
}"#;

/// Google Workspace CLI tool backed by the sandbox bridge.
const GOOGLE_WORKSPACE_TOOL: BuiltInTool = BuiltInTool {
    name: "google_workspace",
    description: "Interact with Google Workspace services (Drive, Gmail, Calendar, Sheets, Docs, Slides, Tasks, People, Chat, Classroom, Forms, Keep, Meet, Events) via the gws CLI. Requires sandbox with Node.js and gws installed.",
};

/// Composio integration tool (available when Composio API key is set).
const COMPOSIO_TOOL: BuiltInTool = BuiltInTool {
    name: "composio",
    description: "Access Composio integrations for third-party APIs",
};

/// Composio Sessions compatibility helper (available for `ck_` consumer keys).
const COMPOSIO_SESSIONS_ALIAS_TOOL: BuiltInTool = BuiltInTool {
    name: "composio",
    description: "Use Composio Sessions integrations through MCP discovery",
};

/// Composio Sessions/MCP discovery tool (available for `ck_` consumer keys).
const COMPOSIO_SESSIONS_TOOL: BuiltInTool = BuiltInTool {
    name: "tool_search",
    description: "Discover and activate Composio Sessions/MCP tools on demand",
};

/// Delegate tool (available when agent delegation is configured).
const DELEGATE_TOOL: BuiltInTool = BuiltInTool {
    name: "delegate",
    description: "Delegate tasks to sub-agents with independent context",
};

/// Tools available in the Android session without a [`SecurityPolicy`].
///
/// Memory, web, and shared folder tools run directly in the FFI session and are always
/// active when the daemon is running and their respective handlers are registered.
const SESSION_TOOLS: &[&str] = &[
    "memory_store",
    "memory_recall",
    "memory_forget",
    "shared_folder_list",
    "shared_folder_read",
    "shared_folder_write",
    "workflow_folder_list",
    "workflow_folder_read",
    "workflow_folder_write",
];

/// Tools that require a [`SecurityPolicy`] and can only execute via daemon
/// channel routing (e.g. Telegram, Discord).
///
/// These are listed in the tool browser for visibility but cannot be
/// invoked from the Android session directly.
///
/// Used in tests to validate that every core tool is classified as either
/// a session tool or a security-policy tool.
#[cfg(test)]
const SECURITY_POLICY_TOOLS: &[&str] = &[
    "shell",
    "file_read",
    "file_write",
    "git_operations",
    "screenshot",
    "image_info",
];

/// Tool names that are incompatible with Android and should be hidden
/// from the tools browser UI. These tools require desktop CLI binaries
/// or capabilities not available on Android.
const ANDROID_EXCLUDED_TOOLS: &[&str] = &["browser", "screenshot"];

/// Inactive reason for tools that require daemon-channel routing.
const REASON_DAEMON_ONLY: &str =
    "Requires daemon-channel security policy; Android device commands use Termux approval";
const REASON_DISABLED: &str = "Disabled in settings";
const REASON_COMPOSIO_SESSIONS_PENDING: &str =
    "Configured; availability is verified when a chat session connects to Composio MCP";
const REASON_COMPOSIO_CLI_USER_KEY: &str =
    "CLI user login keys are not supported here; use the MCP consumer key from Composio";
const TERMUX_CAPABILITIES_PARAMETERS_JSON: &str = r#"{
  "type": "object",
  "properties": {
    "refresh": {
      "type": "boolean",
      "description": "Optional. When true, request fresh capability discovery from the bridge."
    }
  },
  "additionalProperties": false
}"#;

const TERMUX_RUN_PARAMETERS_JSON: &str = r#"{
  "type": "object",
  "properties": {
    "command": {
      "type": "string",
      "description": "Command name or executable path. Low-risk diagnostics run directly; medium/high-risk argv commands require user approval."
    },
    "arguments": {
      "type": "array",
      "items": { "type": "string" },
      "description": "Discrete argv arguments. Use a flat array such as [\"test1.txt\", \"test2.txt\"] for touch. Shell heredocs, command chaining, pipes, redirection, and interpreters require user approval; create a script file first instead of passing << heredoc syntax."
    },
    "working_directory": {
      "type": "string",
      "description": "Optional Termux working directory. Direct low-risk execution uses Termux home/usr paths; outside paths require user approval and may fail if Termux lacks access."
    },
    "timeout_seconds": {
      "type": "integer",
      "minimum": 1,
      "maximum": 120,
      "description": "Optional execution timeout. Defaults to 30 seconds."
    }
  },
  "required": ["command"],
  "additionalProperties": false
}"#;

const SANDBOX_EXECUTE_PARAMETERS_JSON: &str = r#"{
  "type": "object",
  "properties": {
    "command": {"type": "string", "description": "The shell command to execute"},
    "timeout": {"type": "integer", "description": "Timeout in seconds (default 30, max 60)"},
    "working_dir": {"type": "string", "description": "If set, run the command starting in this directory. The cd persists for subsequent calls."},
    "env": {"type": "object", "description": "Per-command environment variable overrides. Scoped to this call only."},
    "background": {"type": "boolean", "description": "Run detached as a background job. Returns a session_id; use sandbox_manage_process to check status."},
    "fresh": {"type": "boolean", "description": "If true, run in a one-shot isolated shell. Default false."}
  },
  "required": ["command"],
  "additionalProperties": false
}"#;

const SANDBOX_MANAGE_PROCESS_PARAMETERS_JSON: &str = r#"{
  "type": "object",
  "properties": {
    "action": {"type": "string", "enum": ["list", "log", "kill", "remove"], "description": "Action to perform: list, log, kill, or remove"},
    "session_id": {"type": "string", "description": "Session ID of the process (required for log, kill, remove)"},
    "offset": {"type": "integer", "description": "Line offset for log output (default: 0)"},
    "limit": {"type": "integer", "description": "Max lines to return for log (default: 200)"}
  },
  "required": ["action"],
  "additionalProperties": false
}"#;

const GOOGLE_WORKSPACE_PARAMETERS_JSON: &str = r#"{
  "type": "object",
  "properties": {
    "service": {"type": "string", "description": "Google Workspace service (drive, gmail, calendar, sheets, docs, slides, tasks, people, chat, classroom, forms, keep, meet, events)"},
    "resource": {"type": "string", "description": "Service resource (files, messages, events, spreadsheets, etc.)"},
    "method": {"type": "string", "description": "Method to call (list, get, create, update, delete)"},
    "sub_resource": {"type": "string", "description": "Optional sub-resource for nested operations"},
    "params": {"type": "object", "description": "URL/query parameters as key-value pairs"},
    "body": {"type": "object", "description": "Request body for POST/PATCH/PUT operations"},
    "format": {"type": "string", "enum": ["json", "table", "yaml", "csv"], "description": "Output format (default: json)"},
    "page_all": {"type": "boolean", "description": "Auto-paginate through all results"},
    "page_limit": {"type": "integer", "description": "Max pages to fetch when using page_all (default: 10)"}
  },
  "required": ["service", "resource", "method"],
  "additionalProperties": false
}"#;

/// Converts a [`BuiltInTool`] to an [`FfiToolSpec`] with `"built-in"` source.
///
/// The default active status is determined by whether the tool name appears
/// in [`SESSION_TOOLS`] (active) or [`SECURITY_POLICY_TOOLS`] (inactive).
/// Conditional tools (browser, HTTP, composio, delegate) default to inactive
/// and are overridden to active when added by [`list_tools_inner`].
fn builtin_to_spec(tool: &BuiltInTool) -> FfiToolSpec {
    let is_session = SESSION_TOOLS.contains(&tool.name);
    FfiToolSpec {
        name: tool.name.to_string(),
        description: tool.description.to_string(),
        source: "built-in".to_string(),
        parameters_json: "{}".to_string(),
        is_active: is_session,
        inactive_reason: if is_session {
            String::new()
        } else {
            REASON_DAEMON_ONLY.to_string()
        },
    }
}

fn active_builtin_spec(tool: &BuiltInTool) -> FfiToolSpec {
    let mut spec = builtin_to_spec(tool);
    spec.is_active = true;
    spec.inactive_reason = String::new();
    spec
}

fn composio_tool_specs_for_key(key: Option<&str>) -> Vec<FfiToolSpec> {
    let Some(key) = key.map(str::trim).filter(|value| !value.is_empty()) else {
        return Vec::new();
    };

    if config_compat::is_composio_sessions_key(key) {
        let mut composio = builtin_to_spec(&COMPOSIO_SESSIONS_ALIAS_TOOL);
        composio.inactive_reason = REASON_COMPOSIO_SESSIONS_PENDING.to_string();

        let mut tool_search = builtin_to_spec(&COMPOSIO_SESSIONS_TOOL);
        tool_search.inactive_reason = REASON_COMPOSIO_SESSIONS_PENDING.to_string();

        return vec![composio, tool_search];
    }

    if config_compat::is_composio_cli_user_key(key) {
        let mut spec = builtin_to_spec(&COMPOSIO_TOOL);
        spec.inactive_reason = REASON_COMPOSIO_CLI_USER_KEY.to_string();
        return vec![spec];
    }

    vec![active_builtin_spec(&COMPOSIO_TOOL)]
}

/// Lists all available tools based on daemon configuration and installed skills.
///
/// Enumerates built-in tools that are always active, conditionally adds
/// browser/HTTP/Composio/delegate tools based on config flags, then
/// appends tools from all installed skills.
///
/// # Errors
///
/// Returns [`FfiError::StateError`] if the daemon is not running.
#[allow(clippy::too_many_lines)]
pub(crate) fn list_tools_inner() -> Result<Vec<FfiToolSpec>, FfiError> {
    let config = crate::runtime::with_daemon_config(zeroclaw::Config::clone)?;
    let workspace_dir = config.workspace_dir.clone();
    let browser_enabled = config.browser.enabled;
    let http_enabled = config.http_request.enabled;
    let composio_enabled = config.composio.enabled;
    let composio_key = config.composio.api_key.clone();
    let has_agents = !config.agents.is_empty();
    let shared_folder_enabled = crate::runtime::is_shared_folder_enabled().unwrap_or(false);
    let workflow_folder_enabled = crate::runtime::is_workflow_folder_enabled().unwrap_or(false);

    let mut specs: Vec<FfiToolSpec> = CORE_TOOLS
        .iter()
        .filter(|t| !ANDROID_EXCLUDED_TOOLS.contains(&t.name))
        .map(builtin_to_spec)
        .collect();
    apply_folder_tool_state(
        &mut specs,
        &[
            "shared_folder_list",
            "shared_folder_read",
            "shared_folder_write",
        ],
        shared_folder_enabled,
    );
    apply_folder_tool_state(
        &mut specs,
        &[
            "workflow_folder_list",
            "workflow_folder_read",
            "workflow_folder_write",
        ],
        workflow_folder_enabled,
    );

    if browser_enabled {
        specs.extend(
            BROWSER_TOOLS
                .iter()
                .filter(|t| !ANDROID_EXCLUDED_TOOLS.contains(&t.name))
                .map(|t| {
                    let mut s = builtin_to_spec(t);
                    s.is_active = true;
                    s.inactive_reason = String::new();
                    s
                }),
        );
    }

    if http_enabled {
        let mut s = builtin_to_spec(&HTTP_TOOL);
        s.is_active = true;
        s.inactive_reason = String::new();
        specs.push(s);
    }

    let termux_inactive_reason = if crate::termux_bridge_client::has_configured_bridge_auth_token()
    {
        "Termux bridge readiness is verified by the Android runtime status provider.".to_string()
    } else {
        "Zero Assist has not configured the Termux bridge token yet.".to_string()
    };
    let mut termux_capabilities_spec = builtin_to_spec(&TERMUX_CAPABILITIES_TOOL);
    termux_capabilities_spec.parameters_json = TERMUX_CAPABILITIES_PARAMETERS_JSON.to_string();
    termux_capabilities_spec.is_active = false;
    termux_capabilities_spec
        .inactive_reason
        .clone_from(&termux_inactive_reason);
    specs.push(termux_capabilities_spec);

    let mut termux_run_spec = builtin_to_spec(&TERMUX_RUN_TOOL);
    termux_run_spec.parameters_json = TERMUX_RUN_PARAMETERS_JSON.to_string();
    termux_run_spec.is_active = false;
    termux_run_spec.inactive_reason = termux_inactive_reason;
    specs.push(termux_run_spec);

    let sandbox_inactive_reason = if crate::sandbox_bridge_client::has_configured_bridge_auth_token()
    {
        "Linux sandbox bridge readiness is verified by the Android runtime status provider.".to_string()
    } else {
        "Zero Assist has not configured the Linux sandbox bridge token yet.".to_string()
    };
    let mut sandbox_execute_spec = builtin_to_spec(&SANDBOX_EXECUTE_TOOL);
    sandbox_execute_spec.parameters_json = SANDBOX_EXECUTE_PARAMETERS_JSON.to_string();
    sandbox_execute_spec.is_active = false;
    sandbox_execute_spec
        .inactive_reason
        .clone_from(&sandbox_inactive_reason);
    specs.push(sandbox_execute_spec);

    let mut sandbox_manage_process_spec = builtin_to_spec(&SANDBOX_MANAGE_PROCESS_TOOL);
    sandbox_manage_process_spec.parameters_json = SANDBOX_MANAGE_PROCESS_PARAMETERS_JSON.to_string();
    sandbox_manage_process_spec.is_active = false;
    sandbox_manage_process_spec.inactive_reason = sandbox_inactive_reason;
    specs.push(sandbox_manage_process_spec);

    let account_enabled = crate::sandbox_bridge_client::account_sandbox_enabled();
    let account_bridge_ready =
        crate::sandbox_bridge_client::has_configured_bridge_auth_token();
    let account_inactive_reason = if !account_enabled {
        "Account Sandbox plugin is disabled. Enable it in Plugins.".to_string()
    } else if !account_bridge_ready {
        "Zero Assist has not configured the sandbox bridge token yet.".to_string()
    } else {
        String::new()
    };
    let mut account_browser_spec = builtin_to_spec(&ACCOUNT_BROWSER_TOOL);
    account_browser_spec.parameters_json =
        crate::sandbox_bridge_client::ACCOUNT_BROWSER_PARAMETERS_JSON.to_string();
    account_browser_spec.is_active = account_enabled && account_bridge_ready;
    account_browser_spec
        .inactive_reason
        .clone_from(&account_inactive_reason);
    specs.push(account_browser_spec);

    let mut account_desktop_spec = builtin_to_spec(&ACCOUNT_DESKTOP_TOOL);
    account_desktop_spec.parameters_json =
        crate::sandbox_bridge_client::ACCOUNT_DESKTOP_PARAMETERS_JSON.to_string();
    account_desktop_spec.is_active = account_enabled && account_bridge_ready;
    account_desktop_spec.inactive_reason = account_inactive_reason;
    specs.push(account_desktop_spec);

    let linux_desktop_enabled = crate::sandbox_bridge_client::linux_desktop_enabled();
    let linux_desktop_inactive_reason = if !linux_desktop_enabled {
        "Linux Desktop plugin is disabled. Enable it in Plugins.".to_string()
    } else if !crate::sandbox_bridge_client::has_configured_bridge_auth_token() {
        "Zero Assist has not configured the sandbox bridge token yet.".to_string()
    } else {
        String::new()
    };
    let mut linux_desktop_spec = builtin_to_spec(&LINUX_DESKTOP_TOOL);
    linux_desktop_spec.parameters_json =
        crate::sandbox_bridge_client::LINUX_DESKTOP_PARAMETERS_JSON.to_string();
    linux_desktop_spec.is_active = linux_desktop_enabled
        && crate::sandbox_bridge_client::has_configured_bridge_auth_token();
    linux_desktop_spec.inactive_reason = linux_desktop_inactive_reason;
    specs.push(linux_desktop_spec);

    let mut device_control_spec = builtin_to_spec(&DEVICE_CONTROL_TOOL);
    device_control_spec.parameters_json = DEVICE_CONTROL_PARAMETERS_JSON.to_string();
    device_control_spec.is_active = true;
    device_control_spec.inactive_reason =
        "Device control handler is registered at app startup. Enable the accessibility service in Android Settings.".to_string();
    specs.push(device_control_spec);

    let mut routine_manager_spec = builtin_to_spec(&ROUTINE_MANAGER_TOOL);
    routine_manager_spec.parameters_json = ROUTINE_MANAGER_PARAMETERS_JSON.to_string();
    routine_manager_spec.is_active = true;
    routine_manager_spec.inactive_reason =
        "Routine manager handler is registered at daemon startup.".to_string();
    specs.push(routine_manager_spec);

    let mut ask_user_spec = builtin_to_spec(&ASK_USER_TOOL);
    ask_user_spec.parameters_json = ASK_USER_PARAMETERS_JSON.to_string();
    ask_user_spec.is_active = true;
    ask_user_spec.inactive_reason =
        "Ask-user handler is registered at daemon startup.".to_string();
    specs.push(ask_user_spec);

    let google_workspace_enabled = config.google_workspace.enabled;
    let gws_inactive_reason = if !google_workspace_enabled {
        "Google Workspace plugin is disabled. Enable it in Plugins.".to_string()
    } else if !crate::sandbox_bridge_client::has_configured_bridge_auth_token() {
        "Linux Sandbox with gws CLI required".to_string()
    } else {
        String::new()
    };
    let mut google_workspace_spec = builtin_to_spec(&GOOGLE_WORKSPACE_TOOL);
    google_workspace_spec.parameters_json = GOOGLE_WORKSPACE_PARAMETERS_JSON.to_string();
    google_workspace_spec.is_active =
        google_workspace_enabled && crate::sandbox_bridge_client::has_configured_bridge_auth_token();
    google_workspace_spec.inactive_reason = gws_inactive_reason;
    specs.push(google_workspace_spec);

    use crate::composio_dispatch::{self, Catalog};
    match composio_dispatch::handler().map(|h| composio_dispatch::catalog(h.as_ref(), false)) {
        Some(Catalog::Connect { tools, .. }) => {
            specs.extend(tools.into_iter().map(|t| t.browser_spec()));
        }
        Some(Catalog::Unavailable) => {
            let mut pending = builtin_to_spec(&COMPOSIO_SESSIONS_ALIAS_TOOL);
            pending.source = "composio".into();
            pending.inactive_reason = REASON_COMPOSIO_SESSIONS_PENDING.into();
            specs.push(pending);
        }
        None | Some(Catalog::Legacy) if composio_enabled => {
            specs.extend(composio_tool_specs_for_key(composio_key.as_deref()));
        }
        _ => {}
    }

    if has_agents {
        let mut s = builtin_to_spec(&DELEGATE_TOOL);
        s.is_active = true;
        s.inactive_reason = String::new();
        specs.push(s);
    }

    let skills = crate::skills::load_skills_from_workspace(&workspace_dir);
    for (skill, tools) in &skills {
        for tool in tools {
            specs.push(FfiToolSpec {
                name: tool.name.clone(),
                description: tool.description.clone(),
                source: skill.name.clone(),
                parameters_json: "{}".to_string(),
                is_active: true,
                inactive_reason: String::new(),
            });
        }
    }

    Ok(specs)
}

fn apply_folder_tool_state(specs: &mut [FfiToolSpec], tool_names: &[&str], enabled: bool) {
    if enabled {
        return;
    }
    for spec in specs
        .iter_mut()
        .filter(|spec| tool_names.contains(&spec.name.as_str()))
    {
        spec.is_active = false;
        spec.inactive_reason = REASON_DISABLED.to_string();
    }
}

#[cfg(test)]
#[allow(clippy::unwrap_used)]
mod tests {
    use super::*;

    #[test]
    fn test_list_tools_not_running() {
        let result = list_tools_inner();
        assert!(result.is_err());
        match result.unwrap_err() {
            FfiError::StateError { detail } => {
                assert!(detail.contains("not running"));
            }
            other => panic!("expected StateError, got {other:?}"),
        }
    }

    #[test]
    fn test_core_tools_count() {
        assert_eq!(CORE_TOOLS.len(), 15);
    }

    #[test]
    fn test_builtin_to_spec() {
        let tool = &CORE_TOOLS[0];
        let spec = builtin_to_spec(tool);
        assert_eq!(spec.name, "shell");
        assert_eq!(spec.source, "built-in");
        assert_eq!(spec.parameters_json, "{}");
        assert!(!spec.description.is_empty());
    }

    #[test]
    fn test_browser_tools_count() {
        assert_eq!(BROWSER_TOOLS.len(), 2);
    }

    #[test]
    fn test_session_tools_are_active() {
        for &name in SESSION_TOOLS {
            let tool = CORE_TOOLS
                .iter()
                .find(|t| t.name == name)
                .unwrap_or_else(|| panic!("session tool {name} missing from CORE_TOOLS"));
            let spec = builtin_to_spec(tool);
            assert!(spec.is_active, "{name} should be active");
            assert!(
                spec.inactive_reason.is_empty(),
                "{name} should have empty inactive_reason"
            );
        }
    }

    #[test]
    fn test_security_policy_tools_are_inactive() {
        for &name in SECURITY_POLICY_TOOLS {
            let tool = CORE_TOOLS
                .iter()
                .find(|t| t.name == name)
                .unwrap_or_else(|| panic!("security tool {name} missing from CORE_TOOLS"));
            let spec = builtin_to_spec(tool);
            assert!(!spec.is_active, "{name} should be inactive");
            assert_eq!(
                spec.inactive_reason, REASON_DAEMON_ONLY,
                "{name} should have daemon-only reason"
            );
        }
    }

    #[test]
    fn test_android_facing_tool_descriptions_reduce_ambiguous_routing() {
        let shell = CORE_TOOLS.iter().find(|t| t.name == "shell").unwrap();
        assert!(shell.description.contains("daemon-channel security policy"));
        assert!(shell.description.contains("sandbox_execute"));

        assert!(TERMUX_RUN_TOOL.description.contains("user's existing Termux environment"));
        assert!(TERMUX_RUN_TOOL.description.contains("sandbox_execute instead"));
    }

    #[test]
    fn test_routine_manager_tool_description_and_schema() {
        let spec = builtin_to_spec(&ROUTINE_MANAGER_TOOL);
        assert_eq!(spec.name, "routine_manager");
        assert_eq!(spec.source, "built-in");
        assert!(spec.description.contains("PENDING"));
        assert!(spec.description.contains("routine_id"));

        let schema: serde_json::Value =
            serde_json::from_str(ROUTINE_MANAGER_PARAMETERS_JSON).unwrap();
        assert_eq!(schema["required"], serde_json::json!(["action"]));
        for property in [
            "routine_id",
            "name",
            "trigger_type",
            "agent_id",
            "agent_name",
            "prompt_template",
            "notify_policy",
            "minute_of_day",
            "days_of_week",
            "charging_on_connect",
            "notification_packages",
            "place_label",
            "active_hours_start",
            "max_runs_per_day",
        ] {
            assert!(
                schema["properties"].get(property).is_some(),
                "routine_manager schema missing property {property}"
            );
        }
    }

    #[test]
    fn test_ask_user_tool_description_and_schema() {
        let spec = builtin_to_spec(&ASK_USER_TOOL);
        assert_eq!(spec.name, "ask_user");
        assert_eq!(spec.source, "built-in");
        assert!(spec.description.contains("interactive card"));
        assert!(spec.description.contains("free-text"));

        let schema: serde_json::Value =
            serde_json::from_str(ASK_USER_PARAMETERS_JSON).unwrap();
        assert_eq!(schema["required"], serde_json::json!(["question"]));
        assert_eq!(schema["properties"]["options"]["maxItems"], 6);
        assert!(
            schema["properties"]["options"]["items"]["properties"]
                .get("label")
                .is_some()
        );
        assert!(
            schema["properties"]["options"]["items"]["properties"]
                .get("description")
                .is_some()
        );
    }

    #[test]
    fn test_session_and_security_cover_all_core_tools() {
        for tool in CORE_TOOLS {
            assert!(
                SESSION_TOOLS.contains(&tool.name) || SECURITY_POLICY_TOOLS.contains(&tool.name),
                "core tool {:?} is in neither SESSION_TOOLS nor SECURITY_POLICY_TOOLS",
                tool.name
            );
        }
    }

    #[test]
    fn test_excluded_tools_not_in_core_filtered() {
        let filtered: Vec<&BuiltInTool> = CORE_TOOLS
            .iter()
            .filter(|t| !ANDROID_EXCLUDED_TOOLS.contains(&t.name))
            .collect();
        assert!(!filtered.iter().any(|t| t.name == "screenshot"));
        assert!(filtered.iter().any(|t| t.name == "shell"));
    }

    #[test]
    fn test_excluded_tools_not_in_browser_filtered() {
        let filtered: Vec<&BuiltInTool> = BROWSER_TOOLS
            .iter()
            .filter(|t| !ANDROID_EXCLUDED_TOOLS.contains(&t.name))
            .collect();
        assert!(!filtered.iter().any(|t| t.name == "browser"));
        assert!(filtered.iter().any(|t| t.name == "browser_open"));
    }

    #[test]
    fn test_conditional_tools_default_inactive() {
        let http = builtin_to_spec(&HTTP_TOOL);
        assert!(!http.is_active, "http_request should default to inactive");
        assert_eq!(http.inactive_reason, REASON_DAEMON_ONLY);

        let composio = builtin_to_spec(&COMPOSIO_TOOL);
        assert!(!composio.is_active, "composio should default to inactive");

        let delegate = builtin_to_spec(&DELEGATE_TOOL);
        assert!(!delegate.is_active, "delegate should default to inactive");

        for browser_tool in BROWSER_TOOLS {
            let spec = builtin_to_spec(browser_tool);
            assert!(
                !spec.is_active,
                "{} should default to inactive",
                browser_tool.name
            );
        }
    }

    #[test]
    fn test_linux_desktop_tool_description_and_schema() {
        let spec = builtin_to_spec(&LINUX_DESKTOP_TOOL);
        assert_eq!(spec.name, "linux_desktop");
        assert_eq!(spec.source, "built-in");
        assert!(!spec.is_active, "linux_desktop should default to inactive");
        assert!(spec.description.contains("XFCE"));
        assert!(spec.description.contains("1440x900"));

        let schema: serde_json::Value =
            serde_json::from_str(crate::sandbox_bridge_client::LINUX_DESKTOP_PARAMETERS_JSON)
                .unwrap();
        assert_eq!(schema["required"], serde_json::json!(["action"]));
        assert_eq!(schema["properties"]["action"]["type"], "string");
        assert!(
            schema["properties"]["action"]["enum"]
                .as_array()
                .unwrap()
                .iter()
                .any(|value| value == "screenshot")
        );
    }

    #[test]
    fn test_composio_project_key_activates_legacy_tool() {
        let specs = composio_tool_specs_for_key(Some("ak_test_project_key"));

        assert_eq!(specs.len(), 1);
        assert_eq!(specs[0].name, "composio");
        assert!(specs[0].is_active);
        assert!(specs[0].inactive_reason.is_empty());
    }

    #[test]
    fn test_composio_sessions_key_lists_pending_tool_search() {
        let specs = composio_tool_specs_for_key(Some("ck_test_sessions_key"));

        assert_eq!(specs.len(), 2);
        let composio = specs
            .iter()
            .find(|spec| spec.name == "composio")
            .expect("composio Sessions helper should be present");
        assert!(!composio.is_active);
        assert_eq!(composio.inactive_reason, REASON_COMPOSIO_SESSIONS_PENDING);
        assert!(composio.description.contains("Sessions"));

        let tool_search = specs
            .iter()
            .find(|spec| spec.name == "tool_search")
            .expect("tool_search should be listed for Composio Sessions");
        assert!(!tool_search.is_active);
        assert_eq!(
            tool_search.inactive_reason,
            REASON_COMPOSIO_SESSIONS_PENDING
        );
    }

    #[test]
    fn test_composio_cli_user_key_is_inactive() {
        let specs = composio_tool_specs_for_key(Some("uak_test_user_key"));

        assert_eq!(specs.len(), 1);
        assert_eq!(specs[0].name, "composio");
        assert!(!specs[0].is_active);
        assert_eq!(specs[0].inactive_reason, REASON_COMPOSIO_CLI_USER_KEY);
    }

    #[test]
    fn test_composio_blank_key_adds_no_tools() {
        assert!(composio_tool_specs_for_key(Some("   ")).is_empty());
        assert!(composio_tool_specs_for_key(None).is_empty());
    }
}
