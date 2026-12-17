package com.veqxoo.liteforge;

import android.os.Handler;
import android.os.Looper;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicBoolean;

// Checks every UID in Accounts.xlsx against Facebook's public picture endpoint.
// Same test Chand uses: data.height -> alive, error payload -> dead, anything
// ambiguous -> unknown (kept). Dead rows are removed from the workbook.
final class AccountChecker {

    interface Callback {
        void onDone(Result result);
    }

    static final class Result {
        int total;
        int alive;
        int dead;
        int unknown;
        int removed;
        final Set<String> aliveUids = new LinkedHashSet<>();
        final Set<String> deadUids = new LinkedHashSet<>();
        String message = "";
    }

    private static final AtomicBoolean RUNNING = new AtomicBoolean(false);
    private static final ExecutorService WORKERS = Executors.newFixedThreadPool(8);
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final String ENDPOINT = "https://graph.facebook.com/";
    private static final String UA =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 "
                    + "(KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36";

    private AccountChecker() {}

    static boolean busy() {
        return RUNNING.get();
    }

    static void checkAsync(Callback callback) {
        if (!RUNNING.compareAndSet(false, true)) return;
        Thread runner = new Thread(() -> {
            Result result = new Result();
            try {
                run(result);
            } catch (Throwable error) {
                result.message = "check failed · " + error.getClass().getSimpleName()
                        + (error.getMessage() == null ? "" : ": " + error.getMessage());
            } finally {
                RUNNING.set(false);
            }
            if (callback != null) {
                MAIN.post(() -> callback.onDone(result));
            }
        }, "lf-account-check");
        runner.setDaemon(true);
        runner.start();
    }

    private static void run(Result result) throws Exception {
        List<String[]> rows = AccountSheet.rows();
        Map<String, String> uids = new LinkedHashMap<>();
        for (int i = 1; i < rows.size(); i++) {
            String[] row = rows.get(i);
            if (row == null || row.length == 0 || row[0] == null) continue;
            String uid = row[0].trim().split("\\|")[0].trim();
            if (!uid.isEmpty() && !uids.containsKey(uid)) uids.put(uid, uid);
        }
        result.total = uids.size();
        if (uids.isEmpty()) {
            result.message = "no accounts in " + AccountSheet.RELATIVE_PATH
                    + (AccountSheet.lastError().isEmpty() ? "" : " · " + AccountSheet.lastError());
            return;
        }
        List<String> list = new ArrayList<>(uids.keySet());
        List<Future<String>> futures = new ArrayList<>();
        for (String uid : list) {
            futures.add(WORKERS.submit(() -> checkOne(uid)));
        }
        Set<String> deadIds = new HashSet<>();
        for (int i = 0; i < list.size(); i++) {
            String state;
            try {
                state = futures.get(i).get();
            } catch (Throwable error) {
                state = "unknown";
            }
            String uid = list.get(i);
            if ("alive".equals(state)) {
                result.alive++;
                result.aliveUids.add(uid);
            } else if ("dead".equals(state)) {
                result.dead++;
                result.deadUids.add(uid);
                deadIds.add(uid);
            } else {
                result.unknown++;
            }
        }
        if (!deadIds.isEmpty()) {
            result.removed = AccountSheet.remove(deadIds);
        }
        result.message = "checked " + result.total + " · live " + result.alive
                + " · dead " + result.dead + " · unknown " + result.unknown
                + (result.removed > 0 ? " · removed " + result.removed : "");
    }

    private static String checkOne(String uid) {
        HttpURLConnection conn = null;
        try {
            if (uid.isEmpty()) return "dead";
            URL url = new URL(ENDPOINT + URLEncoder.encode(uid, "UTF-8") + "/picture?redirect=false");
            conn = (HttpURLConnection) url.openConnection();
            conn.setConnectTimeout(12000);
            conn.setReadTimeout(12000);
            conn.setInstanceFollowRedirects(true);
            conn.setRequestMethod("GET");
            conn.setRequestProperty("User-Agent", UA);
            conn.setRequestProperty("Accept", "application/json");
            int code = conn.getResponseCode();
            InputStream stream = code >= 400 ? conn.getErrorStream() : conn.getInputStream();
            String body = read(stream);
            JSONObject json = null;
            try {
                json = new JSONObject(body);
            } catch (Throwable ignored) {}
            if (json != null) {
                JSONObject data = json.optJSONObject("data");
                if (data != null && data.optInt("height", 0) > 0) return "alive";
                JSONObject error = json.optJSONObject("error");
                if (error != null) {
                    int errCode = error.optInt("code", 0);
                    String message = error.optString("message", "").toLowerCase();
                    if (errCode == 4 || errCode == 17 || errCode == 32 || errCode == 613
                            || message.contains("rate limit") || message.contains("temporarily")
                            || message.contains("try again") || message.contains("timeout")
                            || message.contains("reduce the amount")) {
                        return "unknown";
                    }
                    return "dead";
                }
            }
            return "unknown";
        } catch (Throwable error) {
            return "unknown";
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    private static String read(InputStream stream) {
        if (stream == null) return "";
        try (InputStream in = stream) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buffer = new byte[4096];
            int n;
            while ((n = in.read(buffer)) > 0) {
                out.write(buffer, 0, n);
                if (out.size() > 131072) break;
            }
            return out.toString(StandardCharsets.UTF_8.name());
        } catch (Throwable error) {
            return "";
        }
    }
}
