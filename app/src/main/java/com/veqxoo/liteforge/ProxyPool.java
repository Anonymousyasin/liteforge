package com.veqxoo.liteforge;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import javax.net.ssl.SNIHostName;
import javax.net.ssl.SSLParameters;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.SSLSocketFactory;

// Scrapes open proxy lists, keeps only exits that tunnel TLS to Facebook's signup
// endpoint, and hands out one never-reused exit per lane. No direct fallback.
public final class ProxyPool {

    public interface Listener {
        void onProxyStatus(String status);
    }

    public interface Callback {
        void onResult(Entry entry);
    }

    public static final class Entry {
        public final String host;
        public final int port;
        public volatile String exitIp;
        public volatile long checkedAt;

        Entry(String host, int port, String exitIp, long checkedAt) {
            this.host = host;
            this.port = port;
            this.exitIp = exitIp;
            this.checkedAt = checkedAt;
        }

        public String label() {
            return host + ":" + port;
        }
    }

    private static final String PREFS = "liteforge";
    private static final String KEY_POOL = "proxyPool";
    private static final String UA =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 "
                    + "(KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36";
    private static final int MAX_CANDIDATES = 5000;
    private static final int MAX_VERIFIED = 200;
    private static final long STALE_MS = 12L * 60L * 1000L;

    private static final String[] SOURCES = {
            "https://raw.githubusercontent.com/TheSpeedX/PROXY-List/master/http.txt",
            "https://raw.githubusercontent.com/monosans/proxy-list/main/proxies/http.txt",
            "https://raw.githubusercontent.com/proxifly/free-proxy-list/main/proxies/protocols/http/data.txt",
            "https://raw.githubusercontent.com/proxifly/free-proxy-list/main/proxies/protocols/https/data.txt",
            "https://raw.githubusercontent.com/proxifly/free-proxy-list/main/proxies/all/data.txt",
            "https://raw.githubusercontent.com/clarketm/proxy-list/master/proxy-list-raw.txt",
            "https://raw.githubusercontent.com/roosterkid/openproxylist/main/HTTPS_RAW.txt",
            "https://raw.githubusercontent.com/vakhov/fresh-proxy-list/master/http.txt",
            "https://raw.githubusercontent.com/ALIILAPRO/Proxy/main/http.txt",
            "https://raw.githubusercontent.com/mmpx12/proxy-list/master/http.txt",
            "https://raw.githubusercontent.com/rdavydov/proxy-list/main/proxies/http.txt",
            "https://raw.githubusercontent.com/prxchk/proxy-list/main/http.txt",
            "https://raw.githubusercontent.com/maximilianfeix/free-proxy-list/main/stable.txt",
            "https://raw.githubusercontent.com/maximilianfeix/free-proxy-list/main/http.txt",
            "https://raw.githubusercontent.com/maximilianfeix/free-proxy-list/main/all.txt"
    };

    private static final Pattern ENDPOINT =
            Pattern.compile("(\\d{1,3}(?:\\.\\d{1,3}){3}):(\\d{2,5})");

    private static final Object LOCK = new Object();
    private static final List<Entry> VERIFIED = new ArrayList<>();
    private static final Set<String> USED = Collections.synchronizedSet(new HashSet<String>());

    private static final ExecutorService SCRAPE = Executors.newFixedThreadPool(32);
    private static final ExecutorService MANUAL = Executors.newFixedThreadPool(4);
    private static final ExecutorService ACQUIRE = Executors.newSingleThreadExecutor();

    private static SharedPreferences prefs;
    private static volatile Listener listener;
    private static volatile boolean scraping;
    private static volatile long lastRefresh;
    private static volatile String phase = "idle";
    private static volatile String directIp = "";
    private static final AtomicInteger checked = new AtomicInteger();
    private static final AtomicInteger total = new AtomicInteger();

    private ProxyPool() {}

    public static void init(Context context) {
        if (prefs != null) return;
        prefs = context.getApplicationContext()
                .getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        load();
        MANUAL.execute(ProxyPool::fetchDirectIp);
    }

    public static void setListener(Listener value) {
        listener = value;
    }

    public static String summary() {
        int pool;
        synchronized (LOCK) {
            pool = VERIFIED.size();
        }
        String text = "pool " + pool + " · used " + USED.size();
        if (scraping) {
            text += " · " + phase;
        }
        return text;
    }

    public static void resetRun() {
        USED.clear();
        notifyStatus();
    }

