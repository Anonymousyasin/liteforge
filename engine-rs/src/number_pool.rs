//! World-wide generated phone-number pool plus optional custom lists.
//!
//! By default every signup lane generates a format-valid mobile number from
//! libphonenumber metadata for a random territory (see `number_data.rs`). When a
//! custom list file is configured (one E.164 number per line), its numbers are
//! used instead of generating new ones. Attempts are tracked in a JSONL state
//! file (`number_pool.jsonl`): a record with a non-empty `uid` means the number
//! already landed an account and is skipped forever; records without a `uid`
//! are retried before fresh numbers are allocated.

use std::collections::{HashMap, HashSet, VecDeque};
use std::fs::{self, OpenOptions};
use std::io::Write;
use std::path::Path;
use std::time::{SystemTime, UNIX_EPOCH};

use crate::json::{escape, string_field};
use crate::number_data::{Country, COUNTRIES};
use crate::rng::{below, pick};

#[derive(Clone, Debug)]
pub struct AllocatedNumber {
    pub number: String,
    pub iso: &'static str,
    pub country: &'static str,
    /// True when this number came from a previous failed attempt in the state file.
    pub retry: bool,
}

/// Normalizes one line from a custom number list into E.164 (`+digits`).
/// Accepts plain lines (`+447408702760`, `447408702760`), human spacing
/// (`+44 7408 702760`, `+44-7408-702760`) and JSONL records with `number`.
pub fn parse_number_line(line: &str) -> Option<String> {
    let line = line
        .trim_start_matches('\u{feff}')
        .trim();
    if line.is_empty() || line.starts_with('#') {
        return None;
    }
    let raw = if line.starts_with('{') {
        let field = string_field(line, "number");
        if field.is_empty() {
            return None;
        }
        field
    } else {
        line.to_string()
    };
    let mut out = String::new();
    for (index, ch) in raw.trim().chars().enumerate() {
        if ch == '+' && index == 0 {
            out.push('+');
        } else if ch.is_ascii_digit() {
            out.push(ch);
        } else if ch.is_whitespace() || matches!(ch, '-' | '(' | ')' | '\'') {
            continue;
        } else if ch == ',' || ch == ';' || ch == '#' {
            break;
        } else {
            return None;
        }
    }
    let digits = out.trim_start_matches('+');
    if !(5..=15).contains(&digits.len()) || !digits.chars().all(|c| c.is_ascii_digit()) {
        return None;
    }
    Some(format!("+{}", digits))
}

fn load_custom_list(path: &str) -> Option<Vec<String>> {
    let content = fs::read_to_string(path).ok()?;
    let mut seen = HashSet::new();
    let mut numbers = Vec::new();
    for line in content.lines() {
        if let Some(number) = parse_number_line(line) {
            if seen.insert(number.clone()) {
                numbers.push(number);
            }
        }
    }
    if numbers.is_empty() {
        None
    } else {
        Some(numbers)
    }
}

/// Generates a national number (without country code) matching a libphonenumber
/// expression compressed to: digits, `.` (any digit), `[01-9]` classes and `(...)`
/// alternation. Expressions from the metadata contain no quantifiers after the
/// length-specific conversion, so matching one expression is a straight walk.
pub fn generate_national(pattern: &str) -> String {
    let mut out = String::new();
    generate_range(pattern, 0, pattern.len(), &mut out);
    out
}

