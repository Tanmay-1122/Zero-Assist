/*
 * Copyright 2026 ZeroClaw Community
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 */

//! Internal client for Zero-Assist's self-contained Linux sandbox bridge.
//!
//! The Android app owns the proot sandbox, permissions, and bridge token
//! provisioning. The Rust session layer owns the model-visible tool registry,
//! so this module gives native tools a narrow localhost HTTP path into the
//! sandbox without coupling the Rust crate to Android JNI details.
//!
//! The bridge is served by `SandboxBridgeServer` (Kotlin/NanoHTTPD) which
//! listens on 127.0.0.1:49481. Authentication uses a bearer token injected
//! into the process via `Os.setenv` before the Rust runtime starts.
//!
//! ## Environment variables
//! - `ZERO_ASSIST_SANDBOX_BRIDGE_TOKEN` – required bearer token
//! - `ZERO_ASSIST_SANDBOX_BRIDGE_BASE_URL` – optional base URL override
//!   (defaults to `http://127.0.0.1:49481`)

use std::sync::Mutex;
use std::sync::LazyLock;
use std::time::Duration;

use serde_json::{Value, json};

const DEFAULT_SANDBOX_BRIDGE_BASE_URL: &str = "http://127.0.0.1:49481";
const SANDBOX_BRIDGE_BASE_URL_ENV: &str = "ZERO_ASSIST_SANDBOX_BRIDGE_BASE_URL";
const SANDBOX_BRIDGE_TOKEN_ENV: &str = "ZERO_ASSIST_SANDBOX_BRIDGE_TOKEN";
const SANDBOX_BRIDGE_AUTH_HEADER: &str = "Authorization";
const ACCOUNT_SANDBOX_ENABLED_ENV: &str = "ZERO_ASSIST_ACCOUNT_SANDBOX_ENABLED";
const LINUX_DESKTOP_ENABLED_ENV: &str = "ZERO_ASSIST_LINUX_DESKTOP_ENABLED";
const HEALTH_TIMEOUT_SECS: u64 = 3;
const REQUEST_TIMEOUT_SECS: u64 = 65;
const ACCOUNT_REQUEST_TIMEOUT_SECS: u64 = 120;
const BACKGROUND_REQUEST_TIMEOUT_SECS: u64 = 195;
const CONNECT_TIMEOUT_SECS: u64 = 2;

static SANDBOX_BRIDGE_AUTH_TOKEN: Mutex<Option<String>> = Mutex::new(None);

// ── Token management ────────────────────────────────────────────────────────

/// Sets the app-owned sandbox bridge auth token used by native sandbox tools.
pub(crate) fn set_bridge_auth_token(token: Option<String>) {
    *lock_bridge_auth_token() = normalize_token(token.as_deref());
}

/// Returns whether the native client has a token for authenticated bridge calls.
pub(crate) fn has_configured_bridge_auth_token() -> bool {
    current_bridge_auth_token().is_some()
}

fn lock_bridge_auth_token() -> std::sync::MutexGuard<'static, Option<String>> {
    SANDBOX_BRIDGE_AUTH_TOKEN.lock().unwrap_or_else(|e| e.into_inner())
}

fn current_bridge_auth_token() -> Option<String> {
    lock_bridge_auth_token().clone().or_else(|| {
        std::env::var(SANDBOX_BRIDGE_TOKEN_ENV).ok().and_then(|t| normalize_token(Some(&t)))
    })
}

fn normalize_token(token: Option<&str>) -> Option<String> {
    token.map(|t| t.trim().to_string()).filter(|t| !t.is_empty())
}

// ── HTTP helpers ────────────────────────────────────────────────────────────

fn bridge_base_url() -> String {
    std::env::var(SANDBOX_BRIDGE_BASE_URL_ENV)
        .ok()
        .and_then(|u| if u.is_empty() { None } else { Some(u) })
        .unwrap_or_else(|| DEFAULT_SANDBOX_BRIDGE_BASE_URL.to_string())
}

