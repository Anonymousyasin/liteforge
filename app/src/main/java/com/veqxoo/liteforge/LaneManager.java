package com.veqxoo.liteforge;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.webkit.CookieManager;
import android.webkit.WebView;

import androidx.webkit.Profile;
import androidx.webkit.ProfileStore;
import androidx.webkit.WebViewFeature;

import org.json.JSONObject;

import java.text.SimpleDateFormat;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;

// Process-scoped owner of the native run and lane WebViews.
// Survives activity teardown so the engine keeps working in the background.
public final class LaneManager implements LiteLane.Listener {

    public interface Listener {
        default void onRunningChanged(boolean running) {}

        default void onLaneStage(int lane, String stage, String email) {}

        default void onLaneRemoved(int lane) {}

        default void onLog(int lane, String line) {}

        default void onAccount(JSONObject account) {}

        default void onAccountsChanged() {}

        default void onPreviewChanged() {}
    }

    public static final class LaneInfo {
        public final int lane;
        public final String stage;
        public final String email;

        LaneInfo(int lane, String stage, String email) {
            this.lane = lane;
            this.stage = stage;
            this.email = email;
        }
    }

    private static final String PREFS = "liteforge";
    private static final int MAX_LOG_LINES = 600;
    private static final LaneManager INSTANCE = new LaneManager();

    public static LaneManager get() {
        return INSTANCE;
    }

    private final Handler main = new Handler(Looper.getMainLooper());
    private final Map<Integer, LiteLane> lanes = new LinkedHashMap<>();
    private final Map<Integer, PendingLane> pending = new LinkedHashMap<>();
    private final Map<Integer, String> emails = new LinkedHashMap<>();
    private final Map<Integer, String> stages = new LinkedHashMap<>();
    private final Map<Integer, String> profileNames = new LinkedHashMap<>();
    private final List<JSONObject> accounts = new ArrayList<>();
    private final ArrayDeque<String> logRing = new ArrayDeque<>();
    private final CopyOnWriteArrayList<Listener> listeners = new CopyOnWriteArrayList<>();

    private Context app;
    private SharedPreferences prefs;
    private boolean running;
    private boolean pumping;
    private boolean resuming;
    private boolean multiProfile;
    private long runStarted;
    private long runElapsed;
    private int workers = 1;
    private int target = 10;
    private int otp = 240;
    private String password = "";

    private LaneManager() {}

