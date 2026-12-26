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
import android.os.PowerManager;
import android.provider.Settings;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.webkit.WebView;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;
import android.widget.ViewFlipper;

import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileReader;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

public final class MainActivity extends Activity implements LaneManager.Listener {

    public static volatile MainActivity INSTANCE;

    private static final String PREFS = "liteforge";
    private static final int MAX_LOG_LINES = 600;
    private static final long CHECK_INTERVAL_MS = 5L * 60L * 1000L;
    private static final int REQ_NOTIFY = 772;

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
    private TextView floatBtn;
    private TextView accessStatus;
    private TextView adminBtn;
    private TextView versionLabel;
    private TextView tgSendBtn;
    private TextView batteryBtn;
    private ViewFlipper flipper;
    private Button startBtn;
    private Button stopBtn;
    private CheckBox phoneModeCheck;
    private EditText numberListPathInput;
    private TextView mailboxStatus;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Map<Integer, LaneRow> laneRows = new LinkedHashMap<>();
    private final Map<Integer, String> laneEmails = new LinkedHashMap<>();

    private LaneManager manager;
    private SharedPreferences prefs;
    private boolean multiProfile;
    private int selectedLane;
    private boolean resumed;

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

    private final Runnable mailboxStatusTick = new Runnable() {
        @Override
        public void run() {
            updateMailboxStatusNow(phoneModeCheck != null && phoneModeCheck.isChecked());
        }
    };

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        INSTANCE = this;
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        setContentView(R.layout.activity_main);

        manager = LaneManager.get();
        manager.init(getApplicationContext());
        manager.addListener(this);
        prefs = getSharedPreferences(PREFS, MODE_PRIVATE);
        bindViews();
        multiProfile = manager.multiProfile();

        profileStatus.setText(multiProfile ? "isolated · per lane" : "shared · lanes queue");
        profileStatus.setTextColor(Color.parseColor(multiProfile ? "#8FA97A" : "#C9A36A"));

        workersInput.setText(String.valueOf(prefs.getInt("workers", 1)));
        targetInput.setText(String.valueOf(prefs.getInt("target", 10)));
        otpInput.setText(String.valueOf(prefs.getInt("otp", 240)));
        checkPathInput.setText(prefs.getString("checkPath", AccountSheet.file().getAbsolutePath()));
        numberListPathInput.setText(prefs.getString("numberListPath", ""));