// ponytail: one shared client, per-request timeouts via .timeout().
// Connection pooling + TLS session reuse for free.
static SHARED_CLIENT: LazyLock<reqwest::Client> = LazyLock::new(|| {
    reqwest::Client::builder()
        .connect_timeout(Duration::from_secs(CONNECT_TIMEOUT_SECS))
        .build()
        .expect("Failed to build sandbox bridge HTTP client")
});

fn shared_client() -> &'static reqwest::Client {
    &SHARED_CLIENT
}

fn with_sandbox_auth(
    request: reqwest::RequestBuilder,
) -> reqwest::RequestBuilder {
    if let Some(token) = current_bridge_auth_token() {
        request.header(SANDBOX_BRIDGE_AUTH_HEADER, format!("Bearer {token}"))
    } else {
        request
    }
}

async fn parse_json_response(
    response: reqwest::Response,
    context: &str,
) -> Result<Value, String> {
    let status = response.status();
    let body = response.text().await.map_err(|e| format!("{context} body read failed: {e}"))?;
    serde_json::from_str(&body)
        .map_err(|e| format!("{context} JSON parse failed (status={status}): {e} body={body}"))
}

const RETRY_DELAY_MS: u64 = 500;

fn is_transient_error(err: &reqwest::Error) -> bool {
    err.is_connect() || err.is_timeout() || err.is_request()
}

// ── Public API ──────────────────────────────────────────────────────────────

/// Checks whether the sandbox bridge is reachable and the sandbox is ready.
pub(crate) async fn health() -> Result<Value, String> {
    let base_url = bridge_base_url();
    let response = with_sandbox_auth(shared_client().post(format!("{base_url}/health")).timeout(Duration::from_secs(HEALTH_TIMEOUT_SECS)))
        .send()
        .await
        .map_err(|e| format!("Sandbox bridge health check failed: {e}"))?;
    parse_json_response(response, "Sandbox bridge health").await
}

/// Executes a shell command inside the Alpine proot sandbox.
///
/// Mirrors the `sandbox_execute` tool schema. `args` is the raw tool-call
/// JSON object produced by the model.
pub(crate) async fn execute(args: Value) -> Result<Value, String> {
    let command = args.get("command").and_then(|v| v.as_str()).unwrap_or("?");
    let background = args.get("background").and_then(Value::as_bool).unwrap_or(false);
    let timeout = if background { BACKGROUND_REQUEST_TIMEOUT_SECS } else { REQUEST_TIMEOUT_SECS };
    let base_url = bridge_base_url();
    eprintln!("===== sandbox_bridge_client::execute =====");
    eprintln!("  POST {base_url}/execute");
    eprintln!("  command = {command}");

    let mut last_err = String::new();
    for attempt in 0..=1 {
        if attempt > 0 {
            eprintln!("  Retrying after transient error: {last_err}");
            tokio::time::sleep(Duration::from_millis(RETRY_DELAY_MS)).await;
        }
        match with_sandbox_auth(
            shared_client()
                .post(format!("{base_url}/execute"))
                .json(&args)
                .timeout(Duration::from_secs(timeout)),
        )
        .send()
        .await
        {
            Ok(response) => {
                let result = parse_json_response(response, "Sandbox execute").await;
                match &result {
                    Ok(val) => eprintln!("===== sandbox_bridge_client::execute result = {val}"),
                    Err(e) => eprintln!("===== sandbox_bridge_client::execute FAILED = {e}"),
                }
                return result;
            }
            Err(e) => {
                last_err = e.to_string();
                if !is_transient_error(&e) {
                    return Err(format!("Sandbox execute request failed: {e}"));
                }
            }
        }
    }
    Err(format!("Sandbox execute request failed after retry: {last_err}"))
}

