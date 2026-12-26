//! Run orchestration: workers, lanes, event queues and accounting.
//! This is the C++ engine's workerLoop/waitEvent/recordAccount logic, with
//! the same lane event protocol the Java layer speaks.

use std::collections::{HashMap, HashSet, VecDeque};
use std::sync::atomic::{AtomicBool, AtomicI32, Ordering};
use std::sync::{Arc, Condvar, Mutex};
use std::time::{Duration, Instant, SystemTime, UNIX_EPOCH};

use crate::host::Host;
use crate::identity::{dob_string, make_identity};
use crate::json::escape;
use crate::mailbox::{create_mailbox, poll_code, sleep_interruptible, Mailbox};
use crate::number_pool::{AllocatedNumber, NumberPool};

pub const EV_FORM_READY: i32 = 1;
pub const EV_SUBMITTED: i32 = 2;
pub const EV_CONFIRM: i32 = 3;
pub const EV_LANDED: i32 = 4;
pub const EV_CONFIRMED: i32 = 5;
pub const EV_UNCONFIRMED: i32 = 6;
pub const EV_FAILED: i32 = 7;

#[derive(Clone, Debug)]
pub struct LaneEvent {
    pub kind: i32,
    pub data: String,
}

struct LaneState {
    queue: Mutex<VecDeque<LaneEvent>>,
    cv: Condvar,
}

pub struct Engine {
    host: Arc<dyn Host>,
    running: AtomicBool,
    active_workers: AtomicI32,
    created: AtomicI32,
    confirmed: AtomicI32,
    failed: AtomicI32,
    attempts: AtomicI32,
    lane_seq: AtomicI32,
    lanes: Mutex<HashMap<i32, Arc<LaneState>>>,
    seen_codes: Mutex<HashSet<String>>,
    workers: AtomicI32,
    target: AtomicI32,
    otp_seconds: AtomicI32,
    fixed_password: Mutex<String>,
    phone_mode: AtomicBool,
    number_pool: Mutex<NumberPool>,
}

impl Engine {
    pub fn new(host: Arc<dyn Host>) -> Arc<Engine> {
        Arc::new(Engine {
            host,
            running: AtomicBool::new(false),
            active_workers: AtomicI32::new(0),
            created: AtomicI32::new(0),
            confirmed: AtomicI32::new(0),
            failed: AtomicI32::new(0),
            attempts: AtomicI32::new(0),
            lane_seq: AtomicI32::new(0),
            lanes: Mutex::new(HashMap::new()),
            seen_codes: Mutex::new(HashSet::new()),
            workers: AtomicI32::new(1),
            target: AtomicI32::new(10),
            otp_seconds: AtomicI32::new(240),
            fixed_password: Mutex::new(String::new()),
            phone_mode: AtomicBool::new(false),
            number_pool: Mutex::new(NumberPool::empty()),
        })
    }

    pub fn running(&self) -> bool {
        self.running.load(Ordering::SeqCst)
    }