        startBtn.setOnClickListener(v -> startRun());
        stopBtn.setOnClickListener(v -> manager.stopRun());
        exportBtn.setOnClickListener(v -> exportAccounts());
        findViewById(R.id.checkBtn).setOnClickListener(v -> runChecker(false));
        findViewById(R.id.formatBtn).setOnClickListener(v -> openFormatter());
        findViewById(R.id.clearLogBtn).setOnClickListener(v -> {
            logText.setText("");
            manager.clearLog();
        });
        findViewById(R.id.wipeBtn).setOnClickListener(v -> confirmWipe());
        phoneModeCheck.setChecked(prefs.getBoolean("phoneMode", false));
        updateMailboxStatus(phoneModeCheck.isChecked());
        phoneModeCheck.setOnCheckedChangeListener((button, checked) -> {
            prefs.edit().putBoolean("phoneMode", checked).apply();
            updateMailboxStatus(checked);
        });
        numberListPathInput.addTextChangedListener(new android.text.TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {}
            @Override public void afterTextChanged(android.text.Editable s) {
                if (prefs != null) {
                    prefs.edit().putString("numberListPath", s == null ? "" : s.toString().trim()).apply();
                }
                updateMailboxStatus(phoneModeCheck != null && phoneModeCheck.isChecked());
            }
        });
        CheckBox pfpCheck = findViewById(R.id.pfpCheck);
        pfpCheck.setChecked(prefs.getBoolean("pfp", true));
        pfpCheck.setOnCheckedChangeListener((button, checked) ->
                prefs.edit().putBoolean("pfp", checked).apply());
        floatBtn.setOnClickListener(v -> openFloating());
        tgSendBtn.setOnClickListener(v -> sendWorkbook());
        batteryBtn.setOnClickListener(v -> disableBatteryLimits());
        adminBtn.setOnClickListener(v -> openAdmin());
        versionLabel.setOnLongClickListener(v -> {
            openAdmin();
            return true;
        });

        bindTab(R.id.tabLanes, 0);
        bindTab(R.id.tabAccounts, 1);
        bindTab(R.id.tabLog, 2);
        bindTab(R.id.tabSettings, 3);

        selectTab(0);
        logText.setText(manager.logText());
        rebuildLaneRows();
        rebuildAccounts();
        updateStatus(manager.running());
        attachPreview();

        ensureStorageAccess();
        requestNotificationPermission();
        handler.post(this::maybeGate);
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
        floatBtn = findViewById(R.id.floatBtn);
        accessStatus = findViewById(R.id.accessStatus);
        adminBtn = findViewById(R.id.adminBtn);
        versionLabel = findViewById(R.id.versionLabel);
        tgSendBtn = findViewById(R.id.tgSendBtn);
        batteryBtn = findViewById(R.id.batteryBtn);
        flipper = findViewById(R.id.flipper);
        startBtn = findViewById(R.id.startBtn);
        stopBtn = findViewById(R.id.stopBtn);
        phoneModeCheck = findViewById(R.id.phoneModeCheck);
        numberListPathInput = findViewById(R.id.numberListPathInput);
        mailboxStatus = findViewById(R.id.mailboxStatus);
    }

    private void updateMailboxStatus(boolean phoneMode) {
        if (mailboxStatus == null) return;
        handler.removeCallbacks(mailboxStatusTick);
        if (!phoneMode) {
            mailboxStatus.setText("grabmail.io");
            return;
        }
        String listPath = numberListPathInput == null ? "" : numberListPathInput.getText().toString().trim();
        if (listPath.isEmpty()) {
            mailboxStatus.setText("generated numbers · 245 formats");
            return;
        }
        mailboxStatus.setText("checking list…");
        handler.postDelayed(mailboxStatusTick, 250);
    }

    private void updateMailboxStatusNow(boolean phoneMode) {
        if (mailboxStatus == null) return;
        if (!phoneMode) {
            mailboxStatus.setText("grabmail.io");
            return;
        }
        String listPath = numberListPathInput == null ? "" : numberListPathInput.getText().toString().trim();
        if (listPath.isEmpty()) {
            mailboxStatus.setText("generated numbers · 245 formats");
            return;
        }
        int count = countCustomNumbers(listPath);
        mailboxStatus.setText(count > 0
                ? "custom list · " + count + " numbers"
                : "list file empty or unreadable");
    }

    private static String normalizeNumberLine(String line) {
        if (line == null) return null;
        String text = line.trim();
        if (text.startsWith("\uFEFF")) text = text.substring(1).trim();
        if (text.isEmpty() || text.startsWith("#")) return null;
        if (text.startsWith("{")) {
            try {
                text = new JSONObject(text).optString("number", "").trim();
            } catch (Throwable ignored) {
                return null;
            }
            if (text.isEmpty()) return null;
        }
        StringBuilder out = new StringBuilder();
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c == '+' && i == 0) {
                out.append('+');
            } else if (c >= '0' && c <= '9') {
                out.append(c);
            } else if (Character.isWhitespace(c) || c == '-' || c == '(' || c == ')' || c == '\'') {
                continue;
            } else if (c == ',' || c == ';' || c == '#') {
                break;
            } else {
                return null;
            }
        }
        String digits = out.toString().replace("+", "");
        if (digits.length() < 5 || digits.length() > 15) return null;
        return "+" + digits;
    }

    private static int countCustomNumbers(String path) {
        String trimmed = path == null ? "" : path.trim();
        if (trimmed.length() >= 2 && trimmed.startsWith("\"") && trimmed.endsWith("\"")) {
            trimmed = trimmed.substring(1, trimmed.length() - 1).trim();
        }
        if (trimmed.isEmpty()) return 0;
        File file = new File(trimmed);
        if (!file.isFile() || !file.canRead()) return 0;
        java.util.HashSet<String> seen = new java.util.HashSet<>();
        try (BufferedReader reader = new BufferedReader(new FileReader(file))) {
            String line;
            while ((line = reader.readLine()) != null) {
                String number = normalizeNumberLine(line);
                if (number != null) seen.add(number);
            }
        } catch (Throwable ignored) {
            return 0;
        }
        return seen.size();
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
        if (manager.running()) return;
        int workers = clamp(parseInt(workersInput, 1), 1, 16);
        int target = clamp(parseInt(targetInput, 10), 1, 9999999);
        int otp = clamp(parseInt(otpInput, 240), 30, 900);
        String fixedPassword = passwordInput.getText().toString().trim();
        String numberListPath = numberListPathInput.getText().toString().trim();
        if (phoneModeCheck != null && phoneModeCheck.isChecked() && !numberListPath.isEmpty()) {
            int count = countCustomNumbers(numberListPath);
            if (count == 0) {
                toast("number list empty or unreadable · fix path or clear it");
                handler.removeCallbacks(mailboxStatusTick);
                updateMailboxStatusNow(true);
                return;
            }
        }
        prefs.edit().putString("numberListPath", numberListPath).apply();

        workersInput.setText(String.valueOf(workers));        targetInput.setText(String.valueOf(target));
        otpInput.setText(String.valueOf(otp));
        prefs.edit().putInt("workers", workers).putInt("target", target)
                .putInt("otp", otp).apply();

        clearLaneUi();
        manager.startRun(workers, target, otp, fixedPassword);
        if (!manager.running()) {
            toast("engine busy · stop the old run first");
            updateStatus(false);
            return;
        }
        statTime.setText("0:00");
        updateStatus(true);
        selectTab(0);
    }

    private void clearLaneUi() {
        detachPreview();
        for (LaneRow row : laneRows.values()) laneList.removeView(row.wrap);
        laneRows.clear();
        laneEmails.clear();
        laneEmpty.setVisibility(View.VISIBLE);
        liveLaneLabel.setText("");
        statMade.setText("0");
        statLive.setText("0");
        statFailed.setText("0");
        statRate.setText("—");
        statTime.setText("0:00");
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
        if (phoneModeCheck != null) {
            phoneModeCheck.setEnabled(!active);
            phoneModeCheck.setAlpha(active ? 0.45f : 1f);
        }
        if (numberListPathInput != null) {
            numberListPathInput.setEnabled(!active);
            numberListPathInput.setAlpha(active ? 0.45f : 1f);
        }
    }

    private void refreshStats() {
        try {
            JSONObject stats = new JSONObject(NativeEngine.stats());
            int created = stats.optInt("created");
            int failed = stats.optInt("failed");
            int active = stats.optInt("active");
            int nativeRunning = stats.optInt("running");
            boolean running = manager.running();

            statMade.setText(String.valueOf(created));
            statLive.setText(String.valueOf(active));
            statFailed.setText(String.valueOf(failed));

            long started = manager.runStarted();
            long seconds = Math.max(1, (System.currentTimeMillis() - started) / 1000L);
            if (running && seconds > 4) {
                double rate = created * 60.0 / seconds;
                statRate.setText(String.format(Locale.US, "%.1f/m", rate));
            } else if (!running) {
                statRate.setText("—");
            }
            if (started > 0) {
                long elapsed = running ? System.currentTimeMillis() - started
                        : Math.max(0, manager.runElapsed());
                statTime.setText(elapsedText(elapsed));
            }

            if (running && nativeRunning == 0 && active == 0) {
                manager.engineFinished();
            }
        } catch (Throwable ignored) {
        }
    }

    @Override
    public void onRunningChanged(boolean running) {
        updateStatus(running);
        if (running) {
            clearLaneUi();
        } else {
            attachPreview();
            autoCheck();
        }
    }

    @Override
    public void onLaneStage(int lane, String stage, String email) {
        updateLaneRow(lane, stage, email);
        if (lane == selectedLane) updateLiveLabel();
    }

    @Override
    public void onLaneRemoved(int lane) {
        attachPreview();
        updateLiveLabel();
    }

    @Override
    public void onLog(int lane, String line) {
        appendLogLine(line);
    }

    @Override
    public void onAccount(JSONObject account) {
        accountEmpty.setVisibility(View.GONE);
        accountCount.setText(String.valueOf(manager.accountsSnapshot().size()));
        accountList.addView(buildAccountRow(account), 0);
    }

    @Override
    public void onAccountsChanged() {
        rebuildAccounts();
    }

    @Override
    public void onPreviewChanged() {
        attachPreview();
    }

    private void updateLaneRow(int lane, String stage, String email) {
        if (email != null) laneEmails.put(lane, email);
        LaneRow row = laneRows.get(lane);
        if (row == null) {
            row = buildLaneRow(lane);
            laneRows.put(lane, row);
            laneList.addView(row.wrap);
        }
        String emailValue = laneEmails.get(lane);
        row.email.setText(emailValue == null ? "" : emailValue);
        String safeStage = stage == null ? "queued" : stage;
        row.stage.setText(safeStage);
        row.stage.setTextColor(Color.parseColor(stageColor(safeStage)));
        row.state.setText(stateLabel(safeStage));
        row.state.setTextColor(Color.parseColor(stageColor(safeStage)));
        laneEmpty.setVisibility(View.GONE);
    }

    private void rebuildLaneRows() {
        for (LaneRow row : laneRows.values()) laneList.removeView(row.wrap);
        laneRows.clear();
        laneEmails.clear();
        for (LaneManager.LaneInfo info : manager.laneInfos()) {
            updateLaneRow(info.lane, info.stage, info.email);
        }
        if (laneRows.isEmpty()) laneEmpty.setVisibility(View.VISIBLE);
    }

    private void rebuildAccounts() {
        accountList.removeAllViews();
        List<JSONObject> snapshot = manager.accountsSnapshot();
        for (int i = snapshot.size() - 1; i >= 0; i--) {
            accountList.addView(buildAccountRow(snapshot.get(i)));
        }
        accountCount.setText(String.valueOf(snapshot.size()));
        accountEmpty.setVisibility(snapshot.isEmpty() ? View.VISIBLE : View.GONE);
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
        if (value.contains("queued") || value.contains("waiting") || value.contains("ip check")) return "#6E6459";
        return "#C9A36A";
    }

    private String stateLabel(String stage) {
        String value = stage == null ? "" : stage.toLowerCase(Locale.ROOT);
        if (value.contains("fail") || value.contains("reject")) return "FAIL";
        if (value.contains("landed") || value.contains("confirmed")) return "DONE";
        if (value.contains("confirm") || value.contains("code")) return "OTP";
        if (value.contains("queued") || value.contains("waiting") || value.contains("ip check")) return "WAIT";
        return "LIVE";
    }

    private void selectLane(int lane) {
        selectedLane = lane;
        attachPreview();
        updateLiveLabel();
    }

    private void updateLiveLabel() {
        if (liveLaneLabel == null) return;
        if (selectedLane <= 0 || !manager.hasLane(selectedLane)) {
            liveLaneLabel.setText("");
            return;
        }
        String email = laneEmails.get(selectedLane);
        String text = "lane " + String.format(Locale.US, "%02d", selectedLane);
        if (email != null) text += " · " + email;
        liveLaneLabel.setText(text);
    }

    private void attachPreview() {
        if (laneHost == null || !resumed) return;
        for (int i = laneHost.getChildCount() - 1; i >= 0; i--) {
            View child = laneHost.getChildAt(i);
            if (child != lanePlaceholder) laneHost.removeView(child);
        }
        WebView view = selectedLane > 0 ? manager.laneView(selectedLane) : null;
        if (view == null) {
            for (LaneManager.LaneInfo info : manager.laneInfos()) {
                WebView candidate = manager.laneView(info.lane);
                if (candidate != null) {
                    selectedLane = info.lane;
                    view = candidate;
                    break;
                }
            }
        }
        if (view == null) {
            lanePlaceholder.setVisibility(View.VISIBLE);
            updateLiveLabel();
            return;
        }
        lanePlaceholder.setVisibility(View.GONE);
        if (view.getParent() instanceof ViewGroup) {
            ((ViewGroup) view.getParent()).removeView(view);
        }
        laneHost.addView(view, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT));
        updateLiveLabel();
    }

    private void detachPreview() {
        if (laneHost == null) return;
        for (int i = laneHost.getChildCount() - 1; i >= 0; i--) {
            View child = laneHost.getChildAt(i);
            if (child != lanePlaceholder) laneHost.removeView(child);
        }
        lanePlaceholder.setVisibility(View.VISIBLE);
    }

    private void appendLogLine(String line) {
        String current = logText.getText().toString() + line + "\n";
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

    private void appendLog(int lane, String message) {
        String time = new SimpleDateFormat("HH:mm:ss", Locale.US).format(new Date());
        String tag = lane > 0 ? String.format(Locale.US, "%02d", lane) : "sys";
        appendLogLine(time + "  " + tag + "  " + message);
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
        } catch (Throwable ignored) {
        }
    }

    private void requestNotificationPermission() {
        if (Build.VERSION.SDK_INT >= 33
                && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, REQ_NOTIFY);
        }
    }

    private View buildAccountRow(JSONObject account) {
        String email = account.optString("email", "");
        if (email.isEmpty()) email = account.optString("number", "");
        final String rowEmail = email;
        String password = account.optString("password", "");
        String uid = account.optString("uid", "");
        String status = account.optString("status", "created");
        String cookie = account.optString("cookies", "");

        LinearLayout wrap = new LinearLayout(this);
        wrap.setOrientation(LinearLayout.VERTICAL);
        wrap.setPadding(0, dp(11), 0, dp(11));
        wrap.setClickable(true);
        wrap.setOnClickListener(v -> copyToClipboard(rowEmail + ":" + password, "account copied"));
        wrap.setOnLongClickListener(v -> {
            copyToClipboard(cookie.isEmpty() ? rowEmail + ":" + password : cookie, "cookies copied");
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
                manager.removeAccounts(new java.util.HashSet<>(result.deadUids));
            }
            if (!quiet) toast(result.message);
        });
    }

    private void exportAccounts() {
        List<JSONObject> snapshot = manager.accountsSnapshot();
        if (snapshot.isEmpty()) {
            toast("no accounts yet");
            return;
        }
        StringBuilder out = new StringBuilder();
        for (JSONObject account : snapshot) {
            String login = account.optString("email", "");
            if (login.isEmpty()) login = account.optString("number", "");
            out.append(login).append(':')
                    .append(account.optString("password")).append(':')
                    .append(account.optString("uid")).append(':')
                    .append(account.optString("status")).append('\n');
        }
        copyToClipboard(out.toString(), "copied " + snapshot.size() + " accounts");
    }

    private void confirmWipe() {
        new AlertDialog.Builder(this)
                .setTitle("wipe lane profiles?")
                .setMessage("Clears every isolated WebView cookie jar created by FB Infinity.")
                .setNegativeButton("cancel", null)
                .setPositiveButton("wipe", (dialog, which) -> wipeProfiles())
                .show();
    }

    private void wipeProfiles() {
        int removed = 0;
        try {
            androidx.webkit.ProfileStore store = androidx.webkit.ProfileStore.getInstance();
            for (String name : store.getAllProfileNames()) {
                if (name != null && name.startsWith("lf_")) {
                    if (store.deleteProfile(name)) removed++;
                }
            }
        } catch (Throwable ignored) {
        }
        try {
            android.webkit.CookieManager.getInstance().removeAllCookies(null);
            android.webkit.CookieManager.getInstance().flush();
        } catch (Throwable ignored) {
        }
        toast("wiped " + removed + " profiles");
    }

    private void autoCheck() {
        if (AccountChecker.resolve(checkPath()).isFile() && !AccountChecker.busy()) {
            handler.postDelayed(() -> runChecker(true), 2500);
        }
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
                for (String[] row : fAdded) manager.addFormattedRow(row);
                appendLog(0, "formatter · " + fOk + " appended"
                        + (fBad > 0 ? " · " + fBad + " skipped" : ""));
                toast(fOk + " accounts formatted");
            });
        }, "lf-format").start();
    }

    private void maybeGate() {
        if (AccessKeys.unlocked(this)) {
            updateAccessStatus();
            return;
        }
        new AccessGate(this, granted -> {
            updateAccessStatus();
            if (!granted) finish();
        }).show();
    }

    private void openAdmin() {
        startActivity(new Intent(this, AdminKeysActivity.class));
    }

    private void updateAccessStatus() {
        if (accessStatus == null) return;
        if (!Supabase.configured()) {
            accessStatus.setText("offline · backend not set");
            accessStatus.setTextColor(Color.parseColor("#C9A36A"));
            return;
        }
        boolean active = AccessKeys.unlocked(this);
        accessStatus.setText(active ? AccessKeys.sessionLabel(this) : "locked · key required");
        accessStatus.setTextColor(Color.parseColor(active ? "#8FA97A" : "#C05B4A"));
    }

    private void openFloating() {        if (!Settings.canDrawOverlays(this)) {
            try {
                startActivity(new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                        Uri.parse("package:" + getPackageName())));
                toast("allow display over other apps, then press FLOAT");
            } catch (Throwable error) {
                toast("overlay permission unavailable");
            }
            return;
        }
        FloatingService.start(this);
        toast("floating panel on · drag header, resize from corner");
    }

    private void disableBatteryLimits() {
        if (Build.VERSION.SDK_INT < 23) return;
        try {
            PowerManager power = (PowerManager) getSystemService(POWER_SERVICE);
            if (power != null && power.isIgnoringBatteryOptimizations(getPackageName())) {
                toast("battery optimization already disabled");
                return;
            }
            Intent intent = new Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                    Uri.parse("package:" + getPackageName()));
            startActivity(intent);
        } catch (Throwable error) {
            try {
                startActivity(new Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS));
            } catch (Throwable ignored) {
                toast("battery settings unavailable");
            }
        }
    }

    private void sendWorkbook() {
        final File file = AccountSheet.file();
        if (!file.isFile() || file.length() == 0) {
            toast("no workbook at " + file.getAbsolutePath());
            return;
        }
        if (manager.running()) {
            toast("stop the run before sending the workbook");
            return;
        }
        String cached = prefs.getString("tgChatId", TelegramUploader.DEFAULT_CHAT_ID);
        if (!cached.isEmpty()) {
            uploadWorkbook(file, cached);
            return;
        }
        appendLog(0, "telegram · linking bot once");
        TelegramUploader.resolveChat(TelegramUploader.DEFAULT_TOKEN, (found, chat) -> {
            if (found) {
                prefs.edit().putString("tgChatId", chat).apply();
                uploadWorkbook(file, chat);
            } else {
                linkTelegram();
            }
        });
    }

    private void uploadWorkbook(File file, String chat) {
        appendLog(0, "telegram · uploading " + file.getName());
        TelegramUploader.sendDocument(TelegramUploader.DEFAULT_TOKEN, chat, file,
                (ok, message) -> {
                    appendLog(0, "telegram · " + message);
                    toast(message);
                    if (!ok && message != null
                            && (message.contains("chat not found") || message.contains("blocked")
                            || message.contains("Forbidden") || message.contains("deactivated"))) {
                        prefs.edit().remove("tgChatId").apply();
                    }
                    if (ok) rebuildAccounts();
                });
    }

    private void linkTelegram() {
        new AlertDialog.Builder(this)
                .setTitle("connect telegram")
                .setMessage("Open @aviator_sgnal_bot and press START once. "
                        + "After that this button sends directly.")
                .setNegativeButton("cancel", null)
                .setPositiveButton("open bot", (dialog, which) -> {
                    try {
                        startActivity(new Intent(Intent.ACTION_VIEW,
                                Uri.parse("https://t.me/aviator_sgnal_bot")));
                    } catch (Throwable error) {
                        toast("telegram not installed");
                    }
                })
                .show();
    }

    private void copyToClipboard(String text, String toast) {
        ClipboardManager clip = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
        clip.setPrimaryClip(ClipData.newPlainText("fbinfinity", text));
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

    private String elapsedText(long ms) {
        long total = Math.max(0, ms) / 1000L;
        long hours = total / 3600;
        long minutes = (total % 3600) / 60;
        long seconds = total % 60;
        if (hours > 0) return String.format(Locale.US, "%d:%02d:%02d", hours, minutes, seconds);
        return String.format(Locale.US, "%d:%02d", minutes, seconds);
    }

    @Override
    protected void onResume() {
        super.onResume();
        resumed = true;
        attachPreview();
        updateAccessStatus();
        AccountSync.checkCommands(this);
    }

    @Override
    protected void onPause() {
        resumed = false;
        detachPreview();
        super.onPause();
    }

    @Override
    protected void onDestroy() {
        if (INSTANCE == this) INSTANCE = null;
        if (manager != null) manager.removeListener(this);
        detachPreview();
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
}
