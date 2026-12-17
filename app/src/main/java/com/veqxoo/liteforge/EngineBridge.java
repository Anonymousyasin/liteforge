package com.veqxoo.liteforge;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;

public final class EngineBridge {

    private static final String UA =
            "Mozilla/5.0 (Linux; Android 13; SM-A536B) AppleWebKit/537.36 "
                    + "(KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36";

    private EngineBridge() {}

    public static String http(String method, String url, String body, String bearer) {
        HttpURLConnection conn = null;
        try {
            conn = (HttpURLConnection) new URL(url).openConnection();
            conn.setRequestMethod(method == null ? "GET" : method);
            conn.setConnectTimeout(20000);
            conn.setReadTimeout(25000);
            conn.setRequestProperty("User-Agent", UA);
            conn.setRequestProperty("Accept", "application/json, text/plain, */*");
            if (bearer != null && !bearer.isEmpty()) {
                conn.setRequestProperty("Authorization", "Bearer " + bearer);
            }
            if (body != null && !body.isEmpty()) {
                byte[] payload = body.getBytes(StandardCharsets.UTF_8);
                conn.setDoOutput(true);
                conn.setFixedLengthStreamingMode(payload.length);
                conn.setRequestProperty("Content-Type", "application/json");
                OutputStream out = conn.getOutputStream();
                out.write(payload);
                out.flush();
                out.close();
            }
            int code = conn.getResponseCode();
            InputStream stream = code >= 400 ? conn.getErrorStream() : conn.getInputStream();
            String text = read(stream);
            return code + "\n" + text;
        } catch (Throwable error) {
            return "0\n" + error.getClass().getSimpleName() + ": " + error.getMessage();
        } finally {
            if (conn != null) conn.disconnect();
        }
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
            try { stream.close(); } catch (Throwable ignored) {}
        }
    }

    public static void spawnLane(int lane, String first, String last, String email,
                                 String password, String day, String month, String year,
                                 String gender) {
        MainActivity activity = MainActivity.INSTANCE;
        if (activity == null) return;
        activity.runOnUiThread(() -> activity.spawnLane(
                lane, first, last, email, password, day, month, year, gender));
    }

    public static void stopLane(int lane) {
        MainActivity activity = MainActivity.INSTANCE;
        if (activity == null) return;
        activity.runOnUiThread(() -> activity.stopLane(lane));
    }

    public static void enterCode(int lane, String code) {
        MainActivity activity = MainActivity.INSTANCE;
        if (activity == null) return;
        activity.runOnUiThread(() -> activity.enterCode(lane, code));
    }

    public static void log(int lane, String message) {
        MainActivity activity = MainActivity.INSTANCE;
        if (activity == null) return;
        activity.runOnUiThread(() -> activity.appendEngineLog(lane, message));
    }

    public static void stage(int lane, String stage) {
        MainActivity activity = MainActivity.INSTANCE;
        if (activity == null) return;
        activity.runOnUiThread(() -> activity.updateLaneStage(lane, stage, null));
    }

    public static void account(String json) {
        MainActivity activity = MainActivity.INSTANCE;
        if (activity == null) return;
        activity.runOnUiThread(() -> activity.addAccount(json));
    }

    public static void finished() {
        MainActivity activity = MainActivity.INSTANCE;
        if (activity == null) return;
        activity.runOnUiThread(activity::engineFinished);
    }

    public static void saveLane(int lane) {
        MainActivity activity = MainActivity.INSTANCE;
        if (activity == null) return;
        activity.runOnUiThread(() -> activity.saveLane(lane));
    }
}
