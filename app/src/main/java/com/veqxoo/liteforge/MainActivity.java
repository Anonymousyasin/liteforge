package com.veqxoo.liteforge;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.graphics.Typeface;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.webkit.CookieManager;
import android.webkit.WebView;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;
import android.widget.ViewFlipper;

import androidx.webkit.Profile;
import androidx.webkit.ProfileStore;
import androidx.webkit.WebViewFeature;

import org.json.JSONObject;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.LinkedList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Queue;

public final class MainActivity extends Activity implements LiteLane.Listener {

    public static volatile MainActivity INSTANCE;

    private static final String PREFS = "liteforge";
    private static final int MAX_LOG_LINES = 600;
    private static final long CHECK_INTERVAL_MS = 5L * 60L * 1000L;

    private EditText workersInput;
    private EditText targetInput;
    private EditText otpInput;
    private EditText passwordInput;
    private EditText checkPathInput;
    private TextView statusText;
    private View statusDot;
    private View statusChip;
    private TextView statMade;
    private TextView statLive;
    private TextView statFailed;
    private TextView statRate;
    private TextView statTime;
    private FrameLayout laneHost;
    private TextView lanePlaceholder;
    private TextView liveLaneLabel;
    private TextView laneEmpty;
    private LinearLayout laneList;
    private LinearLayout accountList;
    private TextView accountCount;
    private TextView accountEmpty;
    private TextView logText;
    private android.widget.ScrollView logScroll;
    private TextView profileStatus;
    private TextView exportBtn;
    private ViewFlipper flipper;
    private Button startBtn;
    private Button stopBtn;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Map<Integer, LiteLane> lanes = new LinkedHashMap<>();
    private final Map<Integer, String> laneEmails = new LinkedHashMap<>();
    private final Map<Integer, String> profileNames = new LinkedHashMap<>();
    private final Map<Integer, LaneRow> laneRows = new LinkedHashMap<>();
    private final List<JSONObject> accounts = new ArrayList<>();
    private final Queue<PendingLane> pendingLanes = new LinkedList<>();

    private SharedPreferences prefs;
    private boolean running;
    private boolean multiProfile;
    private long runStarted;
    private long runElapsed;
    private int selectedLane;

    private final Runnable statsTick = new Runnable() {
        @Override
        public void run() {
            refreshStats();
            handler.postDelayed(this, 650);
        }
    };

    private final Runnable checkTick = new Runnable() {
        @Override
        public void run() {
            if (AccountChecker.resolve(checkPath()).isFile() && !AccountChecker.busy()) {
                runChecker(true);
            }
            handler.postDelayed(this, CHECK_INTERVAL_MS);
        }
    };

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        INSTANCE = this;
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        setContentView(R.layout.activity_main);