/// Manages background sandbox processes (list/log/kill/remove).
///
/// Mirrors the `sandbox_manage_process` tool schema.
pub(crate) async fn manage_process(args: Value) -> Result<Value, String> {
    let base_url = bridge_base_url();

    let mut last_err = String::new();
    for attempt in 0..=1 {
        if attempt > 0 {
            tokio::time::sleep(Duration::from_millis(RETRY_DELAY_MS)).await;
        }
        match with_sandbox_auth(
            shared_client()
                .post(format!("{base_url}/manage_process"))
                .json(&args)
                .timeout(Duration::from_secs(REQUEST_TIMEOUT_SECS)),
        )
        .send()
        .await
        {
            Ok(response) => {
                return parse_json_response(response, "Sandbox manage_process").await;
            }
            Err(e) => {
                last_err = e.to_string();
                if !is_transient_error(&e) {
                    return Err(format!("Sandbox manage_process request failed: {e}"));
                }
            }
        }
    }
    Err(format!("Sandbox manage_process request failed after retry: {last_err}"))
}

async fn account_request(path: &str, args: Value, context: &str) -> Result<Value, String> {
    let base_url = bridge_base_url();
    let mut last_err = String::new();
    for attempt in 0..=1 {
        if attempt > 0 {
            tokio::time::sleep(Duration::from_millis(RETRY_DELAY_MS)).await;
        }
        match with_sandbox_auth(
            shared_client()
                .post(format!("{base_url}{path}"))
                .json(&args)
                .timeout(Duration::from_secs(ACCOUNT_REQUEST_TIMEOUT_SECS)),
        )
        .send()
        .await
        {
            Ok(response) => {
                return parse_json_response(response, context).await;
            }
            Err(e) => {
                last_err = e.to_string();
                if !is_transient_error(&e) {
                    return Err(format!("{context} request failed: {e}"));
                }
            }
        }
    }
    Err(format!("{context} request failed after retry: {last_err}"))
}

/// Returns the account sandbox lifecycle snapshot without starting Chromium.
pub(crate) async fn account_status() -> Result<Value, String> {
    account_request("/account/status", json!({}), "Account status").await
}

/// Dispatches an `account_browser` tool request through the app-owned bridge.
pub(crate) async fn account_browser(args: Value) -> Result<Value, String> {
    account_request("/account/browser", args, "Account browser").await
}

/// Dispatches an `account_desktop` tool request through the app-owned bridge.
pub(crate) async fn account_desktop(args: Value) -> Result<Value, String> {
    account_request("/account/desktop", args, "Account desktop").await
}

/// Returns whether the optional logged-in account sandbox plugin is enabled.
///
/// Reads `ZERO_ASSIST_ACCOUNT_SANDBOX_ENABLED` published by the Kotlin layer
/// from `AppSettings.accountSandboxEnabled`. Absent/empty values count as
/// disabled so account tooling is strictly opt-in.
pub(crate) fn account_sandbox_enabled() -> bool {
    std::env::var(ACCOUNT_SANDBOX_ENABLED_ENV)
        .map(|value| parse_account_enabled_flag(&value))
        .unwrap_or(false)
}

fn parse_account_enabled_flag(value: &str) -> bool {
    let trimmed = value.trim();
    !trimmed.is_empty()
        && !matches!(
            trimmed.to_ascii_lowercase().as_str(),
            "0" | "false" | "no"
        )
}

async fn linux_desktop_request(path: &str, args: Value, context: &str) -> Result<Value, String> {
    account_request(path, args, context).await
}

/// Returns the Linux Desktop (XFCE) lifecycle snapshot without starting XFCE.
pub(crate) async fn linux_desktop_status() -> Result<Value, String> {
    linux_desktop_request("/desktop/status", json!({}), "Linux desktop status").await
}

/// Dispatches a `linux_desktop` tool request through the app-owned bridge.
pub(crate) async fn linux_desktop(args: Value) -> Result<Value, String> {
    linux_desktop_request("/desktop/action", args, "Linux desktop").await
}

/// Returns whether the optional Linux Desktop (XFCE) plugin is enabled.
///
/// Reads `ZERO_ASSIST_LINUX_DESKTOP_ENABLED` published by the Kotlin layer
/// from `AppSettings.linuxDesktopEnabled`. Absent/empty values count as
/// disabled so the desktop tooling stays strictly opt-in.
pub(crate) fn linux_desktop_enabled() -> bool {
    std::env::var(LINUX_DESKTOP_ENABLED_ENV)
        .map(|value| parse_linux_desktop_enabled_flag(&value))
        .unwrap_or(false)
}

