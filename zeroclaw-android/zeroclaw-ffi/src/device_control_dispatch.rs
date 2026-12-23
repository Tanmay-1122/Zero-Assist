// Copyright (c) 2026 ZeroClaw Community. MIT License.

#![allow(clippy::unnecessary_literal_bound)]

//! Device-control tool dispatch via UniFFI callback into Kotlin.
//!
//! The `device_control` tool is registered in the Rust tools registry but
//! executes entirely in Kotlin (accessibility service + LLM-backed planner).
//! This module provides a [`DeviceControlHandler`] callback interface that
//! Kotlin implements, plus a [`dispatch`] function called from the Rust
//! tool's `execute()` method.
//!
//! Pattern matches [`crate::shared_folder`] — direct FFI callback instead
//! of a localhost HTTP bridge.

use crate::FfiError;
use std::sync::{Arc, Mutex};

/// Callback interface implemented in Kotlin for device-control execution.
#[uniffi::export(callback_interface)]
pub trait DeviceControlHandler: Send + Sync {
    /// Executes a device-control goal.
    ///
    /// `params_json` contains the tool call arguments as JSON, e.g.
    /// `{"goal":"Open Settings","max_steps":30}`.
    ///
    /// Returns a JSON object with `success`, `message`/`error`, and `steps`.
    fn execute_device_control(&self, params_json: String) -> Result<String, FfiError>;
}

static HANDLER: Mutex<Option<Arc<dyn DeviceControlHandler>>> = Mutex::new(None);

/// Registers the Kotlin-side device-control handler.
#[uniffi::export]
pub fn register_device_control_handler(handler: Box<dyn DeviceControlHandler>) {
    // Keep the handler alive in our global so `dispatch()` can call into it.
    // Store an `Arc` so `dispatch()` can clone the handle and release the
    // mutex before blocking on the Kotlin callback.
    {
        let mut guard = HANDLER
            .lock()
            .unwrap_or_else(std::sync::PoisonError::into_inner);
        *guard = Some(Arc::from(handler));
    }

    // Also register a dispatch closure in the runtime tool registry so that
    // `all_tools_with_runtime()` picks up the device_control tool in the
    // channel/orchestrator path.
    zeroclaw_runtime::tools::register_device_control_dispatch(|params_json| dispatch(params_json));
}

/// Unregisters the device-control handler.
#[uniffi::export]
pub fn unregister_device_control_handler() {
    let mut guard = HANDLER
        .lock()
        .unwrap_or_else(std::sync::PoisonError::into_inner);
    *guard = None;
}

fn dispatch_from(
    handler_slot: &Mutex<Option<Arc<dyn DeviceControlHandler>>>,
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
            "device_control handler not registered. The app must call register_device_control_handler.".to_string(),
        );
    };
    // The lock is released above so concurrent dispatch/registration never
    // blocks while the Kotlin executor drives the device UI.
    handler
        .execute_device_control(params_json.to_string())
        .map_err(|e| format!("device_control handler error: {e}"))
}

/// Dispatches a device-control tool call to the registered Kotlin handler.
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

    impl DeviceControlHandler for BlockingHandler {
        fn execute_device_control(&self, params_json: String) -> Result<String, FfiError> {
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
        let slot: Arc<Mutex<Option<Arc<dyn DeviceControlHandler>>>> =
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
            "handler mutex must not be held across execute_device_control"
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
        let slot: Mutex<Option<Arc<dyn DeviceControlHandler>>> = Mutex::new(None);
        let error = dispatch_from(&slot, "{}").expect_err("missing handler should fail");
        assert!(error.contains("not registered"));
    }
}