        prefs = getSharedPreferences(PREFS, MODE_PRIVATE);
        bindViews();
        multiProfile = WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE);

        profileStatus.setText(multiProfile ? "isolated · per lane" : "shared · lanes queue");
        profileStatus.setTextColor(Color.parseColor(multiProfile ? "#8FA97A" : "#C9A36A"));

        workersInput.setText(String.valueOf(prefs.getInt("workers", 1)));
        targetInput.setText(String.valueOf(prefs.getInt("target", 10)));
        otpInput.setText(String.valueOf(prefs.getInt("otp", 240)));
        ensureStorageAccess();

        startBtn.setOnClickListener(v -> startRun());
        stopBtn.setOnClickListener(v -> stopRun());
        exportBtn.setOnClickListener(v -> exportAccounts());
        findViewById(R.id.checkBtn).setOnClickListener(v -> runChecker(false));
        findViewById(R.id.formatBtn).setOnClickListener(v -> openFormatter());
        checkPathInput.setText(prefs.getString("checkPath", AccountSheet.file().getAbsolutePath()));
        findViewById(R.id.clearLogBtn).setOnClickListener(v -> logText.setText(""));
        findViewById(R.id.wipeBtn).setOnClickListener(v -> confirmWipe());

        bindTab(R.id.tabLanes, 0);
        bindTab(R.id.tabAccounts, 1);
        bindTab(R.id.tabLog, 2);
        bindTab(R.id.tabSettings, 3);

        selectTab(0);
        updateStatus(false);
        updateEmptyState();
        handler.post(statsTick);
        handler.postDelayed(checkTick, CHECK_INTERVAL_MS);
    }

    private void bindViews() {
        workersInput = findViewById(R.id.workersInput);
        targetInput = findViewById(R.id.targetInput);
        otpInput = findViewById(R.id.otpInput);
        passwordInput = findViewById(R.id.passwordInput);
        checkPathInput = findViewById(R.id.checkPathInput);
        statusText = findViewById(R.id.statusText);
        statusDot = findViewById(R.id.statusDot);
        statusChip = findViewById(R.id.statusChip);
        statMade = findViewById(R.id.statMade);
        statLive = findViewById(R.id.statLive);
        statFailed = findViewById(R.id.statFailed);
        statRate = findViewById(R.id.statRate);
        statTime = findViewById(R.id.statTime);
        laneHost = findViewById(R.id.laneHost);
        lanePlaceholder = findViewById(R.id.lanePlaceholder);
        liveLaneLabel = findViewById(R.id.liveLaneLabel);
        laneEmpty = findViewById(R.id.laneEmpty);
        laneList = findViewById(R.id.laneList);
        accountList = findViewById(R.id.accountList);
        accountCount = findViewById(R.id.accountCount);
        accountEmpty = findViewById(R.id.accountEmpty);
        logText = findViewById(R.id.logText);
        logScroll = findViewById(R.id.logScroll);
        profileStatus = findViewById(R.id.profileStatus);
        exportBtn = findViewById(R.id.exportBtn);
        flipper = findViewById(R.id.flipper);
        startBtn = findViewById(R.id.startBtn);
        stopBtn = findViewById(R.id.stopBtn);
    }

    private void bindTab(int id, int index) {
        findViewById(id).setOnClickListener(v -> selectTab(index));
    }

    private void selectTab(int index) {
        flipper.setDisplayedChild(index);
        int[] texts = {R.id.tabLanesText, R.id.tabAccountsText, R.id.tabLogText, R.id.tabSettingsText};
        int[] indicators = {R.id.indLanes, R.id.indAccounts, R.id.indLog, R.id.indSettings};
        for (int i = 0; i < texts.length; i++) {
            TextView label = findViewById(texts[i]);
            label.setTextColor(Color.parseColor(i == index ? "#E06A3F" : "#6E6459"));
            findViewById(indicators[i]).setVisibility(i == index ? View.VISIBLE : View.INVISIBLE);
        }
    }

    private void startRun() {
        if (running) return;
        int workers = clamp(parseInt(workersInput, 1), 1, 16);
        int target = clamp(parseInt(targetInput, 10), 1, 9999999);
        int otp = clamp(parseInt(otpInput, 240), 30, 900);
        String fixedPassword = passwordInput.getText().toString().trim();

        workersInput.setText(String.valueOf(workers));
        targetInput.setText(String.valueOf(target));
        otpInput.setText(String.valueOf(otp));
        prefs.edit().putInt("workers", workers).putInt("target", target).putInt("otp", otp).apply();

        stopAllLanes();
        clearRunUi();

        int result = NativeEngine.start(workers, target, otp, fixedPassword);
        if (result != 0) {
            toast("engine busy · stop the old run first");
            return;
        }

        running = true;
        runStarted = System.currentTimeMillis();
        runElapsed = 0;
        statTime.setText("0:00");
        updateStatus(true);
        appendLog(0, "run started · " + workers + " lane" + (workers == 1 ? "" : "s")
                + " · target " + target + " · otp " + otp + "s"
                + " · password " + (fixedPassword.isEmpty() ? "random" : "custom"));
        if (!multiProfile && workers > 1) {
            toast("shared WebView profile · lanes run one at a time");
        }
        selectTab(0);
    }

    private void stopRun() {
        finishClock();
        running = false;
        NativeEngine.stop();
        stopAllLanes();
        updateStatus(false);
        appendLog(0, "run stopped · " + elapsedText(runElapsed));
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

    private void clearRunUi() {
        for (LaneRow row : laneRows.values()) laneList.removeView(row.wrap);
        laneRows.clear();
        laneEmails.clear();
        profileNames.clear();
        accounts.clear();
        accountList.removeAllViews();
        accountCount.setText("0");
        accountEmpty.setVisibility(View.VISIBLE);
        pendingLanes.clear();
        laneEmpty.setVisibility(View.VISIBLE);
        liveLaneLabel.setText("");
        statMade.setText("0");
        statLive.setText("0");
        statFailed.setText("0");
        statRate.setText("—");
        statTime.setText("0:00");
        runStarted = 0;
        runElapsed = 0;
    }

    private void updateStatus(boolean active) {
        statusText.setText(active ? "RUNNING" : "IDLE");
        statusText.setTextColor(Color.parseColor(active ? "#8FA97A" : "#9C9083"));
        statusDot.setBackgroundResource(active ? R.drawable.dot_run : R.drawable.dot_idle);
        statusChip.setBackgroundResource(active ? R.drawable.chip_run : R.drawable.chip_idle);
        startBtn.setEnabled(!active);
        startBtn.setAlpha(active ? 0.45f : 1f);
        stopBtn.setEnabled(active);
        stopBtn.setAlpha(active ? 1f : 0.45f);
    }

    private void refreshStats() {
        try {
            JSONObject stats = new JSONObject(NativeEngine.stats());
            int created = stats.optInt("created");
            int failed = stats.optInt("failed");
            int active = stats.optInt("active");
            int nativeRunning = stats.optInt("running");

            statMade.setText(String.valueOf(created));
            statLive.setText(String.valueOf(active));
            statFailed.setText(String.valueOf(failed));

            long seconds = Math.max(1, (System.currentTimeMillis() - runStarted) / 1000L);
            if (running && seconds > 4) {
                double rate = created * 60.0 / seconds;
                statRate.setText(String.format(Locale.US, "%.1f/m", rate));
            } else if (!running) {
                statRate.setText("—");
            }
            if (runStarted > 0) {
                long elapsed = running ? System.currentTimeMillis() - runStarted
                        : Math.max(0, runElapsed);
                statTime.setText(elapsedText(elapsed));
            }

            if (running && nativeRunning == 0 && active == 0) {
                finishClock();
                running = false;
                updateStatus(false);
                appendLog(0, "engine finished · " + created + " made · " + failed
                        + " failed · " + elapsedText(runElapsed));
                stopAllLanes();
            }
        } catch (Throwable ignored) {}
    }

    public void spawnLane(int lane, String first, String last, String email,
                          String password, String day, String month, String year, String gender) {
        laneEmails.put(lane, email);
        updateLaneStage(lane, "queued", email);

        if (!multiProfile && !lanes.isEmpty()) {
            pendingLanes.add(new PendingLane(lane, first, last, email, password,
                    day, month, year, gender));
            appendLog(lane, "queued · waiting for a free shared profile");
            return;
        }
        createLane(lane, first, last, email, password, day, month, year, gender);
    }

    private void createLane(int lane, String first, String last, String email,
                            String password, String day, String month, String year, String gender) {
        if (lanes.containsKey(lane)) return;

        Profile profile = null;
        String profileName = null;

        if (multiProfile) {
            profileName = "lf_" + lane + "_" + (System.currentTimeMillis() % 1000000L);
            try {
                ProfileStore store = ProfileStore.getInstance();
                store.getOrCreateProfile(profileName);
                profile = store.getProfile(profileName);
            } catch (Throwable error) {
                profileName = null;
                profile = null;
                appendLog(lane, "profile create failed · " + error.getClass().getSimpleName());
            }
        } else {
            CookieManager.getInstance().removeAllCookies(null);
            CookieManager.getInstance().flush();
        }

        LiteLane liteLane = new LiteLane(this, lane, first, last, email, password,
                day, month, year, gender, profile, profileName, this);
        lanes.put(lane, liteLane);
        if (profileName != null) profileNames.put(lane, profileName);

        try {
            liteLane.start();
            WebView view = liteLane.getView();
            if (view != null) {
                laneHost.addView(view, new FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.MATCH_PARENT));
            }
        } catch (Throwable error) {
            appendLog(lane, "lane create failed · " + error.getClass().getSimpleName());
            try {
                NativeEngine.laneEvent(lane, LiteLane.EV_FAILED, "lane create failed");
            } catch (Throwable ignored) {}
            removeLane(lane);
            return;
        }
        lanePlaceholder.setVisibility(View.GONE);
        selectLane(lane);
        updateEmptyState();
    }

    private void selectLane(int lane) {
        selectedLane = lane;
        for (Map.Entry<Integer, LiteLane> entry : lanes.entrySet()) {
            WebView view = entry.getValue().getView();
            if (view != null) {
                view.setVisibility(entry.getKey() == lane ? View.VISIBLE : View.INVISIBLE);
            }
        }
        String email = laneEmails.get(lane);
        liveLaneLabel.setText("lane " + String.format(Locale.US, "%02d", lane)
                + (email == null ? "" : " · " + email));
    }

    public void stopLane(int lane) {
        removeLane(lane);
    }

    private void removeLane(int lane) {
        LiteLane liteLane = lanes.remove(lane);
        if (liteLane != null) {
            WebView view = liteLane.getView();
            if (view != null) {
                laneHost.removeView(view);
            }
            liteLane.destroy();
        }
        String profileName = profileNames.remove(lane);
        if (profileName != null) {
            try {
                ProfileStore.getInstance().deleteProfile(profileName);
            } catch (Throwable ignored) {}
        }
        if (lanes.isEmpty()) {
            lanePlaceholder.setVisibility(View.VISIBLE);
            liveLaneLabel.setText("");
            selectNextPending();
        } else if (!lanes.containsKey(selectedLane)) {
            selectLane(lanes.keySet().iterator().next());
        }
        updateEmptyState();
    }

    private void selectNextPending() {
        if (!multiProfile && lanes.isEmpty() && !pendingLanes.isEmpty() && running) {
            PendingLane next = pendingLanes.poll();
            if (next != null) {
                createLane(next.lane, next.first, next.last, next.email, next.password,
                        next.day, next.month, next.year, next.gender);
            }
        }
    }

    @Override
    public void onLaneFinished(int lane) {
        removeLane(lane);
    }

    @Override
    public void onLaneCrashed(int lane) {
        appendLog(lane, "lane crashed · engine will retry");
        try {
            NativeEngine.laneEvent(lane, LiteLane.EV_FAILED, "renderer crashed");
        } catch (Throwable ignored) {}
        removeLane(lane);
    }

    public void enterCode(int lane, String code) {
        LiteLane liteLane = lanes.get(lane);
        if (liteLane != null) liteLane.enterCode(code);
    }

    public void saveLane(int lane) {
        LiteLane liteLane = lanes.get(lane);
        if (liteLane != null) liteLane.forceSave();
    }

    public void updateLaneStage(int lane, String stage, String email) {
        if (email != null) laneEmails.put(lane, email);
        LaneRow row = laneRows.get(lane);
        if (row == null) {
            row = buildLaneRow(lane);
            laneRows.put(lane, row);
            laneList.addView(row.wrap);
        }
        String emailValue = laneEmails.get(lane);
        if (emailValue != null) row.email.setText(emailValue);
        row.stage.setText(stage);
        row.stage.setTextColor(Color.parseColor(stageColor(stage)));
        row.state.setText(stateLabel(stage));
        row.state.setTextColor(Color.parseColor(stageColor(stage)));
        updateEmptyState();
    }

    private LaneRow buildLaneRow(int lane) {
        LinearLayout wrap = new LinearLayout(this);
        wrap.setOrientation(LinearLayout.VERTICAL);
        wrap.setClickable(true);
        wrap.setOnClickListener(v -> selectLane(lane));

        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(0, dp(12), 0, dp(12));

        TextView chip = new TextView(this);
        chip.setText(String.format(Locale.US, "%02d", lane));
        chip.setTextSize(10);
        chip.setTextColor(Color.parseColor("#C9A36A"));
        chip.setBackgroundResource(R.drawable.lane_chip);
        chip.setPadding(dp(8), dp(4), dp(8), dp(4));
        row.addView(chip);

        LinearLayout middle = new LinearLayout(this);
        middle.setOrientation(LinearLayout.VERTICAL);
        middle.setPadding(dp(12), 0, dp(8), 0);
        LinearLayout.LayoutParams middleParams = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        middle.setLayoutParams(middleParams);

        TextView stage = new TextView(this);
        stage.setTextSize(12);
        stage.setTextColor(Color.parseColor("#F1E7D8"));
        stage.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        middle.addView(stage);

        TextView email = new TextView(this);
        email.setTextSize(10);
        email.setTextColor(Color.parseColor("#9C9083"));
        email.setPadding(0, dp(2), 0, 0);
        middle.addView(email);
        row.addView(middle);

        TextView state = new TextView(this);
        state.setTextSize(9);
        state.setLetterSpacing(0.10f);
        state.setTextColor(Color.parseColor("#9C9083"));
        row.addView(state);

        View divider = new View(this);
        divider.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(1)));
        divider.setBackgroundColor(Color.parseColor("#2E2721"));

        wrap.addView(row);
        wrap.addView(divider);
        return new LaneRow(wrap, stage, email, state);
    }

    private String stageColor(String stage) {
        String value = stage == null ? "" : stage.toLowerCase(Locale.ROOT);
        if (value.contains("fail") || value.contains("reject")) return "#C05B4A";
        if (value.contains("confirm") || value.contains("code")) return "#E06A3F";
        if (value.contains("landed") || value.contains("confirmed")) return "#8FA97A";
        if (value.contains("queued")) return "#6E6459";
        return "#C9A36A";
    }

    private String stateLabel(String stage) {
        String value = stage == null ? "" : stage.toLowerCase(Locale.ROOT);
        if (value.contains("fail") || value.contains("reject")) return "FAIL";
        if (value.contains("landed") || value.contains("confirmed")) return "DONE";
        if (value.contains("confirm") || value.contains("code")) return "OTP";
        if (value.contains("queued")) return "WAIT";
        return "LIVE";
    }

    private void updateEmptyState() {
        boolean empty = lanes.isEmpty() && laneRows.isEmpty() && pendingLanes.isEmpty();
        laneEmpty.setVisibility(empty ? View.VISIBLE : View.GONE);
        if (lanes.isEmpty() && pendingLanes.isEmpty()) {
            lanePlaceholder.setVisibility(View.VISIBLE);
        }
    }

    public void appendEngineLog(int lane, String message) {
        appendLog(lane, message);
    }

    private void appendLog(int lane, String message) {
        String time = new SimpleDateFormat("HH:mm:ss", Locale.US).format(new Date());
        String tag = lane > 0 ? String.format(Locale.US, "%02d", lane) : "sys";
        String line = time + "  " + tag + "  " + message + "\n";
        String current = logText.getText().toString() + line;
        String[] lines = current.split("\n");
        if (lines.length > MAX_LOG_LINES) {
            StringBuilder trimmed = new StringBuilder();
            for (int i = lines.length - MAX_LOG_LINES; i < lines.length; i++) {
                trimmed.append(lines[i]).append('\n');
            }
            current = trimmed.toString();
        }
        logText.setText(current);
        logScroll.post(() -> logScroll.fullScroll(View.FOCUS_DOWN));
    }

    public void addAccount(String json) {
        try {
            JSONObject account = new JSONObject(json);
            accounts.add(account);
            accountEmpty.setVisibility(View.GONE);
            accountCount.setText(String.valueOf(accounts.size()));
            accountList.addView(buildAccountRow(account), 0);

            saveAccount(account);
        } catch (Throwable error) {
            appendLog(0, "account parse failed · " + error.getMessage());
        }
    }

    private void saveAccount(JSONObject account) {
        String uid = account.optString("uid", "");
        if (uid.isEmpty()) return;
        AccountSheet.appendAsync(uid, account.optString("password", ""),
                account.optString("twofa", ""), account.optString("cookies", ""),
                (ok, message) -> appendLog(0, "xlsx · uid " + uid + " · " + message));
    }

    private void ensureStorageAccess() {
        try {
            if (Build.VERSION.SDK_INT >= 30) {
                if (!Environment.isExternalStorageManager()) {
                    try {
                        Intent intent = new Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                                Uri.parse("package:" + getPackageName()));
                        startActivity(intent);
                    } catch (Throwable error) {
                        startActivity(new Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION));
                    }
                }
            } else if (Build.VERSION.SDK_INT >= 23
                    && checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE)
                    != PackageManager.PERMISSION_GRANTED) {
                requestPermissions(new String[]{Manifest.permission.WRITE_EXTERNAL_STORAGE}, 771);
            }
        } catch (Throwable ignored) {}
    }

    private View buildAccountRow(JSONObject account) {
        String email = account.optString("email", "");
        String password = account.optString("password", "");
        String uid = account.optString("uid", "");
        String status = account.optString("status", "created");
        String cookie = account.optString("cookies", "");

        LinearLayout wrap = new LinearLayout(this);
        wrap.setOrientation(LinearLayout.VERTICAL);
        wrap.setPadding(0, dp(11), 0, dp(11));
        wrap.setClickable(true);
        wrap.setOnClickListener(v -> {
            copyToClipboard(email + ":" + password, "account copied");
        });
        wrap.setOnLongClickListener(v -> {
            copyToClipboard(cookie.isEmpty() ? email + ":" + password : cookie, "cookies copied");
            return true;
        });

        LinearLayout top = new LinearLayout(this);
        top.setOrientation(LinearLayout.HORIZONTAL);
        top.setGravity(Gravity.CENTER_VERTICAL);

        TextView emailView = new TextView(this);
        emailView.setText(email.isEmpty() && !uid.isEmpty() ? "uid " + uid : email);
        emailView.setTextSize(12);
        emailView.setTextColor(Color.parseColor("#F1E7D8"));
        LinearLayout.LayoutParams emailParams = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        emailView.setLayoutParams(emailParams);
        top.addView(emailView);

        TextView statusView = new TextView(this);
        statusView.setText(status.toUpperCase(Locale.ROOT));
        statusView.setTextSize(8);
        statusView.setLetterSpacing(0.10f);
        statusView.setPadding(dp(7), dp(3), dp(7), dp(3));
        statusView.setBackgroundResource(R.drawable.lane_chip);
        statusView.setTextColor(Color.parseColor(accountColor(status)));
        top.addView(statusView);

        LinearLayout bottom = new LinearLayout(this);
        bottom.setOrientation(LinearLayout.HORIZONTAL);
        bottom.setPadding(0, dp(3), 0, 0);

        TextView passView = new TextView(this);
        passView.setText(password);
        passView.setTextSize(10);
        passView.setTextColor(Color.parseColor("#9C9083"));
        LinearLayout.LayoutParams passParams = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        passView.setLayoutParams(passParams);
        bottom.addView(passView);

        TextView uidView = new TextView(this);
        uidView.setText(uid.isEmpty() ? "" : "uid " + uid);
        uidView.setTextSize(9);
        uidView.setTextColor(Color.parseColor("#6E6459"));
        bottom.addView(uidView);

        View divider = new View(this);
        divider.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(1)));
        divider.setBackgroundColor(Color.parseColor("#2E2721"));

        wrap.addView(top);
        wrap.addView(bottom);
        wrap.addView(divider);
        return wrap;
    }

    private String accountColor(String status) {
        switch (status == null ? "" : status) {
            case "confirmed": return "#8FA97A";
            case "created": return "#C9A36A";
            case "unconfirmed": return "#E06A3F";
            case "imported": return "#C9A36A";
            default: return "#C05B4A";
        }
    }

    private String checkPath() {
        String path = checkPathInput == null ? "" : checkPathInput.getText().toString().trim();
        if (path.isEmpty()) path = AccountSheet.file().getAbsolutePath();
        return path;
    }

    private void runChecker(boolean quiet) {
        if (AccountChecker.busy()) {
            if (!quiet) toast("check already running");
            return;
        }
        String path = checkPath();
        prefs.edit().putString("checkPath", path).apply();
        appendLog(0, "checker · reading " + path);
        AccountChecker.checkAsync(path, result -> {
            appendLog(0, "checker · " + result.message);
            for (String dead : result.deadUids) appendLog(0, "checker · dead " + dead);
            if (result.removed > 0) {
                accounts.removeIf(account -> result.deadUids.contains(
                        account.optString("uid", "").trim().split("\\|")[0].trim()));
                accountList.removeAllViews();
                for (int i = accounts.size() - 1; i >= 0; i--) {
                    accountList.addView(buildAccountRow(accounts.get(i)));
                }
                accountCount.setText(String.valueOf(accounts.size()));
                accountEmpty.setVisibility(accounts.isEmpty() ? View.VISIBLE : View.GONE);
            }
            if (!quiet) toast(result.message);
        });
    }

    private void exportAccounts() {
        if (accounts.isEmpty()) {
            toast("no accounts yet");
            return;
        }
        StringBuilder out = new StringBuilder();
        for (JSONObject account : accounts) {
            out.append(account.optString("email")).append(':')
                    .append(account.optString("password")).append(':')
                    .append(account.optString("uid")).append(':')
                    .append(account.optString("status")).append('\n');
        }
        copyToClipboard(out.toString(), "copied " + accounts.size() + " accounts");
    }

    private void confirmWipe() {
        new AlertDialog.Builder(this)
                .setTitle("wipe lane profiles?")
                .setMessage("Clears every isolated WebView cookie jar created by LiteForge.")
                .setNegativeButton("cancel", null)
                .setPositiveButton("wipe", (dialog, which) -> wipeProfiles())
                .show();
    }

    private void wipeProfiles() {
        int removed = 0;
        try {
            ProfileStore store = ProfileStore.getInstance();
            for (String name : store.getAllProfileNames()) {
                if (name != null && name.startsWith("lf_")) {
                    if (store.deleteProfile(name)) removed++;
                }
            }
        } catch (Throwable ignored) {}
        try {
            CookieManager.getInstance().removeAllCookies(null);
            CookieManager.getInstance().flush();
        } catch (Throwable ignored) {}
        toast("wiped " + removed + " profiles");
    }

    public void engineFinished() {
        if (!running && lanes.isEmpty()) return;
        finishClock();
        running = false;
        updateStatus(false);
        appendLog(0, "engine finished · " + elapsedText(runElapsed));
        stopAllLanes();
        autoCheck();
    }

    private void autoCheck() {
        if (!AccountChecker.resolve(checkPath()).isFile()) return;
        if (AccountChecker.busy()) return;
        handler.postDelayed(() -> runChecker(true), 2500);
    }

    private void openFormatter() {
        EditText input = new EditText(this);
        input.setHint("uid|pass|2fa|cookies  or  uid-pass-cookies · one per line");
        input.setTextColor(Color.parseColor("#F1E7D8"));
        input.setHintTextColor(Color.parseColor("#6E6459"));
        input.setTextSize(11);
        input.setTypeface(Typeface.MONOSPACE);
        input.setMinLines(6);
        input.setGravity(Gravity.TOP | Gravity.START);
        input.setBackgroundResource(R.drawable.inset);
        int pad = dp(10);
        input.setPadding(pad, pad, pad, pad);
        FrameLayout wrap = new FrameLayout(this);
        wrap.setPadding(dp(16), dp(8), dp(16), 0);
        wrap.addView(input, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(220)));
        new AlertDialog.Builder(this)
                .setTitle("format accounts")
                .setView(wrap)
                .setNegativeButton("cancel", null)
                .setPositiveButton("append", (dialog, which) -> formatAccounts(input.getText().toString()))
                .show();
    }

    private void formatAccounts(String text) {
        new Thread(() -> {
            int ok = 0;
            int bad = 0;
            List<String[]> added = new ArrayList<>();
            for (String line : text.split("\n")) {
                String[] row = AccountFormat.parseLine(line);
                if (row == null) {
                    if (!line.trim().isEmpty()) bad++;
                    continue;
                }
                if (AccountSheet.append(row[0], row[1], row[2], row[3])) {
                    ok++;
                    added.add(row);
                } else {
                    bad++;
                }
            }
            final int fOk = ok;
            final int fBad = bad;
            List<String[]> fAdded = added;
            runOnUiThread(() -> {
                for (String[] row : fAdded) addFormattedRow(row);
                appendLog(0, "formatter · " + fOk + " appended"
                        + (fBad > 0 ? " · " + fBad + " skipped" : ""));
                toast(fOk + " accounts formatted");
            });
        }, "lf-format").start();
    }

    private void addFormattedRow(String[] row) {
        try {
            JSONObject account = new JSONObject();
            account.put("uid", row[0]);
            account.put("password", row[1]);
            account.put("twofa", row[2]);
            account.put("cookies", row[3]);
            account.put("status", "imported");
            accounts.add(account);
            accountList.addView(buildAccountRow(account), 0);
            accountCount.setText(String.valueOf(accounts.size()));
            accountEmpty.setVisibility(View.GONE);
        } catch (Throwable ignored) {}
    }

    private void stopAllLanes() {
        pendingLanes.clear();
        List<Integer> ids = new ArrayList<>(lanes.keySet());
        for (Integer lane : ids) {
            LiteLane liteLane = lanes.remove(lane);
            if (liteLane != null) {
                WebView view = liteLane.getView();
                if (view != null) laneHost.removeView(view);
                liteLane.destroy();
            }
            String profileName = profileNames.remove(lane);
            if (profileName != null) {
                try {
                    ProfileStore.getInstance().deleteProfile(profileName);
                } catch (Throwable ignored) {}
            }
        }
        lanePlaceholder.setVisibility(View.VISIBLE);
        liveLaneLabel.setText("");
        updateEmptyState();
    }

    private void copyToClipboard(String text, String toast) {
        ClipboardManager manager = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
        manager.setPrimaryClip(ClipData.newPlainText("liteforge", text));
        toast(toast);
    }

    private void toast(String text) {
        Toast.makeText(this, text, Toast.LENGTH_SHORT).show();
    }

    private int parseInt(EditText input, int fallback) {
        try {
            String value = input.getText().toString().trim();
            return value.isEmpty() ? fallback : Integer.parseInt(value);
        } catch (Throwable ignored) {
            return fallback;
        }
    }

    private int clamp(int value, int min, int max) {
        return Math.max(min, Math.min(max, value));
    }

    private int dp(int value) {
        return Math.round(getResources().getDisplayMetrics().density * value);
    }

    @Override
    protected void onDestroy() {
        if (INSTANCE == this) INSTANCE = null;
        NativeEngine.shutdown();
        stopAllLanes();
        handler.removeCallbacksAndMessages(null);
        super.onDestroy();
    }

    private static final class LaneRow {
        final LinearLayout wrap;
        final TextView stage;
        final TextView email;
        final TextView state;

        LaneRow(LinearLayout wrap, TextView stage, TextView email, TextView state) {
            this.wrap = wrap;
            this.stage = stage;
            this.email = email;
            this.state = state;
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