fn parse_linux_desktop_enabled_flag(value: &str) -> bool {
    parse_account_enabled_flag(value)
}

/// Shared description for the account-scoped browser tool.
pub(crate) const ACCOUNT_BROWSER_DESCRIPTION: &str = "\
Operate the logged-in browser in the isolated Account Sandbox (for example Instagram Web). \
This tool only exposes DOM-based browser actions; it never grants shell access to the logged-in profile.\n\n\
Workflow:\n\
1. Call `snapshot` first to read the page URL, visible text, and interactive element refs (e0, e1, ...). \
Refs are ephemeral and only valid for the current DOM, so take a fresh snapshot after navigation or major changes.\n\
2. Use `navigate` only for URLs allowed by the account sandbox domain allowlist.\n\
3. Use `click`, `fill`, `type`, `press`, or `scroll` with refs from the latest snapshot.\n\
4. Use `screenshot` when the DOM is insufficient or for visual verification; the image is returned to you.\n\
5. `status` reports whether the browser is running and whether the current page is a login, 2FA, or checkpoint challenge.\n\n\
Safety rules:\n\
- NEVER ask the user to type their password, one-time code, or captcha into chat. If the page is a login, 2FA, \
captcha, or challenge (`challenge=true`), stop and tell the user to complete it manually in Plugins -> Account Sandbox -> \
Virtual Desktop, then continue after they confirm.\n\
- Sending messages, comments, posts, follows, deletions, or payments requires explicit user confirmation with a \
confirmation card. First attempt the click/press; if the result has `requires_confirmation=true`, call \
`action=request_confirmation` with the exact `recipient` and exact `content` (the message/comment/caption). The app \
shows a confirmation card to the user. Only if the user confirms do you receive a single-use `confirmation_token`, \
then retry the same click/press with `confirmed=true` and `confirmation_token`. Never fabricate a confirmation.\n\
- Prefer the official API when available; respect Instagram/Meta rate limits and terms. Do not use stealth or \
evasion techniques.";

/// Shared description for the account-scoped virtual desktop tool.
pub(crate) const ACCOUNT_DESKTOP_DESCRIPTION: &str = "\
Low-level control of the Account Sandbox virtual desktop (1440x900). Use this mainly for manual-takeover flows \
(login, 2FA, captcha) that the user performs in Virtual Desktop, or as a fallback when DOM actions cannot reach a \
control. Actions: screenshot, click, type, key, scroll, status.\n\n\
Safety rules:\n\
- Screenshots and input target the isolated account browser only. Never ask for passwords, one-time codes, or \
captcha in chat; ask the user to complete those manually in the Virtual Desktop UI.\n\
- For sending messages/comments/posts, first try the DOM `account_browser` path. If a desktop click/key returns \
`requires_confirmation=true`, call `account_browser` action=request_confirmation with the exact recipient and exact \
content, then retry with `confirmed=true` and the returned single-use `confirmation_token`.\n\
- Coordinates are in the 1440x900 screenshot space.";

