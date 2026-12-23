// Copyright (c) 2026 ZeroClaw Community. MIT License.

#![allow(clippy::unnecessary_literal_bound)]

//! Routine-management tool dispatch via UniFFI callback into Kotlin.
//!
//! The `routine_manager` tool is registered in the Rust tools registry but
//! executes its read-only and proposal logic in Kotlin (Room persistence,
//! validation, and pending proposal cards). This module provides a
//! [`RoutineHandler`] callback interface implemented by Kotlin plus a
//! [`dispatch`] function called from the Rust tool's `execute()` method.

use crate::FfiError;
use std::sync::{Arc, Mutex};

/// Callback interface implemented in Kotlin for routine-management tool calls.
#[uniffi::export(callback_interface)]
pub trait RoutineHandler: Send + Sync {
    /// Executes a routine-management tool call.
    ///
    /// `params_json` contains the tool call arguments as JSON, e.g.
    /// `{"action":"list"}` or `{"action":"create","name":"Drink water",...}`.
    ///
    /// Returns a JSON object with `ok` and either result fields or structured
    /// `error` / `field_errors` details.
    fn execute_routine_tool(&self, params_json: String) -> Result<String, FfiError>;
}

static HANDLER: Mutex<Option<Arc<dyn RoutineHandler>>> = Mutex::new(None);

/// Registers the Kotlin-side routine-management handler.
#[uniffi::export]
pub fn register_routine_handler(handler: Box<dyn RoutineHandler>) {
    // Store an `Arc` so `dispatch()` can clone the handle and release the
    // mutex before blocking on the Kotlin callback.
    let mut guard = HANDLER
        .lock()
        .unwrap_or_else(std::sync::PoisonError::into_inner);
    *guard = Some(Arc::from(handler));
}

/// Unregisters the routine-management handler.
#[uniffi::export]
pub fn unregister_routine_handler() {
    let mut guard = HANDLER
        .lock()
        .unwrap_or_else(std::sync::PoisonError::into_inner);
    *guard = None;
}

fn dispatch_from(
    handler_slot: &Mutex<Option<Arc<dyn RoutineHandler>>>,
    params_json: &str,
) -> Result<String, String> {
    let handler = {
        let guard = handler_slot
            .lock()
            .unwrap_or_else(std::sync::PoisonError::into_inner);
        guard.clone()
    };
    let Some(handler) = handler else {
        return Err(
            "routine_manager handler not registered. The app must call register_routine_handler."
                .to_string(),
        );
    };
    // The lock is released above so concurrent dispatch/registration never
    // blocks while the Kotlin handler runs validation and Room operations.
    handler
        .execute_routine_tool(params_json.to_string())
        .map_err(|e| format!("routine_manager handler error: {e}"))
}

/// Dispatches a routine-management tool call to the registered Kotlin handler.
pub(crate) fn dispatch(params_json: &str) -> Result<String, String> {
    dispatch_from(&HANDLER, params_json)
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::time::{Duration, Instant};

    struct BlockingHandler {
        started: std::sync::mpsc::Sender<()>,
        release: Mutex<std::sync::mpsc::Receiver<()>>,
    }

    impl RoutineHandler for BlockingHandler {
        fn execute_routine_tool(&self, params_json: String) -> Result<String, FfiError> {
            let _ = self.started.send(());
            let receiver = self
                .release
                .lock()
                .unwrap_or_else(std::sync::PoisonError::into_inner);
            let _ = receiver.recv_timeout(Duration::from_secs(2));
            Ok(format!("done:{params_json}"))
        }
    }

    #[test]
    fn dispatch_releases_handler_lock_while_callback_blocks() {
        let (started_tx, started_rx) = std::sync::mpsc::channel();
        let (release_tx, release_rx) = std::sync::mpsc::channel();
        let slot: Arc<Mutex<Option<Arc<dyn RoutineHandler>>>> =
            Arc::new(Mutex::new(Some(Arc::new(BlockingHandler {
                started: started_tx,
                release: Mutex::new(release_rx),
            }))));

        let first = {
            let slot = Arc::clone(&slot);
            std::thread::spawn(move || dispatch_from(&slot, "first"))
        };
        started_rx
            .recv_timeout(Duration::from_secs(1))
            .expect("handler should start blocking");

        // While the callback is blocked, the global handler mutex must be free
        // so registration, unregistration, and other dispatches do not deadlock.
        let start = Instant::now();
        assert!(
            slot.try_lock().is_ok(),
            "handler mutex must not be held across execute_routine_tool"
        );
        let taken = slot
            .lock()
            .unwrap_or_else(std::sync::PoisonError::into_inner)
            .take();
        assert!(taken.is_some(), "handler should still be registered");
        assert!(start.elapsed() < Duration::from_secs(1));

        release_tx.send(()).expect("release handler");
        let result = first.join().expect("dispatch thread panicked");
        assert_eq!(result.expect("dispatch result"), "done:first");
    }

    #[test]
    fn dispatch_returns_error_without_handler() {
        let slot: Mutex<Option<Arc<dyn RoutineHandler>>> = Mutex::new(None);
        let error = dispatch_from(&slot, "{}").expect_err("missing handler should fail");
        assert!(error.contains("not registered"));
    }
}
