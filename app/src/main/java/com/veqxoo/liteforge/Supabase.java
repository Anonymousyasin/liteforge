package com.veqxoo.liteforge;

import android.os.Handler;
import android.os.Looper;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;

// Minimal PostgREST client: only RPC calls, anon key, no table access.
public final class Supabase {

    public interface Callback {
        void onDone(boolean ok, JSONObject body, String error);
    }

    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final String UA = "LiteForge/1.1";

    private Supabase() {}

    public static String url() {
        String value = BuildConfig.SUPABASE_URL == null ? "" : BuildConfig.SUPABASE_URL.trim();
        while (value.endsWith("/")) value = value.substring(0, value.length() - 1);
        return value;
    }

    public static String anonKey() {
        return BuildConfig.SUPABASE_ANON_KEY == null ? "" : BuildConfig.SUPABASE_ANON_KEY.trim();
    }

    public static boolean configured() {
        return !url().isEmpty() && !anonKey().isEmpty();
    }

    public static void rpc(String function, JSONObject args, Callback callback) {
        if (!configured()) {
            deliver(callback, false, null, "auth backend not configured");
            return;
        }
        final String endpoint = url() + "/rest/v1/rpc/" + function;
        final String payload = args == null ? "{}" : args.toString();
        new Thread(() -> {
            HttpURLConnection conn = null;
            boolean ok = false;
            JSONObject body = null;
            String error = "";
            try {
                conn = (HttpURLConnection) new URL(endpoint).openConnection();
                conn.setRequestMethod("POST");
                conn.setConnectTimeout(15000);
                conn.setReadTimeout(25000);
                conn.setDoOutput(true);
                conn.setRequestProperty("apikey", anonKey());
                conn.setRequestProperty("Authorization", "Bearer " + anonKey());
                conn.setRequestProperty("Content-Type", "application/json");
                conn.setRequestProperty("Accept", "application/json");
                conn.setRequestProperty("User-Agent", UA);
                byte[] bytes = payload.getBytes(StandardCharsets.UTF_8);
                conn.setFixedLengthStreamingMode(bytes.length);
                OutputStream out = conn.getOutputStream();
                out.write(bytes);
                out.flush();
                out.close();

                int code = conn.getResponseCode();
                InputStream stream = code >= 400 ? conn.getErrorStream() : conn.getInputStream();
                String text = read(stream);
                try {
                    body = new JSONObject(text);
                } catch (Throwable parse) {
                    body = null;
                    error = "HTTP " + code + " · " + text;
                }
                if (code >= 200 && code < 300) {
                    ok = true;
                } else if (body != null) {
                    error = body.optString("message", body.optString("hint", "HTTP " + code));
                }
            } catch (Throwable failure) {
                error = failure.getClass().getSimpleName() + ": " + failure.getMessage();
            } finally {
                if (conn != null) conn.disconnect();
            }
            deliver(callback, ok, body, error);
        }, "lf-supabase").start();
    }

    private static void deliver(Callback callback, boolean ok, JSONObject body, String error) {
        MAIN.post(() -> {
            if (callback != null) callback.onDone(ok, body, error);
        });
    }

    private static String read(InputStream stream) {
        if (stream == null) return "";
        try {
            ByteArrayOutputStream buffer = new ByteArrayOutputStream();
            byte[] chunk = new byte[8192];
            int n;
            while ((n = stream.read(chunk)) > 0) buffer.write(chunk, 0, n);
            return buffer.toString("UTF-8");
        } catch (Throwable ignored) {
            return "";
        } finally {
            try {
                stream.close();
            } catch (Throwable ignored) {
            }
        }
    }
}
