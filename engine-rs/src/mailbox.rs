//! Disposable mailboxes and OTP polling across several providers.
//!
//! mail.tm is preferred but regularly runs out of public domains, so creation
//! falls through a rotating provider list instead of stalling on one host:
//! mail.tm, temp-mail.io, maildrop.cc, guerrillamail, mail.gw.

use std::collections::HashSet;
use std::sync::atomic::{AtomicBool, AtomicUsize, Ordering};
use std::sync::{Condvar, Mutex};
use std::time::{Duration, SystemTime, UNIX_EPOCH};

use crate::host::Host;
use crate::json::{numeric_values, string_field, string_values, value};
use crate::rng::{below, login, password};
use crate::text::{
    code_from_text, extract_code, extract_code_loose, html_to_text, mime_body, message_ids,
};

#[derive(Clone, Copy, PartialEq, Eq, Debug)]
pub enum Provider {
    MailTm,
    TempMailIo,
    TempMailOrg,
    Maildrop,
    Guerrilla,
    TempMailPlus,
    InboxKitten,
    MailGw,
}

impl Provider {
    pub const ALL: [Provider; 8] = [
        Provider::MailTm,
        Provider::TempMailIo,
        Provider::TempMailOrg,
        Provider::Maildrop,
        Provider::Guerrilla,
        Provider::TempMailPlus,
        Provider::InboxKitten,
        Provider::MailGw,
    ];

    pub fn name(self) -> &'static str {
        match self {
            Provider::MailTm => "mail.tm",
            Provider::TempMailIo => "temp-mail.io",
            Provider::TempMailOrg => "temp-mail.org",
            Provider::Maildrop => "maildrop.cc",
            Provider::Guerrilla => "guerrillamail",
            Provider::TempMailPlus => "tempmail.plus",
            Provider::InboxKitten => "inboxkitten",
            Provider::MailGw => "mail.gw",
        }
    }
}

pub struct Mailbox {
    pub email: String,
    pub password: String,
    pub token: String,
    pub session: String,
    pub provider: Provider,
    pub checked: HashSet<String>,
}

impl Mailbox {
    fn new(provider: Provider) -> Self {
        Mailbox {
            email: String::new(),
            password: String::new(),
            token: String::new(),
            session: String::new(),
            provider,
            checked: HashSet::new(),
        }
    }

