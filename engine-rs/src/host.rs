//! The bridge between the engine and whatever drives it: on Android the
//! JNI implementation calls into EngineBridge, in tests a recording host
//! collects every call.

use crate::identity::Identity;

pub trait Host: Send + Sync {
    /// Blocking HTTP; returns "status\nbody" exactly like EngineBridge.http.
    fn http(&self, method: &str, url: &str, body: &str, bearer: &str) -> String;
    fn log(&self, lane: i32, message: &str);
    fn stage(&self, lane: i32, stage: &str);
    fn spawn_lane(&self, lane: i32, identity: &Identity, email: &str);
    fn stop_lane(&self, lane: i32);
    fn enter_code(&self, lane: i32, code: &str);
    fn account(&self, json: &str);
    fn finished(&self);
    fn save_lane(&self, lane: i32);

    /// When true the engine allocates phone numbers (custom list or generated)
    /// instead of creating grabmail.io inboxes. Android reads the UI preference;
    /// tests default to the existing email flow.
    fn phone_mode(&self) -> bool {
        false
    }

    /// JSONL file used to persist generated-number attempts.
    fn number_state_path(&self) -> String {
        String::new()
    }

    /// Optional text file with one phone number per line; when readable and
    /// non-empty the engine uses those numbers instead of generating them.
    fn number_list_path(&self) -> String {
        String::new()
    }
}

/// Splits the "status\nbody" convention the bridge returns.
pub fn split_response(response: &str) -> (i32, &str) {
    match response.find('\n') {
        Some(index) => (
            response[..index].parse().unwrap_or(0),
            &response[index + 1..],
        ),
        None => (0, ""),
    }
}
