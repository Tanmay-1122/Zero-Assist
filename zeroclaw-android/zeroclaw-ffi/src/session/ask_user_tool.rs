// Copyright (c) 2026 ZeroClaw Community. MIT License.

//! Android session tool for asking the user an interactive question.
//!
//! The tool forwards its JSON arguments to Kotlin through
//! [`crate::ask_user_dispatch`]. Kotlin shows a question card with the
//! provided options plus a free-text answer field, waits for the user (up to
//! five minutes), and returns a JSON result describing what the user chose.

use async_trait::async_trait;
use zeroclaw::tools::{Tool, ToolResult};

/// Maximum number of options accepted from the model.
const MAX_OPTIONS: usize = 6;

/// Maximum length of a question, in characters.
const MAX_QUESTION_CHARS: usize = 500;

/// Maximum length of an option label or description, in characters.
const MAX_LABEL_CHARS: usize = 120;
const MAX_DESCRIPTION_CHARS: usize = 240;

/// FFI-backed `ask_user` tool.
pub(super) struct FfiAskUserTool;

impl FfiAskUserTool {
    fn invalid_request(message: &str) -> ToolResult {
        ToolResult {
            success: false,
            output: String::new(),
            error: Some(format!("Invalid ask_user request: {message}")),
            blocks: Vec::new(),
            metadata: None,
        }
    }
}

/// Truncates a string to at most `max_chars` characters (not bytes).
fn truncate_chars(value: &str, max_chars: usize) -> String {
    match value.char_indices().nth(max_chars) {
        Some((idx, _)) => value[..idx].trim_end().to_string(),
        None => value.to_string(),
    }
}

/// Normalizes and validates raw model arguments into the request JSON sent to
/// Kotlin.
///
/// Accepts options either as `{ "label": ..., "description": ... }` objects or
/// as plain strings (rendered as labels) so slightly malformed model calls
/// still work instead of failing the turn.
fn normalize_request(args: &serde_json::Value) -> Result<serde_json::Value, String> {
    let question = args
        .get("question")
        .and_then(serde_json::Value::as_str)
        .map(str::trim)
        .filter(|value| !value.is_empty())
        .ok_or_else(|| "missing a non-empty 'question' string".to_string())?;
    let question = truncate_chars(question, MAX_QUESTION_CHARS);

    let mut options: Vec<serde_json::Value> = Vec::new();
    if let Some(raw_options) = args.get("options").and_then(serde_json::Value::as_array) {
        for raw in raw_options {
            if options.len() >= MAX_OPTIONS {
                break;
            }
            let (label, description) = match raw {
                serde_json::Value::String(label) => (Some(label.as_str()), None),
                serde_json::Value::Object(map) => (
                    map.get("label").and_then(serde_json::Value::as_str),
                    map.get("description").and_then(serde_json::Value::as_str),
                ),
                _ => (None, None),
            };
            let Some(label) = label.map(str::trim).filter(|value| !value.is_empty()) else {
                continue;
            };
            let label = truncate_chars(label, MAX_LABEL_CHARS);
            let description = description
                .map(str::trim)
                .filter(|value| !value.is_empty())
                .map(|value| truncate_chars(value, MAX_DESCRIPTION_CHARS));
            let mut option = serde_json::Map::new();
            option.insert("label".into(), serde_json::Value::String(label));
            if let Some(description) = description {
                option.insert(
                    "description".into(),
                    serde_json::Value::String(description),
                );
            }
            options.push(serde_json::Value::Object(option));
        }
    }

    let mut request = serde_json::Map::new();
    request.insert("question".into(), serde_json::Value::String(question));
    if !options.is_empty() {
        request.insert("options".into(), serde_json::Value::Array(options));
    }
    Ok(serde_json::Value::Object(request))
}

#[async_trait]
impl Tool for FfiAskUserTool {
    fn name(&self) -> &'static str {
        "ask_user"
    }

    fn description(&self) -> &'static str {
        crate::tools_browse::ASK_USER_DESCRIPTION
    }

    fn parameters_schema(&self) -> serde_json::Value {
        serde_json::from_str(crate::tools_browse::ASK_USER_PARAMETERS_JSON).unwrap_or_else(|_| {
            serde_json::json!({
                "type": "object",
                "properties": {
                    "question": { "type": "string" },
                    "options": {
                        "type": "array",
                        "items": {
                            "type": "object",
                            "properties": {
                                "label": { "type": "string" },
                                "description": { "type": "string" }
                            },
                            "required": ["label"]
                        }
                    }
                },
                "required": ["question"]
            })
        })
    }

    async fn execute(&self, args: serde_json::Value) -> anyhow::Result<ToolResult> {
        let normalized = match normalize_request(&args) {
            Ok(value) => value,
            Err(message) => return Ok(Self::invalid_request(&message)),
        };
        let request_json = serde_json::to_string(&normalized).unwrap_or_default();
        let dispatch_result = tokio::task::spawn_blocking(move || {
            crate::ask_user_dispatch::dispatch(&request_json)
        })
        .await
        .unwrap_or_else(|e| Err(format!("ask_user task panicked: {e}")));

        Ok(map_dispatch_result(dispatch_result))
    }
}