    public static void refresh(Context context) {
        init(context);
        if (scraping) return;
        long now = System.currentTimeMillis();
        if (now - lastRefresh < 60000L) return;
        lastRefresh = now;
        scraping = true;
        phase = "scraping sources";
        notifyStatus();
        SCRAPE.execute(() -> {
            try {
                scrapeAndValidate();
            } catch (Throwable ignored) {
            } finally {
                scraping = false;
                phase = "ready";
                persist();
                notifyStatus();
            }
        });
    }

    public static void addManual(Context context, String text) {
        init(context);
        if (text == null || text.trim().isEmpty()) return;
        LinkedHashSet<String> endpoints = parse(text);
        if (endpoints.isEmpty()) return;
        phase = "manual " + endpoints.size();
        notifyStatus();
        final AtomicInteger left = new AtomicInteger(endpoints.size());
        final AtomicInteger added = new AtomicInteger();
        for (String endpoint : endpoints) {
            MANUAL.execute(() -> {
                try {
                    String[] hp = split(endpoint);
                    if (hp != null) {
                        Entry entry = validate(hp[0], Integer.parseInt(hp[1]));
                        if (entry != null && addVerified(entry)) added.incrementAndGet();
                    }
                } catch (Throwable ignored) {
                } finally {
                    if (left.decrementAndGet() == 0) {
                        phase = "ready";
                        persist();
                        notifyStatus();
                    }
                }
            });
        }
    }

    public static void acquireFreshAsync(Callback callback) {
        ACQUIRE.execute(() -> {
            Entry picked = null;
            List<Entry> snapshot;
            synchronized (LOCK) {
                snapshot = new ArrayList<>(VERIFIED);
            }
            for (Entry entry : snapshot) {
                if (entry.exitIp == null || entry.exitIp.isEmpty()) continue;
                if (USED.contains(entry.exitIp)) continue;
                if (entry.exitIp.equals(directIp)) continue;
                long now = System.currentTimeMillis();
                if (now - entry.checkedAt > STALE_MS) {
                    Entry fresh = validate(entry.host, entry.port);
                    if (fresh == null) {
                        synchronized (LOCK) {
                            VERIFIED.remove(entry);
                        }
                        persist();
                        continue;
                    }
                    entry.exitIp = fresh.exitIp;
                    entry.checkedAt = now;
                    if (USED.contains(entry.exitIp) || entry.exitIp.equals(directIp)) continue;
                }
                if (USED.add(entry.exitIp)) {
                    picked = entry;
                    break;
                }
            }
            if (callback != null) callback.onResult(picked);
        });
    }

    public static void release(Entry entry) {
        if (entry == null) return;
        USED.remove(entry.exitIp);
        notifyStatus();
    }

    public static void markDead(Entry entry) {
        if (entry == null) return;
        synchronized (LOCK) {
            VERIFIED.remove(entry);
        }
        persist();
        notifyStatus();
    }