    pub fn start(
        self: &Arc<Self>,
        workers: i32,
        target: i32,
        otp_seconds: i32,
        fixed_password: &str,
    ) -> i32 {
        if self.active_workers.load(Ordering::SeqCst) > 0 {
            return -1;
        }

        let phone_mode = self.host.phone_mode();
        let state_path = if phone_mode {
            self.host.number_state_path()
        } else {
            String::new()
        };
        let list_path = if phone_mode {
            self.host.number_list_path()
        } else {
            String::new()
        };
        self.phone_mode.store(phone_mode, Ordering::SeqCst);
        let (number_done, number_pending, custom_active, custom_count) = {
            let mut pool = self.number_pool.lock().unwrap();
            *pool = NumberPool::load_with_list(&state_path, &list_path);
            (
                pool.done_count(),
                pool.pending_count(),
                pool.custom_active(),
                pool.custom_count(),
            )
        };
        if phone_mode {
            let state_label = if state_path.is_empty() {
                "memory".to_string()
            } else {
                state_path.clone()
            };
            if custom_active {
                self.host.log(
                    0,
                    &format!(
                        "number pool · custom list {} numbers · {} landed · {} pending retry · {}",
                        custom_count, number_done, number_pending, state_label
                    ),
                );
            } else {
                if !list_path.is_empty() {
                    self.host.log(
                        0,
                        &format!(
                            "number list empty or unreadable · {} · using generated formats",
                            list_path
                        ),
                    );
                }
                self.host.log(
                    0,
                    &format!(
                        "number pool · {} world formats · {} landed · {} pending retry · {}",
                        NumberPool::country_count(),
                        number_done,
                        number_pending,
                        state_label
                    ),
                );
            }
        }

        *self.fixed_password.lock().unwrap() = fixed_password.to_string();
        let target = target.clamp(1, 9_999_999);
        let workers = workers.clamp(1, 16).min(target.max(1));
        let otp_seconds = otp_seconds.clamp(30, 900);

        self.workers.store(workers, Ordering::SeqCst);
        self.target.store(target, Ordering::SeqCst);
        self.otp_seconds.store(otp_seconds, Ordering::SeqCst);
        self.created.store(0, Ordering::SeqCst);
        self.confirmed.store(0, Ordering::SeqCst);
        self.failed.store(0, Ordering::SeqCst);
        self.attempts.store(0, Ordering::SeqCst);
        self.lane_seq.store(0, Ordering::SeqCst);
        self.seen_codes.lock().unwrap().clear();
        self.active_workers.store(workers, Ordering::SeqCst);
        self.running.store(true, Ordering::SeqCst);

        for _ in 0..workers {
            let engine = Arc::clone(self);
            std::thread::spawn(move || {
                let outcome = std::panic::catch_unwind(std::panic::AssertUnwindSafe(|| {
                    engine.worker_loop();
                }));
                if outcome.is_err() {
                    engine.host.log(0, "worker crashed");
                }
                let remaining = engine.active_workers.fetch_sub(1, Ordering::SeqCst) - 1;
                if remaining == 0 {
                    engine.running.store(false, Ordering::SeqCst);
                    engine.host.finished();
                }
            });
        }
        0
    }

    pub fn stop(&self) {
        self.running.store(false, Ordering::SeqCst);
        for state in self.lanes.lock().unwrap().values() {
            state.cv.notify_all();
        }
    }

    pub fn shutdown(&self) {
        self.stop();
    }

    pub fn stats(&self) -> String {
        let pool = self.number_pool.lock().unwrap();
        format!(
            "{{\"running\":{},\"active\":{},\"created\":{},\"confirmed\":{},\"failed\":{},\"attempts\":{},\"workers\":{},\"target\":{},\"phoneMode\":{},\"numberCountries\":{},\"numberDone\":{},\"numberPending\":{}}}",
            if self.running.load(Ordering::SeqCst) { 1 } else { 0 },
            self.active_workers.load(Ordering::SeqCst),
            self.created.load(Ordering::SeqCst),
            self.confirmed.load(Ordering::SeqCst),
            self.failed.load(Ordering::SeqCst),
            self.attempts.load(Ordering::SeqCst),
            self.workers.load(Ordering::SeqCst),
            self.target.load(Ordering::SeqCst),
            if self.phone_mode.load(Ordering::SeqCst) { 1 } else { 0 },
            NumberPool::country_count(),
            pool.done_count(),
            pool.pending_count()
        )
    }

    pub fn lane_event(&self, lane: i32, kind: i32, data: &str) {
        let Some(state) = self.lane_state(lane) else {
            return;
        };
        state.queue.lock().unwrap().push_back(LaneEvent {
            kind,
            data: data.to_string(),
        });
        state.cv.notify_all();
    }

    fn lane_state(&self, lane: i32) -> Option<Arc<LaneState>> {
        self.lanes.lock().unwrap().get(&lane).cloned()
    }

    fn register_lane(&self, lane: i32) {
        self.lanes.lock().unwrap().insert(
            lane,
            Arc::new(LaneState {
                queue: Mutex::new(VecDeque::new()),
                cv: Condvar::new(),
            }),
        );
    }

    fn unregister_lane(&self, lane: i32) {
        self.lanes.lock().unwrap().remove(&lane);
    }