/// Maps the Kotlin callback result into a [`ToolResult`].
///
/// A structured response (answered, skipped, cancelled, timed out, ...) is a
/// successful tool execution: the JSON payload carries `"answered": false`
/// with the reason so the model can react without the call being flagged as a
/// tool failure. Transport/handler errors (for example the handler not being
/// registered) are reported as tool failures with guidance to ask in plain
/// text instead.
fn map_dispatch_result(dispatch_result: Result<String, String>) -> ToolResult {
    match dispatch_result {
        Ok(response_json) => {
            let value: serde_json::Value = serde_json::from_str(&response_json).unwrap_or_else(
                |_| {
                    serde_json::json!({
                        "answered": false,
                        "reason": "error",
                        "message": response_json,
                    })
                },
            );
            let output =
                serde_json::to_string_pretty(&value).unwrap_or_else(|_| value.to_string());
            ToolResult {
                success: true,
                output,
                error: None,
                blocks: Vec::new(),
                metadata: None,
            }
        }
        Err(error) => ToolResult {
            success: false,
            output: String::new(),
            error: Some(format!(
                "ask_user failed: {error}. Ask the user your question in plain reply text instead."
            )),
            blocks: Vec::new(),
            metadata: None,
        },
    }
}

#[cfg(test)]
#[allow(clippy::unwrap_used)]
mod tests {
    use super::*;

    #[test]
    fn normalize_requires_non_blank_question() {
        assert!(normalize_request(&serde_json::json!({})).is_err());
        assert!(normalize_request(&serde_json::json!({ "question": "   " })).is_err());
        assert!(normalize_request(&serde_json::json!({ "question": 42 })).is_err());
    }

    #[test]
    fn normalize_accepts_object_and_string_options() {
        let normalized = normalize_request(&serde_json::json!({
            "question": "  Which browser?  ",
            "options": [
                { "label": "Chrome", "description": "Use the installed Chrome app" },
                { "label": "Brave" },
                "Firefox",
                { "label": "  " },
                { "label": "Edge", "description": "   " }
            ]
        }))
        .unwrap();
        assert_eq!(normalized["question"], "Which browser?");
        let options = normalized["options"].as_array().unwrap();
        assert_eq!(options.len(), 4);
        assert_eq!(options[0]["label"], "Chrome");
        assert_eq!(options[0]["description"], "Use the installed Chrome app");
        assert_eq!(options[1]["label"], "Brave");
        assert!(options[1].get("description").is_none());
        assert_eq!(options[2]["label"], "Firefox");
        assert_eq!(options[3]["label"], "Edge");
        assert!(options[3].get("description").is_none());
    }

    #[test]
    fn normalize_caps_options_and_truncates_long_text() {
        let long_question = "q".repeat(MAX_QUESTION_CHARS + 50);
        let options: Vec<serde_json::Value> = (0..10)
            .map(|i| serde_json::json!({ "label": format!("Option {i}") }))
            .collect();
        let normalized = normalize_request(&serde_json::json!({
            "question": long_question,
            "options": options
        }))
        .unwrap();
        assert_eq!(
            normalized["question"].as_str().unwrap().chars().count(),
            MAX_QUESTION_CHARS
        );
        assert_eq!(
            normalized["options"].as_array().unwrap().len(),
            MAX_OPTIONS
        );
    }

    #[test]
    fn normalize_omits_empty_options() {
        let normalized = normalize_request(&serde_json::json!({
            "question": "What should I name it?",
            "options": []
        }))
        .unwrap();
        assert_eq!(normalized["question"], "What should I name it?");
        assert!(normalized.get("options").is_none());
    }

    #[test]
    fn tool_metadata_matches_catalog() {
        let tool = FfiAskUserTool;
        assert_eq!(tool.name(), "ask_user");
        assert_eq!(tool.description(), crate::tools_browse::ASK_USER_DESCRIPTION);
        let schema = tool.parameters_schema();
        assert_eq!(schema["type"], "object");
        assert!(schema["properties"]["question"].is_object());
        assert!(schema["properties"]["options"].is_object());
        assert_eq!(schema["required"], serde_json::json!(["question"]));
    }

    #[tokio::test]
    async fn execute_rejects_missing_question_without_dispatch() {
        let result = FfiAskUserTool.execute(serde_json::json!({})).await.unwrap();
        assert!(!result.success);
        assert!(
            result
                .error
                .as_deref()
                .unwrap_or_default()
                .contains("question")
        );
    }

    #[test]
    fn map_answered_response_succeeds_with_payload() {
        let result = map_dispatch_result(Ok(
            r#"{"answered":true,"answer":"Chrome","selected_option":0,"source":"option"}"#
                .to_string(),
        ));
        assert!(result.success);
        assert!(result.error.is_none());
        let value: serde_json::Value = serde_json::from_str(&result.output).unwrap();
        assert_eq!(value["answered"], true);
        assert_eq!(value["answer"], "Chrome");
        assert_eq!(value["selected_option"], 0);
    }

    #[test]
    fn map_not_answered_response_is_successful_tool_execution() {
        for reason in ["skipped", "timeout", "cancelled", "unavailable", "busy"] {
            let payload = serde_json::json!({
                "answered": false,
                "reason": reason,
                "message": "guidance",
            });
            let result = map_dispatch_result(Ok(payload.to_string()));
            assert!(result.success, "{reason} should not fail the tool call");
            assert!(result.error.is_none());
            let value: serde_json::Value = serde_json::from_str(&result.output).unwrap();
            assert_eq!(value["answered"], false);
            assert_eq!(value["reason"], reason);
        }
    }

    #[test]
    fn map_invalid_json_response_degrades_to_error_payload() {
        let result = map_dispatch_result(Ok("not json".to_string()));
        assert!(result.success);
        let value: serde_json::Value = serde_json::from_str(&result.output).unwrap();
        assert_eq!(value["answered"], false);
        assert_eq!(value["reason"], "error");
    }

    #[test]
    fn map_dispatch_error_fails_with_plain_text_guidance() {
        let result = map_dispatch_result(Err(
            "ask_user handler not registered".to_string(),
        ));
        assert!(!result.success);
        assert!(result.output.is_empty());
        let error = result.error.expect("error message");
        assert!(error.contains("not registered"));
        assert!(error.contains("plain reply text"));
    }
}