fn generate_range(pattern: &str, begin: usize, end: usize, out: &mut String) {
    let bytes = pattern.as_bytes();
    let mut branches: Vec<(usize, usize)> = Vec::new();
    let mut depth = 0i32;
    let mut start = begin;
    for (i, byte) in bytes.iter().enumerate().take(end).skip(begin) {
        match *byte {
            b'(' => depth += 1,
            b')' => depth -= 1,
            b'|' if depth == 0 => {
                branches.push((start, i));
                start = i + 1;
            }
            _ => {}
        }
    }
    branches.push((start, end));
    let (branch_start, branch_end) = branches[below(branches.len() as u32) as usize];

    let mut i = branch_start;
    while i < branch_end {
        match bytes[i] {
            b'(' => {
                let mut nested = 1i32;
                let mut j = i + 1;
                while j < branch_end {
                    match bytes[j] {
                        b'(' => nested += 1,
                        b')' => {
                            nested -= 1;
                            if nested == 0 {
                                break;
                            }
                        }
                        _ => {}
                    }
                    j += 1;
                }
                generate_range(pattern, i + 1, j, out);
                i = j + 1;
            }
            b'.' => {
                out.push((b'0' + below(10) as u8) as char);
                i += 1;
            }
            b'[' => {
                let close = pattern[i..branch_end]
                    .find(']')
                    .map(|offset| i + offset)
                    .unwrap_or(branch_end);
                let mut choices: Vec<u8> = Vec::new();
                let mut k = i + 1;
                while k < close {
                    if k + 2 < close && bytes[k + 1] == b'-' {
                        for digit in bytes[k]..=bytes[k + 2] {
                            choices.push(digit);
                        }
                        k += 3;
                    } else {
                        choices.push(bytes[k]);
                        k += 1;
                    }
                }
                if !choices.is_empty() {
                    out.push(choices[below(choices.len() as u32) as usize] as char);
                }
                i = close + 1;
            }
            byte => {
                out.push(byte as char);
                i += 1;
            }
        }
    }
}

pub fn generate_for(country: &Country) -> String {
    format!("+{}{}", country.dial, generate_national(country.pattern))
}

fn now_secs() -> u64 {
    SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .map(|d| d.as_secs())
        .unwrap_or(0)
}

pub struct NumberPool {
    path: String,
    /// Optional custom list path that was loaded into `custom`.
    list_path: String,
    /// Numbers from the custom file in file order; when present allocation only
    /// uses this list instead of generating format-valid numbers.
    custom: Option<Vec<String>>,
    custom_index: usize,
    /// Latest known uid per number (empty string = allocated / failed, not landed).
    uids: HashMap<String, String>,
    /// Insertion order of loaded numbers, used for pending retries.
    order: Vec<String>,
    pending: VecDeque<String>,
    /// Numbers handed out during this run (never allocate the same one twice).
    allocated: HashSet<String>,
}

impl NumberPool {
    pub fn empty() -> Self {
        NumberPool {
            path: String::new(),
            list_path: String::new(),
            custom: None,
            custom_index: 0,
            uids: HashMap::new(),
            order: Vec::new(),
            pending: VecDeque::new(),
            allocated: HashSet::new(),
        }
    }

    pub fn load(path: &str) -> Self {
        NumberPool::load_with_list(path, "")
    }

    pub fn load_with_list(path: &str, list_path: &str) -> Self {
        let mut pool = NumberPool::empty();
        pool.path = path.to_string();
        let list_path = list_path.trim().trim_matches('"');
        pool.list_path = list_path.to_string();
        if !path.is_empty() {
            if let Ok(content) = fs::read_to_string(path) {
                let mut seen: HashSet<String> = HashSet::new();
                for line in content.lines() {
                    let line = line.trim();
                    if line.is_empty() {
                        continue;
                    }
                    let number = string_field(line, "number");
                    if number.is_empty() {
                        continue;
                    }
                    let uid = string_field(line, "uid");
                    if seen.insert(number.clone()) {
                        pool.order.push(number.clone());
                    }
                    // Later records for the same number replace earlier attempts.
                    pool.uids.insert(number, uid);
                }
            }
        }
        pool.custom = load_custom_list(list_path);
        if let Some(custom) = &pool.custom {
            // Retry failed custom numbers first, in file order.
            for number in custom {
                if pool
                    .uids
                    .get(number)
                    .map(|uid| uid.is_empty())
                    .unwrap_or(false)
                {
                    pool.pending.push_back(number.clone());
                }
            }
        } else {
            for number in &pool.order {
                if pool.uids.get(number).map(|uid| uid.is_empty()).unwrap_or(false) {
                    pool.pending.push_back(number.clone());
                }
            }
        }
        pool
    }

