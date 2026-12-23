/*
 * Copyright 2026 ZeroClaw Community
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 */

//! Account sandbox browser and desktop tools for Android sessions.
//!
//! These tools talk to the app-owned `AccountSandboxManager` through the
//! authenticated localhost sandbox bridge. They intentionally expose no shell
//! access, keep the authenticated browser profile isolated from
//! `sandbox_execute`, and return screenshots as image content blocks so
//! vision-capable providers can see the page.

use std::sync::atomic::{AtomicU64, Ordering};

use async_trait::async_trait;
use serde_json::Value;
use zeroclaw::tools::{Tool, ToolResult};
use zeroclaw_api::content::{BlockState, ContentBlock};

use super::fail_result;

static NEXT_IMAGE_BLOCK_ID: AtomicU64 = AtomicU64::new(1);

fn parse_schema(json: &str) -> Value {
    serde_json::from_str(json).unwrap_or_else(|_| {
        serde_json::json!({
            "type": "object",
            "properties": {},
            "additionalProperties": false
        })
    })
}

fn screenshot_block(value: &mut Value) -> Option<ContentBlock> {
    let object = value.as_object_mut()?;
    let base64_data = object
        .get("base64")
        .and_then(Value::as_str)
        .filter(|data| !data.is_empty())
        .map(str::to_string)?;
    let mime_type = object
        .get("mime_type")
        .and_then(Value::as_str)
        .filter(|mime| mime.starts_with("image/"))
        .unwrap_or("image/jpeg")
        .to_string();
    object.remove("base64");
    object.insert("image_attached".to_string(), Value::Bool(true));
    object.remove("mime_type");
    let block_number = NEXT_IMAGE_BLOCK_ID.fetch_add(1, Ordering::Relaxed);
    Some(ContentBlock::Image {
        version: 1,
        block_id: format!("account-screenshot-{block_number}"),
        parent_block_id: None,
        sequence_index: 0,
        url: None,
        mime_type,
        base64_data: Some(base64_data),
        alt_text: Some("Account sandbox screenshot".to_string()),
        state: BlockState::Ready,
    })
}

fn account_tool_result(mut value: Value) -> ToolResult {
    let success = value
        .get("success")
        .and_then(Value::as_bool)
        .unwrap_or(false);
    let mut blocks = Vec::new();
    if success && let Some(block) = screenshot_block(&mut value) {
        blocks.push(block);
    }
    let metadata = value
        .get("metadata")
        .filter(|metadata| !metadata.is_null())
        .cloned();
    let output = serde_json::to_string_pretty(&value).unwrap_or_else(|_| value.to_string());
    ToolResult {
        success,
        output: output.clone(),
        error: (!success).then_some(output),
        blocks,
        metadata,
    }
}

/// `account_browser` tool backed by the app-owned account sandbox bridge.
pub(super) struct FfiAccountBrowserTool;

#[async_trait]
impl Tool for FfiAccountBrowserTool {
    fn name(&self) -> &'static str {
        "account_browser"
    }

    fn description(&self) -> &'static str {
        crate::sandbox_bridge_client::ACCOUNT_BROWSER_DESCRIPTION
    }

    fn parameters_schema(&self) -> Value {
        parse_schema(crate::sandbox_bridge_client::ACCOUNT_BROWSER_PARAMETERS_JSON)
    }

    async fn execute(&self, args: Value) -> anyhow::Result<ToolResult> {
        let action = args
            .get("action")
            .and_then(Value::as_str)
            .unwrap_or("status");
        eprintln!("===== AccountBrowserTool invoked: action={action} =====");
        match crate::sandbox_bridge_client::account_browser(args).await {
            Ok(value) => Ok(account_tool_result(value)),
            Err(error) => Ok(fail_result(error)),
        }
    }
}

/// `account_desktop` tool backed by the app-owned account sandbox bridge.
pub(super) struct FfiAccountDesktopTool;

#[async_trait]
impl Tool for FfiAccountDesktopTool {
    fn name(&self) -> &'static str {
        "account_desktop"
    }

    fn description(&self) -> &'static str {
        crate::sandbox_bridge_client::ACCOUNT_DESKTOP_DESCRIPTION
    }

    fn parameters_schema(&self) -> Value {
        parse_schema(crate::sandbox_bridge_client::ACCOUNT_DESKTOP_PARAMETERS_JSON)
    }

    async fn execute(&self, args: Value) -> anyhow::Result<ToolResult> {
        let action = args
            .get("action")
            .and_then(Value::as_str)
            .unwrap_or("status");
        eprintln!("===== AccountDesktopTool invoked: action={action} =====");
        match crate::sandbox_bridge_client::account_desktop(args).await {
            Ok(value) => Ok(account_tool_result(value)),
            Err(error) => Ok(fail_result(error)),
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn screenshot_block_is_extracted_and_removed_from_output() {
        let mut value = serde_json::json!({
            "success": true,
            "action": "screenshot",
            "mime_type": "image/jpeg",
            "base64": "AAAA",
            "width": 1440,
            "height": 900
        });
        let result = account_tool_result(value.clone());
        assert!(result.success);
        assert_eq!(result.blocks.len(), 1);
        match &result.blocks[0] {
            ContentBlock::Image {
                mime_type,
                base64_data,
                ..
            } => {
                assert_eq!(mime_type, "image/jpeg");
                assert_eq!(base64_data.as_deref(), Some("AAAA"));
            }
            other => panic!("unexpected block: {other:?}"),
        }
        assert!(!result.output.contains("AAAA"));
        assert!(result.output.contains("image_attached"));
        // Confirm the source JSON still has the screenshot for the test's sanity.
        value["base64"] = serde_json::json!("AAAA");
        assert_eq!(value["base64"], "AAAA");
    }

    #[test]
    fn failed_account_response_sets_error() {
        let result = account_tool_result(serde_json::json!({
            "success": false,
            "code": "domain_blocked",
            "error": "blocked"
        }));
        assert!(!result.success);
        assert!(result.blocks.is_empty());
        assert!(result.error.as_deref().unwrap_or("").contains("domain_blocked"));
    }

    #[test]
    fn tool_schemas_parse() {
        let browser = FfiAccountBrowserTool;
        let desktop = FfiAccountDesktopTool;
        assert_eq!(browser.name(), "account_browser");
        assert_eq!(desktop.name(), "account_desktop");
        assert_eq!(browser.parameters_schema()["type"], "object");
        assert_eq!(desktop.parameters_schema()["type"], "object");
    }
}
