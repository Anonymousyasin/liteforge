package com.veqxoo.liteforge;

import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

// Normalizes pasted account lines into the workbook layout:
// UID | Pass | 2Fa | Cookies
//
// Accepted shapes:
//   uid|pass|2fa|cookies      uid|pass|cookies      uid|pass
//   uid-pass-2fa-cookies      uid-pass-cookies
// The hyphen form is split at the first cookie marker (datr=, sb=, c_user=,
// xs=, ...) so cookie values that contain dashes survive intact.
final class AccountFormat {

    private static final Pattern HYPHEN = Pattern.compile("^(\\d{5,20})-(.+)$");
    private static final Pattern COOKIE_MARKER = Pattern.compile(
            "(?i)(?:^|[;\\s])(c_user|xs|datr|sb|fr|sessionid|ds_user_id|m_pixel_ratio|wd|dpr)=");
    private static final Pattern BASE32 = Pattern.compile("^[A-Z2-7]{16,32}$");

    private AccountFormat() {}

    static String[] parseLine(String raw) {
        if (raw == null) return null;
        String line = raw.trim();
        if (line.isEmpty()) return null;
        String[] out = {"", "", "", ""};
        if (line.contains("|")) return parsePipe(line, out);
        return parseHyphen(line, out);
    }

    private static String[] parsePipe(String line, String[] out) {
        String[] parts = line.split("\\|", -1);
        if (parts.length < 2) return null;
        out[0] = parts[0].trim();
        out[1] = parts[1].trim();
        if (parts.length == 2) return valid(out);
        if (parts.length == 3) {
            String third = parts[2].trim();
            if (looksLikeCookies(third)) out[3] = third;
            else if (isBase32(third)) out[2] = third;
            else out[3] = third;
            return valid(out);
        }
        out[2] = parts[2].trim();
        StringBuilder cookies = new StringBuilder();
        for (int i = 3; i < parts.length; i++) {
            if (cookies.length() > 0) cookies.append('|');
            cookies.append(parts[i]);
        }
        out[3] = cookies.toString().trim();
        return valid(out);
    }

    private static String[] parseHyphen(String line, String[] out) {
        Matcher matcher = HYPHEN.matcher(line);
        if (!matcher.matches()) return null;
        out[0] = matcher.group(1);
        String rest = matcher.group(2);
        int cut = cookieIndex(rest);
        String head = cut >= 0 ? rest.substring(0, cut) : rest;
        String cookies = cut >= 0 ? rest.substring(cut) : "";
        head = head.replaceAll("[;\\s]+$", "");
        while (head.endsWith("-")) head = head.substring(0, head.length() - 1);
        String[] tokens = head.split("-");
        if (tokens.length >= 2) {
            String last = tokens[tokens.length - 1].toUpperCase(Locale.ROOT);
            if (BASE32.matcher(last).matches()) {
                out[2] = last;
                StringBuilder pass = new StringBuilder();
                for (int i = 0; i < tokens.length - 1; i++) {
                    if (pass.length() > 0) pass.append('-');
                    pass.append(tokens[i]);
                }
                out[1] = pass.toString();
                out[3] = cookies;
                return valid(out);
            }
        }
        out[1] = head;
        out[3] = cookies;
        return valid(out);
    }

    private static int cookieIndex(String text) {
        Matcher matcher = COOKIE_MARKER.matcher(text);
        if (!matcher.find()) return -1;
        return matcher.start(1);
    }

    private static boolean looksLikeCookies(String value) {
        return COOKIE_MARKER.matcher(value).find() || value.contains("=");
    }

    private static boolean isBase32(String value) {
        return value != null && BASE32.matcher(value.toUpperCase(Locale.ROOT)).matches();
    }

    private static String[] valid(String[] out) {
        if (out[0] == null || out[0].trim().isEmpty()) return null;
        for (int i = 0; i < out.length; i++) out[i] = out[i] == null ? "" : out[i].trim();
        return out;
    }
}
