package com.veqxoo.liteforge;

import java.nio.ByteBuffer;
import java.util.Locale;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

final class Totp {

    private static final String ALPHABET = "ABCDEFGHIJKLMNOPQRSTUVWXYZ234567";
    private static final long STEP_MS = 30000L;

    private Totp() {}

    static String normalize(String raw) {
        if (raw == null) return "";
        return raw.toUpperCase(Locale.ROOT).replaceAll("[^A-Z2-7]", "");
    }

    static boolean plausible(String key) {
        return key != null && key.length() >= 16 && key.length() <= 40;
    }

    static String code(String secret, long timeMillis) {
        byte[] key = base32(secret);
        if (key.length == 0) return "";
        long counter = timeMillis / STEP_MS;
        byte[] message = ByteBuffer.allocate(8).putLong(counter).array();
        try {
            Mac mac = Mac.getInstance("HmacSHA1");
            mac.init(new SecretKeySpec(key, "HmacSHA1"));
            byte[] hash = mac.doFinal(message);
            int offset = hash[hash.length - 1] & 0x0F;
            int binary = ((hash[offset] & 0x7F) << 24)
                    | ((hash[offset + 1] & 0xFF) << 16)
                    | ((hash[offset + 2] & 0xFF) << 8)
                    | (hash[offset + 3] & 0xFF);
            return String.format(Locale.US, "%06d", binary % 1000000);
        } catch (Throwable error) {
            return "";
        }
    }

    static long nextWindowAt(long timeMillis) {
        return ((timeMillis / STEP_MS) + 1L) * STEP_MS + 1200L;
    }

    private static byte[] base32(String secret) {
        String clean = normalize(secret);
        if (clean.isEmpty()) return new byte[0];
        byte[] out = new byte[clean.length() * 5 / 8];
        int buffer = 0;
        int bits = 0;
        int count = 0;
        for (int i = 0; i < clean.length(); i++) {
            int value = ALPHABET.indexOf(clean.charAt(i));
            if (value < 0) continue;
            buffer = (buffer << 5) | value;
            bits += 5;
            if (bits >= 8) {
                bits -= 8;
                if (count < out.length) {
                    out[count++] = (byte) ((buffer >> bits) & 0xFF);
                }
            }
        }
        if (count == out.length) return out;
        byte[] trimmed = new byte[count];
        System.arraycopy(out, 0, trimmed, 0, count);
        return trimmed;
    }
}