    public void init(Context context) {
        if (app != null) return;
        app = context.getApplicationContext();
        prefs = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        multiProfile = WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE);
        running = false;
        boolean phoneMode = prefs.getBoolean("phoneMode", false);
        EngineBridge.configureNumbers(phoneMode, phoneMode ? numberStatePath() : "",
                phoneMode ? numberListPath() : "");
    }

    private String numberListPath() {
        if (prefs == null) return "";
        return prefs.getString("numberListPath", "").trim();
    }

    private String numberStatePath() {
        if (app == null) return "";
        return new java.io.File(app.getFilesDir(), "number_pool.jsonl").getAbsolutePath();
    }

    public void addListener(Listener listener) {
        if (listener != null && !listeners.contains(listener)) listeners.add(listener);
    }

    public void removeListener(Listener listener) {
        listeners.remove(listener);
    }

    public boolean running() {
        return running;
    }

    public boolean multiProfile() {
        return multiProfile;
    }

    public long runStarted() {
        return runStarted;
    }

    public long runElapsed() {
        return runElapsed;
    }

    public void startRun(int workers, int target, int otp, String password) {
        ensureMain();
        if (app == null) return;
        if (running) return;
        int safeWorkers = Math.max(1, Math.min(16, workers));
        int safeTarget = Math.max(1, Math.min(9999999, target));
        int safeOtp = Math.max(30, Math.min(900, otp));
        this.workers = safeWorkers;
        this.target = safeTarget;
        this.otp = safeOtp;
        this.password = password == null ? "" : password;
        boolean phoneMode = prefs.getBoolean("phoneMode", false);
        EngineBridge.configureNumbers(phoneMode, phoneMode ? numberStatePath() : "",
                phoneMode ? numberListPath() : "");

        stopAllLanes();
        emails.clear();
        stages.clear();
        profileNames.clear();
        accounts.clear();
        for (Listener listener : listeners) listener.onAccountsChanged();

        int result = NativeEngine.start(safeWorkers, safeTarget, safeOtp, this.password);
        if (result != 0) {
            logLine(0, "engine busy · stop the old run first");
            return;
        }

        running = true;
        runStarted = System.currentTimeMillis();
        runElapsed = 0;
        prefs.edit()
                .putBoolean("active", true)
                .putInt("runWorkers", safeWorkers)
                .putInt("runTarget", safeTarget)
                .putInt("runOtp", safeOtp)
                .putString("runPassword", this.password)
                .apply();
        String modeLabel = phoneMode
                ? (numberListPath().isEmpty() ? "numbers" : "custom numbers")
                : "mailbox";
        logLine(0, "run started · " + safeWorkers + " lane" + (safeWorkers == 1 ? "" : "s")
                + " · target " + safeTarget + " · " + modeLabel
                + " · otp " + safeOtp
                + "s · password " + (this.password.isEmpty() ? "random" : "custom"));
        if (!multiProfile && safeWorkers > 1) {
            logLine(0, "shared WebView profile · lanes run one at a time");
        }
        for (Listener listener : listeners) listener.onRunningChanged(true);
        if (!resuming) ForgeService.start(app);
    }

    public void resumeFromService() {
        ensureMain();
        if (app == null || running) return;
        if (!prefs.getBoolean("active", false)) return;
        resuming = true;
        try {
            startRun(prefs.getInt("runWorkers", 1), prefs.getInt("runTarget", 10),
                    prefs.getInt("runOtp", 240), prefs.getString("runPassword", ""));
        } finally {
            resuming = false;
        }
    }

    public void stopRun() {
        ensureMain();
        finishClock();
        running = false;
        pending.clear();
        NativeEngine.stop();
        stopAllLanes();
        if (app != null) {
            prefs.edit().putBoolean("active", false).apply();
            ForgeService.stop(app);
        }
        logLine(0, "run stopped · " + elapsedText(runElapsed));
        for (Listener listener : listeners) listener.onRunningChanged(false);
    }

    public void engineFinished() {
        ensureMain();
        if (!running && lanes.isEmpty()) return;
        finishClock();
        running = false;
        pending.clear();
        stopAllLanes();
        if (app != null) {
            prefs.edit().putBoolean("active", false).apply();
            ForgeService.stop(app);
        }
        logLine(0, "engine finished · " + elapsedText(runElapsed));
        for (Listener listener : listeners) listener.onRunningChanged(false);
    }

    public void spawnLane(int lane, String first, String last, String email,
                          String password, String day, String month, String year,
                          String gender) {
        ensureMain();
        if (!running) return;
        emails.put(lane, email);
        stages.put(lane, "queued");
        notifyStage(lane, "queued", email);
        pending.put(lane, new PendingLane(lane, first, last, email, password,
                day, month, year, gender));
        pump();
    }

    public void stopLane(int lane) {
        ensureMain();
        pending.remove(lane);
        removeLane(lane);
    }

    public void enterCode(int lane, String code) {
        ensureMain();
        LiteLane liteLane = lanes.get(lane);
        if (liteLane != null) liteLane.enterCode(code);
    }

    public void saveLane(int lane) {
        ensureMain();
        LiteLane liteLane = lanes.get(lane);
        if (liteLane != null) liteLane.forceSave();
    }

    public void stage(int lane, String stage) {
        ensureMain();
        stages.put(lane, stage);
        notifyStage(lane, stage, emails.get(lane));
    }

    public void log(int lane, String message) {
        ensureMain();
        logLine(lane, message);
    }

    public void addAccount(String json) {
        ensureMain();
        try {
            JSONObject account = new JSONObject(json);
            accounts.add(account);
            for (Listener listener : listeners) listener.onAccount(account);
            String uid = account.optString("uid", "");
            if (uid.isEmpty()) return;
            AccountSheet.appendAsync(uid, account.optString("password", ""),
                    account.optString("twofa", ""), account.optString("cookies", ""),
                    (ok, message) -> logLine(0, "xlsx · uid " + uid + " · " + message));
            AccountSync.push(app, account);
        } catch (Throwable error) {
            logLine(0, "account parse failed · " + error.getMessage());
        }
    }

    public void addFormattedRow(String[] row) {
        ensureMain();
        try {
            JSONObject account = new JSONObject();
            account.put("uid", row[0]);
            account.put("password", row[1]);
            account.put("twofa", row[2]);
            account.put("cookies", row[3]);
            account.put("status", "imported");
            accounts.add(account);
            for (Listener listener : listeners) listener.onAccount(account);
        } catch (Throwable ignored) {
        }
    }

    public void removeAccounts(Set<String> uids) {
        ensureMain();
        if (uids == null || uids.isEmpty()) return;
        boolean changed = accounts.removeIf(account -> {
            String uid = account.optString("uid", "").trim();
            String key = uid.split("\\|")[0].trim();
            return uids.contains(key);
        });
        if (changed) {
            for (Listener listener : listeners) listener.onAccountsChanged();
        }
    }

    public List<JSONObject> accountsSnapshot() {
        return new ArrayList<>(accounts);
    }

    public List<LaneInfo> laneInfos() {
        List<Integer> ids = new ArrayList<>(stages.keySet());
        ids.sort(Integer::compareTo);
        List<LaneInfo> out = new ArrayList<>();
        for (Integer id : ids) {
            out.add(new LaneInfo(id, stages.get(id), emails.get(id)));
        }
        return out;
    }

    public WebView laneView(int lane) {
        LiteLane liteLane = lanes.get(lane);
        return liteLane == null ? null : liteLane.getView();
    }

    public boolean hasLane(int lane) {
        return lanes.containsKey(lane);
    }

    public String logText() {
        StringBuilder builder = new StringBuilder();
        synchronized (logRing) {
            for (String line : logRing) builder.append(line).append('\n');
        }
        return builder.toString();
    }

    public String statsJson() {
        return NativeEngine.stats();
    }

    public void clearLog() {
        synchronized (logRing) {
            logRing.clear();
        }
    }

    @Override
    public void onLaneFinished(int lane) {
        ensureMain();
        main.post(() -> removeLane(lane));
    }

    @Override
    public void onLaneCrashed(int lane) {
        ensureMain();
        main.post(() -> {
            logLine(lane, "lane crashed · engine will retry");
            try {
                NativeEngine.laneEvent(lane, LiteLane.EV_FAILED, "renderer crashed");
            } catch (Throwable ignored) {
            }
            removeLane(lane);
        });
    }

    private void pump() {
        ensureMain();
        if (!running || pumping) return;
        if (!multiProfile) {
            if (!lanes.isEmpty()) return;
            PendingLane next = firstPending();
            if (next == null) return;
            pending.remove(next.lane);
            createLane(next);
            return;
        }
        pumping = true;
        try {
            for (PendingLane next : new ArrayList<>(pending.values())) {
                pending.remove(next.lane);
                createLane(next);
            }
        } finally {
            pumping = false;
        }
    }

    private PendingLane firstPending() {
        for (PendingLane value : pending.values()) return value;
        return null;
    }

    private void createLane(PendingLane value) {
        if (lanes.containsKey(value.lane)) return;
        if (!running) return;
        Profile profile = null;
        String profileName = null;
        if (multiProfile) {
            profileName = "lf_" + value.lane + "_" + (System.currentTimeMillis() % 1000000L);
            try {
                ProfileStore store = ProfileStore.getInstance();
                store.getOrCreateProfile(profileName);
                profile = store.getProfile(profileName);
            } catch (Throwable error) {
                profileName = null;
                profile = null;
                logLine(value.lane, "profile create failed · "
                        + error.getClass().getSimpleName());
            }
        } else {
            try {
                CookieManager.getInstance().removeAllCookies(null);
                CookieManager.getInstance().flush();
            } catch (Throwable ignored) {
            }
        }

        LiteLane liteLane = new LiteLane(app, value.lane, value.first, value.last,
                value.email, value.password, value.day, value.month, value.year,
                value.gender, profile, profileName, this);
        lanes.put(value.lane, liteLane);
        if (profileName != null) profileNames.put(value.lane, profileName);
        try {
            liteLane.start();
        } catch (Throwable error) {
            logLine(value.lane, "lane create failed · " + error.getClass().getSimpleName());
            try {
                NativeEngine.laneEvent(value.lane, LiteLane.EV_FAILED, "lane create failed");
            } catch (Throwable ignored) {
            }
            removeLane(value.lane);
            return;
        }
        stages.put(value.lane, "opening");
        notifyStage(value.lane, "opening", value.email);
        logLine(value.lane, "lane live · " + value.email);
        for (Listener listener : listeners) listener.onPreviewChanged();
    }

    private void removeLane(int lane) {
        LiteLane liteLane = lanes.remove(lane);
        if (liteLane != null) liteLane.destroy();
        String profileName = profileNames.remove(lane);
        if (profileName != null) {
            try {
                ProfileStore.getInstance().deleteProfile(profileName);
            } catch (Throwable ignored) {
            }
        }
        for (Listener listener : listeners) listener.onLaneRemoved(lane);
        pump();
    }

    private void stopAllLanes() {
        for (Integer lane : new ArrayList<>(lanes.keySet())) {
            LiteLane liteLane = lanes.remove(lane);
            if (liteLane != null) liteLane.destroy();
            String profileName = profileNames.remove(lane);
            if (profileName != null) {
                try {
                    ProfileStore.getInstance().deleteProfile(profileName);
                } catch (Throwable ignored) {
                }
            }
            for (Listener listener : listeners) listener.onLaneRemoved(lane);
        }
        pending.clear();
        for (Listener listener : listeners) listener.onPreviewChanged();
    }

    private void notifyStage(int lane, String stage, String email) {
        for (Listener listener : listeners) listener.onLaneStage(lane, stage, email);
    }

    private void logLine(int lane, String message) {
        String time = new SimpleDateFormat("HH:mm:ss", Locale.US).format(new Date());
        String tag = lane > 0 ? String.format(Locale.US, "%02d", lane) : "sys";
        String line = time + "  " + tag + "  " + message;
        synchronized (logRing) {
            logRing.addLast(line);
            while (logRing.size() > MAX_LOG_LINES) logRing.removeFirst();
        }
        Log.d("LiteForge", line);
        for (Listener listener : listeners) listener.onLog(lane, line);
    }

    private void finishClock() {
        if (runStarted > 0) runElapsed = System.currentTimeMillis() - runStarted;
    }

    private String elapsedText(long ms) {
        long total = Math.max(0, ms) / 1000L;
        long hours = total / 3600;
        long minutes = (total % 3600) / 60;
        long seconds = total % 60;
        if (hours > 0) return String.format(Locale.US, "%d:%02d:%02d", hours, minutes, seconds);
        return String.format(Locale.US, "%d:%02d", minutes, seconds);
    }

    private void ensureMain() {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            throw new IllegalStateException("LaneManager touched off the main thread");
        }
    }

    private static final class PendingLane {
        final int lane;
        final String first;
        final String last;
        final String email;
        final String password;
        final String day;
        final String month;
        final String year;
        final String gender;

        PendingLane(int lane, String first, String last, String email, String password,
                    String day, String month, String year, String gender) {
            this.lane = lane;
            this.first = first;
            this.last = last;
            this.email = email;
            this.password = password;
            this.day = day;
            this.month = month;
            this.year = year;
            this.gender = gender;
        }
    }
}
