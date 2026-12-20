package com.veqxoo.liteforge;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.graphics.Color;
import android.graphics.Typeface;
import android.os.Bundle;
import android.os.Environment;
import android.text.Editable;
import android.text.InputType;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;

// Per-user dashboard: today's account counts, pull to this device, remote delete.
public final class AdminUsersActivity extends Activity {

    private static final String INK = "#F1E7D8";
    private static final String MUTED = "#9C9083";
    private static final String FAINT = "#6E6459";
    private static final String EMBER = "#E06A3F";
    private static final String RUST = "#C05B4A";
    private static final String MOSS = "#8FA97A";
    private static final String SAND = "#C9A36A";

    private String adminKey = "";
    private String query = "";
    private JSONArray users = new JSONArray();
    private LinearLayout listContainer;
    private TextView countLabel;
    private EditText searchInput;

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        adminKey = getIntent().getStringExtra("admin");
        if (adminKey == null) adminKey = "";

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Color.parseColor("#14110F"));
        int pad = dp(18);
        root.setPadding(pad, dp(16), pad, pad);
        setContentView(root);

        if (adminKey.isEmpty()) {
            toast("admin key missing");
            finish();
            return;
        }

        LinearLayout header = new LinearLayout(this);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        root.addView(header, matchWrap());

        TextView back = text("←", 18, MUTED, false);
        back.setPadding(dp(4), dp(4), dp(12), dp(4));
        back.setOnClickListener(v -> finish());
        header.addView(back);

        TextView title = text("USERS", 15, INK, true);
        title.setLetterSpacing(0.14f);
        header.addView(title);

        View spacer = new View(this);
        header.addView(spacer, new LinearLayout.LayoutParams(0, 1, 1f));

        TextView online = text("ONLINE", 8, MOSS, true);
        online.setLetterSpacing(0.10f);
        online.setBackgroundResource(R.drawable.gate_pill);
        online.setPadding(dp(9), dp(5), dp(9), dp(5));
        header.addView(online);

        searchInput = new EditText(this);
        searchInput.setHint("Search user, key or HWID");
        searchInput.setHintTextColor(Color.parseColor(FAINT));
        searchInput.setTextColor(Color.parseColor(INK));
        searchInput.setTextSize(12);
        searchInput.setTypeface(Typeface.MONOSPACE);
        searchInput.setBackgroundResource(R.drawable.gate_field);
        searchInput.setSingleLine(true);
        searchInput.setPadding(dp(11), dp(4), dp(11), dp(4));
        searchInput.setInputType(InputType.TYPE_CLASS_TEXT
                | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        searchInput.addTextChangedListener(new TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {}

            @Override
            public void onTextChanged(CharSequence s, int start, int before, int count) {}

            @Override
            public void afterTextChanged(Editable s) {
                query = s.toString().trim().toLowerCase(Locale.ROOT);
                renderList();
            }
        });
        LinearLayout.LayoutParams searchParams = matchWrap();
        searchParams.topMargin = dp(14);
        root.addView(searchInput, searchParams);

        LinearLayout actions = new LinearLayout(this);
        actions.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams actionsParams = matchWrap();
        actionsParams.topMargin = dp(8);
        root.addView(actions, actionsParams);

        TextView refresh = action("REFRESH", SAND);
        actions.addView(refresh, new LinearLayout.LayoutParams(0, dp(38), 1f));
        refresh.setOnClickListener(v -> refreshUsers());

        countLabel = text("", 9, FAINT, false);
        countLabel.setLetterSpacing(0.10f);
        LinearLayout.LayoutParams countParams = matchWrap();
        countParams.topMargin = dp(12);
        root.addView(countLabel, countParams);

        ScrollView scroll = new ScrollView(this);
        scroll.setVerticalScrollBarEnabled(false);
        root.addView(scroll, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        listContainer = new LinearLayout(this);
        listContainer.setOrientation(LinearLayout.VERTICAL);
        scroll.addView(listContainer);

        refreshUsers();
    }

    private void refreshUsers() {
        AccessKeys.adminUsers(adminKey, (ok, data, message) -> {
            if (!ok) {
                toast(message);
                return;
            }
            users = data;
            renderList();
        });
    }

    private void renderList() {
        if (listContainer == null) return;
        listContainer.removeAllViews();
        List<JSONObject> shown = new ArrayList<>();
        for (int i = 0; i < users.length(); i++) {
            JSONObject user = users.optJSONObject(i);
            if (user == null) continue;
            if (!query.isEmpty()) {
                String haystack = (user.optString("owner_name") + " "
                        + user.optString("key") + " " + user.optString("hwid") + " "
                        + user.optString("model")).toLowerCase(Locale.ROOT);
                if (!haystack.contains(query)) continue;
            }
            shown.add(user);
        }
        countLabel.setText(shown.size() + " USER" + (shown.size() == 1 ? "" : "S"));
        if (shown.isEmpty()) {
            TextView empty = text("No users yet.", 11, FAINT, false);
            empty.setGravity(Gravity.CENTER);
            empty.setPadding(0, dp(24), 0, dp(24));
            listContainer.addView(empty, matchWrap());
            return;
        }
        for (JSONObject user : shown) {
            LinearLayout.LayoutParams params = matchWrap();
            params.topMargin = dp(8);
            listContainer.addView(buildUserCard(user), params);
        }
    }

    private View buildUserCard(JSONObject user) {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackgroundResource(R.drawable.gate_field);
        card.setPadding(dp(12), dp(11), dp(12), dp(10));

        LinearLayout top = new LinearLayout(this);
        top.setOrientation(LinearLayout.HORIZONTAL);
        top.setGravity(Gravity.CENTER_VERTICAL);
        card.addView(top, matchWrap());

        String owner = user.optString("owner_name", "");
        if (owner.isEmpty()) owner = "unnamed";
        TextView name = text(owner, 13, INK, true);
        top.addView(name, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        String status = user.optString("status", "unused");
        TextView statusPill = text(status.toUpperCase(Locale.ROOT), 7,
                statusColor(status), true);
        statusPill.setLetterSpacing(0.08f);
        statusPill.setBackgroundResource(R.drawable.gate_pill);
        statusPill.setPadding(dp(8), dp(4), dp(8), dp(4));
        top.addView(statusPill);

        String key = user.optString("key", "");
        TextView keyView = text(key, 10, SAND, false);
        keyView.setTypeface(Typeface.MONOSPACE);
        LinearLayout.LayoutParams keyParams = matchWrap();
        keyParams.topMargin = dp(3);
        card.addView(keyView, keyParams);

        LinearLayout counts = new LinearLayout(this);
        counts.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams countsParams = matchWrap();
        countsParams.topMargin = dp(8);
        card.addView(counts, countsParams);
        counts.addView(statTile("TODAY", String.valueOf(user.optInt("today")), MOSS), tileParams(0));
        counts.addView(statTile("TOTAL", String.valueOf(user.optInt("total")), SAND), tileParams(6));
        counts.addView(statTile("DEVICES", String.valueOf(user.optInt("devices")), INK), tileParams(6));

        String hwid = user.optString("hwid", "");
        String model = user.optString("model", "");
        if (!hwid.isEmpty() || !model.isEmpty()) {
            TextView device = text((hwid.isEmpty() ? "" : "HWID " + hwid)
                    + (model.isEmpty() ? "" : " · " + model), 8, FAINT, false);
            device.setTypeface(Typeface.MONOSPACE);
            LinearLayout.LayoutParams deviceParams = matchWrap();
            deviceParams.topMargin = dp(4);
            card.addView(device, deviceParams);
        }

        String seen = user.optString("last_seen", "");
        String expiry = user.optString("expires_at", "");
        String meta = (seen.isEmpty() || "null".equals(seen) ? "never seen" : "seen " + shortDate(seen))
                + " · " + (expiry.isEmpty() || "null".equals(expiry)
                ? "not activated" : "until " + shortDate(expiry));
        TextView metaView = text(meta, 8, MUTED, false);
        LinearLayout.LayoutParams metaParams = matchWrap();
        metaParams.topMargin = dp(3);
        card.addView(metaView, metaParams);

        if (!user.optString("wipe_requested_at", "").isEmpty()
                && !"null".equals(user.optString("wipe_requested_at", ""))) {
            TextView wipe = text("wipe queued · removes their workbook on next launch",
                    8, RUST, true);
            LinearLayout.LayoutParams wipeParams = matchWrap();
            wipeParams.topMargin = dp(4);
            card.addView(wipe, wipeParams);
        }

        LinearLayout buttons = new LinearLayout(this);
        buttons.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams buttonsParams = matchWrap();
        buttonsParams.topMargin = dp(8);
        card.addView(buttons, buttonsParams);

        TextView copy = miniAction("COPY", MUTED);
        buttons.addView(copy, new LinearLayout.LayoutParams(0, dp(32), 1f));
        copy.setOnClickListener(v -> copy(key));

        TextView pull = miniAction("PULL", SAND);
        LinearLayout.LayoutParams pullParams = new LinearLayout.LayoutParams(0, dp(32), 1f);
        pullParams.leftMargin = dp(6);
        buttons.addView(pull, pullParams);
        pull.setOnClickListener(v -> pullAccounts(user));

        TextView delete = miniAction("DELETE", RUST);
        LinearLayout.LayoutParams deleteParams = new LinearLayout.LayoutParams(0, dp(32), 1f);
        deleteParams.leftMargin = dp(6);
        buttons.addView(delete, deleteParams);
        delete.setOnClickListener(v -> confirmDelete(user));

        return card;
    }

    private void pullAccounts(JSONObject user) {
        String key = user.optString("key", "");
        String owner = user.optString("owner_name", "");
        toast("pulling…");
        AccessKeys.adminPull(adminKey, key, (ok, body, message) -> {
            if (!ok || body == null) {
                toast(message);
                return;
            }
            JSONArray accounts = body.optJSONArray("accounts");
            String name = body.optString("owner_name", owner);
            if (name.isEmpty()) name = "user";
            String safe = name.replaceAll("[^A-Za-z0-9._-]", "_");
            File dir = new File(Environment.getExternalStorageDirectory(), "Accounts/pulled");
            String stamp = new SimpleDateFormat("yyyyMMdd-HHmm", Locale.US).format(new Date());
            File target = new File(dir, safe + "-" + stamp + ".xlsx");
            new Thread(() -> {
                int written = 0;
                int count = accounts == null ? 0 : accounts.length();
                for (int i = 0; i < count; i++) {
                    JSONObject account = accounts.optJSONObject(i);
                    if (account == null) continue;
                    if (AccountSheet.append(target, account.optString("uid"),
                            account.optString("password"), account.optString("twofa"),
                            account.optString("cookies"))) {
                        written++;
                    }
                }
                final int total = written;
                runOnUiThread(() -> toast(total + " saved · " + target.getAbsolutePath()));
            }, "lf-pull").start();
        });
    }

    private void confirmDelete(JSONObject user) {
        String key = user.optString("key", "");
        String owner = user.optString("owner_name", "");
        if (owner.isEmpty()) owner = key;
        new AlertDialog.Builder(this)
                .setTitle("delete " + owner + "'s accounts?")
                .setMessage("Marks every stored account deleted. Device wipe also removes "
                        + "the workbook from their phone on its next launch.")
                .setNegativeButton("cancel", null)
                .setNeutralButton("server only", (d, w) -> deleteAccounts(key, false))
                .setPositiveButton("delete + wipe", (d, w) -> deleteAccounts(key, true))
                .show();
    }

    private void deleteAccounts(String key, boolean wipe) {
        AccessKeys.adminDeleteAccounts(adminKey, key, wipe, (ok, body, message) -> {
            toast(message);
            if (ok) refreshUsers();
        });
    }

    private View statTile(String label, String value, String color) {
        LinearLayout tile = new LinearLayout(this);
        tile.setOrientation(LinearLayout.VERTICAL);
        tile.setBackgroundResource(R.drawable.gate_pill);
        tile.setPadding(dp(9), dp(6), dp(9), dp(6));
        TextView valueView = text(value, 14, color, true);
        tile.addView(valueView);
        TextView labelView = text(label, 7, MUTED, false);
        labelView.setLetterSpacing(0.10f);
        tile.addView(labelView);
        return tile;
    }

    private LinearLayout.LayoutParams tileParams(int marginStart) {
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(0, dp(46), 1f);
        params.leftMargin = dp(marginStart);
        return params;
    }

    private TextView action(String label, String color) {
        TextView view = text(label, 10, color, true);
        view.setLetterSpacing(0.10f);
        view.setGravity(Gravity.CENTER);
        view.setBackgroundResource(R.drawable.gate_pill);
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

    private void toast(String message) {
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show();
    }

    private LinearLayout.LayoutParams matchWrap() {
        return new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
    }

    private int dp(int value) {
        return Math.round(getResources().getDisplayMetrics().density * value);
    }
}