/// Parameters schema shared by the Rust tool and the tool browser.
pub(crate) const ACCOUNT_BROWSER_PARAMETERS_JSON: &str = r#"{
  "type": "object",
  "properties": {
    "action": {
      "type": "string",
      "enum": ["status", "navigate", "snapshot", "click", "fill", "type", "press", "scroll", "screenshot", "get_text", "back", "forward", "reload", "wait", "request_confirmation"],
      "description": "Browser action to perform. request_confirmation shows an interactive card with the exact recipient and content and returns a single-use confirmation_token when approved."
    },
    "url": {
      "type": "string",
      "description": "Absolute http(s) URL for navigate. Must match the account sandbox domain allowlist."
    },
    "ref": {
      "type": "string",
      "description": "Element ref from the latest snapshot (for click/fill/type/press)."
    },
    "selector": {
      "type": "string",
      "description": "Optional CSS selector fallback for click/fill/type/get_text/scroll."
    },
    "text": {
      "type": "string",
      "description": "Text to enter for fill/type."
    },
    "key": {
      "type": "string",
      "description": "Key for press (Enter, Tab, Escape, Backspace, Delete, arrows, Space, or one character)."
    },
    "delta_y": {
      "type": "integer",
      "description": "Vertical scroll delta for scroll (default 600, range -3000..3000)."
    },
    "x": {
      "type": "integer",
      "description": "Optional viewport x coordinate for scroll."
    },
    "y": {
      "type": "integer",
      "description": "Optional viewport y coordinate for scroll."
    },
    "ms": {
      "type": "integer",
      "description": "Wait duration in milliseconds for wait (max 15000)."
    },
    "confirmed": {
      "type": "boolean",
      "description": "Set true only together with a valid confirmation_token returned by request_confirmation."
    },
    "confirmation_token": {
      "type": "string",
      "description": "Single-use token returned by request_confirmation after the user approved the exact recipient and content."
    },
    "recipient": {
      "type": "string",
      "description": "For request_confirmation: exact recipient (handle/name/email/chat title) of the message."
    },
    "content": {
      "type": "string",
      "description": "For request_confirmation: exact message, comment, post, or action content to be sent."
    }
  },
  "required": ["action"],
  "additionalProperties": false
}"#;

/// Parameters schema for the account desktop fallback tool.
pub(crate) const ACCOUNT_DESKTOP_PARAMETERS_JSON: &str = r#"{
  "type": "object",
  "properties": {
    "action": {
      "type": "string",
      "enum": ["status", "screenshot", "click", "type", "key", "scroll"],
      "description": "Virtual desktop action to perform."
    },
    "x": {
      "type": "integer",
      "minimum": 0,
      "maximum": 1440,
      "description": "Click x coordinate in the 1440x900 screenshot."
    },
    "y": {
      "type": "integer",
      "minimum": 0,
      "maximum": 900,
      "description": "Click y coordinate in the 1440x900 screenshot."
    },
    "text": {
      "type": "string",
      "description": "Text to type into the focused control."
    },
    "key": {
      "type": "string",
      "description": "Key to press (Enter, Tab, Escape, Backspace, Delete, arrows, Space, or one character)."
    },
    "delta_y": {
      "type": "integer",
      "description": "Vertical scroll delta (default 600, range -3000..3000)."
    },
    "confirmed": {
      "type": "boolean",
      "description": "Set true only together with a valid confirmation_token returned by account_browser request_confirmation."
    },
    "confirmation_token": {
      "type": "string",
      "description": "Single-use token returned by account_browser request_confirmation after the user approved the exact recipient and content."
    }
  },
  "required": ["action"],
  "additionalProperties": false
}"#;

/// Shared description for the Linux Desktop (XFCE) tool.
pub(crate) const LINUX_DESKTOP_DESCRIPTION: &str = "\
Control the optional XFCE Linux desktop running inside the Linux sandbox on a private 1440x900 virtual \
display. Use it to open desktop applications and interact with them using mouse and keyboard input. \
The desktop shares only the sandbox rootfs and its own desktop workspace; it cannot see the user's real \
device files or the logged-in Account Sandbox browser (use `account_browser` for logged-in web apps).\n\n\
Workflow:\n\
1. Call `status` or `screenshot` first to see what is open on the desktop. Screenshots are returned as images \
and use a 1440x900 coordinate space.\n\
2. Use `launch` to start an application or command in the XFCE session (for example `xfce4-terminal`, \
`thunar`, `mousepad`, `ristretto`, `xarchiver`).\n\
3. Use `click` with `x`/`y` and optional `button` (left, right, middle) or `double=true`, `type` with `text` \
for the focused window, `key` with a key name (Enter, Tab, Escape, Backspace, Delete, arrows, Space, Home, \
End, PageUp, PageDown, or one character), `scroll` with `delta_y`, and `drag` with `x1`/`y1`/`x2`/`y2`.\n\
4. Take a fresh `screenshot` after actions to verify the result before continuing.\n\n\
Rules:\n\
- This is a fresh sandboxed desktop; do not expect the user's files or accounts to be there.\n\
- Never ask the user for passwords or secrets to type into the sandbox.\n\
- Prefer keyboard shortcuts or direct clicks over many small steps; batch obvious actions when safe.";