    fn set_provider(&mut self, provider: Provider) {
        self.provider = provider;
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

/// One blocking HTTP call through the host, split into (status, body).
/// The response is bound locally so the returned body can outlive the borrow.
fn http_call(host: &dyn Host, method: &str, url: &str, body: &str, bearer: &str) -> (i32, String) {
    let response = host.http(method, url, body, bearer);
    let (status, text) = crate::host::split_response(&response);
    (status, text.to_string())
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

static ZEON_COOLDOWN: Mutex<[u64; 2]> = Mutex::new([0, 0]);
static PROVIDER_SEQ: AtomicUsize = AtomicUsize::new(0);

fn in_cooldown(index: usize) -> bool {
    let cooldowns = ZEON_COOLDOWN.lock().unwrap();
    now_ms() < cooldowns[index]
}

fn cooldown_for(index: usize, millis: u64) {
    let mut cooldowns = ZEON_COOLDOWN.lock().unwrap();
    cooldowns[index] = now_ms() + millis;
}

/// mail.tm / mail.gw share the Zeon API. A host with no public domains (the
/// domains get purged) or one that rate-limits us is skipped for a while.
fn create_zeon(
    host: &dyn Host,
    provider: Provider,
    hostname: &str,
    cooldown: usize,
    running: &AtomicBool,
) -> Option<Mailbox> {
    if in_cooldown(cooldown) {
        return None;
    }
    let base = format!("https://{}", hostname);
    let (status, body) = http_call(host, "GET", &format!("{}/domains", base), "", "");
    if status != 200 {
        host.log(0, &format!("{} domains -> {} (cooling)", hostname, status));
        cooldown_for(cooldown, if status == 429 { 60_000 } else { 20_000 });
        return None;
    }
    let domains = domains_from(&body);
    if domains.is_empty() {
        host.log(0, &format!("{} no public domains (cooling)", hostname));
        cooldown_for(cooldown, 120_000);
        return None;
    }
    for i in 0..domains.len().min(3) {
        let domain = &domains[(i + below(1000) as usize) % domains.len()];
        let mut mailbox = Mailbox::new(provider);
        mailbox.email = format!("{}@{}", login(12), domain);
        mailbox.password = password(16);
        let payload = format!(
            "{{\"address\":\"{}\",\"password\":\"{}\"}}",
            mailbox.email, mailbox.password
        );
        let (code, _) = http_call(host, "POST", &format!("{}/accounts", base), &payload, "");
        if code == 429 {
            host.log(0, &format!("{} account -> 429 (cooling)", hostname));
            cooldown_for(cooldown, 90_000);
            return None;
        }
        if code != 200 && code != 201 {
            host.log(0, &format!("{} account -> {}", hostname, code));
            sleep_interruptible(300 + below(250) as u64, running);
            continue;
        }
        let (token_code, token_body) =
            http_call(host, "POST", &format!("{}/token", base), &payload, "");
        if token_code == 429 {
            host.log(0, &format!("{} token -> 429 (cooling)", hostname));
            cooldown_for(cooldown, 90_000);
            return None;
        }
        if token_code != 200 {
            host.log(0, &format!("{} token -> {}", hostname, token_code));
            continue;
        }
        mailbox.token = value(&token_body, "token");
        if !mailbox.token.is_empty() {
            return Some(mailbox);
        }
    }
    None
}

fn create_temp_mail_io(host: &dyn Host) -> Option<Mailbox> {
    let (code, body) = http_call(
        host,
        "POST",
        "https://api.internal.temp-mail.io/api/v3/email/new",
        "{\"min_name_length\":10,\"max_name_length\":10}",
        "",
    );
    if code != 200 && code != 201 {
        host.log(0, &format!("temp-mail.io create -> {}", code));
        return None;
    }
    let mut mailbox = Mailbox::new(Provider::TempMailIo);
    mailbox.email = value(&body, "email");
    mailbox.token = value(&body, "token");
    mailbox.password = password(16);
    if mailbox.email.is_empty() {
        return None;
    }
    Some(mailbox)
}

// web2.temp-mail.org hands out an anonymous inbox plus a JWT; Cloudflare lets
// the app's Chrome user agent through, so no extra headers are needed.
fn create_temp_mail_org(host: &dyn Host) -> Option<Mailbox> {
    let (code, body) = http_call(host, "POST", "https://web2.temp-mail.org/mailbox", "", "");
    if code != 200 && code != 201 {
        host.log(0, &format!("temp-mail.org create -> {}", code));
        return None;
    }
    let mut mailbox = Mailbox::new(Provider::TempMailOrg);
    mailbox.email = value(&body, "mailbox");
    mailbox.token = value(&body, "token");
    mailbox.password = password(16);
    if mailbox.email.is_empty() || mailbox.token.is_empty() {
        return None;
    }
    Some(mailbox)
}

fn create_maildrop(host: &dyn Host) -> Option<Mailbox> {
    let mut mailbox = Mailbox::new(Provider::Maildrop);
    mailbox.email = format!("{}@maildrop.cc", login(12));
    mailbox.password = password(16);
    // One probe request keeps a dead service from burning a whole lane.
    let alias = mailbox.email.split('@').next().unwrap_or("");
    let query = format!(
        "{{\"query\":\"query {{ inbox(mailbox:\\\"{}\\\") {{ id }} }}\"}}",
        alias
    );
    let (status, _) = http_call(host, "POST", "https://api.maildrop.cc/graphql", &query, "");
    if status != 200 {
        host.log(0, &format!("maildrop.cc probe -> {}", status));
        return None;
    }
    Some(mailbox)
}

fn create_guerrilla(host: &dyn Host) -> Option<Mailbox> {
    let (status, body) = http_call(
        host,
        "GET",
        "https://api.guerrillamail.com/ajax.php?f=get_email_address&lang=en&site=guerrillamail.com",
        "",
        "",
    );
    if status != 200 {
        host.log(0, &format!("guerrillamail create -> {}", status));
        return None;
    }
    let mut mailbox = Mailbox::new(Provider::Guerrilla);
    mailbox.email = value(&body, "email_addr");
    mailbox.session = value(&body, "sid_token");
    mailbox.password = password(16);
    if mailbox.email.is_empty() || mailbox.session.is_empty() {
        return None;
    }
    Some(mailbox)
}

// tempmail.plus: any address works, guarded by a PIN that reads also need.
fn create_temp_mail_plus(host: &dyn Host) -> Option<Mailbox> {
    let mut mailbox = Mailbox::new(Provider::TempMailPlus);
    mailbox.email = format!("{}@rover.info", login(12));
    mailbox.session = (1000 + below(9000)).to_string();
    mailbox.password = password(16);
    let probe = format!(
        "https://tempmail.plus/api/mails?email={}&epin={}",
        mailbox.email, mailbox.session
    );
    let (status, _) = http_call(host, "GET", &probe, "", "");
    if status != 200 {
        host.log(0, &format!("tempmail.plus probe -> {}", status));
        return None;
    }
    Some(mailbox)
}

// inboxkitten: a catch-all worker, no creation call at all.
fn create_inboxkitten(host: &dyn Host) -> Option<Mailbox> {
    let mut mailbox = Mailbox::new(Provider::InboxKitten);
    mailbox.email = format!("{}@inboxkitten.com", login(12));
    mailbox.password = password(16);
    let recipient = mailbox.email.split('@').next().unwrap_or("");
    let probe = format!(
        "https://inboxkitten.com/api/v1/mail/list?recipient={}",
        recipient
    );
    let (status, _) = http_call(host, "GET", &probe, "", "");
    if status != 200 {
        host.log(0, &format!("inboxkitten probe -> {}", status));
        return None;
    }
    Some(mailbox)
}

fn domains_from(body: &str) -> Vec<String> {
    let mut out = Vec::new();
    let mut pos = 0;
    while let Some(found) = body[pos..].find("\"domain\":\"") {
        let start = pos + found + 10;
        let Some(end) = body[start..].find('"') else {
            break;
        };
        let domain = &body[start..start + end];
        // Only this domain's own object: a look-ahead window leaks the next
        // entry's flags into the decision.
        let object_start = body[..start].rfind('{').unwrap_or(0);
        let object_end = body[start..]
            .find('}')
            .map(|offset| start + offset)
            .unwrap_or(body.len());
        let context = body[object_start..object_end].to_lowercase();
        if !domain.is_empty()
            && !context.contains("\"isprivate\":true")
            && !context.contains("\"isactive\":false")
        {
            out.push(domain.to_string());
        }
        pos = start;
    }
    out
}

pub fn create_mailbox(host: &dyn Host, running: &AtomicBool) -> Option<Mailbox> {
    let _slot = MailSlot::acquire(running)?;
    let start = PROVIDER_SEQ.fetch_add(1, Ordering::Relaxed);
    for round in 0..3u64 {
        if !running.load(Ordering::SeqCst) {
            return None;
        }
        for i in 0..Provider::ALL.len() {
            if !running.load(Ordering::SeqCst) {
                return None;
            }
            let provider = Provider::ALL[(start + i) % Provider::ALL.len()];
            let mailbox = match provider {
                Provider::MailTm => create_zeon(host, provider, "api.mail.tm", 0, running),
                Provider::MailGw => create_zeon(host, provider, "api.mail.gw", 1, running),
                Provider::TempMailIo => create_temp_mail_io(host),
                Provider::TempMailOrg => create_temp_mail_org(host),
                Provider::Maildrop => create_maildrop(host),
                Provider::Guerrilla => create_guerrilla(host),
                Provider::TempMailPlus => create_temp_mail_plus(host),
                Provider::InboxKitten => create_inboxkitten(host),
            };
            if let Some(mut mailbox) = mailbox {
                mailbox.set_provider(provider);
                host.log(
                    0,
                    &format!("mailbox {} via {}", mailbox.email, mailbox.provider.name()),
                );
                sleep_interruptible(150 + below(150) as u64, running);
                return Some(mailbox);
            }
        }
        sleep_interruptible(1200 + round * 700 + below(500) as u64, running);
    }
    None
}

fn fetch_zeon(host: &dyn Host, mailbox: &mut Mailbox, hostname: &str) -> String {
    let base = format!("https://{}", hostname);
    let (status, body) = http_call(host, "GET", &format!("{}/messages?page=1", base), "", &mailbox.token);
    if status != 200 {
        return String::new();
    }
    for id in message_ids(&body) {
        if mailbox.checked.contains(&id) {
            continue;
        }
        let (status, message) = http_call(
            host,
            "GET",
            &format!("{}/messages/{}", base, id),
            "",
            &mailbox.token,
        );
        if status != 200 {
            continue;
        }
        mailbox.checked.insert(id);
        let code = extract_code(&message);
        if !code.is_empty() {
            return code;
        }
    }
    String::new()
}

fn fetch_temp_mail_io(host: &dyn Host, mailbox: &Mailbox) -> String {
    let (status, body) = http_call(
        host,
        "GET",
        &format!(
            "https://api.internal.temp-mail.io/api/v3/email/{}/messages",
            mailbox.email
        ),
        "",
        "",
    );
    if status != 200 {
        return String::new();
    }
    extract_code_loose(&body)
}

fn fetch_temp_mail_org(host: &dyn Host, mailbox: &Mailbox) -> String {
    let (status, body) = http_call(
        host,
        "GET",
        "https://web2.temp-mail.org/messages",
        "",
        &mailbox.token,
    );
    if status != 200 {
        return String::new();
    }
    extract_code_loose(&body)
}

fn fetch_maildrop(host: &dyn Host, mailbox: &Mailbox) -> String {
    let alias = mailbox.email.split('@').next().unwrap_or("");
    let query = format!(
        "{{\"query\":\"query {{ inbox(mailbox:\\\"{}\\\") {{ id subject headerfrom data html }} }}\"}}",
        alias
    );
    let (status, body) = http_call(host, "POST", "https://api.maildrop.cc/graphql", &query, "");
    if status != 200 {
        return String::new();
    }
    let code = code_from_text(&string_field(&body, "subject"));
    if !code.is_empty() {
        return code;
    }
    for data in string_values(&body, "data", 8) {
        let code = code_from_text(&html_to_text(mime_body(&data)));
        if !code.is_empty() {
            return code;
        }
    }
    for html in string_values(&body, "html", 8) {
        let code = code_from_text(&html_to_text(&html));
        if !code.is_empty() {
            return code;
        }
    }
    String::new()
}

fn fetch_temp_mail_plus(host: &dyn Host, mailbox: &mut Mailbox) -> String {
    let inbox = format!(
        "https://tempmail.plus/api/mails?email={}&epin={}",
        mailbox.email, mailbox.session
    );
    let (status, body) = http_call(host, "GET", &inbox, "", "");
    if status != 200 {
        return String::new();
    }
    let code = code_from_text(&string_field(&body, "mail_subject"));
    if !code.is_empty() {
        return code;
    }
    for excerpt in string_values(&body, "mail_excerpt", 5) {
        let code = code_from_text(&excerpt);
        if !code.is_empty() {
            return code;
        }
    }
    for id in numeric_values(&body, "mail_id", 5) {
        let key = id.to_string();
        if mailbox.checked.contains(&key) {
            continue;
        }
        let (status, mail) = http_call(
            host,
            "GET",
            &format!(
                "https://tempmail.plus/api/mails/{}?email={}&epin={}",
                key, mailbox.email, mailbox.session
            ),
            "",
            "",
        );
        if status != 200 {
            continue;
        }
        mailbox.checked.insert(key);
        let code = extract_code_loose(&mail);
        if !code.is_empty() {
            return code;
        }
    }
    String::new()
}

fn fetch_inboxkitten(host: &dyn Host, mailbox: &Mailbox) -> String {
    let recipient = mailbox.email.split('@').next().unwrap_or("");
    let (status, body) = http_call(
        host,
        "GET",
        &format!(
            "https://inboxkitten.com/api/v1/mail/list?recipient={}",
            recipient
        ),
        "",
        "",
    );
    if status != 200 {
        return String::new();
    }
    extract_code_loose(&body)
}

fn fetch_guerrilla(host: &dyn Host, mailbox: &mut Mailbox) -> String {
    let (status, body) = http_call(
        host,
        "GET",
        &format!(
            "https://api.guerrillamail.com/ajax.php?f=check_email&seq=0&sid_token={}",
            mailbox.session
        ),
        "",
        "",
    );
    if status != 200 {
        return String::new();
    }
    let code = code_from_text(&string_field(&body, "mail_subject"));
    if !code.is_empty() {
        return code;
    }
    for id in numeric_values(&body, "mail_id", 6) {
        let key = id.to_string();
        if mailbox.checked.contains(&key) {
            continue;
        }
        let (status, mail_body) = http_call(
            host,
            "GET",
            &format!(
                "https://api.guerrillamail.com/ajax.php?f=fetch_email&email_id={}&sid_token={}",
                key, mailbox.session
            ),
            "",
            "",
        );
        if status != 200 {
            continue;
        }
        mailbox.checked.insert(key);
        let code = code_from_text(&format!(
            "{}\n{}",
            string_field(&mail_body, "mail_subject"),
            string_field(&mail_body, "mail_body")
        ));
        if !code.is_empty() {
            return code;
        }
    }
    String::new()
}

/// Polls the mailbox until a fresh code appears or the deadline passes.
pub fn poll_code(
    host: &dyn Host,
    mailbox: &mut Mailbox,
    timeout_seconds: i32,
    running: &AtomicBool,
    seen: &Mutex<HashSet<String>>,
) -> String {
    let deadline = now_ms() + (timeout_seconds.max(0) as u64) * 1000;
    let mut wait_ms = 250u64;
    while running.load(Ordering::SeqCst) && now_ms() < deadline {
        let code = match mailbox.provider {
            Provider::MailTm => fetch_zeon(host, mailbox, "api.mail.tm"),
            Provider::MailGw => fetch_zeon(host, mailbox, "api.mail.gw"),
            Provider::TempMailIo => fetch_temp_mail_io(host, mailbox),
            Provider::TempMailOrg => fetch_temp_mail_org(host, mailbox),
            Provider::Maildrop => fetch_maildrop(host, mailbox),
            Provider::Guerrilla => fetch_guerrilla(host, mailbox),
            Provider::TempMailPlus => fetch_temp_mail_plus(host, mailbox),
            Provider::InboxKitten => fetch_inboxkitten(host, mailbox),
        };
        if !code.is_empty() {
            let fresh = seen.lock().unwrap().insert(code.clone());
            if fresh {
                host.log(
                    0,
                    &format!("otp {} via {}", code, mailbox.provider.name()),
                );
                return code;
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
        calls: AtomicUsize,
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
                calls: AtomicUsize::new(0),
            }
        }

        fn next(&self) -> String {
            self.calls.fetch_add(1, Ordering::SeqCst);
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
    fn domains_skip_private_and_inactive() {
        let body = r#"{"hydra:member":[
            {"domain":"good.tld","isActive":true,"isPrivate":false},
            {"domain":"private.tld","isActive":true,"isPrivate":true},
            {"domain":"off.tld","isActive":false,"isPrivate":false}
        ]}"#;
        assert_eq!(domains_from(body), vec!["good.tld"]);
    }

    #[test]
    fn zeon_creation_uses_first_domain() {
        let host = FakeHost::new(vec![
            ("200", r#"{"hydra:member":[{"domain":"mail.test","isActive":true,"isPrivate":false}]}"#),
            ("201", "{}"),
            ("200", r#"{"token":"tok-123"}"#),
        ]);
        let mailbox =
            create_zeon(&host, Provider::MailTm, "api.mail.tm", 0, &AtomicBool::new(true))
                .unwrap();
        assert!(mailbox.email.ends_with("@mail.test"));
        assert_eq!(mailbox.token, "tok-123");
    }

    #[test]
    fn zeon_cooldown_after_empty_domains() {
        let host = FakeHost::new(vec![("200", r#"{"hydra:member":[]}"#)]);
        let running = AtomicBool::new(true);
        assert!(create_zeon(&host, Provider::MailTm, "api.mail.tm", 1, &running).is_none());
        let calls = host.calls.load(Ordering::SeqCst);
        assert!(create_zeon(&host, Provider::MailTm, "api.mail.tm", 1, &running).is_none());
        assert_eq!(host.calls.load(Ordering::SeqCst), calls, "cooldown must skip http");
        cooldown_for(1, 0);
    }

    #[test]
    fn temp_mail_io_parses_creation() {
        let host = FakeHost::new(vec![
            ("200", r#"{"email":"abc@temp.test","token":"secret"}"#),
        ]);
        let mailbox = create_temp_mail_io(&host).unwrap();
        assert_eq!(mailbox.email, "abc@temp.test");
        assert_eq!(mailbox.token, "secret");
    }

    #[test]
    fn temp_mail_org_parses_creation() {
        let host = FakeHost::new(vec![(
            "200",
            r#"{"token":"jwt","mailbox":"abc@konceptuel.com"}"#,
        )]);
        let mailbox = create_temp_mail_org(&host).unwrap();
        assert_eq!(mailbox.email, "abc@konceptuel.com");
        assert_eq!(mailbox.token, "jwt");
    }

    #[test]
    fn tempmail_plus_creation_probes_inbox() {
        let host = FakeHost::new(vec![("200", r#"{"result":true,"mail_list":[]}"#)]);
        let mailbox = create_temp_mail_plus(&host).unwrap();
        assert!(mailbox.email.ends_with("@rover.info"));
        assert_eq!(mailbox.session.len(), 4);
    }

    #[test]
    fn inboxkitten_creation_probes_list() {
        let host = FakeHost::new(vec![("200", "[]")]);
        let mailbox = create_inboxkitten(&host).unwrap();
        assert!(mailbox.email.ends_with("@inboxkitten.com"));
    }

    #[test]
    fn guerrilla_parses_creation() {
        let host = FakeHost::new(vec![
            ("200", r#"{"email_addr":"g@guerrilla.test","sid_token":"sid-1"}"#),
        ]);
        let mailbox = create_guerrilla(&host).unwrap();
        assert_eq!(mailbox.email, "g@guerrilla.test");
        assert_eq!(mailbox.session, "sid-1");
    }

    #[test]
    fn poll_reads_code_from_maildrop_payload() {
        let host = FakeHost::new(vec![(
            "200",
            r#"{"data":{"inbox":[{"id":"x","subject":"Confirm your account","headerfrom":"Facebook","data":"From: Facebook\n\nYour confirmation code is 246810","html":"<p>246810</p>"}]}}"#,
        )]);
        let mut mailbox = Mailbox::new(Provider::Maildrop);
        mailbox.email = "abc@maildrop.cc".into();
        let seen = Mutex::new(HashSet::new());
        let running = AtomicBool::new(true);
        let code = poll_code(&host, &mut mailbox, 2, &running, &seen);
        assert_eq!(code, "246810");
    }
}
