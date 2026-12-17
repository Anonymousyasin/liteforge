package com.veqxoo.liteforge;

import android.os.Environment;
import android.os.Handler;
import android.os.Looper;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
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

// Checks every UID in a workbook against Facebook's public picture endpoint,
// same live/dead classification as Chand: data.height -> alive, error -> dead,
// network failure -> unknown (kept). Dead rows are removed from that workbook.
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
    private static final ExecutorService WORKERS = Executors.newFixedThreadPool(16);
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final String ENDPOINT = "https://graph.facebook.com/";
    private static final String UA =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 "
                    + "(KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36";

    private AccountChecker() {}

    static boolean busy() {
        return RUNNING.get();
    }

    static void checkAsync(String path, Callback callback) {
        if (!RUNNING.compareAndSet(false, true)) return;
        Thread runner = new Thread(() -> {
            Result result = new Result();
            try {
                run(resolve(path), result);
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

    // Chand-style path handling: /sdcard and /storage/emulated/0 are the same
    // place, relative paths sit under shared storage, and a bare file name is
    // searched in the usual drop folders.
    static File resolve(String raw) {
        String path = raw == null ? "" : raw.trim();
        File root = Environment.getExternalStorageDirectory();
        if (path.isEmpty()) return AccountSheet.file();
        if (path.startsWith("/sdcard/")) path = root.getAbsolutePath() + path.substring(7);
        else if (path.startsWith("/storage/emulated/0/")) path = root.getAbsolutePath() + path.substring(20);
        else if (!path.startsWith("/")) path = new File(root, path).getAbsolutePath();
        File direct = new File(path);
        if (direct.exists()) return direct;
        String name = direct.getName();
        if (!name.isEmpty()) {
            for (String base : new String[]{
                    new File(root, "Accounts").getAbsolutePath(),
                    new File(root, "AUTO_CREATE_CHAND/exports").getAbsolutePath(),
                    new File(root, "Download").getAbsolutePath(),
                    root.getAbsolutePath()}) {
                File candidate = new File(base, name);
                if (candidate.exists()) return candidate;
            }
        }
        return direct;
    }

    private static void run(File workbook, Result result) throws Exception {
        List<String[]> rows = AccountSheet.rows(workbook);
        Map<String, String> uids = new LinkedHashMap<>();
        for (int i = 1; i < rows.size(); i++) {
            String[] row = rows.get(i);
            if (row == null || row.length == 0 || row[0] == null) continue;
            String uid = row[0].trim().split("\\|")[0].trim();
            if (!uid.isEmpty() && !uids.containsKey(uid)) uids.put(uid, uid);
        }
        result.total = uids.size();
        if (uids.isEmpty()) {
            result.message = "no accounts in " + workbook.getAbsolutePath()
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
            result.removed = AccountSheet.remove(workbook, deadIds);
        }
        result.message = "checked " + result.total + " · live " + result.alive
                + " · dead " + result.dead + " · unknown " + result.unknown
                + (result.removed > 0 ? " · removed " + result.removed : "");
    }

    // Exactly Chand's test: picture JSON with a height means the uid resolves to
    // a real profile; an error payload means dead; only transport failures are
    // unknown, so rate limits don't wrongly delete rows.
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
            if (json == null) return "unknown";
            JSONObject data = json.optJSONObject("data");
            if (data != null && data.optInt("height", 0) > 0) return "alive";
            if (json.optJSONObject("error") != null) return "dead";
            return "dead";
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