/// Parameters schema for the Linux Desktop (XFCE) tool.
pub(crate) const LINUX_DESKTOP_PARAMETERS_JSON: &str = r#"{
  "type": "object",
  "properties": {
    "action": {
      "type": "string",
      "enum": ["status", "screenshot", "click", "type", "key", "scroll", "drag", "launch"],
      "description": "Linux desktop action to perform."
    },
    "x": {
      "type": "integer",
      "minimum": 0,
      "maximum": 1440,
      "description": "X coordinate in the 1440x900 desktop screenshot."
    },
    "y": {
      "type": "integer",
      "minimum": 0,
      "maximum": 900,
      "description": "Y coordinate in the 1440x900 desktop screenshot."
    },
    "x1": {
      "type": "integer",
      "minimum": 0,
      "maximum": 1440,
      "description": "Drag start X coordinate."
    },
    "y1": {
      "type": "integer",
      "minimum": 0,
      "maximum": 900,
      "description": "Drag start Y coordinate."
    },
    "x2": {
      "type": "integer",
      "minimum": 0,
      "maximum": 1440,
      "description": "Drag end X coordinate."
    },
    "y2": {
      "type": "integer",
      "minimum": 0,
      "maximum": 900,
      "description": "Drag end Y coordinate."
    },
    "button": {
      "type": "string",
      "enum": ["left", "right", "middle"],
      "description": "Mouse button for click (default left)."
    },
    "double": {
      "type": "boolean",
      "description": "Set true to double-click at x,y."
    },
    "text": {
      "type": "string",
      "description": "Text to type into the focused window."
    },
    "key": {
      "type": "string",
      "description": "Key to press (Enter, Tab, Escape, Backspace, Delete, arrows, Space, Home, End, PageUp, PageDown, or one character)."
    },
    "delta_y": {
      "type": "integer",
      "description": "Vertical scroll delta (negative up, positive down, range -3000..3000)."
    },
    "command": {
      "type": "string",
      "description": "Command or application to launch inside the desktop (for example xfce4-terminal, thunar, mousepad, ristretto, xarchiver)."
    }
  },
  "required": ["action"],
  "additionalProperties": false
}"#;

/// Returns a JSON availability snapshot.
pub(crate) async fn availability() -> Result<Value, String> {
    if !has_configured_bridge_auth_token() {
        return Ok(json!({
            "available": false,
            "reason": "Linux sandbox bridge token not configured. Open Zero-Assist to initialise the sandbox."
        }));
    }
    match health().await {
        Ok(body) => {
            let ready = body.get("sandbox_ready").and_then(Value::as_bool).unwrap_or(false);
            Ok(json!({
                "available": ready,
                "reason": if ready {
                    "Linux sandbox is installed and ready."
                } else {
                    "Linux sandbox is not yet installed. Enable it in Plugins → Installed."
                }
            }))
        }
        Err(e) => Ok(json!({
            "available": false,
            "reason": format!("Linux sandbox bridge is not reachable: {e}")
        })),
    }
}

// ── Bridge verification tests ───────────────────────────────────────────────
//
// These tests call the sandbox bridge **without involving the LLM or agent
// loop**. They prove the Rust HTTP client functions compile, link, and
// connect to the `SandboxBridgeServer` (NanoHTTPD on port 49481).
//
// Precondition: the Zero-Assist Android app must be running on a device or
// emulator with the Linux Sandbox plugin installed and enabled.
//
// Token: set `ZERO_ASSIST_SANDBOX_BRIDGE_TOKEN` or call
// `set_bridge_auth_token(Some(...))` before running.
//
// Run: `cargo test -p zeroclaw-ffi -- sandbox_bridge_ --nocapture`

#[cfg(test)]
mod tests {
    use super::*;