    fn wait_event(&self, lane: i32, wanted: &[i32], timeout_ms: u64) -> Option<LaneEvent> {
        let state = self.lane_state(lane)?;
        let deadline = Instant::now() + Duration::from_millis(timeout_ms);
        while self.running.load(Ordering::SeqCst) {
            let mut queue = state.queue.lock().unwrap();
            if queue.is_empty() {
                let now = Instant::now();
                if now >= deadline {
                    break;
                }
                let wait = (deadline - now).min(Duration::from_millis(250));
                let (guard, _) = state.cv.wait_timeout(queue, wait).unwrap();
                queue = guard;
            }
            while let Some(event) = queue.pop_front() {
                if event.kind == EV_FAILED || wanted.contains(&event.kind) {
                    return Some(event);
                }
            }
            if Instant::now() >= deadline {
                break;
            }
        }
        None
    }

    fn fail_lane(&self, lane: i32, reason: &str) {
        self.failed.fetch_add(1, Ordering::SeqCst);
        self.host.log(lane, &format!("failed · {}", reason));
        self.host.stage(lane, "failed");
        self.host.stop_lane(lane);
    }

    #[allow(clippy::too_many_arguments)]
    fn record_account(
        &self,
        lane: i32,
        identity: &crate::identity::Identity,
        mailbox: Option<&Mailbox>,
        number: Option<&str>,
        uid: &str,
        status: &str,
        cookies: &str,
    ) {
        if status == "confirmed" {
            self.confirmed.fetch_add(1, Ordering::SeqCst);
        }
        self.created.fetch_add(1, Ordering::SeqCst);
        let login = match (mailbox, number) {
            (Some(mailbox), _) => mailbox.email.clone(),
            (None, Some(number)) => number.to_string(),
            (None, None) => String::new(),
        };
        let mut json = String::from("{");
        json += &format!("\"email\":\"{}\",", escape(&login));
        json += &format!("\"password\":\"{}\",", escape(&identity.password));
        match mailbox {
            Some(mailbox) => {
                json += &format!("\"mailPassword\":\"{}\",", escape(&mailbox.password));
                json += "\"mailProvider\":\"grabmail.io\",";
            }
            None => {
                json += "\"mailPassword\":\"\",";
                json += "\"mailProvider\":\"phone\",";
                if let Some(number) = number {
                    json += &format!("\"number\":\"{}\",", escape(number));
                }
            }
        }
        json += &format!("\"twofa\":\"{}\",", escape(&identity.twofa));
        json += &format!("\"uid\":\"{}\",", escape(uid));
        json += &format!("\"status\":\"{}\",", escape(status));
        json += &format!("\"cookies\":\"{}\",", escape(cookies));
        json += &format!("\"name\":\"{}\",", escape(&format!("{} {}", identity.first, identity.last)));
        json += &format!("\"dob\":\"{}\",", dob_string(identity));
        json += &format!("\"sex\":\"{}\",", escape(&identity.gender));
        json += &format!("\"lane\":{},", lane);
        json += &format!(
            "\"ts\":{}",
            SystemTime::now()
                .duration_since(UNIX_EPOCH)
                .map(|d| d.as_secs())
                .unwrap_or(0)
        );
        json += "}";
        self.host.account(&json);
        self.host.log(
            lane,
            &format!("account {} · {} · uid {}", status, login, uid),
        );
        self.host.stage(lane, status);
        if let Some(number) = number {
            self.record_number(lane, number, uid, &identity.password, status);
        }
    }

    fn record_number(&self, lane: i32, number: &str, uid: &str, password: &str, status: &str) {
        let result = self
            .number_pool
            .lock()
            .unwrap()
            .record(number, uid, password, status);
        if let Err(error) = result {
            self.host
                .log(lane, &format!("number state write failed · {}", error));
        }
    }