    private static void scrapeAndValidate() {
        LinkedHashSet<String> candidates = new LinkedHashSet<>();
        ExecutorService fetchers = Executors.newFixedThreadPool(8);
        try {
            List<Future<String>> futures = new ArrayList<>();
            for (String source : SOURCES) {
                futures.add(fetchers.submit(() -> fetch(source)));
            }
            for (Future<String> future : futures) {
                try {
                    String body = future.get(25, TimeUnit.SECONDS);
                    if (body == null || body.isEmpty()) continue;
                    for (String endpoint : parse(body)) {
                        if (candidates.size() >= MAX_CANDIDATES) break;
                        candidates.add(endpoint);
                    }
                } catch (Throwable ignored) {
                }
            }
        } finally {
            fetchers.shutdownNow();
        }
        if (candidates.isEmpty()) {
            phase = "no sources";
            return;
        }

        total.set(candidates.size());
        checked.set(0);
        phase = "tcp 0/" + candidates.size();
        notifyStatus();

        final List<String> open = Collections.synchronizedList(new ArrayList<>());
        final CountDownLatch tcpLatch = new CountDownLatch(candidates.size());
        for (String endpoint : candidates) {
            SCRAPE.execute(() -> {
                try {
                    String[] hp = split(endpoint);
                    if (hp != null && tcpOpen(hp[0], Integer.parseInt(hp[1]))) {
                        open.add(endpoint);
                    }
                } catch (Throwable ignored) {
                } finally {
                    int done = checked.incrementAndGet();
                    if (done % 50 == 0) {
                        phase = "tcp " + done + "/" + total.get();
                        notifyStatus();
                    }
                    tcpLatch.countDown();
                }
            });
        }
        try {
            tcpLatch.await(30, TimeUnit.MINUTES);
        } catch (InterruptedException ignored) {
        }

        if (open.isEmpty()) {
            phase = "tcp 0 open";
            return;
        }

        checked.set(0);
        total.set(open.size());
        phase = "fb 0/" + open.size();
        notifyStatus();

        final CountDownLatch fbLatch = new CountDownLatch(open.size());
        for (String endpoint : new ArrayList<>(open)) {
            SCRAPE.execute(() -> {
                try {
                    String[] hp = split(endpoint);
                    if (hp != null) {
                        Entry entry = validate(hp[0], Integer.parseInt(hp[1]));
                        if (entry != null) {
                            addVerified(entry);
                            persist();
                        }
                    }
                } catch (Throwable ignored) {
                } finally {
                    int done = checked.incrementAndGet();
                    if (done % 5 == 0) {
                        phase = "fb " + done + "/" + total.get();
                        notifyStatus();
                    }
                    fbLatch.countDown();
                }
            });
        }
        try {
            fbLatch.await(30, TimeUnit.MINUTES);
        } catch (InterruptedException ignored) {
        }
        phase = "checked " + total.get() + " · " + summary();
    }

    private static boolean addVerified(Entry entry) {
        if (entry == null || entry.exitIp == null || entry.exitIp.isEmpty()) return false;
        if (!directIp.isEmpty() && entry.exitIp.equals(directIp)) return false;
        synchronized (LOCK) {
            if (VERIFIED.size() >= MAX_VERIFIED) return false;
            for (Entry existing : VERIFIED) {
                if (existing.exitIp != null && existing.exitIp.equals(entry.exitIp)) {
                    return false;
                }
                if (existing.host.equals(entry.host) && existing.port == entry.port) {
                    return false;
                }
            }
            VERIFIED.add(entry);
        }
        notifyStatus();
        return true;
    }

    private static Entry validate(String host, int port) {
        String fb = facebookStatus(host, port);
        if (fb == null) return null;
        if (!(fb.contains(" 200") || fb.contains(" 301") || fb.contains(" 302")
                || fb.contains(" 303"))) {
            return null;
        }
        String exit = exitIp(host, port);
        if (exit == null || exit.isEmpty()) return null;
        return new Entry(host, port, exit, System.currentTimeMillis());
    }

    private static String facebookStatus(String host, int port) {
        SSLSocket tunnel = null;
        try {
            tunnel = openTunnel(host, port, "m.facebook.com", 443);
            if (tunnel == null) return null;
            OutputStream out = tunnel.getOutputStream();
            String request = "GET /reg/ HTTP/1.1\r\n"
                    + "Host: m.facebook.com\r\n"
                    + "User-Agent: " + UA + "\r\n"
                    + "Accept: text/html,application/xhtml+xml\r\n"
                    + "Accept-Language: en-US,en;q=0.9\r\n"
                    + "Connection: close\r\n\r\n";
            out.write(request.getBytes(StandardCharsets.ISO_8859_1));
            out.flush();
            return readLine(tunnel.getInputStream());
        } catch (Throwable ignored) {
            return null;
        } finally {
            close(tunnel);
        }
    }

    private static String exitIp(String host, int port) {
        String ip = tunnelBody(host, port, "api.ipify.org", "/");
        if (!isIp(ip)) ip = tunnelBody(host, port, "checkip.amazonaws.com", "/");
        return isIp(ip) ? ip : null;
    }

    private static String tunnelBody(String host, int port, String target, String path) {
        SSLSocket tunnel = null;
        try {
            tunnel = openTunnel(host, port, target, 443);
            if (tunnel == null) return null;
            OutputStream out = tunnel.getOutputStream();
            String request = "GET " + path + " HTTP/1.1\r\n"
                    + "Host: " + target + "\r\n"
                    + "User-Agent: " + UA + "\r\n"
                    + "Accept: text/plain,*/*\r\n"
                    + "Connection: close\r\n\r\n";
            out.write(request.getBytes(StandardCharsets.ISO_8859_1));
            out.flush();
            InputStream in = tunnel.getInputStream();
            String status = readLine(in);
            if (status == null || !status.contains(" 200")) return null;
            String line;
            int guard = 0;
            do {
                line = readLine(in);
                guard++;
            } while (line != null && !line.isEmpty() && guard < 80);
            ByteArrayOutputStream body = new ByteArrayOutputStream();
            byte[] buffer = new byte[256];
            int n;
            while ((n = in.read(buffer)) > 0 && body.size() < 64) {
                body.write(buffer, 0, Math.min(n, 64 - body.size()));
            }
            return body.toString("UTF-8").trim();
        } catch (Throwable ignored) {
            return null;
        } finally {
            close(tunnel);
        }
    }

