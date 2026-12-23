// Copyright (c) 2026 ZeroClaw Community. MIT License.

//! Android session tool for chat-driven routine creation and management.
//!
//! The tool forwards its JSON arguments to Kotlin through
//! [`crate::routine_dispatch`]. Kotlin validates requests, answers read-only
//! `list`/`get` calls directly, and turns mutating actions into persisted
//! pending proposals that the user confirms in a chat card.

use async_trait::async_trait;
use zeroclaw::tools::{Tool, ToolResult};

/// FFI-backed `routine_manager` tool.
pub(super) struct FfiRoutineTool;

#[async_trait]
impl Tool for FfiRoutineTool {
    fn name(&self) -> &'static str {
        "routine_manager"
    }

    fn description(&self) -> &'static str {
        crate::tools_browse::ROUTINE_MANAGER_DESCRIPTION
    }

    fn parameters_schema(&self) -> serde_json::Value {
        serde_json::from_str(crate::tools_browse::ROUTINE_MANAGER_PARAMETERS_JSON).unwrap_or_else(
            |_| {
                serde_json::json!({
                    "type": "object",
                    "properties": {
                        "action": {
                            "type": "string",
                            "enum": ["list", "get", "create", "update", "delete", "enable", "disable"]
                        }
                    },
                    "required": ["action"]
                })
            },
        )
    }

    async fn execute(&self, args: serde_json::Value) -> anyhow::Result<ToolResult> {
        let params_json = serde_json::to_string(&args).unwrap_or_default();
        let dispatch_result = tokio::task::spawn_blocking(move || {
            crate::routine_dispatch::dispatch(&params_json)
        })
        .await
        .unwrap_or_else(|e| Err(format!("routine_manager task panicked: {e}")));

        match dispatch_result {
            Ok(response_json) => {
                let value: serde_json::Value = serde_json::from_str(&response_json)
                    .unwrap_or(serde_json::json!({ "ok": false, "error": response_json }));
                let success = value
                    .get("ok")
                    .and_then(serde_json::Value::as_bool)
                    .or_else(|| value.get("success").and_then(serde_json::Value::as_bool))
                    .unwrap_or(false);
                let output =
                    serde_json::to_string_pretty(&value).unwrap_or_else(|_| value.to_string());
                Ok(ToolResult {
                    success,
                    output: output.clone(),
                    error: (!success).then_some(output),
                    blocks: Vec::new(),
                    metadata: None,
                })
            }
            Err(error) => Ok(ToolResult {
                success: false,
                output: error.clone(),
                error: Some(error),
                blocks: Vec::new(),
                metadata: None,
            }),
        }
    }
}
