package com.veqxoo.liteforge;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;

// Pushes created accounts to the signed-in key's cloud row and applies
// admin delete / wipe commands to local storage.
public final class AccountSync {

    private static final AtomicBoolean CHECKING = new AtomicBoolean();
    private static final Handler MAIN = new Handler(Looper.getMainLooper());

    private AccountSync() {}

    public static void push(Context context, JSONObject account) {
        if (context == null || account == null) return;
        if (!Supabase.configured() || !AccessKeys.unlocked(context)) return;
        String key = AccessKeys.sessionKey(context);
        if (key == null || key.isEmpty()) return;
        String uid = account.optString("uid", "");
        if (uid.isEmpty()) return;
        AccessKeys.syncAccount(key, AccessKeys.hwid(context), uid,
                account.optString("password", ""), account.optString("twofa", ""),
                account.optString("cookies", ""), account.optString("status", "created"),
                AccessKeys.model(), (ok, data, message) -> {
                });
    }

    public static void checkCommands(Context context) {
        if (context == null) return;
        if (!Supabase.configured() || !AccessKeys.unlocked(context)) return;
        if (!CHECKING.compareAndSet(false, true)) return;
        final Context app = context.getApplicationContext();
        final String key = AccessKeys.sessionKey(app);
        final String hwid = AccessKeys.hwid(app);
        AccessKeys.myStatus(key, hwid, (ok, data, message) -> {
            if (!ok || data == null) {
                CHECKING.set(false);
                return;
            }
            final boolean wipe = data.optBoolean("wipe", false);
            final JSONArray uids = data.optJSONArray("delete_uids");
            new Thread(() -> {
                try {
                    if (wipe) {
                        File file = AccountSheet.file();
                        if (file.exists()) file.delete();
                    }
                    if (uids != null && uids.length() > 0) {
                        Set<String> set = new HashSet<>();
                        for (int i = 0; i < uids.length(); i++) {
                            String uid = uids.optString(i, "");
                            if (!uid.isEmpty()) set.add(uid);
                        }
                        if (!set.isEmpty()) AccountSheet.remove(set);
                    }
                } catch (Throwable ignored) {
                } finally {
                    MAIN.post(() -> {
                        try {
                            if (wipe) {
                                Set<String> all = new HashSet<>();
                                for (JSONObject account : LaneManager.get().accountsSnapshot()) {
                                    all.add(account.optString("uid", ""));
                                }
                                if (!all.isEmpty()) LaneManager.get().removeAccounts(all);
                                AccessKeys.ackWipe(key, hwid, (done, body, note) -> {
                                });
                            }
                            if (uids != null && uids.length() > 0) {
                                Set<String> set = new HashSet<>();
                                for (int i = 0; i < uids.length(); i++) {
                                    String uid = uids.optString(i, "");
                                    if (!uid.isEmpty()) set.add(uid);
                                }
                                if (!set.isEmpty()) {
                                    LaneManager.get().removeAccounts(set);
                                    AccessKeys.ackDeleted(key, hwid, uids, (done, body, note) -> {
                                    });
                                }
                            }
                        } finally {
                            CHECKING.set(false);
                        }
                    });
                }
            }, "lf-command-sync").start();
        });
    }
}