    private static SSLSocket openTunnel(String proxyHost, int proxyPort,
                                        String targetHost, int targetPort) {
        Socket raw = new Socket();
        try {
            raw.connect(new InetSocketAddress(proxyHost, proxyPort), 5000);
            raw.setSoTimeout(9000);
            raw.setTcpNoDelay(true);
            OutputStream out = raw.getOutputStream();
            String connect = "CONNECT " + targetHost + ":" + targetPort + " HTTP/1.1\r\n"
                    + "Host: " + targetHost + ":" + targetPort + "\r\n"
                    + "User-Agent: " + UA + "\r\n"
                    + "Proxy-Connection: keep-alive\r\n\r\n";
            out.write(connect.getBytes(StandardCharsets.ISO_8859_1));
            out.flush();
            InputStream in = raw.getInputStream();
            String status = readLine(in);
            if (status == null || !status.contains(" 200")) {
                raw.close();
                return null;
            }
            String line;
            int guard = 0;
            do {
                line = readLine(in);
                guard++;
            } while (line != null && !line.isEmpty() && guard < 80);

            SSLSocket ssl = (SSLSocket) ((SSLSocketFactory) SSLSocketFactory.getDefault())
                    .createSocket(raw, targetHost, targetPort, true);
            ssl.setSoTimeout(9000);
            try {
                SSLParameters params = ssl.getSSLParameters();
                params.setServerNames(Collections.singletonList(new SNIHostName(targetHost)));
                ssl.setSSLParameters(params);
            } catch (Throwable ignored) {
            }
            ssl.startHandshake();
            return ssl;
        } catch (Throwable error) {
            close(raw);
            return null;
        }
    }