    /// Returns the next number to use: pending failures first, otherwise a fresh
    /// generated number not present anywhere in the state file.
    pub fn allocate(&mut self) -> Option<AllocatedNumber> {
        while let Some(number) = self.pending.pop_front() {
            if !self.uids.get(&number).map(|uid| uid.is_empty()).unwrap_or(false) {
                continue;
            }
            if !self.allocated.insert(number.clone()) {
                continue;
            }
            return Some(AllocatedNumber {
                number,
                iso: "",
                country: "",
                retry: true,
            });
        }

        if let Some(custom) = &self.custom {
            while self.custom_index < custom.len() {
                let number = custom[self.custom_index].clone();
                self.custom_index += 1;
                // Landed numbers are skipped forever; failed/attempted-in-state
                // numbers were already queued in `pending` above.
                if self.uids.contains_key(&number) || !self.allocated.insert(number.clone()) {
                    continue;
                }
                self.uids.insert(number.clone(), String::new());
                return Some(AllocatedNumber {
                    number,
                    iso: "",
                    country: "",
                    retry: false,
                });
            }
            return None;
        }

        for _ in 0..4096 {
            let country = pick(&COUNTRIES);
            let number = generate_for(country);
            if self.uids.contains_key(&number) || !self.allocated.insert(number.clone()) {
                continue;
            }
            self.uids.insert(number.clone(), String::new());
            return Some(AllocatedNumber {
                number,
                iso: country.iso,
                country: country.name,
                retry: false,
            });
        }
        None
    }

    /// Appends one attempt record to the JSONL state file and updates memory.
    /// `uid` empty means failure/pending; non-empty means landed and skipped on reruns.
    pub fn record(
        &mut self,
        number: &str,
        uid: &str,
        password: &str,
        status: &str,
    ) -> std::io::Result<()> {
        if number.is_empty() {
            return Ok(());
        }
        self.uids.insert(number.to_string(), uid.to_string());
        let line = format!(
            "{{\"number\":\"{}\",\"uid\":\"{}\",\"pass\":\"{}\",\"status\":\"{}\",\"ts\":{}}}\n",
            escape(number),
            escape(uid),
            escape(password),
            escape(status),
            now_secs()
        );
        if self.path.is_empty() {
            return Ok(());
        }
        if let Some(parent) = Path::new(&self.path).parent() {
            if !parent.as_os_str().is_empty() {
                fs::create_dir_all(parent)?;
            }
        }
        let mut file = OpenOptions::new()
            .create(true)
            .append(true)
            .open(&self.path)?;
        file.write_all(line.as_bytes())?;
        file.flush()?;
        Ok(())
    }

    pub fn done_count(&self) -> usize {
        match &self.custom {
            Some(custom) => custom.iter().filter(|n| self.is_landed(n)).count(),
            None => self.uids.values().filter(|uid| !uid.is_empty()).count(),
        }
    }

    pub fn pending_count(&self) -> usize {
        match &self.custom {
            Some(custom) => custom
                .iter()
                .filter(|n| self.uids.get(*n).map(|uid| uid.is_empty()).unwrap_or(false))
                .count(),
            None => self.uids.values().filter(|uid| uid.is_empty()).count(),
        }
    }

    pub fn is_landed(&self, number: &str) -> bool {
        self.uids
            .get(number)
            .map(|uid| !uid.is_empty())
            .unwrap_or(false)
    }

    pub fn path(&self) -> &str {
        &self.path
    }

    pub fn custom_active(&self) -> bool {
        self.custom.is_some()
    }

    pub fn custom_count(&self) -> usize {
        self.custom.as_ref().map(|list| list.len()).unwrap_or(0)
    }

    pub fn list_path(&self) -> &str {
        &self.list_path
    }

