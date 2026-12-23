// Copyright 2026 Zero-Assist Community. MIT License.

//! Composio Connect for Android sessions. Kotlin owns OAuth, the MCP session,
//! and all HTTP requests. Only tool definitions, arguments and results cross
//! the bridge. The connection id is local and conveys no authorization.

use crate::{FfiError, tools_browse::FfiToolSpec};
use serde::Deserialize;
use serde_json::Value;
use std::sync::{Arc, Mutex};
use zeroclaw::tools::{Tool, ToolResult};

/// Application-scoped Composio client implemented by Android.
#[uniffi::export(callback_interface)]
pub trait ComposioHandler: Send + Sync {
    /// Resolve the current configuration. Only a chat turn may initiate discovery.
    fn composio_catalog(&self, discover: bool) -> Result<String, FfiError>;
    /// Execute one tool against the same connection that advertised it.
    fn execute_composio_tool(
        &self,
        connection_id: String,
        name: String,
        arguments_json: String,
    ) -> Result<String, FfiError>;
}

static HANDLER: Mutex<Option<Arc<dyn ComposioHandler>>> = Mutex::new(None);

/// Install the Android client once, independently of daemon restarts.
#[uniffi::export]
pub fn register_composio_handler(handler: Box<dyn ComposioHandler>) {
    *HANDLER.lock().unwrap_or_else(|e| e.into_inner()) = Some(Arc::from(handler));
}

pub(crate) fn handler() -> Option<Arc<dyn ComposioHandler>> {
    HANDLER.lock().unwrap_or_else(|e| e.into_inner()).clone()
}

#[derive(Deserialize)]
#[serde(tag = "mode", rename_all = "lowercase")]
pub(crate) enum Catalog {
    Disabled,
    Legacy,
    Unavailable,
    Connect { id: String, tools: Vec<Definition> },
}

#[derive(Deserialize)]
pub(crate) struct Definition {
    name: String,
    description: String,
    #[serde(rename = "inputSchema")]
    schema: Value,
}

pub(crate) fn catalog(handler: &dyn ComposioHandler, discover: bool) -> Catalog {
    let result = handler
        .composio_catalog(discover)
        .ok()
        .and_then(|s| serde_json::from_str::<Catalog>(&s).ok());
    match result {
        Some(Catalog::Connect { id, tools }) => {
            // Remote definitions must never shadow local tools.
            let mut names = std::collections::HashSet::new();
            if id.is_empty()
                || tools.is_empty()
                || tools.iter().any(|t| {
                    !t.name.starts_with("COMPOSIO_")
                        || t.name.len() > 64
                        || !t
                            .name
                            .bytes()
                            .all(|b| b.is_ascii_alphanumeric() || b == b'_')
                        || !names.insert(&t.name)
                        || !t.schema.is_object()
                })
            {
                return Catalog::Unavailable;
            }
            Catalog::Connect { id, tools }
        }
        other => other.unwrap_or(Catalog::Unavailable),
    }
}

impl Definition {
    pub(crate) fn browser_spec(self) -> FfiToolSpec {
        FfiToolSpec {
            name: self.name,
            description: self.description,
            parameters_json: self.schema.to_string(),
            source: "composio".into(),
            is_active: true,
            inactive_reason: String::new(),
        }
    }

    pub(crate) fn bind(self, id: &str, handler: &Arc<dyn ComposioHandler>) -> Box<dyn Tool> {
        Box::new(ConnectTool {
            definition: self,
            connection_id: id.to_owned(),
            handler: Arc::clone(handler),
        })
    }
}

struct ConnectTool {
    definition: Definition,
    connection_id: String,
    handler: Arc<dyn ComposioHandler>,
}

#[async_trait::async_trait]
impl Tool for ConnectTool {
    fn name(&self) -> &str {
        &self.definition.name
    }

    fn description(&self) -> &str {
        &self.definition.description
    }

    fn parameters_schema(&self) -> Value {
        self.definition.schema.clone()
    }

    async fn execute(&self, args: Value) -> anyhow::Result<ToolResult> {
        let handler = Arc::clone(&self.handler);
        let id = self.connection_id.clone();
        let name = self.name().to_owned();
        let response = tokio::task::spawn_blocking(move || {
            handler.execute_composio_tool(id, name, args.to_string())
        })
        .await
        .ok()
        .and_then(Result::ok)
        .and_then(|raw| serde_json::from_str::<Value>(&raw).ok());
        let success = response.as_ref().is_some_and(|r| {
            r["isError"] != true && (r["content"].is_array() || r["structuredContent"].is_object())
        });
        let output = response.map_or_else(
            || "Could not confirm the Composio result. Check its status before retrying.".into(),
            |r| r.to_string(),
        );
        let (output, error) = if success {
            (output, None)
        } else {
            (String::new(), Some(output))
        };
        Ok(ToolResult {
            success,
            output,
            error,
            blocks: Vec::new(),
            metadata: None,
        })
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    struct Fake(&'static str);
    impl ComposioHandler for Fake {
        fn composio_catalog(&self, _: bool) -> Result<String, FfiError> {
            Ok(serde_json::json!({
                "mode": "connect", "id": "local-1", "tools": [{
                    "name": self.0, "description": "Search", "inputSchema": {"type": "object"}
                }]
            })
            .to_string())
        }

        fn execute_composio_tool(
            &self,
            id: String,
            name: String,
            args: String,
        ) -> Result<String, FfiError> {
            assert_eq!(id, "local-1");
            assert_eq!(name, self.0);
            Ok(serde_json::json!({"content": [{"type":"text", "text": args}], "isError": args == "{}"}).to_string())
        }
    }

    #[tokio::test]
    async fn composio_exposes_discovered_schema_and_dispatches_with_original_connection() {
        let handler: Arc<dyn ComposioHandler> = Arc::new(Fake("COMPOSIO_SEARCH_TOOLS"));
        let Catalog::Connect { id, mut tools } = catalog(handler.as_ref(), true) else {
            panic!("missing Composio tools")
        };
        let tool = tools.remove(0).bind(&id, &handler);
        assert_eq!(tool.spec().parameters["type"], "object");
        let result = tool
            .execute(serde_json::json!({"query":"gmail"}))
            .await
            .unwrap();
        assert!(result.success && result.output.contains("gmail"));
        assert!(!tool.execute(serde_json::json!({})).await.unwrap().success);
    }

    #[test]
    fn composio_rejects_foreign_tool_names() {
        assert!(matches!(
            catalog(&Fake("device_control"), true),
            Catalog::Unavailable
        ));
    }
}