    private static String readLine(InputStream in) {
        try {
            ByteArrayOutputStream line = new ByteArrayOutputStream();
            int c;
            while ((c = in.read()) >= 0) {
                if (c == '\n') break;
                if (c != '\r') line.write(c);
                if (line.size() > 512) break;
            }
            if (c < 0 && line.size() == 0) return null;
            return line.toString("ISO-8859-1");
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static boolean tcpOpen(String host, int port) {
        Socket socket = new Socket();
        try {
            socket.connect(new InetSocketAddress(host, port), 2200);
            return true;
        } catch (Throwable ignored) {
            return false;
        } finally {
            close(socket);
        }
    }

    private static String fetch(String source) {
        HttpURLConnection conn = null;
        try {
            conn = (HttpURLConnection) new URL(source).openConnection();
            conn.setConnectTimeout(12000);
            conn.setReadTimeout(15000);
            conn.setRequestProperty("User-Agent", UA);
            conn.setRequestProperty("Accept", "text/plain,*/*");
            int code = conn.getResponseCode();
            if (code < 200 || code >= 400) return "";
            InputStream in = conn.getInputStream();
            ByteArrayOutputStream body = new ByteArrayOutputStream();
            byte[] buffer = new byte[16384];
            int n;
            while ((n = in.read(buffer)) > 0 && body.size() < 3 * 1024 * 1024) {
                body.write(buffer, 0, n);
            }
            in.close();
            return body.toString("UTF-8");
        } catch (Throwable ignored) {
            return "";
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    private static void fetchDirectIp() {
        if (!directIp.isEmpty()) return;
        directIp = directIp("https://api.ipify.org");
        if (directIp.isEmpty()) directIp = directIp("https://checkip.amazonaws.com");
        notifyStatus();
    }

    private static String directIp(String url) {
        HttpURLConnection conn = null;
        try {
            conn = (HttpURLConnection) new URL(url).openConnection();
            conn.setConnectTimeout(10000);
            conn.setReadTimeout(12000);
            conn.setRequestProperty("User-Agent", UA);
            InputStream in = conn.getInputStream();
            ByteArrayOutputStream body = new ByteArrayOutputStream();
            byte[] buffer = new byte[128];
            int n;
            while ((n = in.read(buffer)) > 0 && body.size() < 64) {
                body.write(buffer, 0, n);
            }
            in.close();
            String ip = body.toString("UTF-8").trim();
            return isIp(ip) ? ip : "";
        } catch (Throwable ignored) {
            return "";
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    private static LinkedHashSet<String> parse(String text) {
        LinkedHashSet<String> endpoints = new LinkedHashSet<>();
        if (text == null) return endpoints;
        Matcher matcher = ENDPOINT.matcher(text);
        while (matcher.find()) {
            String host = matcher.group(1);
            int port;
            try {
                port = Integer.parseInt(matcher.group(2));
            } catch (Throwable ignored) {
                continue;
            }
            if (!routable(host, port)) continue;
            endpoints.add(host + ":" + port);
            if (endpoints.size() >= MAX_CANDIDATES) break;
        }
        return endpoints;
    }

    private static String[] split(String endpoint) {
        int idx = endpoint.lastIndexOf(':');
        if (idx <= 0) return null;
        try {
            return new String[]{endpoint.substring(0, idx),
                    endpoint.substring(idx + 1)};
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static boolean routable(String host, int port) {
        if (port < 80 || port > 65535) return false;
        String[] parts = host.split("\\.");
        if (parts.length != 4) return false;
        int a;
        int b;
        try {
            a = Integer.parseInt(parts[0]);
            b = Integer.parseInt(parts[1]);
            for (String part : parts) {
                int value = Integer.parseInt(part);
                if (value < 0 || value > 255) return false;
            }
        } catch (Throwable ignored) {
            return false;
        }
        if (a == 0 || a == 10 || a == 127) return false;
        if (a == 169 && b == 254) return false;
        if (a == 172 && b >= 16 && b <= 31) return false;
        if (a == 192 && b == 168) return false;
        if (a == 100 && b >= 64 && b <= 127) return false;
        return true;
    }

    private static boolean isIp(String value) {
        if (value == null) return false;
        String ip = value.trim();
        if (ip.length() < 7 || ip.length() > 45) return false;
        if (!ip.matches("[0-9a-fA-F:.]+")) return false;
        if (!ip.contains(".") && !ip.contains(":")) return false;
        if (ip.equals(directIp)) return false;
        return true;
    }

    private static void load() {
        try {
            String raw = prefs.getString(KEY_POOL, "[]");
            JSONArray array = new JSONArray(raw);
            long now = System.currentTimeMillis();
            synchronized (LOCK) {
                VERIFIED.clear();
                for (int i = 0; i < array.length() && VERIFIED.size() < MAX_VERIFIED; i++) {
                    JSONObject object = array.optJSONObject(i);
                    if (object == null) continue;
                    String host = object.optString("h", "");
                    int port = object.optInt("p", 0);
                    String exit = object.optString("e", "");
                    long checkedAt = object.optLong("t", 0);
                    if (host.isEmpty() || port <= 0 || exit.isEmpty()) continue;
                    if (now - checkedAt > 24L * 60L * 60L * 1000L) continue;
                    if (!routable(host, port)) continue;
                    boolean duplicate = false;
                    for (Entry existing : VERIFIED) {
                        if (existing.exitIp.equals(exit)) {
                            duplicate = true;
                            break;
                        }
                    }
                    if (duplicate) continue;
                    VERIFIED.add(new Entry(host, port, exit, checkedAt));
                }
            }
        } catch (Throwable ignored) {
        }
    }

    private static void persist() {
        if (prefs == null) return;
        try {
            JSONArray array = new JSONArray();
            synchronized (LOCK) {
                for (Entry entry : VERIFIED) {
                    JSONObject object = new JSONObject();
                    object.put("h", entry.host);
                    object.put("p", entry.port);
                    object.put("e", entry.exitIp);
                    object.put("t", entry.checkedAt);
                    array.put(object);
                }
            }
            prefs.edit().putString(KEY_POOL, array.toString()).apply();
        } catch (Throwable ignored) {
        }
    }

    private static void notifyStatus() {
        Listener sink = listener;
        if (sink != null) sink.onProxyStatus(summary());
    }

    private static void close(Socket socket) {
        if (socket == null) return;
        try {
            socket.close();
        } catch (Throwable ignored) {
        }
    }
}
