//! Text helpers for OTP extraction: HTML flattening, URL stripping and the
//! digit-window scanner that finds a confirmation code near a keyword.

pub fn lower(value: &str) -> String {
    value.to_lowercase()
}

pub fn html_to_text(html: &str) -> String {
    let lower_html = lower(html);
    let bytes = html.as_bytes();
    let mut out = String::with_capacity(html.len());
    let mut i = 0;
    while i < bytes.len() {
        let rest = lower_html.get(i..).unwrap_or("");
        if rest.starts_with("<style") || rest.starts_with("<script") {
            let is_style = rest.starts_with("<style");
            let close = if is_style { "</style" } else { "</script" };
            let Some(end) = lower_html[i..].find(close) else {
                break;
            };
            i += end + close.len();
            while i < bytes.len() && bytes[i] != b'>' {
                i += 1;
            }
            if i < bytes.len() {
                i += 1;
            }
            out.push(' ');
            continue;
        }
        if bytes[i] == b'<' {
            let Some(end) = html[i..].find('>') else {
                break;
            };
            i += end + 1;
            out.push(' ');
            continue;
        }
        // Copy one full UTF-8 character, not one byte.
        let ch_len = utf8_len(bytes[i]);
        let end = (i + ch_len).min(bytes.len());
        out.push_str(&html[i..end]);
        i = end;
    }
    out
}

fn utf8_len(first: u8) -> usize {
    if first < 0x80 {
        1
    } else if first >> 5 == 0b110 {
        2
    } else if first >> 4 == 0b1110 {
        3
    } else if first >> 3 == 0b11110 {
        4
    } else {
        1
    }
}

pub fn strip_urls(text: &str) -> String {
    let mut out = text.to_string();
    let mut pos = 0;
    while let Some(found) = out[pos..].find("http") {
        let start = pos + found;
        let mut end = start;
        for (offset, c) in out[start..].char_indices() {
            if c.is_whitespace() || matches!(c, '"' | '<' | ')' | '>') {
                break;
            }
            end = start + offset + c.len_utf8();
        }
        out.replace_range(start..end, "");
        pos = start;
    }
    out
}

/// Accepts contiguous 5-8 digits or spaced/hyphen-grouped ones ("123 456", "123-456").
pub fn digits_code_in_window(text: &str, from: usize, to: usize) -> String {
    let bytes = text.as_bytes();
    let limit = to.min(bytes.len());
    let mut i = from;
    while i < limit {
        if !bytes[i].is_ascii_digit() {
            i += 1;
            continue;
        }
        let mut digits = String::new();
        let mut last_digit = i;
        let mut j = i;
        while j < limit {
            let c = bytes[j];
            if c.is_ascii_digit() {
                if digits.len() >= 9 {
                    break;
                }
                digits.push(c as char);
                last_digit = j;
                j += 1;
            } else if matches!(c, b' ' | b'-' | b'\t')
                && j + 1 < limit
                && bytes[j + 1].is_ascii_digit()
                && digits.len() < 8
            {
                j += 1;
            } else {
                break;
            }
        }
        if (5..=8).contains(&digits.len()) {
            let year_like = digits.len() == 8
                && (digits.starts_with("19") || digits.starts_with("20"));
            if !year_like {
                return digits;
            }
            i = last_digit + 1;
            continue;
        }
        i = last_digit + 1;
    }
    String::new()
}

pub fn code_from_text(raw_text: &str) -> String {
    let text = strip_urls(raw_text);
    let low_text = lower(&text);
    const KEYS: [&str; 8] = [
        "code",
        "confirmation",
        "confirm",
        "verify",
        "verification",
        "security",
        "enter",
        "otp",
    ];
    for key in KEYS {
        let mut pos = 0;
        while let Some(found) = low_text[pos..].find(key) {
            let found = pos + found;
            let from = found.saturating_sub(60);
            let to = (found + key.len() + 180).min(text.len());
            let code = digits_code_in_window(&text, from, to);
            if !code.is_empty() {
                return code;
            }
            pos = found + key.len();
        }
    }
    digits_code_in_window(&text, 0, text.len())
}

/// 24-char lowercase hex message ids, the shape mail.tm returns.
pub fn message_ids(body: &str) -> Vec<String> {
    let bytes = body.as_bytes();
    let mut ids = Vec::new();
    let mut pos = 0;
    while let Some(found) = body[pos..].find("\"id\"") {
        let mut i = pos + found + 4;
        while i < bytes.len() && matches!(bytes[i], b' ' | b'\t' | b'\n') {
            i += 1;
        }
        if i >= bytes.len() || bytes[i] != b':' {
            pos = i;
            continue;
        }
        i += 1;
        while i < bytes.len() && matches!(bytes[i], b' ' | b'\t' | b'\n') {
            i += 1;
        }
        if i >= bytes.len() || bytes[i] != b'"' {
            pos = i;
            continue;
        }
        i += 1;
        let start = i;
        while i < bytes.len() && bytes[i].is_ascii_hexdigit() && !bytes[i].is_ascii_uppercase() {
            i += 1;
        }
        if i - start == 24 && i < bytes.len() && bytes[i] == b'"' {
            ids.push(body[start..i].to_string());
        }
        pos = i;
    }
    ids
}