    pub fn country_count() -> usize {
        COUNTRIES.len()
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::json::numeric_values;
    use std::sync::atomic::{AtomicU64, Ordering};

    static TEMP_SEQ: AtomicU64 = AtomicU64::new(0);

    fn temp_state(name: &str) -> String {
        let seq = TEMP_SEQ.fetch_add(1, Ordering::SeqCst);
        let path = std::env::temp_dir().join(format!(
            "liteforge_number_pool_{}_{}_{}.jsonl",
            std::process::id(),
            seq,
            name
        ));
        let _ = fs::remove_file(&path);
        path.to_string_lossy().into_owned()
    }

    #[test]
    fn table_covers_world_countries() {
        assert_eq!(COUNTRIES.len(), 245);
        assert_eq!(NumberPool::country_count(), 245);
        let mut seen = HashSet::new();
        for country in &COUNTRIES {
            assert_eq!(country.iso.len(), 2, "bad iso {}", country.iso);
            assert!(seen.insert(country.iso), "duplicate iso {}", country.iso);
            assert!(!country.name.is_empty());
            assert!(!country.dial.is_empty());
            assert!(country.dial.chars().all(|c| c.is_ascii_digit()));
            assert!(!country.pattern.is_empty());
            assert_eq!(country.example.len(), country.length);
            assert!(country.example.chars().all(|c| c.is_ascii_digit()));
        }
        let by_iso = |iso: &str| COUNTRIES.iter().find(|c| c.iso == iso).unwrap();
        assert_eq!(by_iso("KH").dial, "855");
        assert_eq!(by_iso("IT").dial, "39");
        assert_eq!(by_iso("GB").dial, "44");
        assert_eq!(by_iso("US").dial, "1");
        assert_eq!(by_iso("XK").dial, "383");
    }

    #[test]
    fn every_country_generates_format_valid_numbers() {
        for country in &COUNTRIES {
            for _ in 0..8 {
                let number = generate_for(country);
                let prefix = format!("+{}", country.dial);
                assert!(number.starts_with(&prefix), "{number} missing {prefix}");
                let national = &number[prefix.len()..];
                assert_eq!(
                    national.len(),
                    country.length,
                    "{} generated wrong length {number}",
                    country.iso
                );
                assert!(
                    national.chars().all(|c| c.is_ascii_digit()),
                    "{} generated non-digit {number}",
                    country.iso
                );
            }
        }
    }

    #[test]
    fn known_country_formats_match_examples() {
        let by_iso = |iso: &str| COUNTRIES.iter().find(|c| c.iso == iso).unwrap();
        for _ in 0..100 {
            let kh = generate_for(by_iso("KH"));
            assert!(kh.starts_with("+855"));
            assert!(kh[4..].len() == 8 || kh[4..].len() == 9);

            let it = generate_for(by_iso("IT"));
            assert!(it.starts_with("+39"));
            assert_eq!(it[3..].len(), 10);
            assert!(it.starts_with("+393") || it.starts_with("+394"));

            let gb = generate_for(by_iso("GB"));
            assert!(gb.starts_with("+447"));
            assert_eq!(gb[3..].len(), 10);

            let us = generate_for(by_iso("US"));
            assert!(us.starts_with("+1"));
            assert_eq!(us[2..].len(), 10);
        }
    }

    #[test]
    fn landed_numbers_are_skipped_and_failed_numbers_retried() {
        let path = temp_state("roundtrip");
        let mut pool = NumberPool::load(&path);
        let failed = pool.allocate().unwrap();
        let landed = pool.allocate().unwrap();
        pool.record(&landed.number, "100001", "pw1", "created").unwrap();
        pool.record(&failed.number, "", "pw2", "failed").unwrap();

        let text = fs::read_to_string(&path).unwrap();
        let lines: Vec<&str> = text.lines().collect();
        assert_eq!(lines.len(), 2);
        assert_eq!(string_field(lines[0], "number"), landed.number);
        assert_eq!(string_field(lines[0], "uid"), "100001");
        assert_eq!(string_field(lines[0], "status"), "created");
        assert!(!numeric_values(lines[0], "ts", 1).is_empty());

        // Rerun: landed is skipped, failed is handed out first for retry.
        let mut again = NumberPool::load(&path);
        assert_eq!(again.done_count(), 1);
        assert_eq!(again.pending_count(), 1);
        assert!(again.is_landed(&landed.number));
        let retried = again.allocate().unwrap();
        assert!(retried.retry);
        assert_eq!(retried.number, failed.number);
        let fresh = again.allocate().unwrap();
        assert!(!fresh.retry);
        assert_ne!(fresh.number, landed.number);
        assert_ne!(fresh.number, failed.number);
        again.record(&failed.number, "200002", "pw2", "created").unwrap();
        again.record(&fresh.number, "", "pw3", "failed").unwrap();

        // Third run sees two landed numbers skipped and only the new failure pending.
        let mut third = NumberPool::load(&path);
        assert_eq!(third.done_count(), 2);
        assert_eq!(third.pending_count(), 1);
        let next = third.allocate().unwrap();
        assert!(next.retry);
        assert_eq!(next.number, fresh.number);
        let _ = fs::remove_file(&path);
    }

    #[test]
    fn duplicate_history_lines_use_the_latest_uid() {
        let path = temp_state("history");
        fs::write(
            &path,
            concat!(
                "{\"number\":\"+85510000001\",\"uid\":\"\",\"pass\":\"p\",\"status\":\"failed\",\"ts\":1}\n",
                "{\"number\":\"+85510000001\",\"uid\":\"999\",\"pass\":\"p\",\"status\":\"created\",\"ts\":2}\n"
            ),
        )
        .unwrap();
        let mut pool = NumberPool::load(&path);
        assert_eq!(pool.done_count(), 1);
        assert_eq!(pool.pending_count(), 0);
        assert!(pool.is_landed("+85510000001"));
        let fresh = pool.allocate().unwrap();
        assert!(!fresh.retry);
        assert_ne!(fresh.number, "+85510000001");
        let _ = fs::remove_file(&path);
    }

    #[test]
    fn custom_list_lines_are_normalized() {
        assert_eq!(parse_number_line("+447408702760").as_deref(), Some("+447408702760"));
        assert_eq!(parse_number_line("447408702760").as_deref(), Some("+447408702760"));
        assert_eq!(parse_number_line("+44 7408-702760").as_deref(), Some("+447408702760"));
        assert_eq!(parse_number_line("\u{feff}+447408702760\r").as_deref(), Some("+447408702760"));
        assert_eq!(parse_number_line("+447408702760 # gb"), Some("+447408702760".to_string()));
        assert_eq!(parse_number_line("+1234567890123456"), None);
        assert_eq!(
            parse_number_line("{\"number\":\"+447408702760\",\"uid\":\"\"}").as_deref(),
            Some("+447408702760")
        );
        assert_eq!(parse_number_line("# comment"), None);
        assert_eq!(parse_number_line(""), None);
        assert_eq!(parse_number_line("not a number"), None);
    }

    #[test]
    fn custom_list_is_used_instead_of_generation() {
        let state = temp_state("custom_state");
        let list = std::env::temp_dir().join(format!(
            "liteforge_custom_list_{}_{}.txt",
            std::process::id(),
            TEMP_SEQ.fetch_add(1, Ordering::SeqCst)
        ));
        fs::write(&list, "+447408702760\n+447408212306\n+447408373119\n").unwrap();
        let list_text = list.to_string_lossy().into_owned();

        let mut pool = NumberPool::load_with_list(&state, &list_text);
        assert!(pool.custom_active());
        assert_eq!(pool.custom_count(), 3);
        assert_eq!(pool.done_count(), 0);
        assert_eq!(pool.pending_count(), 0);
        let first = pool.allocate().unwrap();
        let second = pool.allocate().unwrap();
        let third = pool.allocate().unwrap();
        assert_eq!(first.number, "+447408702760");
        assert_eq!(second.number, "+447408212306");
        assert_eq!(third.number, "+447408373119");
        assert!(!first.retry && first.iso.is_empty());
        assert!(pool.allocate().is_none(), "custom list must not generate numbers");

        pool.record(&second.number, "500", "pw", "created").unwrap();
        pool.record(&first.number, "", "pw", "failed").unwrap();

        // Rerun: landed number skipped, failed number retried first, third
        // never-attempted number still comes from the list, then exhausted.
        let mut again = NumberPool::load_with_list(&state, &list_text);
        assert_eq!(again.done_count(), 1);
        assert_eq!(again.pending_count(), 1);
        let retry = again.allocate().unwrap();
        assert!(retry.retry);
        assert_eq!(retry.number, first.number);
        let fresh = again.allocate().unwrap();
        assert!(!fresh.retry);
        assert_eq!(fresh.number, third.number);
        assert!(again.allocate().is_none(), "landed custom number must be skipped");
        let _ = fs::remove_file(&state);
        let _ = fs::remove_file(&list);
    }

    #[test]
    fn missing_custom_list_falls_back_to_generation() {
        let state = temp_state("missing_custom");
        let pool = NumberPool::load_with_list(&state, "/definitely/not/here.txt");
        assert!(!pool.custom_active());
        assert_eq!(pool.custom_count(), 0);
        let mut pool = pool;
        let fresh = pool.allocate().unwrap();
        assert!(fresh.number.starts_with('+'));
        let _ = fs::remove_file(&state);
    }

    #[test]
    fn allocations_are_unique_within_a_run() {
        let path = temp_state("unique");
        let mut pool = NumberPool::load(&path);
        let mut numbers = HashSet::new();
        for _ in 0..300 {
            let allocated = pool.allocate().unwrap();
            assert!(!allocated.retry);
            assert!(numbers.insert(allocated.number.clone()));
        }
        assert_eq!(numbers.len(), 300);
        let _ = fs::remove_file(&path);
    }
}
