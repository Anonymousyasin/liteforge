package com.veqxoo.liteforge;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.util.Base64;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;

// Fetches a random portrait for a freshly created account from free,
// unlimited image endpoints. Sources are tried in order until a real JPEG
// arrives; nothing here is billed or rate-keyed.
final class RandomImage {

    private static final String UA =
            "Mozilla/5.0 (Linux; Android 13; SM-A536B) AppleWebKit/537.36 "
                    + "(KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36";

    interface Callback {
        void onImage(File file, String base64);
    }

    private RandomImage() {}

    static void fetchAsync(Context context, String gender, Callback callback) {
        Context app = context.getApplicationContext();
        new Thread(() -> {
            File file = fetch(app, gender);
            String base64 = "";
            if (file != null) {
                try (FileInputStream in = new FileInputStream(file);
                     ByteArrayOutputStream out = new ByteArrayOutputStream()) {
                    byte[] chunk = new byte[8192];
                    int n;
                    while ((n = in.read(chunk)) > 0) out.write(chunk, 0, n);
                    base64 = Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP);
                } catch (Throwable ignored) {}
            }
            String finalBase64 = base64;
            new Handler(Looper.getMainLooper()).post(() -> callback.onImage(file, finalBase64));
        }, "lf-pfp").start();
    }

    private static File fetch(Context context, String gender) {
        boolean female = "Female".equalsIgnoreCase(gender);
        String seed = Long.toHexString(System.nanoTime());
        String[] sources = {
                "https://randomuser.me/api/portraits/" + (female ? "women" : "men")
                        + "/" + (int) (Math.random() * 90) + ".jpg",
                "https://api.dicebear.com/9.x/notionists/jpg?seed=" + seed + "&size=512",
                "https://picsum.photos/seed/" + seed + "/512",
        };
        File dir = new File(context.getCacheDir(), "pfp");
        if (!dir.exists() && !dir.mkdirs()) return null;
        for (String source : sources) {
            byte[] bytes = download(source);
            if (bytes == null || bytes.length < 1024) continue;
            if (bytes.length < 2
                    || (bytes[0] & 0xFF) != 0xFF || (bytes[1] & 0xFF) != 0xD8) {
                continue; // not a JPEG
            }
            File out = new File(dir, "pfp_" + seed + ".jpg");
            try (FileOutputStream stream = new FileOutputStream(out)) {
                stream.write(bytes);
                return out;
            } catch (Throwable ignored) {}
        }
        return null;
    }

    private static byte[] download(String url) {
        HttpURLConnection conn = null;
        try {
            conn = (HttpURLConnection) new URL(url).openConnection();
            conn.setInstanceFollowRedirects(true);
            conn.setConnectTimeout(15000);
            conn.setReadTimeout(20000);
            conn.setRequestProperty("User-Agent", UA);
            conn.setRequestProperty("Accept", "image/jpeg,image/*;q=0.9,*/*;q=0.5");
            if (conn.getResponseCode() != 200) return null;
            try (InputStream in = conn.getInputStream();
                 ByteArrayOutputStream out = new ByteArrayOutputStream()) {
                byte[] chunk = new byte[8192];
                int n;
                while ((n = in.read(chunk)) > 0) {
                    out.write(chunk, 0, n);
                    if (out.size() > 4 * 1024 * 1024) return null;
                }
                return out.toByteArray();
            }
        } catch (Throwable ignored) {
            return null;
        } finally {
            if (conn != null) conn.disconnect();
        }
    }
}