/// Everything after the MIME headers, so header timestamps and ids never
/// compete with the code in the body.
pub fn mime_body(raw: &str) -> &str {
    if let Some(split) = raw.find("\r\n\r\n") {
        return &raw[split + 4..];
    }
    match raw.find("\n\n") {
        Some(split) => &raw[split + 2..],
        None => raw,
    }
}

/// mail.tm-shaped payload: text/subject/intro first, then the html field.
pub fn extract_code(raw: &str) -> String {
    let plain = crate::json::string_field(raw, "text");
    let subject = crate::json::string_field(raw, "subject");
    let intro = crate::json::string_field(raw, "intro");
    let combined = format!("{}\n{}\n{}", plain, subject, intro);
    if !combined.is_empty() {
        let code = code_from_text(&combined);
        if !code.is_empty() {
            return code;
        }
    }
    let mut html_text = crate::json::string_field(raw, "html");
    if html_text.is_empty() {
        if let Some(start) = raw.find("\"html\":[") {
            html_text = crate::json::unescape(&raw[start + 8..]);
        }
    }
    let mut stripped = html_to_text(&html_text);
    if stripped.is_empty() {
        stripped = html_to_text(&crate::json::unescape(raw));
    }
    code_from_text(&stripped)
}

/// Provider-agnostic: pulls every JSON string value out and hunts a code in
/// the joined text, so a renamed field never breaks OTP extraction.
pub fn extract_code_loose(raw: &str) -> String {
    let bytes = raw.as_bytes();
    let mut text = String::with_capacity(raw.len());
    let mut i = 0;
    while i < bytes.len() {
        if bytes[i] != b'"' {
            let ch_len = utf8_len(bytes[i]);
            let end = (i + ch_len).min(bytes.len());
            text.push_str(&raw[i..end]);
            i = end;
            continue;
        }
        let (value, next) = {
            let mut raw_value = Vec::new();
            let mut j = i + 1;
            while j < bytes.len() {
                let c = bytes[j];
                if c == b'\\' && j + 1 < bytes.len() {
                    raw_value.push(c);
                    raw_value.push(bytes[j + 1]);
                    j += 2;
                    continue;
                }
                if c == b'"' {
                    j += 1;
                    break;
                }
                raw_value.push(c);
                j += 1;
            }
            (String::from_utf8_lossy(&raw_value).into_owned(), j)
        };
        text.push_str(&crate::json::unescape(&value));
        text.push('\n');
        i = next;
    }
    let code = code_from_text(&text);
    if !code.is_empty() {
        return code;
    }
    code_from_text(&html_to_text(&crate::json::unescape(raw)))
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn finds_code_next_to_keyword() {
        assert_eq!(
            code_from_text("Your confirmation code is 482913. Use it soon."),
            "482913"
        );
    }

    #[test]
    fn accepts_grouped_digits() {
        assert_eq!(code_from_text("Enter this code: 123 456"), "123456");
    }

    #[test]
    fn ignores_urls() {
        assert_eq!(
            code_from_text("code 771122 https://example.com/123456789"),
            "771122"
        );
    }

    #[test]
    fn skips_year_like_eight_digits() {
        assert_eq!(
            code_from_text("code issued on 20261221 then 551234"),
            "551234"
        );
    }

    #[test]
    fn html_flattens_tags_and_scripts() {
        let html = "<b>Hello</b><script>var x = 1;</script><p>code 998877</p>";
        let text = html_to_text(html);
        assert!(text.contains("Hello"));
        assert!(text.contains("code 998877"));
        assert!(!text.contains("var x"));
    }

    #[test]
    fn mime_body_skips_headers() {
        let raw = "From: a@b\r\nDate: Mon, 21 Dec 2026\r\n\r\ncode 445566\r\n";
        assert_eq!(mime_body(raw), "code 445566\r\n");
    }

    #[test]
    fn loose_extraction_reads_any_field_names() {
        let raw = r#"{"id":"abc","body_text":"Your code: 664422","subject":"verify"}"#;
        assert_eq!(extract_code_loose(raw), "664422");
    }

    #[test]
    fn message_ids_only_takes_24_hex() {
        let body = r#"[{"id":"0123456789abcdef01234567"},{"id":"short"}]"#;
        assert_eq!(message_ids(body), vec!["0123456789abcdef01234567"]);
    }

    #[test]
    fn extract_code_reads_mail_tm_shape() {
        let raw = r#"{"subject":"Confirm","text":"Your code is 135790","html":["<p>Your code is 135790</p>"]}"#;
        assert_eq!(extract_code(raw), "135790");
    }
}