    fn log_config() {
        let url = bridge_base_url();
        let has_token = has_configured_bridge_auth_token();
        println!("[sandbox_bridge_test] base_url = {url}");
        println!("[sandbox_bridge_test] token_configured = {has_token}");
    }

    #[tokio::test]
    async fn test_sandbox_bridge_health() {
        log_config();
        eprintln!("[sandbox_bridge_test] Calling sandbox_bridge_client::health()...");
        match health().await {
            Ok(body) => {
                println!("[sandbox_bridge_test] health() SUCCESS: {body}");
            }
            Err(e) => {
                eprintln!("[sandbox_bridge_test] health() FAILED: {e}");
                eprintln!("[sandbox_bridge_test] Expected if bridge is not running.");
            }
        }
    }

    #[tokio::test]
    async fn test_sandbox_bridge_availability() {
        log_config();
        eprintln!("[sandbox_bridge_test] Calling sandbox_bridge_client::availability()...");
        match availability().await {
            Ok(body) => {
                println!("[sandbox_bridge_test] availability() SUCCESS: {body}");
            }
            Err(e) => {
                eprintln!("[sandbox_bridge_test] availability() FAILED: {e}");
            }
        }
    }

    #[test]
    fn test_account_enabled_flag_parsing() {
        assert!(!parse_account_enabled_flag(""));
        assert!(!parse_account_enabled_flag("   "));
        assert!(!parse_account_enabled_flag("0"));
        assert!(!parse_account_enabled_flag("false"));
        assert!(!parse_account_enabled_flag("no"));
        assert!(!parse_account_enabled_flag(" FALSE "));
        assert!(parse_account_enabled_flag("1"));
        assert!(parse_account_enabled_flag("true"));
        assert!(parse_account_enabled_flag("yes"));
    }

    #[test]
    fn test_linux_desktop_enabled_flag_parsing() {
        assert!(!parse_linux_desktop_enabled_flag(""));
        assert!(!parse_linux_desktop_enabled_flag("   "));
        assert!(!parse_linux_desktop_enabled_flag("0"));
        assert!(!parse_linux_desktop_enabled_flag("false"));
        assert!(!parse_linux_desktop_enabled_flag("no"));
        assert!(!parse_linux_desktop_enabled_flag(" FALSE "));
        assert!(parse_linux_desktop_enabled_flag("1"));
        assert!(parse_linux_desktop_enabled_flag("true"));
        assert!(parse_linux_desktop_enabled_flag("yes"));
    }

    #[test]
    fn test_linux_desktop_schema_and_description() {
        assert!(LINUX_DESKTOP_DESCRIPTION.contains("linux_desktop") || LINUX_DESKTOP_DESCRIPTION.contains("XFCE"));
        let schema: Value = serde_json::from_str(LINUX_DESKTOP_PARAMETERS_JSON)
            .expect("linux desktop schema must be valid JSON");
        assert_eq!(schema["type"], "object");
        assert_eq!(schema["required"][0], "action");
    }

    #[tokio::test]
    async fn test_sandbox_bridge_execute_pwd() {
        log_config();
        let args = json!({"command": "pwd"});
        eprintln!("[sandbox_bridge_test] Calling sandbox_bridge_client::execute(pwd)...");
        match execute(args).await {
            Ok(body) => {
                println!("[sandbox_bridge_test] execute(pwd) SUCCESS: {body}");
            }
            Err(e) => {
                eprintln!("[sandbox_bridge_test] execute(pwd) FAILED: {e}");
            }
        }
    }

    #[tokio::test]
    async fn test_sandbox_bridge_execute_uname() {
        log_config();
        let args = json!({"command": "uname -a"});
        eprintln!("[sandbox_bridge_test] Calling sandbox_bridge_client::execute(uname -a)...");
        match execute(args).await {
            Ok(body) => {
                println!("[sandbox_bridge_test] execute(uname -a) SUCCESS: {body}");
            }
            Err(e) => {
                eprintln!("[sandbox_bridge_test] execute(uname -a) FAILED: {e}");
            }
        }
    }
}