    fn worker_loop(&self) {
        while self.running.load(Ordering::SeqCst) {
            if self.created.load(Ordering::SeqCst) >= self.target.load(Ordering::SeqCst) {
                break;
            }
            if self.attempts.load(Ordering::SeqCst) >= self.target.load(Ordering::SeqCst) * 10 + 10 {
                break;
            }

            let mut identity = make_identity();
            let fixed = self.fixed_password.lock().unwrap().clone();
            if !fixed.is_empty() {
                identity.password = fixed;
            }
            self.attempts.fetch_add(1, Ordering::SeqCst);
            let lane = self.lane_seq.fetch_add(1, Ordering::SeqCst) + 1;
            self.register_lane(lane);

            self.host.log(
                lane,
                &format!(
                    "identity {} {} · {} · {}",
                    identity.first,
                    identity.last,
                    dob_string(&identity),
                    identity.gender
                ),
            );

            let phone_mode = self.phone_mode.load(Ordering::SeqCst);
            let mut allocated_number: Option<AllocatedNumber> = None;
            if phone_mode {
                let next = self.number_pool.lock().unwrap().allocate();
                let Some(allocated) = next else {
                    self.fail_lane(lane, "number pool exhausted");
                    self.unregister_lane(lane);
                    break;
                };
                if allocated.retry {
                    self.host.log(
                        lane,
                        &format!("number {} · retry pending from state", allocated.number),
                    );
                } else if allocated.iso.is_empty() {
                    self.host.log(
                        lane,
                        &format!("number {} · custom list", allocated.number),
                    );
                } else {
                    self.host.log(
                        lane,
                        &format!(
                            "number {} · {} ({})",
                            allocated.number, allocated.country, allocated.iso
                        ),
                    );
                }
                allocated_number = Some(allocated);
            } else {
                self.host.stage(lane, "mailbox");
            }

            let mut mailbox: Option<Mailbox> = None;
            let mut event: Option<LaneEvent> = None;
            let mut mail_gave_up = false;
            let mut phone_confirm = false;
            for spawn_try in 1..=3 {
                if !self.running.load(Ordering::SeqCst) {
                    break;
                }
                if spawn_try > 1 {
                    if let Some(state) = self.lane_state(lane) {
                        state.queue.lock().unwrap().clear();
                    }
                    self.host
                        .log(lane, &format!("fresh webview · try {}", spawn_try));
                }

                let identifier = if let Some(allocated) = allocated_number.as_ref() {
                    // Phone signup uses the generated number in the email/mobile
                    // identifier field; no inbox is created.
                    allocated.number.clone()
                } else {
                    // Fresh inbox per try: a rejected signup is usually the email
                    // domain, so reusing the same inbox repeats the rejection.
                    let mut created = None;
                    for mail_try in 0..5 {
                        if !self.running.load(Ordering::SeqCst) {
                            break;
                        }
                        created = create_mailbox(self.host.as_ref(), &self.running);
                        if created.is_some() {
                            break;
                        }
                        self.host.log(lane, "mailbox busy · retrying");
                        sleep_interruptible(
                            700 + mail_try * 500 + crate::rng::below(400) as u64,
                            &self.running,
                        );
                    }
                    let Some(fresh) = created else {
                        self.fail_lane(lane, "mailbox create failed");
                        mail_gave_up = true;
                        break;
                    };
                    self.host.log(
                        lane,
                        &format!("inbox {} · grabmail.io ready", fresh.email),
                    );
                    let email = fresh.email.clone();
                    mailbox = Some(fresh);
                    email
                };

                self.host.stage(lane, if spawn_try == 1 { "opening" } else { "reopening" });
                self.host.spawn_lane(lane, &identity, &identifier);
                event = self.wait_event(lane, &[EV_CONFIRM, EV_LANDED], 210_000);
                if event.as_ref().map(|e| e.kind == EV_FAILED).unwrap_or(false) {
                    event = None;
                }
                if phone_mode
                    && event
                        .as_ref()
                        .map(|e| e.kind == EV_CONFIRM)
                        .unwrap_or(false)
                {
                    // Phone numbers cannot receive an OTP. Reaching the confirmation
                    // page therefore means the signup landed; handle it below with
                    // the uid/cookies Java captured on that page.
                    phone_confirm = true;
                    break;
                }
                if event.is_some() {
                    break;
                }
                if event.is_none() && self.running.load(Ordering::SeqCst) {
                    self.host.stop_lane(lane);
                    sleep_interruptible(500, &self.running);
                }
            }
            if mail_gave_up {
                self.unregister_lane(lane);
                continue;
            }
            if phone_confirm {
                // In phone mode, reaching the confirmation page means the session
                // landed (phone numbers cannot receive OTP). Record the account
                // with the uid/cookies received from Java and skip retry.
                if let Some(event) = event.as_ref() {
                    let mut parts = event.data.splitn(2, '|');
                    let uid = parts.next().unwrap_or("").to_string();
                    let cookies = parts.next().unwrap_or("").to_string();
                    if !uid.is_empty() {
                        if let Some(allocated) = allocated_number.as_ref() {
                            self.record_account(
                                lane,
                                &identity,
                                None,
                                Some(&allocated.number),
                                &uid,
                                "created",
                                &cookies,
                            );
                        }
                    }
                }
                // Phone numbers land on confirmation page without OTP — account is
                // created, lane completes successfully. Do not fail/retry.
                self.host.stop_lane(lane);
                self.unregister_lane(lane);
                sleep_interruptible(350, &self.running);
                continue;
            }
            let Some(event) = event else {
                if self.running.load(Ordering::SeqCst) {
                    self.fail_lane(lane, "lane timed out");
                }
                if let Some(allocated) = allocated_number.as_ref() {
                    self.record_number(
                        lane,
                        &allocated.number,
                        "",
                        &identity.password,
                        "failed",
                    );
                }
                self.host.stop_lane(lane);
                self.unregister_lane(lane);
                continue;
            };

            if let Some(allocated) = allocated_number.as_ref() {
                let mut parts = event.data.splitn(2, '|');
                let uid = parts.next().unwrap_or("").to_string();
                let cookies = parts.next().unwrap_or("").to_string();
                if uid.is_empty() {
                    self.record_number(
                        lane,
                        &allocated.number,
                        "",
                        &identity.password,
                        "failed",
                    );
                    self.fail_lane(lane, "no uid");
                } else {
                    self.record_account(
                        lane,
                        &identity,
                        None,
                        Some(&allocated.number),
                        &uid,
                        "created",
                        &cookies,
                    );
                }
                self.host.stop_lane(lane);
                self.unregister_lane(lane);
                sleep_interruptible(350, &self.running);
                continue;
            }

            let Some(mailbox) = mailbox else {
                self.fail_lane(lane, "mailbox lost");
                self.unregister_lane(lane);
                continue;
            };

            let (uid, cookies, status) = if event.kind == EV_LANDED {
                let mut parts = event.data.splitn(2, '|');
                (
                    parts.next().unwrap_or("").to_string(),
                    parts.next().unwrap_or("").to_string(),
                    "created".to_string(),
                )
            } else {
                self.host.stage(lane, "otp wait");
                self.host.log(lane, "confirmation page · polling mailbox");
                let code = poll_code(
                    self.host.as_ref(),
                    &mailbox,
                    self.otp_seconds.load(Ordering::SeqCst),
                    &self.running,
                    &self.seen_codes,
                );
                if code.is_empty() {
                    self.host.log(lane, "no otp · saving session as unconfirmed");
                    self.host.save_lane(lane);
                    if let Some(saved) = self.wait_event(lane, &[EV_CONFIRMED, EV_UNCONFIRMED], 20_000) {
                        if saved.kind != EV_CONFIRMED && saved.kind != EV_UNCONFIRMED {
                            self.host
                                .log(lane, &format!("save aborted · {}", saved.data));
                        } else {
                            let mut parts = saved.data.splitn(2, '|');
                            let saved_uid = parts.next().unwrap_or("").to_string();
                            let saved_cookies = parts.next().unwrap_or("").to_string();
                            if !saved_uid.is_empty() {
                                self.record_account(
                                    lane,
                                    &identity,
                                    Some(&mailbox),
                                    None,
                                    &saved_uid,
                                    "unconfirmed",
                                    &saved_cookies,
                                );
                            }
                        }
                    }
                    self.host.stop_lane(lane);
                    self.unregister_lane(lane);
                    continue;
                }
                self.host.log(lane, &format!("otp {} · submitting", code));
                self.host.stage(lane, "code entered");
                self.host.enter_code(lane, &code);

                let Some(confirm) =
                    self.wait_event(lane, &[EV_CONFIRMED, EV_UNCONFIRMED], 130_000)
                else {
                    if self.running.load(Ordering::SeqCst) {
                        self.fail_lane(lane, "confirmation timed out");
                    }
                    self.host.stop_lane(lane);
                    self.unregister_lane(lane);
                    continue;
                };
                let mut parts = confirm.data.splitn(2, '|');
                (
                    parts.next().unwrap_or("").to_string(),
                    parts.next().unwrap_or("").to_string(),
                    if confirm.kind == EV_CONFIRMED {
                        "confirmed".to_string()
                    } else {
                        "unconfirmed".to_string()
                    },
                )
            };

            self.record_account(
                lane,
                &identity,
                Some(&mailbox),
                None,
                &uid,
                &status,
                &cookies,
            );
            self.host.stop_lane(lane);
            self.unregister_lane(lane);
            sleep_interruptible(350, &self.running);
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::identity::Identity;
    use std::sync::Mutex as StdMutex;

    struct Recorded {
        logs: StdMutex<Vec<(i32, String)>>,
        stages: StdMutex<Vec<(i32, String)>>,
        spawned: StdMutex<Vec<(i32, String)>>,
        accounts: StdMutex<Vec<String>>,
        finished: AtomicI32,
    }

    impl Default for Recorded {
        fn default() -> Self {
            Recorded {
                logs: StdMutex::new(Vec::new()),
                stages: StdMutex::new(Vec::new()),
                spawned: StdMutex::new(Vec::new()),
                accounts: StdMutex::new(Vec::new()),
                finished: AtomicI32::new(0),
            }
        }
    }

    impl Host for Recorded {
        fn http(&self, _method: &str, _url: &str, _body: &str, _bearer: &str) -> String {
            "0\n".to_string()
        }
        fn log(&self, lane: i32, message: &str) {
            self.logs.lock().unwrap().push((lane, message.to_string()));
        }
        fn stage(&self, lane: i32, stage: &str) {
            self.stages.lock().unwrap().push((lane, stage.to_string()));
        }
        fn spawn_lane(&self, lane: i32, _identity: &Identity, email: &str) {
            self.spawned.lock().unwrap().push((lane, email.to_string()));
        }
        fn stop_lane(&self, _lane: i32) {}
        fn enter_code(&self, _lane: i32, _code: &str) {}
        fn account(&self, json: &str) {
            self.accounts.lock().unwrap().push(json.to_string());
        }
        fn finished(&self) {
            self.finished.fetch_add(1, Ordering::SeqCst);
        }
        fn save_lane(&self, _lane: i32) {}
    }

    #[test]
    fn stats_reports_idle_engine() {
        let host = Arc::new(Recorded::default());
        let engine = Engine::new(host);
        let stats = engine.stats();
        assert!(stats.contains("\"running\":0"));
        assert!(stats.contains("\"active\":0"));
    }

    #[test]
    fn lane_events_are_queued_and_consumed_in_order() {
        let host = Arc::new(Recorded::default());
        let engine = Engine::new(host);
        engine.register_lane(7);
        engine.lane_event(7, EV_FORM_READY, "");
        engine.lane_event(7, EV_LANDED, "uid|ck");
        engine.running.store(true, Ordering::SeqCst);
        let first = engine.wait_event(7, &[EV_FORM_READY, EV_LANDED], 100).unwrap();
        assert_eq!(first.kind, EV_FORM_READY);
        let second = engine.wait_event(7, &[EV_FORM_READY, EV_LANDED], 100).unwrap();
        assert_eq!(second.data, "uid|ck");
        engine.unregister_lane(7);
    }

    #[test]
    fn failed_event_wakes_a_wait() {
        let host = Arc::new(Recorded::default());
        let engine = Engine::new(host);
        engine.register_lane(3);
        engine.running.store(true, Ordering::SeqCst);
        engine.lane_event(3, EV_FAILED, "renderer crashed");
        let event = engine.wait_event(3, &[EV_CONFIRM], 100).unwrap();
        assert_eq!(event.kind, EV_FAILED);
    }

    #[test]
    fn start_rejects_overlap() {
        let host = Arc::new(Recorded::default());
        let engine = Engine::new(host);
        engine.active_workers.store(1, Ordering::SeqCst);
        assert_eq!(engine.start(1, 1, 240, ""), -1);
    }

    struct PhoneHost {
        path: String,
        list_path: String,
        confirm: bool,
        spawned: StdMutex<Vec<String>>,
        accounts: StdMutex<Vec<String>>,
        logs: StdMutex<Vec<String>>,
        finished: AtomicI32,
        engine: StdMutex<std::sync::Weak<Engine>>,
    }

    impl PhoneHost {
        fn new(path: String) -> Arc<Self> {
            Arc::new(PhoneHost {
                path,
                list_path: String::new(),
                confirm: false,
                spawned: StdMutex::new(Vec::new()),
                accounts: StdMutex::new(Vec::new()),
                logs: StdMutex::new(Vec::new()),
                finished: AtomicI32::new(0),
                engine: StdMutex::new(std::sync::Weak::new()),
            })
        }

        fn with_list(path: String, list_path: String, confirm: bool) -> Arc<Self> {
            Arc::new(PhoneHost {
                path,
                list_path,
                confirm,
                spawned: StdMutex::new(Vec::new()),
                accounts: StdMutex::new(Vec::new()),
                logs: StdMutex::new(Vec::new()),
                finished: AtomicI32::new(0),
                engine: StdMutex::new(std::sync::Weak::new()),
            })
        }
    }

    impl Host for PhoneHost {
        fn http(&self, _method: &str, _url: &str, _body: &str, _bearer: &str) -> String {
            "0\n".to_string()
        }
        fn log(&self, _lane: i32, message: &str) {
            self.logs.lock().unwrap().push(message.to_string());
        }
        fn stage(&self, _lane: i32, _stage: &str) {}
        fn spawn_lane(&self, lane: i32, _identity: &Identity, email: &str) {
            self.spawned.lock().unwrap().push(email.to_string());
            let weak = self.engine.lock().unwrap().clone();
            if let Some(engine) = weak.upgrade() {
                if self.confirm {
                    engine.lane_event(lane, EV_CONFIRM, "888002|c_user=888002");
                } else {
                    engine.lane_event(lane, EV_LANDED, "777001|c_user=777001");
                }
            }
        }
        fn stop_lane(&self, _lane: i32) {}
        fn enter_code(&self, _lane: i32, _code: &str) {}
        fn account(&self, json: &str) {
            self.accounts.lock().unwrap().push(json.to_string());
        }
        fn finished(&self) {
            self.finished.fetch_add(1, Ordering::SeqCst);
        }
        fn save_lane(&self, _lane: i32) {}
        fn phone_mode(&self) -> bool {
            true
        }
        fn number_state_path(&self) -> String {
            self.path.clone()
        }
        fn number_list_path(&self) -> String {
            self.list_path.clone()
        }
    }

    fn wait_finished(host: &PhoneHost) {
        for _ in 0..250 {
            if host.finished.load(Ordering::SeqCst) > 0 {
                return;
            }
            std::thread::sleep(Duration::from_millis(20));
        }
        panic!("engine did not finish");
    }

    #[test]
    fn phone_mode_lands_number_and_skips_it_on_rerun() {
        let path = std::env::temp_dir().join(format!(
            "liteforge_engine_phone_{}.jsonl",
            std::process::id()
        ));
        let _ = std::fs::remove_file(&path);
        let path_text = path.to_string_lossy().into_owned();

        let host = PhoneHost::new(path_text.clone());
        let engine = Engine::new(host.clone());
        *host.engine.lock().unwrap() = Arc::downgrade(&engine);
        assert_eq!(engine.start(1, 1, 240, ""), 0);
        wait_finished(&host);

        let spawned = host.spawned.lock().unwrap().clone();
        assert_eq!(spawned.len(), 1);
        let number = spawned[0].clone();
        assert!(number.starts_with('+'), "expected E.164 number, got {number}");
        assert!(number[1..].chars().all(|c| c.is_ascii_digit()));
        let accounts = host.accounts.lock().unwrap().clone();
        assert_eq!(accounts.len(), 1);
        assert!(accounts[0].contains(&format!("\"number\":\"{}\"", number)));
        assert!(accounts[0].contains(&format!("\"email\":\"{}\"", number)));
        assert!(accounts[0].contains("\"mailProvider\":\"phone\""));
        assert!(accounts[0].contains("\"uid\":\"777001\""));
        let state = std::fs::read_to_string(&path).unwrap();
        assert!(state.contains(&format!("\"number\":\"{}\"", number)));
        assert!(state.contains("\"uid\":\"777001\""));
        assert!(host
            .logs
            .lock()
            .unwrap()
            .iter()
            .any(|line| line.contains("number pool · 245 world formats")));

        // A second run must skip the landed number and generate a fresh one.
        let host2 = PhoneHost::new(path_text.clone());
        let engine2 = Engine::new(host2.clone());
        *host2.engine.lock().unwrap() = Arc::downgrade(&engine2);
        assert_eq!(engine2.start(1, 1, 240, ""), 0);
        wait_finished(&host2);
        let spawned2 = host2.spawned.lock().unwrap().clone();
        assert_eq!(spawned2.len(), 1);
        assert_ne!(spawned2[0], number);
        assert!(spawned2[0].starts_with('+'));
        let state2 = std::fs::read_to_string(&path).unwrap();
        assert_eq!(state2.lines().count(), 2);
        let _ = std::fs::remove_file(&path);
    }

    #[test]
    fn phone_mode_confirmation_page_lands_account_with_uid_and_cookies() {
        let path = std::env::temp_dir().join(format!(
            "liteforge_engine_phone_confirm_{}.jsonl",
            std::process::id()
        ));
        let _ = std::fs::remove_file(&path);
        let path_text = path.to_string_lossy().into_owned();

        let host = PhoneHost::with_list(path_text.clone(), String::new(), true);
        let engine = Engine::new(host.clone());
        *host.engine.lock().unwrap() = Arc::downgrade(&engine);
        assert_eq!(engine.start(1, 1, 240, ""), 0);
        wait_finished(&host);

        let accounts = host.accounts.lock().unwrap().clone();
        assert_eq!(accounts.len(), 1);
        assert!(accounts[0].contains("\"status\":\"created\""));
        assert!(accounts[0].contains("\"uid\":\"888002\""));
        assert!(accounts[0].contains("\"cookies\":\"c_user=888002\""));
        assert!(accounts[0].contains("\"mailProvider\":\"phone\""));
        let state = std::fs::read_to_string(&path).unwrap();
        assert!(state.contains("\"uid\":\"888002\""));
        let logs = host.logs.lock().unwrap().clone();
        assert!(!logs.iter().any(|line| line.contains("failed")));
        let _ = std::fs::remove_file(&path);
    }

    #[test]
    fn phone_mode_uses_custom_list_and_exhausts_it() {
        let path = std::env::temp_dir().join(format!(
            "liteforge_engine_phone_list_state_{}.jsonl",
            std::process::id()
        ));
        let list = std::env::temp_dir().join(format!(
            "liteforge_engine_phone_list_{}.txt",
            std::process::id()
        ));
        let _ = std::fs::remove_file(&path);
        std::fs::write(&list, "+447408702760\n+447408212306\n").unwrap();
        let path_text = path.to_string_lossy().into_owned();
        let list_text = list.to_string_lossy().into_owned();

        let host = PhoneHost::with_list(path_text.clone(), list_text, false);
        let engine = Engine::new(host.clone());
        *host.engine.lock().unwrap() = Arc::downgrade(&engine);
        assert_eq!(engine.start(1, 2, 240, ""), 0);
        wait_finished(&host);

        let spawned = host.spawned.lock().unwrap().clone();
        assert_eq!(spawned, vec!["+447408702760", "+447408212306"]);
        let logs = host.logs.lock().unwrap().clone();
        assert!(logs
            .iter()
            .any(|line| line.contains("number pool · custom list 2 numbers")));
        let accounts = host.accounts.lock().unwrap().clone();
        assert_eq!(accounts.len(), 2);
        let _ = std::fs::remove_file(&path);
        let _ = std::fs::remove_file(&list);
    }
}
