// Copyright (c) 2026 ZeroClaw Community. MIT License.

#![allow(clippy::unnecessary_literal_bound)]

//! Interactive `ask_user` tool dispatch via UniFFI callback into Kotlin.
//!
//! The `ask_user` tool is registered in the Rust tools registry but the
//! question card, user interaction, and answer collection happen in the
//! Android app. This module provides an [`AskUserHandler`] callback interface
//! implemented by Kotlin plus a [`dispatch`] function called from the Rust
//! tool's `execute()` method.
//!
//! Pattern matches [`crate::routine_dispatch`] and
//! [`crate::device_control_dispatch`]: a synchronous UniFFI callback that
//! blocks the calling Rust thread until Kotlin produces a JSON response.

use crate::FfiError;
use std::sync::{Arc, Mutex};

/// Callback interface implemented in Kotlin for interactive user questions.
#[uniffi::export(callback_interface)]
pub trait AskUserHandler: Send + Sync {
    /// Shows a question to the user and blocks until they answer, skip,
    /// cancel, or the wait times out.
    ///
    /// `request_json` contains the normalized tool arguments as JSON, e.g.
    /// `{"question":"Which browser should I use?","options":[{"label":"Chrome","description":"Use Chrome"}]}`.
    ///
    /// Returns a JSON object, for example
    /// `{"answered":true,"answer":"Chrome","selected_option":0,"source":"option"}`
    /// or `{"answered":false,"reason":"skipped","message":"..."}`.
    fn ask_user(&self, request_json: String) -> Result<String, FfiError>;
}

static HANDLER: Mutex<Option<Arc<dyn AskUserHandler>>> = Mutex::new(None);

/// Registers the Kotlin-side interactive question handler.
#[uniffi::export]
pub fn register_ask_user_handler(handler: Box<dyn AskUserHandler>) {
    // Store an `Arc` so `dispatch()` can clone the handle and release the
    // mutex before blocking on the Kotlin callback.
    let mut guard = HANDLER
        .lock()
        .unwrap_or_else(std::sync::PoisonError::into_inner);
    *guard = Some(Arc::from(handler));
}

/// Unregisters the interactive question handler.
#[uniffi::export]
pub fn unregister_ask_user_handler() {
    let mut guard = HANDLER
        .lock()
        .unwrap_or_else(std::sync::PoisonError::into_inner);
    *guard = None;
}

fn dispatch_from(
    handler_slot: &Mutex<Option<Arc<dyn AskUserHandler>>>,
    request_json: &str,
) -> Result<String, String> {
    let handler = {
        let guard = handler_slot
            .lock()
            .unwrap_or_else(std::sync::PoisonError::into_inner);
        guard.clone()
    };
    let Some(handler) = handler else {
        return Err(
            "ask_user handler not registered. The app must call register_ask_user_handler."
                .to_string(),
        );
    };
    // The lock is released above so concurrent dispatch/registration never
    // blocks while the Kotlin handler waits for the user.
    handler
        .ask_user(request_json.to_string())
        .map_err(|e| format!("ask_user handler error: {e}"))
}

/// Dispatches an interactive question to the registered Kotlin handler.
pub(crate) fn dispatch(request_json: &str) -> Result<String, String> {
    dispatch_from(&HANDLER, request_json)
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::time::{Duration, Instant};

    struct BlockingHandler {
        started: std::sync::mpsc::Sender<()>,
        release: Mutex<std::sync::mpsc::Receiver<()>>,
    }

    impl AskUserHandler for BlockingHandler {
        fn ask_user(&self, request_json: String) -> Result<String, FfiError> {
            let _ = self.started.send(());
            let receiver = self
                .release
                .lock()
                .unwrap_or_else(std::sync::PoisonError::into_inner);
            let _ = receiver.recv_timeout(Duration::from_secs(2));
            Ok(format!("answered:{request_json}"))
        }
    }

    #[test]
    fn dispatch_releases_handler_lock_while_callback_blocks() {
        let (started_tx, started_rx) = std::sync::mpsc::channel();
        let (release_tx, release_rx) = std::sync::mpsc::channel();
        let slot: Arc<Mutex<Option<Arc<dyn AskUserHandler>>>> =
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
            "handler mutex must not be held across ask_user"
        );
        let taken = slot
            .lock()
            .unwrap_or_else(std::sync::PoisonError::into_inner)
            .take();
        assert!(taken.is_some(), "handler should still be registered");
        assert!(start.elapsed() < Duration::from_secs(1));

        release_tx.send(()).expect("release handler");
        let result = first.join().expect("dispatch thread panicked");
        assert_eq!(result.expect("dispatch result"), "answered:first");
    }

    #[test]
    fn dispatch_returns_error_without_handler() {
        let slot: Mutex<Option<Arc<dyn AskUserHandler>>> = Mutex::new(None);
        let error = dispatch_from(&slot, "{}").expect_err("missing handler should fail");
        assert!(error.contains("not registered"));
    }
}
