//! Disposable mailboxes and OTP polling.
//!
//! grabmail.io is the only provider: verified against real Facebook signups
//! through Chromium, its public domains landed 10/10 (mixozia 5, linqmail 4,
//! grabmail.io 1) while temp-mail.io landed 6/10 in the same harness and the
//! per-address @uvorion.com alias was refused 0/1. No signup or key is needed:
//! any address on the public domains is live as soon as mail reaches it, so
//! creation is local and the API is only read.

use std::collections::HashSet;
use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::Mutex;
use std::time::{Duration, Instant, SystemTime, UNIX_EPOCH};

use crate::host::{split_response, Host};
use crate::rng::{login, password, pick};
use crate::text::extract_code_loose;

const GRABMAIL_DOMAINS: [&str; 3] = ["mixozia.com", "linqmail.com", "grabmail.io"];

pub struct Mailbox {
    pub email: String,
    pub password: String,
}

impl Mailbox {
    fn new() -> Self {
        Mailbox {
            email: String::new(),
            password: String::new(),
        }
    }
}

fn now_ms() -> u64 {
    SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .map(|d| d.as_millis() as u64)
        .unwrap_or(0)
}

pub fn sleep_interruptible(millis: u64, running: &AtomicBool) {
    let mut remaining = millis;
    while remaining > 0 && running.load(Ordering::SeqCst) {
        let step = remaining.min(120);
        std::thread::sleep(Duration::from_millis(step));
        remaining -= step;
    }
}

static GRAB_NEXT: Mutex<Option<Instant>> = Mutex::new(None);

/// grabmail allows 60 reads/min per IP and 1/s per address. Serialising every
/// read at 1100 ms keeps concurrent lanes under both caps without a 429.
fn grab_get(host: &dyn Host, url: &str, running: &AtomicBool) -> String {
    let mut next = GRAB_NEXT.lock().unwrap();
    if let Some(t) = *next {
        let now = Instant::now();
        if t > now {
            sleep_interruptible((t - now).as_millis() as u64, running);
        }
    }
    if !running.load(Ordering::SeqCst) {
        return String::new();
    }
    let response = host.http("GET", url, "", "");
    *next = Some(Instant::now() + Duration::from_millis(1100));
    response
}

fn encode_query(value: &str) -> String {
    let mut out = String::with_capacity(value.len() + 8);
    for byte in value.bytes() {
        if byte.is_ascii_alphanumeric() || matches!(byte, b'-' | b'_' | b'.' | b'~') {
            out.push(byte as char);
        } else {
            out.push_str(&format!("%{:02X}", byte));
        }
    }
    out
}

fn message_ids(json: &str) -> Vec<String> {
    let needle = "\"id\":\"";
    let mut ids = Vec::new();
    let mut rest = json;
    while let Some(pos) = rest.find(needle) {
        let after = &rest[pos + needle.len()..];
        let Some(end) = after.find('"') else { break };
        ids.push(after[..end].to_string());
        rest = &after[end + 1..];
    }
    ids
}

pub fn create_mailbox(host: &dyn Host, running: &AtomicBool) -> Option<Mailbox> {
    if !running.load(Ordering::SeqCst) {
        return None;
    }
    let mut mailbox = Mailbox::new();
    mailbox.email = format!("{}@{}", login(12), pick(&GRABMAIL_DOMAINS));
    mailbox.password = password(16);
    host.log(0, &format!("mailbox {} via grabmail.io", mailbox.email));
    Some(mailbox)
}

