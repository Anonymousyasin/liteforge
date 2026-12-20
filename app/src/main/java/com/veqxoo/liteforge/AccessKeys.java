package com.veqxoo.liteforge;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Build;
import android.provider.Settings;

import org.json.JSONArray;
import org.json.JSONObject;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.TimeZone;
import java.util.UUID;

// Access-key domain: device identity, session cache and Supabase RPCs.
public final class AccessKeys {

    public interface KeyCallback {
        void onDone(boolean ok, JSONObject data, String message);
    }

    public interface ListCallback {
        void onDone(boolean ok, JSONArray keys, String message);
    }

    public interface StatsCallback {
        void onDone(boolean ok, JSONObject stats, String message);
    }

    private static final String PREFS = "liteforge";

    private AccessKeys() {}

    private static SharedPreferences prefs(Context context) {
        return context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    public static String hwid(Context context) {
        String raw = "";
        try {
            raw = Settings.Secure.getString(context.getContentResolver(),
                    Settings.Secure.ANDROID_ID);
        } catch (Throwable ignored) {
        }
        if (raw == null || raw.trim().isEmpty()) {
            raw = prefs(context).getString("hwidFallback", "");
            if (raw == null || raw.isEmpty()) {
                raw = UUID.randomUUID().toString();
                prefs(context).edit().putString("hwidFallback", raw).apply();
            }
        }
        String digest = sha256("liteforge|" + raw.trim());
        return digest.substring(0, 16).toUpperCase(Locale.ROOT);
    }

    public static String shortHwid(Context context) {
        String value = hwid(context);
        StringBuilder out = new StringBuilder();
        for (int i = 0; i < value.length(); i++) {
            if (i > 0 && i % 4 == 0) out.append(':');
            out.append(value.charAt(i));
        }
        return out.toString();
    }

    public static String model() {
        String maker = Build.MANUFACTURER == null ? "" : Build.MANUFACTURER.trim();
        if (!maker.isEmpty()) {
            maker = Character.toUpperCase(maker.charAt(0)) + maker.substring(1);
        }
        String name = Build.MODEL == null ? "android" : Build.MODEL.trim();
        return maker.isEmpty() ? name : maker + " " + name;
    }

    public static void validate(Context context, String key, KeyCallback callback) {
        if (!Supabase.configured()) {
            callback.onDone(false, null, "auth backend not configured");
            return;
        }
        JSONObject args = new JSONObject();
        try {
            args.put("p_key", key == null ? "" : key.trim().toUpperCase(Locale.ROOT));
            args.put("p_hwid", hwid(context));
            args.put("p_model", model());
        } catch (Throwable ignored) {
        }
        Supabase.rpc("validate_access_key", args, (ok, body, error) -> {
            if (!ok || body == null) {
                callback.onDone(false, null, error == null || error.isEmpty()
                        ? "network unreachable" : error);
                return;
            }
            if (body.optBoolean("ok", false)) {
                saveSession(context, body.optString("key", key),
                        parseIso(body.optString("expires_at", "")));
                callback.onDone(true, body, "access granted");
            } else {
                callback.onDone(false, body, reason(body.optString("reason", "")));
            }
        });
    }

    public static boolean unlocked(Context context) {
        if (!Supabase.configured()) return true;
        SharedPreferences prefs = prefs(context);
        String key = prefs.getString("accessKey", "");
        long expiry = prefs.getLong("accessExpiry", 0L);
        return key != null && !key.isEmpty() && expiry > System.currentTimeMillis();
    }

    public static String sessionKey(Context context) {
        return prefs(context).getString("accessKey", "");
    }

    public static long sessionExpiry(Context context) {
        return prefs(context).getLong("accessExpiry", 0L);
    }

    public static String sessionLabel(Context context) {
        if (!Supabase.configured()) return "offline · backend not set";
        String key = sessionKey(context);
        if (key == null || key.isEmpty()) return "no key";
        long expiry = sessionExpiry(context);
        if (expiry <= System.currentTimeMillis()) return key + " · expired";
        return key + " · until " + date(expiry);
    }

    private static void saveSession(Context context, String key, long expiry) {
        prefs(context).edit()
                .putString("accessKey", key == null ? "" : key)
                .putLong("accessExpiry", expiry)
                .apply();
    }

    public static void clearSession(Context context) {
        prefs(context).edit().remove("accessKey").remove("accessExpiry").apply();
    }

    public static void adminList(String admin, ListCallback callback) {
        if (!Supabase.configured()) {
            callback.onDone(false, new JSONArray(), "auth backend not configured");
            return;
        }
        JSONObject args = new JSONObject();
        try {
            args.put("p_admin", admin);
        } catch (Throwable ignored) {
        }
        Supabase.rpc("admin_list_keys", args, (ok, body, error) -> {
            if (!ok || body == null) {
                callback.onDone(false, new JSONArray(), error);
                return;
            }
            if (!body.optBoolean("ok", false)) {
                callback.onDone(false, new JSONArray(), "wrong admin key");
                return;
            }
            JSONArray keys = body.optJSONArray("keys");
            callback.onDone(true, keys == null ? new JSONArray() : keys, "ok");
        });
    }

    public static void adminStats(String admin, StatsCallback callback) {
        if (!Supabase.configured()) {
            callback.onDone(false, null, "auth backend not configured");
            return;
        }
        JSONObject args = new JSONObject();
        try {
            args.put("p_admin", admin);
        } catch (Throwable ignored) {
        }
        Supabase.rpc("admin_stats", args, (ok, body, error) -> {
            if (!ok || body == null) {
                callback.onDone(false, null, error);
                return;
            }
            if (!body.optBoolean("ok", false)) {
                callback.onDone(false, null, "wrong admin key");
                return;
            }
            callback.onDone(true, body.optJSONObject("stats"), "ok");
        });
    }

    public static void adminCreate(String admin, int days, int limit, String hwid,
                                   String model, boolean bulk, String ownerName,
                                   KeyCallback callback) {
        JSONObject args = new JSONObject();
        try {
            args.put("p_admin", admin);
            args.put("p_duration", days);
            args.put("p_device_limit", limit);
            args.put("p_hwid", hwid == null ? "" : hwid);
            args.put("p_model", model == null ? "" : model);
            args.put("p_bulk", bulk);
            args.put("p_owner_name", ownerName == null ? "" : ownerName.trim());
        } catch (Throwable ignored) {
        }
        Supabase.rpc("admin_create_key", args, (ok, body, error) -> {
            if (!ok || body == null) {
                callback.onDone(false, null, error);
                return;
            }
            if (!body.optBoolean("ok", false)) {
                callback.onDone(false, body, "wrong admin key");
                return;
            }
            JSONArray keys = body.optJSONArray("keys");
            int count = keys == null ? 0 : keys.length();
            callback.onDone(true, body, count + " key" + (count == 1 ? "" : "s") + " created");
        });
    }

    public static void adminDelete(String admin, String key, KeyCallback callback) {
        JSONObject args = new JSONObject();
        try {
            args.put("p_admin", admin);
            args.put("p_key", key);
        } catch (Throwable ignored) {
        }
        Supabase.rpc("admin_delete_key", args, (ok, body, error) -> {
            if (!ok || body == null || !body.optBoolean("ok", false)) {
                callback.onDone(false, body, error == null || error.isEmpty()
                        ? "delete failed" : error);
                return;
            }
            callback.onDone(true, body, "key deleted");
        });
    }

    public static void adminReset(String admin, String key, KeyCallback callback) {
        JSONObject args = new JSONObject();
        try {
            args.put("p_admin", admin);
            args.put("p_key", key);
        } catch (Throwable ignored) {
        }
        Supabase.rpc("admin_reset_key", args, (ok, body, error) -> {
            if (!ok || body == null || !body.optBoolean("ok", false)) {
                callback.onDone(false, body, error == null || error.isEmpty()
                        ? "reset failed" : error);
                return;
            }
            callback.onDone(true, body, "binding reset");
        });
    }

    public static void adminToggle(String admin, String key, boolean active,
                                   KeyCallback callback) {
        JSONObject args = new JSONObject();
        try {
            args.put("p_admin", admin);
            args.put("p_key", key);
            args.put("p_active", active);
        } catch (Throwable ignored) {
        }
        Supabase.rpc("admin_toggle_key", args, (ok, body, error) -> {
            if (!ok || body == null || !body.optBoolean("ok", false)) {
                callback.onDone(false, body, error == null || error.isEmpty()
                        ? "toggle failed" : error);
                return;
            }
            callback.onDone(true, body, active ? "key enabled" : "key disabled");
        });
    }

    public static void syncAccount(String key, String hwid, String uid, String password,
                                   String twofa, String cookies, String status, String model,
                                   KeyCallback callback) {
        if (!Supabase.configured()) {
            callback.onDone(false, null, "auth backend not configured");
            return;
        }
        JSONObject args = new JSONObject();
        try {
            args.put("p_key", key == null ? "" : key);
            args.put("p_hwid", hwid == null ? "" : hwid);
            args.put("p_uid", uid == null ? "" : uid);
            args.put("p_password", password == null ? "" : password);
            args.put("p_twofa", twofa == null ? "" : twofa);
            args.put("p_cookies", cookies == null ? "" : cookies);
            args.put("p_status", status == null ? "created" : status);
            args.put("p_model", model == null ? "" : model);
        } catch (Throwable ignored) {
        }
        Supabase.rpc("sync_account", args, (ok, body, error) -> {
            boolean good = ok && body != null && body.optBoolean("ok", false);
            callback.onDone(good, body, good ? "synced"
                    : (error == null || error.isEmpty() ? "sync rejected" : error));
        });
    }

    public static void myStatus(String key, String hwid, KeyCallback callback) {
        JSONObject args = new JSONObject();
        try {
            args.put("p_key", key == null ? "" : key);
            args.put("p_hwid", hwid == null ? "" : hwid);
        } catch (Throwable ignored) {
        }
        Supabase.rpc("my_status", args, (ok, body, error) -> {
            boolean good = ok && body != null && body.optBoolean("ok", false);
            callback.onDone(good, body, good ? "ok" : (error == null ? "status failed" : error));
        });
    }

    public static void ackWipe(String key, String hwid, KeyCallback callback) {
        JSONObject args = new JSONObject();
        try {
            args.put("p_key", key == null ? "" : key);
            args.put("p_hwid", hwid == null ? "" : hwid);
        } catch (Throwable ignored) {
        }
        Supabase.rpc("ack_wipe", args, (ok, body, error) -> {
            boolean good = ok && body != null && body.optBoolean("ok", false);
            callback.onDone(good, body, good ? "wipe acked" : "wipe ack failed");
        });
    }

    public static void ackDeleted(String key, String hwid, JSONArray uids,
                                  KeyCallback callback) {
        JSONObject args = new JSONObject();
        try {
            args.put("p_key", key == null ? "" : key);
            args.put("p_hwid", hwid == null ? "" : hwid);
            args.put("p_uids", uids == null ? new JSONArray() : uids);
        } catch (Throwable ignored) {
        }
        Supabase.rpc("ack_deleted", args, (ok, body, error) -> {
            boolean good = ok && body != null && body.optBoolean("ok", false);
            callback.onDone(good, body, good ? "deletes acked" : "ack failed");
        });
    }

    public static void adminUsers(String admin, ListCallback callback) {
        if (!Supabase.configured()) {
            callback.onDone(false, new JSONArray(), "auth backend not configured");
            return;
        }
        JSONObject args = new JSONObject();
        try {
            args.put("p_admin", admin);
        } catch (Throwable ignored) {
        }
        Supabase.rpc("admin_users", args, (ok, body, error) -> {
            if (!ok || body == null) {
                callback.onDone(false, new JSONArray(), error);
                return;
            }
            if (!body.optBoolean("ok", false)) {
                callback.onDone(false, new JSONArray(), "wrong admin key");
                return;
            }
            JSONArray users = body.optJSONArray("users");
            callback.onDone(true, users == null ? new JSONArray() : users, "ok");
        });
    }

    public static void adminPull(String admin, String key, KeyCallback callback) {
        JSONObject args = new JSONObject();
        try {
            args.put("p_admin", admin);
            args.put("p_key", key);
        } catch (Throwable ignored) {
        }
        Supabase.rpc("admin_pull", args, (ok, body, error) -> {
            if (!ok || body == null || !body.optBoolean("ok", false)) {
                callback.onDone(false, body, error == null || error.isEmpty()
                        ? "pull failed" : error);
                return;
            }
            JSONArray accounts = body.optJSONArray("accounts");
            int count = accounts == null ? 0 : accounts.length();
            callback.onDone(true, body, count + " account" + (count == 1 ? "" : "s"));
        });
    }

    public static void adminDeleteAccounts(String admin, String key, boolean wipe,
                                           KeyCallback callback) {
        JSONObject args = new JSONObject();
        try {
            args.put("p_admin", admin);
            args.put("p_key", key);
            args.put("p_wipe", wipe);
        } catch (Throwable ignored) {
        }
        Supabase.rpc("admin_delete_accounts", args, (ok, body, error) -> {
            if (!ok || body == null || !body.optBoolean("ok", false)) {
                callback.onDone(false, body, error == null || error.isEmpty()
                        ? "delete failed" : error);
                return;
            }
            int marked = body.optInt("marked", 0);
            callback.onDone(true, body, marked + " account" + (marked == 1 ? "" : "s")
                    + " marked" + (body.optBoolean("wipe") ? " · device wipe queued" : ""));
        });
    }

    private static String reason(String code) {
        switch (code == null ? "" : code) {
            case "invalid": return "key not recognized";
            case "expired": return "key expired";
            case "device_limit": return "device limit reached";
            case "disabled": return "key disabled";
            case "no_hwid": return "device id missing";
            default: return "access denied";
        }
    }

    public static long parseIso(String iso) {
        if (iso == null || iso.isEmpty() || "null".equals(iso)) return 0L;
        if ("unlimited".equalsIgnoreCase(iso.trim()) || "infinity".equalsIgnoreCase(iso.trim())) {
            return Long.MAX_VALUE;
        }
        try {
            String value = iso.trim().replace("+00:00", "Z");
            int dot = value.indexOf('.');
            if (dot > 0) {
                int end = value.indexOf('Z', dot);
                value = end > 0 ? value.substring(0, dot) + "Z"
                        : value.substring(0, dot);
            }
            if (value.endsWith("Z")) value = value.substring(0, value.length() - 1);
            SimpleDateFormat format = new SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss",
                    Locale.US);
            format.setTimeZone(TimeZone.getTimeZone("UTC"));
            Date parsed = format.parse(value);
            return parsed == null ? 0L : parsed.getTime();
        } catch (Throwable ignored) {
            return 0L;
        }
    }

    public static String date(long millis) {
        if (millis == Long.MAX_VALUE) return "unlimited";
        SimpleDateFormat format = new SimpleDateFormat("MMM d, HH:mm", Locale.US);
        return format.format(new Date(millis));
    }

    private static String sha256(String input) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] hash = digest.digest(input.getBytes(StandardCharsets.UTF_8));
            StringBuilder out = new StringBuilder(hash.length * 2);
            for (byte b : hash) out.append(String.format(Locale.US, "%02x", b));
            return out.toString();
        } catch (Throwable ignored) {
            return Integer.toHexString(input.hashCode());
        }
    }
}
