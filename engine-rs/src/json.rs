//! Minimal JSON scanning helpers.
//! The engine never needs a full DOM: it reads a handful of fields out of
//! provider payloads, so a quote-aware scanner keeps the dependency list empty.

pub fn escape(value: &str) -> String {
    let mut out = String::with_capacity(value.len() + 16);
    for c in value.chars() {
        match c {
            '"' => out.push_str("\\\""),
            '\\' => out.push_str("\\\\"),
            '\n' => out.push_str("\\n"),
            '\r' => out.push_str("\\r"),
            '\t' => out.push_str("\\t"),
            c if (c as u32) < 0x20 => out.push_str(&format!("\\u{:04x}", c as u32)),
            c => out.push(c),
        }
    }
    out
}

/// Decodes JSON escapes at the byte level so multi-byte UTF-8 that was never
/// escaped survives untouched (the C++ engine rebuilt `\u` code points the
/// same way, but mangled raw UTF-8 bytes; this keeps both correct).
pub fn unescape(raw: &str) -> String {
    let bytes = raw.as_bytes();
    let mut out: Vec<u8> = Vec::with_capacity(bytes.len());
    let mut i = 0;
    while i < bytes.len() {
        let c = bytes[i];
        if c != b'\\' || i + 1 >= bytes.len() {
            out.push(c);
            i += 1;
            continue;
        }
        i += 1;
        let n = bytes[i];
        i += 1;
        match n {
            b'n' => out.push(b'\n'),
            b'r' => out.push(b'\r'),
            b't' => out.push(b'\t'),
            b'b' => out.push(0x08),
            b'f' => out.push(0x0c),
            b'u' => {
                if i + 4 <= bytes.len() {
                    let hex = std::str::from_utf8(&bytes[i..i + 4]).unwrap_or("");
                    if let Ok(cp) = u32::from_str_radix(hex, 16) {
                        i += 4;
                        if let Some(ch) = char::from_u32(cp) {
                            let mut buf = [0u8; 4];
                            out.extend_from_slice(ch.encode_utf8(&mut buf).as_bytes());
                        }
                    }
                }
            }
            other => out.push(other),
        }
    }
    String::from_utf8_lossy(&out).into_owned()
}

/// First `"key":"value"` pair, compact form only. No unescaping.
pub fn value(json: &str, key: &str) -> String {
    let needle = format!("\"{}\":\"", key);
    let Some(start) = json.find(&needle) else {
        return String::new();
    };
    let start = start + needle.len();
    match json[start..].find('"') {
        Some(end) => json[start..start + end].to_string(),
        None => String::new(),
    }
}

/// Reads one quoted string starting at `start`, honouring backslash escapes.
/// Returns the raw (still escaped) text and the index just past the closing quote.
fn scan_string(bytes: &[u8], start: usize) -> (Vec<u8>, usize) {
    let mut raw = Vec::new();
    let mut i = start;
    while i < bytes.len() {
        let c = bytes[i];
        if c == b'\\' && i + 1 < bytes.len() {
            raw.push(c);
            raw.push(bytes[i + 1]);
            i += 2;
            continue;
        }
        if c == b'"' {
            return (raw, i + 1);
        }
        raw.push(c);
        i += 1;
    }
    (raw, i)
}

/// First `"key":"value"` pair, unescaped, tolerant of a space after the colon.
pub fn string_field(json: &str, key: &str) -> String {
    let mut needle = format!("\"{}\":\"", key);
    let mut start = json.find(&needle);
    if start.is_none() {
        needle = format!("\"{}\": \"", key);
        start = json.find(&needle);
    }
    let Some(start) = start else {
        return String::new();
    };
    let (raw, _) = scan_string(json.as_bytes(), start + needle.len());
    unescape(&String::from_utf8_lossy(&raw))
}

/// Every `"key":"value"` occurrence, unescaped, up to `max`.
pub fn string_values(json: &str, key: &str, max: usize) -> Vec<String> {
    let needle = format!("\"{}\":\"", key);
    let bytes = json.as_bytes();
    let mut out = Vec::new();
    let mut pos = 0;
    while out.len() < max {
        let Some(found) = json[pos..].find(&needle) else {
            break;
        };
        let start = pos + found + needle.len();
        let (raw, next) = scan_string(bytes, start);
        pos = next;
        out.push(unescape(&String::from_utf8_lossy(&raw)));
    }
    out
}

/// Every numeric `"key":123` occurrence, up to `max`.
pub fn numeric_values(json: &str, key: &str, max: usize) -> Vec<i64> {
    let needle = format!("\"{}\":", key);
    let bytes = json.as_bytes();
    let mut out = Vec::new();
    let mut pos = 0;
    while out.len() < max {
        let Some(found) = json[pos..].find(&needle) else {
            break;
        };
        let mut i = pos + found + needle.len();
        while i < bytes.len() && (bytes[i] == b' ' || bytes[i] == b'\t') {
            i += 1;
        }
        let start = i;
        while i < bytes.len() && bytes[i].is_ascii_digit() {
            i += 1;
        }
        if i > start {
            if let Ok(value) = json[start..i].parse::<i64>() {
                out.push(value);
            }
        }
        pos = i.max(start);
    }
    out
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn value_reads_compact_pair() {
        assert_eq!(value(r#"{"token":"abc123","x":1}"#, "token"), "abc123");
        assert_eq!(value(r#"{"token": "abc123"}"#, "token"), "");
    }

    #[test]
    fn string_field_unescapes() {
        assert_eq!(
            string_field(r#"{"text":"code is 123\nthanks"}"#, "text"),
            "code is 123\nthanks"
        );
    }

    #[test]
    fn string_field_keeps_raw_utf8() {
        assert_eq!(string_field(r#"{"text":"héllo ✓"}"#, "text"), "héllo ✓");
    }

    #[test]
    fn string_field_decodes_unicode_escape() {
        assert_eq!(string_field(r#"{"text":"caf\u00e9"}"#, "text"), "café");
    }

    #[test]
    fn string_values_collects_each_occurrence() {
        let json = r#"{"data":"one","data":"two","data":"three"}"#;
        assert_eq!(string_values(json, "data", 8), vec!["one", "two", "three"]);
    }

    #[test]
    fn numeric_values_collects_ids() {
        let json = r#"{"list":[{"mail_id":1},{"mail_id":42}]}"#;
        assert_eq!(numeric_values(json, "mail_id", 6), vec![1, 42]);
    }

    #[test]
    fn escape_roundtrips_with_unescape() {
        let original = "line\nquote\" tab\t slash\\";
        assert_eq!(unescape(&escape(original)), original);
    }
}
