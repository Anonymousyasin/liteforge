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
        format!(
            "{{\"running\":{},\"active\":{},\"created\":{},\"confirmed\":{},\"failed\":{},\"attempts\":{},\"workers\":{},\"target\":{}}}",
            if self.running.load(Ordering::SeqCst) { 1 } else { 0 },
            self.active_workers.load(Ordering::SeqCst),
            self.created.load(Ordering::SeqCst),
            self.confirmed.load(Ordering::SeqCst),
            self.failed.load(Ordering::SeqCst),
            self.attempts.load(Ordering::SeqCst),
            self.workers.load(Ordering::SeqCst),
            self.target.load(Ordering::SeqCst)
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

    fn record_account(
        &self,
        lane: i32,
        identity: &crate::identity::Identity,
        mailbox: &Mailbox,
        uid: &str,
        status: &str,
        cookies: &str,
    ) {
        if status == "confirmed" {
            self.confirmed.fetch_add(1, Ordering::SeqCst);
        }
        self.created.fetch_add(1, Ordering::SeqCst);
        let mut json = String::from("{");
        json += &format!("\"email\":\"{}\",", escape(&mailbox.email));
        json += &format!("\"password\":\"{}\",", escape(&identity.password));
        json += &format!("\"mailPassword\":\"{}\",", escape(&mailbox.password));
        json += &format!("\"mailProvider\":\"{}\",", escape(mailbox.provider.name()));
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
            &format!("account {} · {} · uid {}", status, mailbox.email, uid),
        );
        self.host.stage(lane, status);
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

            self.host.stage(lane, "mailbox");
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

            let mut mailbox: Option<Mailbox> = None;
            let mut event: Option<LaneEvent> = None;
            let mut mail_gave_up = false;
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
                    &format!("inbox {} · {} ready", fresh.email, fresh.provider.name()),
                );
                let email = fresh.email.clone();
                mailbox = Some(fresh);

                self.host.stage(lane, if spawn_try == 1 { "opening" } else { "reopening" });
                self.host.spawn_lane(lane, &identity, &email);
                event = self.wait_event(lane, &[EV_CONFIRM, EV_LANDED], 210_000);
                if event.as_ref().map(|e| e.kind == EV_FAILED).unwrap_or(false) {
                    event = None;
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
            let Some(event) = event else {
                if self.running.load(Ordering::SeqCst) {
                    self.fail_lane(lane, "lane timed out");
                }
                self.host.stop_lane(lane);
                self.unregister_lane(lane);
                continue;
            };
            let Some(mut mailbox) = mailbox else {
                self.fail_lane(lane, "mailbox lost");
                self.unregister_lane(lane);
                continue;
            };

            let uid;
            let cookies;
            let status;

            if event.kind == EV_LANDED {
                let mut parts = event.data.splitn(2, '|');
                uid = parts.next().unwrap_or("").to_string();
                cookies = parts.next().unwrap_or("").to_string();
                status = "created";
            } else {
                self.host.stage(lane, "otp wait");
                self.host.log(lane, "confirmation page · polling mailbox");
                let code = poll_code(
                    self.host.as_ref(),
                    &mut mailbox,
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
                                    &mailbox,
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
                uid = parts.next().unwrap_or("").to_string();
                cookies = parts.next().unwrap_or("").to_string();
                status = if confirm.kind == EV_CONFIRMED {
                    "confirmed"
                } else {
                    "unconfirmed"
                };
            }

            if uid.is_empty() {
                self.fail_lane(lane, "no uid");
            } else {
                self.record_account(lane, &identity, &mailbox, &uid, status, &cookies);
            }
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
}
