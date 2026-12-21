//! Small, dependency-free PRNG shared by every engine thread.
//! xorshift64* with an atomic state: fast, good enough for names and keys,
//! never used for anything cryptographic.

use std::sync::atomic::{AtomicU64, Ordering};
use std::time::{SystemTime, UNIX_EPOCH};

static STATE: AtomicU64 = AtomicU64::new(0);

fn seed() -> u64 {
    let nanos = SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .map(|d| d.as_nanos() as u64)
        .unwrap_or(0x9E37_79B9_7F4A_7C15);
    let addr = &STATE as *const _ as u64;
    nanos ^ addr.rotate_left(17) ^ 0xD1B5_4A32_D192_ED03
}

pub fn next_u64() -> u64 {
    let mut current = STATE.load(Ordering::Relaxed);
    loop {
        let base = if current == 0 { seed() } else { current };
        let mut next = base;
        next ^= next >> 12;
        next ^= next << 25;
        next ^= next >> 27;
        next = next.wrapping_mul(0x2545_F491_4F6C_DD1D);
        match STATE.compare_exchange_weak(current, next, Ordering::Relaxed, Ordering::Relaxed) {
            Ok(_) => return next,
            Err(actual) => current = actual,
        }
    }
}

pub fn below(limit: u32) -> u32 {
    if limit == 0 {
        return 0;
    }
    (next_u64() % limit as u64) as u32
}

pub fn pick<'a, T>(items: &'a [T]) -> &'a T {
    &items[below(items.len() as u32) as usize]
}

pub fn login(length: usize) -> String {
    const CHARS: &[u8] = b"abcdefghijkmnpqrstuvwxyz23456789";
    (0..length)
        .map(|_| CHARS[below(CHARS.len() as u32) as usize] as char)
        .collect()
}

pub fn password(length: usize) -> String {
    const LETTERS: &[u8] = b"abcdefghijkmnpqrstuvwxyzABCDEFGHJKLMNPQRSTUVWXYZ";
    const ALNUM: &[u8] = b"abcdefghijkmnpqrstuvwxyzABCDEFGHJKLMNPQRSTUVWXYZ23456789";
    let mut out = String::with_capacity(length + 1);
    for i in 0..length {
        let pool = if i == 0 { LETTERS } else { ALNUM };
        out.push(pool[below(pool.len() as u32) as usize] as char);
    }
    out.push((b'2' + below(8) as u8) as char);
    out
}

/// RFC 4648 base32 secret (20 random bytes -> 32 chars, no padding).
pub fn twofa_secret() -> String {
    const B32: &[u8] = b"ABCDEFGHIJKLMNOPQRSTUVWXYZ234567";
    let bytes: Vec<u8> = (0..20).map(|_| (next_u64() & 0xFF) as u8).collect();
    let mut secret = String::with_capacity(32);
    let mut buffer: u32 = 0;
    let mut bits = 0;
    for byte in bytes {
        buffer = (buffer << 8) | byte as u32;
        bits += 8;
        while bits >= 5 {
            secret.push(B32[((buffer >> (bits - 5)) & 31) as usize] as char);
            bits -= 5;
        }
    }
    if bits > 0 {
        secret.push(B32[((buffer << (5 - bits)) & 31) as usize] as char);
    }
    secret
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn login_is_lowercase_alnum() {
        let value = login(12);
        assert_eq!(value.len(), 12);
        assert!(value.chars().all(|c| c.is_ascii_lowercase() || c.is_ascii_digit()));
    }

    #[test]
    fn password_starts_with_letter_and_ends_with_digit() {
        let value = password(14);
        assert_eq!(value.len(), 15);
        assert!(value.chars().next().unwrap().is_ascii_alphabetic());
        assert!(value.chars().last().unwrap().is_ascii_digit());
    }

    #[test]
    fn twofa_secret_is_32_base32_chars() {
        let value = twofa_secret();
        assert_eq!(value.len(), 32);
        assert!(value
            .chars()
            .all(|c| c.is_ascii_uppercase() || ('2'..='7').contains(&c)));
    }
}