/// Polls the grabmail.io inbox until a fresh code appears or time runs out.
pub fn poll_code(
    host: &dyn Host,
    mailbox: &Mailbox,
    timeout_seconds: i32,
    running: &AtomicBool,
    seen: &Mutex<HashSet<String>>,
) -> String {
    let deadline = now_ms() + (timeout_seconds.max(0) as u64) * 1000;
    let mut wait_ms = 900u64;
    let mut checked: HashSet<String> = HashSet::new();
    let encoded = encode_query(&mailbox.email);
    while running.load(Ordering::SeqCst) && now_ms() < deadline {
        let response = grab_get(
            host,
            &format!(
                "https://grabmail.io/api/v1/mailbox?address={}",
                encoded
            ),
            running,
        );
        let (status, body) = split_response(&response);
        if status == 200 {
            for id in message_ids(body) {
                if checked.contains(&id) {
                    continue;
                }
                let detail = grab_get(
                    host,
                    &format!(
                        "https://grabmail.io/api/v1/message/{}?mailbox={}",
                        encode_query(&id),
                        encoded
                    ),
                    running,
                );
                let (detail_status, detail_body) = split_response(&detail);
                if detail_status != 200 {
                    continue;
                }
                checked.insert(id);
                let code = extract_code_loose(detail_body);
                if code.is_empty() {
                    continue;
                }
                let fresh = seen.lock().unwrap().insert(code.clone());
                if fresh {
                    host.log(0, &format!("otp {} via grabmail.io", code));
                    return code;
                }
            }
        }
        sleep_interruptible(wait_ms, running);
        if wait_ms < 1100 {
            wait_ms += 50;
        }
    }
    String::new()
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::identity::Identity;

    struct FakeHost {
        responses: Mutex<Vec<(String, String)>>,
    }

    impl FakeHost {
        fn new(responses: Vec<(&str, &str)>) -> Self {
            FakeHost {
                responses: Mutex::new(
                    responses
                        .into_iter()
                        .map(|(status, body)| (status.to_string(), body.to_string()))
                        .collect(),
                ),
            }
        }

        fn next(&self) -> String {
            let mut responses = self.responses.lock().unwrap();
            if responses.is_empty() {
                return "0\n".to_string();
            }
            let (status, body) = responses.remove(0);
            format!("{}\n{}", status, body)
        }
    }

    impl Host for FakeHost {
        fn http(&self, _method: &str, _url: &str, _body: &str, _bearer: &str) -> String {
            self.next()
        }
        fn log(&self, _lane: i32, _message: &str) {}
        fn stage(&self, _lane: i32, _stage: &str) {}
        fn spawn_lane(&self, _lane: i32, _identity: &Identity, _email: &str) {}
        fn stop_lane(&self, _lane: i32) {}
        fn enter_code(&self, _lane: i32, _code: &str) {}
        fn account(&self, _json: &str) {}
        fn finished(&self) {}
        fn save_lane(&self, _lane: i32) {}
    }

    #[test]
    fn creation_builds_public_grabmail_address() {
        let host = FakeHost::new(vec![]);
        let running = AtomicBool::new(true);
        let mailbox = create_mailbox(&host, &running).unwrap();
        let (local, domain) = mailbox.email.split_once('@').unwrap();
        assert_eq!(local.len(), 12);
        assert!(local.chars().all(|c| c.is_ascii_lowercase() || c.is_ascii_digit()));
        assert!(GRABMAIL_DOMAINS.contains(&domain));
        assert!(!mailbox.password.is_empty());
    }

    #[test]
    fn creation_stops_when_not_running() {
        let host = FakeHost::new(vec![]);
        let running = AtomicBool::new(false);
        assert!(create_mailbox(&host, &running).is_none());
    }

    #[test]
    fn query_encoding_escapes_at_sign() {
        assert_eq!(
            encode_query("abc123@mixozia.com"),
            "abc123%40mixozia.com"
        );
    }

    #[test]
    fn message_ids_reads_list_payload() {
        let body = r#"{"address":"abc@mixozia.com","count":2,"next":null,"messages":[{"id":"m1","subject":"one"},{"id":"m2","subject":"two"}]}"#;
        assert_eq!(message_ids(body), vec!["m1".to_string(), "m2".to_string()]);
    }

    #[test]
    fn poll_reads_code_from_message_payload() {
        let host = FakeHost::new(vec![
            (
                "200",
                r#"{"address":"abc@mixozia.com","alias":"x@uvorion.com","count":1,"next":null,"messages":[{"id":"m1","from":"noreply@facebookmail.com","subject":"Confirm your account","date":"2026-12-22T00:00:00Z","seen":false,"attachments":0}]}"#,
            ),
            (
                "200",
                r#"{"id":"m1","from":"noreply@facebookmail.com","to":"abc@mixozia.com","subject":"Confirm your account","date":"2026-12-22T00:00:00Z","text":"Your confirmation code is 246810.","html":null,"attachments":[]}"#,
            ),
        ]);
        let mailbox = Mailbox {
            email: "abc@mixozia.com".into(),
            password: "pw".into(),
        };
        let seen = Mutex::new(HashSet::new());
        let running = AtomicBool::new(true);
        let code = poll_code(&host, &mailbox, 3, &running, &seen);
        assert_eq!(code, "246810");
    }
}
