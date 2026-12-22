//! Disposable mailboxes and OTP polling.
//!
//! temp-mail.io is the only provider: verified against real Facebook signups,
//! its domains are the ones that get accounts created (4/5 landed, while
//! maildrop, temp-mail.org and ethereal were refused). api.internal.temp-mail.io
//! hands out an anonymous inbox plus its token.

use std::collections::HashSet;
use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::{Condvar, Mutex};
use std::time::{Duration, SystemTime, UNIX_EPOCH};

use crate::host::{split_response, Host};
use crate::json::value;
use crate::rng::{below, password};
use crate::text::extract_code_loose;

pub struct Mailbox {
    pub email: String,
    pub password: String,
    pub token: String,
}

impl Mailbox {
    fn new() -> Self {
        Mailbox {
            email: String::new(),
            password: String::new(),
            token: String::new(),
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

const MAIL_PARALLEL: i32 = 4;
static MAIL_ACTIVE: Mutex<i32> = Mutex::new(0);
static MAIL_CV: Condvar = Condvar::new();

/// Caps concurrent mailbox creations so lanes overlap without a request storm.
struct MailSlot;

impl MailSlot {
    fn acquire(running: &AtomicBool) -> Option<MailSlot> {
        let mut active = MAIL_ACTIVE.lock().unwrap();
        while *active >= MAIL_PARALLEL {
            if !running.load(Ordering::SeqCst) {
                return None;
            }
            let (guard, _) = MAIL_CV
                .wait_timeout(active, Duration::from_millis(250))
                .unwrap();
            active = guard;
        }
        *active += 1;
        Some(MailSlot)
    }
}

impl Drop for MailSlot {
    fn drop(&mut self) {
        *MAIL_ACTIVE.lock().unwrap() -= 1;
        MAIL_CV.notify_one();
    }
}

pub fn create_mailbox(host: &dyn Host, running: &AtomicBool) -> Option<Mailbox> {
    let _slot = MailSlot::acquire(running)?;
    for round in 0..3u64 {
        if !running.load(Ordering::SeqCst) {
            return None;
        }
        let response = host.http(
            "POST",
            "https://api.internal.temp-mail.io/api/v3/email/new",
            "{\"min_name_length\":10,\"max_name_length\":10}",
            "",
        );
        let (code, body) = split_response(&response);
        if code == 200 || code == 201 {
            let mut mailbox = Mailbox::new();
            mailbox.email = value(body, "email");
            mailbox.token = value(body, "token");
            mailbox.password = password(16);
            if !mailbox.email.is_empty() {
                host.log(0, &format!("mailbox {} via temp-mail.io", mailbox.email));
                sleep_interruptible(150 + below(150) as u64, running);
                return Some(mailbox);
            }
        }
        host.log(0, &format!("temp-mail.io create -> {}", code));
        sleep_interruptible(900 + round * 700 + below(500) as u64, running);
    }
    None
}

/// Polls the temp-mail.io inbox until a fresh code appears or time runs out.
pub fn poll_code(
    host: &dyn Host,
    mailbox: &Mailbox,
    timeout_seconds: i32,
    running: &AtomicBool,
    seen: &Mutex<HashSet<String>>,
) -> String {
    let deadline = now_ms() + (timeout_seconds.max(0) as u64) * 1000;
    let mut wait_ms = 250u64;
    while running.load(Ordering::SeqCst) && now_ms() < deadline {
        let response = host.http(
            "GET",
            &format!(
                "https://api.internal.temp-mail.io/api/v3/email/{}/messages",
                mailbox.email
            ),
            "",
            "",
        );
        let (status, body) = split_response(&response);
        if status == 200 {
            let code = extract_code_loose(body);
            if !code.is_empty() {
                let fresh = seen.lock().unwrap().insert(code.clone());
                if fresh {
                    host.log(0, &format!("otp {} via temp-mail.io", code));
                    return code;
                }
            }
        }
        sleep_interruptible(wait_ms, running);
        if wait_ms < 700 {
            wait_ms += 150;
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
    fn creation_parses_email_and_token() {
        let host = FakeHost::new(vec![(
            "200",
            r#"{"email":"abc@temp.test","token":"secret"}"#,
        )]);
        let running = AtomicBool::new(true);
        let mailbox = create_mailbox(&host, &running).unwrap();
        assert_eq!(mailbox.email, "abc@temp.test");
        assert_eq!(mailbox.token, "secret");
    }

    #[test]
    fn creation_fails_cleanly_on_http_error() {
        let host = FakeHost::new(vec![("403", "blocked"), ("403", "blocked"), ("403", "blocked")]);
        let running = AtomicBool::new(true);
        assert!(create_mailbox(&host, &running).is_none());
    }

    #[test]
    fn poll_reads_code_from_message_payload() {
        let host = FakeHost::new(vec![(
            "200",
            r#"[{"id":"m1","subject":"Confirm your account","text":"Your confirmation code is 246810"}]"#,
        )]);
        let mailbox = Mailbox {
            email: "abc@temp.test".into(),
            password: "pw".into(),
            token: "tok".into(),
        };
        let seen = Mutex::new(HashSet::new());
        let running = AtomicBool::new(true);
        let code = poll_code(&host, &mailbox, 2, &running, &seen);
        assert_eq!(code, "246810");
    }
}
