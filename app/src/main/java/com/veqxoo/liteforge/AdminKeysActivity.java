package com.veqxoo.liteforge;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.graphics.Color;
import android.graphics.Typeface;
import android.os.Bundle;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

// Admin key panel: unlock with the admin key, then list, filter, generate,
// copy, reset and delete LiteForge access keys backed by Supabase.
public final class AdminKeysActivity extends Activity {

    private static final String INK = "#F1E7D8";
    private static final String MUTED = "#9C9083";
    private static final String FAINT = "#6E6459";
    private static final String EMBER = "#E06A3F";
    private static final String RUST = "#C05B4A";
    private static final String MOSS = "#8FA97A";
    private static final String SAND = "#C9A36A";
    private static final String LINE = "#2E2721";
    private static final String SURFACE = "#1C1815";

    private String adminKey = "";
    private String filter = "ALL";
    private String query = "";
    private JSONArray keys = new JSONArray();
    private JSONObject stats;

    private LinearLayout root;
    private LinearLayout listContainer;
    private LinearLayout statsRow;
    private TextView statusChip;
    private TextView countLabel;
    private EditText searchInput;
    private LinearLayout filtersRow;
    private final List<TextView> filterChips = new ArrayList<>();

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Color.parseColor("#14110F"));
        int pad = dp(18);
        root.setPadding(pad, dp(16), pad, pad);
        setContentView(root);
        showLock();
    }

    // ------------------------------------------------------------ lock

    private void showLock() {
        root.removeAllViews();
        header("KEY ADMIN", false);

        LinearLayout card = panel();
        LinearLayout.LayoutParams cardParams = matchWrap();
        cardParams.topMargin = dp(18);
        root.addView(card, cardParams);

        card.addView(text("Admin access", 18, INK, true));
        TextView hint = text(Supabase.configured()
                ? "Unlock with the admin key to manage LiteForge access keys."
                : "Supabase is not configured in this build. Set SUPABASE_URL and "
                + "SUPABASE_ANON_KEY, then rebuild.", 11, MUTED, false);
        hint.setLineSpacing(dp(3), 1f);
        LinearLayout.LayoutParams hintParams = matchWrap();
        hintParams.topMargin = dp(6);
        card.addView(hint, hintParams);

        if (!Supabase.configured()) {
            return;
        }

        EditText input = field("ADMIN-XXXX-XXXX-XXXX");
        input.setInputType(InputType.TYPE_CLASS_TEXT
                | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        LinearLayout.LayoutParams inputParams = matchWrap();
        inputParams.topMargin = dp(14);
        card.addView(input, inputParams);

        TextView unlock = action("UNLOCK", EMBER, true);
        LinearLayout.LayoutParams unlockParams = matchWrap();
        unlockParams.topMargin = dp(12);
        card.addView(unlock, unlockParams);

        TextView error = text("", 10, RUST, false);
        error.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams errorParams = matchWrap();
        errorParams.topMargin = dp(8);
        card.addView(error, errorParams);

        unlock.setOnClickListener(v -> {
            String value = input.getText().toString().trim();
            if (value.isEmpty()) {
                error.setText("enter the admin key");
                return;
            }
            unlock.setAlpha(0.5f);
            AccessKeys.adminStats(value, (ok, data, message) -> {
                unlock.setAlpha(1f);
                if (!ok) {
                    error.setText(message);
                    shake(card);
                    return;
                }
                adminKey = value;
                showPanel();
            });
        });
    }

    // ------------------------------------------------------------ panel

    private void showPanel() {
        root.removeAllViews();
        header("KEY ADMIN", true);

        statsRow = new LinearLayout(this);
        statsRow.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams statsParams = matchWrap();
        statsParams.topMargin = dp(14);
        root.addView(statsRow, statsParams);
        renderStats();

        LinearLayout searchRow = new LinearLayout(this);
        searchRow.setOrientation(LinearLayout.HORIZONTAL);
        searchRow.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams searchParams = matchWrap();
        searchParams.topMargin = dp(12);
        root.addView(searchRow, searchParams);

        searchInput = field("Search key, HWID or model");
        searchInput.setText(query);
        searchInput.addTextChangedListener(new android.text.TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {}

            @Override
            public void onTextChanged(CharSequence s, int start, int before, int count) {}

            @Override
            public void afterTextChanged(android.text.Editable s) {
                query = s.toString().trim().toLowerCase(Locale.ROOT);
                renderList();
            }
        });
        searchRow.addView(searchInput, new LinearLayout.LayoutParams(0, dp(44), 1f));

        TextView add = action("+", "#1A120E", true);
        add.setBackgroundResource(R.drawable.gate_accent);
        LinearLayout.LayoutParams addParams = new LinearLayout.LayoutParams(dp(46), dp(44));
        addParams.leftMargin = dp(8);
        searchRow.addView(add, addParams);
        add.setOnClickListener(v -> showGenerate());

        HorizontalScrollView filterScroll = new HorizontalScrollView(this);
        filterScroll.setHorizontalScrollBarEnabled(false);
        filtersRow = new LinearLayout(this);
        filtersRow.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams filtersParams = matchWrap();
        filtersParams.topMargin = dp(10);
        root.addView(filterScroll, filtersParams);
        filterScroll.addView(filtersRow);
        for (String name : new String[]{"ALL", "ACTIVE", "UNUSED", "EXPIRED", "DISABLED"}) {
            TextView chip = text(name, 9, MUTED, true);
            chip.setLetterSpacing(0.08f);
            chip.setPadding(dp(11), dp(7), dp(11), dp(7));
            chip.setBackgroundResource(R.drawable.gate_pill);
            LinearLayout.LayoutParams chipParams = wrapWrap();
            chipParams.rightMargin = dp(6);
            filtersRow.addView(chip, chipParams);
            chip.setOnClickListener(v -> {
                filter = name;
                updateFilterChips();
                renderList();
            });
            filterChips.add(chip);
        }
        updateFilterChips();

        LinearLayout actions = new LinearLayout(this);
        actions.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams actionsParams = matchWrap();
        actionsParams.topMargin = dp(8);
        root.addView(actions, actionsParams);

        TextView refresh = action("REFRESH", SAND, false);
        actions.addView(refresh, new LinearLayout.LayoutParams(0, dp(38), 1f));
        refresh.setOnClickListener(v -> refreshAll());

        TextView users = action("USERS", MOSS, false);
        LinearLayout.LayoutParams usersParams = new LinearLayout.LayoutParams(0, dp(38), 1f);
        usersParams.leftMargin = dp(8);
        actions.addView(users, usersParams);
        users.setOnClickListener(v -> {
            android.content.Intent intent = new android.content.Intent(
                    this, AdminUsersActivity.class);
            intent.putExtra("admin", adminKey);
            startActivity(intent);
        });

        TextView logout = action("DISCONNECT", MUTED, false);
        LinearLayout.LayoutParams logoutParams = new LinearLayout.LayoutParams(0, dp(38), 1f);
        logoutParams.leftMargin = dp(8);
        actions.addView(logout, logoutParams);
        logout.setOnClickListener(v -> {
            adminKey = "";
            keys = new JSONArray();
            stats = null;
            showLock();
        });

        countLabel = text("", 9, FAINT, false);
        countLabel.setLetterSpacing(0.10f);
        LinearLayout.LayoutParams countParams = matchWrap();
        countParams.topMargin = dp(12);
        root.addView(countLabel, countParams);

        ScrollView scroll = new ScrollView(this);
        scroll.setVerticalScrollBarEnabled(false);
        LinearLayout.LayoutParams scrollParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f);
        scrollParams.topMargin = dp(4);
        root.addView(scroll, scrollParams);
        listContainer = new LinearLayout(this);
        listContainer.setOrientation(LinearLayout.VERTICAL);
        scroll.addView(listContainer);

        refreshAll();
    }

    private void refreshAll() {
        if (adminKey.isEmpty()) return;
        AccessKeys.adminStats(adminKey, (ok, data, message) -> {
            if (ok) {
                stats = data;
                renderStats();
            }
        });
        AccessKeys.adminList(adminKey, (ok, data, message) -> {
            if (ok) {
                keys = data;
                renderList();
            } else {
                toast(message);
            }
        });
    }

    private void renderStats() {
        if (statsRow == null) return;
        statsRow.removeAllViews();
        String[] labels = {"TOTAL", "ACTIVE", "UNUSED", "EXPIRED"};
        String[] values = {
                stats == null ? "0" : String.valueOf(stats.optInt("total")),
                stats == null ? "0" : String.valueOf(stats.optInt("active")),
                stats == null ? "0" : String.valueOf(stats.optInt("unused")),
                stats == null ? "0" : String.valueOf(stats.optInt("expired"))
        };
        String[] colors = {INK, MOSS, SAND, RUST};
        for (int i = 0; i < labels.length; i++) {
            LinearLayout tile = new LinearLayout(this);
            tile.setOrientation(LinearLayout.VERTICAL);
            tile.setBackgroundResource(R.drawable.gate_field);
            tile.setPadding(dp(10), dp(9), dp(10), dp(9));
            TextView value = text(values[i], 18, colors[i], true);
            tile.addView(value);
            TextView label = text(labels[i], 7, MUTED, false);
            label.setLetterSpacing(0.12f);
            tile.addView(label);
            LinearLayout.LayoutParams tileParams = new LinearLayout.LayoutParams(0, dp(52), 1f);
            if (i > 0) tileParams.leftMargin = dp(6);
            statsRow.addView(tile, tileParams);
        }
    }

    private void updateFilterChips() {
        for (TextView chip : filterChips) {
            String name = chip.getText().toString();
            chip.setTextColor(Color.parseColor(name.equals(filter) ? "#1A120E" : MUTED));
            chip.setBackgroundResource(name.equals(filter)
                    ? R.drawable.gate_accent : R.drawable.gate_pill);
        }
    }

    private void renderList() {
        if (listContainer == null) return;
        listContainer.removeAllViews();
        List<JSONObject> shown = new ArrayList<>();
        for (int i = 0; i < keys.length(); i++) {
            JSONObject key = keys.optJSONObject(i);
            if (key == null) continue;
            String status = key.optString("status", "").toUpperCase(Locale.ROOT);
            if (!filter.equals("ALL") && !status.equals(filter)) continue;
            if (!query.isEmpty()) {
                String haystack = (key.optString("key") + " " + key.optString("hwid") + " "
                        + key.optString("model") + " " + status).toLowerCase(Locale.ROOT);
                if (!haystack.contains(query)) continue;
            }
            shown.add(key);
        }
        countLabel.setText(shown.size() + " KEY" + (shown.size() == 1 ? "" : "S") + " SHOWN");
        if (shown.isEmpty()) {
            TextView empty = text("No keys match.", 11, FAINT, false);
            empty.setGravity(Gravity.CENTER);
            empty.setPadding(0, dp(24), 0, dp(24));
            listContainer.addView(empty, matchWrap());
            return;
        }
        for (JSONObject key : shown) listContainer.addView(buildKeyCard(key), matchWrap());
    }

    private View buildKeyCard(JSONObject data) {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackgroundResource(R.drawable.gate_field);
        card.setPadding(dp(12), dp(11), dp(12), dp(10));
        LinearLayout.LayoutParams cardParams = matchWrap();
        cardParams.topMargin = dp(8);
        card.setLayoutParams(cardParams);

        LinearLayout top = new LinearLayout(this);
        top.setOrientation(LinearLayout.HORIZONTAL);
        top.setGravity(Gravity.CENTER_VERTICAL);
        card.addView(top, matchWrap());

        String keyText = data.optString("key", "");
        TextView name = text(keyText, 12, INK, true);
        name.setTypeface(Typeface.MONOSPACE);
        top.addView(name, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        String status = data.optString("status", "unused");
        TextView statusPill = text(status.toUpperCase(Locale.ROOT), 7,
                statusColor(status), true);
        statusPill.setLetterSpacing(0.08f);
        statusPill.setBackgroundResource(R.drawable.gate_pill);
        statusPill.setPadding(dp(8), dp(4), dp(8), dp(4));
        top.addView(statusPill);

        String expiry = data.optString("expires_at", "");
        String hwid = data.optString("hwid", "");
        String meta = data.optInt("duration_days", 7) + "d · "
                + data.optInt("devices", 0) + "/" + data.optInt("device_limit", 1)
                + " devices · " + (expiry.isEmpty() || "null".equals(expiry)
                ? "not activated" : "until " + shortDate(expiry));
        TextView metaView = text(meta, 9, MUTED, false);
        LinearLayout.LayoutParams metaParams = matchWrap();
        metaParams.topMargin = dp(4);
        card.addView(metaView, metaParams);

        if (!hwid.isEmpty()) {
            TextView device = text("HWID " + hwid + " · " + data.optString("model", ""),
                    8, SAND, false);
            device.setTypeface(Typeface.MONOSPACE);
            LinearLayout.LayoutParams deviceParams = matchWrap();
            deviceParams.topMargin = dp(3);
            card.addView(device, deviceParams);
        }

        LinearLayout actions = new LinearLayout(this);
        actions.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams actionsParams = matchWrap();
        actionsParams.topMargin = dp(8);
        card.addView(actions, actionsParams);

        TextView copy = miniAction("COPY", MUTED);
        actions.addView(copy, new LinearLayout.LayoutParams(0, dp(32), 1f));
        copy.setOnClickListener(v -> copy(keyText));

        TextView reset = miniAction("RESET", SAND);
        LinearLayout.LayoutParams resetParams = new LinearLayout.LayoutParams(0, dp(32), 1f);
        resetParams.leftMargin = dp(6);
        actions.addView(reset, resetParams);
        reset.setOnClickListener(v -> AccessKeys.adminReset(adminKey, keyText,
                (ok, body, message) -> {
                    toast(message);
                    if (ok) refreshAll();
                }));

        TextView delete = miniAction("DELETE", RUST);
        LinearLayout.LayoutParams deleteParams = new LinearLayout.LayoutParams(0, dp(32), 1f);
        deleteParams.leftMargin = dp(6);
        actions.addView(delete, deleteParams);
        delete.setOnClickListener(v -> confirmDelete(keyText));

        return card;
    }

    private void confirmDelete(String key) {
        new AlertDialog.Builder(this)
                .setTitle("delete key?")
                .setMessage(key + "\n\nDevices lose access immediately.")
                .setNegativeButton("cancel", null)
                .setPositiveButton("delete", (d, w) -> AccessKeys.adminDelete(adminKey, key,
                        (ok, body, message) -> {
                            toast(message);
                            if (ok) refreshAll();
                        }))
                .show();
    }

    // ------------------------------------------------------------ generate

    private void showGenerate() {
        LinearLayout form = new LinearLayout(this);
        form.setOrientation(LinearLayout.VERTICAL);
        form.setPadding(dp(18), dp(6), dp(18), dp(6));
        form.setBackgroundColor(Color.parseColor("#14110F"));

        TextView nameLabel = text("USER NAME", 8, MUTED, true);
        nameLabel.setLetterSpacing(0.12f);
        form.addView(nameLabel);
        EditText owner = field("e.g. dj");
        LinearLayout.LayoutParams fieldParams = matchWrap();
        fieldParams.topMargin = dp(5);
        form.addView(owner, fieldParams);

        TextView durationLabel = text("DURATION · DAYS · 0 = ∞", 8, MUTED, true);
        durationLabel.setLetterSpacing(0.12f);
        LinearLayout.LayoutParams durationLabelParams = matchWrap();
        durationLabelParams.topMargin = dp(12);
        form.addView(durationLabel, durationLabelParams);
        EditText duration = field("7");
        duration.setText("7");
        duration.setInputType(InputType.TYPE_CLASS_NUMBER);
        form.addView(duration, fieldParams);

        LinearLayout presets = new LinearLayout(this);
        presets.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams presetsParams = matchWrap();
        presetsParams.topMargin = dp(8);
        form.addView(presets, presetsParams);
        int[] days = {1, 7, 30, 365};
        for (int day : days) {
            TextView preset = text(day + (day == 1 ? "d" : " days"), 8, SAND, true);
            preset.setBackgroundResource(R.drawable.gate_pill);
            preset.setPadding(dp(9), dp(5), dp(9), dp(5));
            preset.setGravity(Gravity.CENTER);
            LinearLayout.LayoutParams presetParams = new LinearLayout.LayoutParams(0, dp(28), 1f);
            if (day != days[0]) presetParams.leftMargin = dp(5);
            presets.addView(preset, presetParams);
            preset.setOnClickListener(v -> duration.setText(String.valueOf(day)));
        }

        TextView limitLabel = text("DEVICE LIMIT · 0 = ∞", 8, MUTED, true);
        limitLabel.setLetterSpacing(0.12f);
        LinearLayout.LayoutParams limitLabelParams = matchWrap();
        limitLabelParams.topMargin = dp(12);
        form.addView(limitLabel, limitLabelParams);
        EditText limit = field("1");
        limit.setText("1");
        limit.setInputType(InputType.TYPE_CLASS_NUMBER);
        form.addView(limit, fieldParams);

        TextView hwidLabel = text("PRE-BIND HWID · OPTIONAL", 8, MUTED, true);
        hwidLabel.setLetterSpacing(0.12f);
        LinearLayout.LayoutParams hwidLabelParams = matchWrap();
        hwidLabelParams.topMargin = dp(12);
        form.addView(hwidLabel, hwidLabelParams);
        EditText hwid = field("e.g. 1B2C3D4E5F607182");
        form.addView(hwid, fieldParams);
        EditText model = field("model · optional");
        form.addView(model, fieldParams);

        CheckBox bulk = new CheckBox(this);
        bulk.setText("Generate bulk keys · 5");
        bulk.setTextColor(Color.parseColor(INK));
        bulk.setTextSize(10);
        bulk.setButtonTintList(android.content.res.ColorStateList.valueOf(Color.parseColor(EMBER)));
        LinearLayout.LayoutParams bulkParams = matchWrap();
        bulkParams.topMargin = dp(10);
        form.addView(bulk, bulkParams);

        ScrollView scroll = new ScrollView(this);
        scroll.setVerticalScrollBarEnabled(false);
        scroll.addView(form);

        AlertDialog dialog = new AlertDialog.Builder(this)
                .setTitle("Generate access key")
                .setView(scroll)
                .setNegativeButton("cancel", null)
                .setPositiveButton("generate", null)
                .create();
        dialog.setOnShowListener(d -> dialog.getButton(AlertDialog.BUTTON_POSITIVE)
                .setOnClickListener(v -> {
                    int daysValue = clamp(parse(duration, 7), 0, 3650);
                    int limitValue = clamp(parse(limit, 1), 0, 20);
                    AccessKeys.adminCreate(adminKey, daysValue, limitValue,
                            hwid.getText().toString().trim(),
                            model.getText().toString().trim(),
                            bulk.isChecked(),
                            owner.getText().toString().trim(), (ok, body, message) -> {
                                toast(message);
                                if (ok) {
                                    dialog.dismiss();
                                    refreshAll();
                                }
                            });
                }));
        dialog.show();
    }

    // ------------------------------------------------------------ shell

    private void header(String title, boolean online) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        root.addView(row, matchWrap());

        TextView back = text("←", 18, MUTED, false);
        back.setPadding(dp(4), dp(4), dp(12), dp(4));
        back.setOnClickListener(v -> finish());
        row.addView(back);

        TextView name = text(title, 15, INK, true);
        name.setLetterSpacing(0.14f);
        row.addView(name);

        View spacer = new View(this);
        row.addView(spacer, new LinearLayout.LayoutParams(0, 1, 1f));

        statusChip = text(online ? "ONLINE" : "LOCKED", 8,
                online ? MOSS : FAINT, true);
        statusChip.setLetterSpacing(0.10f);
        statusChip.setBackgroundResource(R.drawable.gate_pill);
        statusChip.setPadding(dp(9), dp(5), dp(9), dp(5));
        row.addView(statusChip);
    }

    private LinearLayout panel() {
        LinearLayout view = new LinearLayout(this);
        view.setOrientation(LinearLayout.VERTICAL);
        view.setBackgroundResource(R.drawable.gate_panel);
        view.setPadding(dp(16), dp(16), dp(16), dp(16));
        return view;
    }

    private EditText field(String hint) {
        EditText input = new EditText(this);
        input.setHint(hint);
        input.setHintTextColor(Color.parseColor(FAINT));
        input.setTextColor(Color.parseColor(INK));
        input.setTextSize(12);
        input.setTypeface(Typeface.MONOSPACE);
        input.setBackgroundResource(R.drawable.gate_field);
        input.setSingleLine(true);
        input.setPadding(dp(11), dp(4), dp(11), dp(4));
        input.setInputType(InputType.TYPE_CLASS_TEXT
                | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        return input;
    }

    private TextView action(String label, String color, boolean filled) {
        TextView view = text(label, 10, color, true);
        view.setLetterSpacing(0.10f);
        view.setGravity(Gravity.CENTER);
        view.setBackgroundResource(filled ? R.drawable.gate_accent : R.drawable.gate_pill);
        view.setPadding(dp(10), dp(10), dp(10), dp(10));
        return view;
    }

    private TextView miniAction(String label, String color) {
        TextView view = text(label, 8, color, true);
        view.setLetterSpacing(0.08f);
        view.setGravity(Gravity.CENTER);
        view.setBackgroundResource(R.drawable.gate_pill);
        return view;
    }

    private TextView text(String value, int size, String color, boolean bold) {
        TextView view = new TextView(this);
        view.setText(value);
        view.setTextSize(size);
        view.setTextColor(Color.parseColor(color));
        view.setTypeface(bold
                ? Typeface.create("sans-serif-medium", Typeface.BOLD)
                : Typeface.create("sans-serif", Typeface.NORMAL));
        return view;
    }

    private String statusColor(String status) {
        switch (status == null ? "" : status) {
            case "active": return MOSS;
            case "unused": return SAND;
            case "expired": return RUST;
            case "disabled": return FAINT;
            default: return MUTED;
        }
    }

    private String shortDate(String iso) {
        long millis = AccessKeys.parseIso(iso);
        return millis > 0 ? AccessKeys.date(millis) : iso;
    }

    private void copy(String value) {
        ClipboardManager clipboard = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
        clipboard.setPrimaryClip(ClipData.newPlainText("liteforge-key", value));
        toast("copied");
    }

    private void shake(View view) {
        view.animate().translationX(0f).setDuration(60).withEndAction(() ->
                view.animate().translationX(-12f).setDuration(50).withEndAction(() ->
                        view.animate().translationX(12f).setDuration(50).withEndAction(() ->
                                view.animate().translationX(0f).setDuration(50).start()
                        ).start()
                ).start()
        ).start();
    }

    private int parse(EditText input, int fallback) {
        try {
            return Integer.parseInt(input.getText().toString().trim());
        } catch (Throwable ignored) {
            return fallback;
        }
    }

    private int clamp(int value, int min, int max) {
        return Math.max(min, Math.min(max, value));
    }

    private void toast(String message) {
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show();
    }

    private LinearLayout.LayoutParams matchWrap() {
        return new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
    }

    private LinearLayout.LayoutParams wrapWrap() {
        return new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
    }

    private int dp(int value) {
        return Math.round(getResources().getDisplayMetrics().density * value);
    }
}
