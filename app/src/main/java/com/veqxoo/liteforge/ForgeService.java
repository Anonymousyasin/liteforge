package com.veqxoo.liteforge;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.PowerManager;

import org.json.JSONObject;

// Foreground anchor: keeps the process, wake lock and lane WebViews alive when
// LiteForge leaves the screen. Restarts itself after process death if a run was active.
public final class ForgeService extends Service {

    public static final String ACTION_START = "com.veqxoo.liteforge.action.START";
    public static final String ACTION_STOP = "com.veqxoo.liteforge.action.STOP";

    private static final String CHANNEL = "liteforge_engine";
    private static final int NOTIFICATION_ID = 4107;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private PowerManager.WakeLock wakeLock;
    private NotificationManager notificationManager;

    private final Runnable tick = new Runnable() {
        @Override
        public void run() {
            try {
                notificationManager.notify(NOTIFICATION_ID, buildNotification(statusLine()));
            } catch (Throwable ignored) {
            }
            handler.postDelayed(this, 2000);
        }
    };

    public static void start(Context context) {
        Intent intent = new Intent(context, ForgeService.class).setAction(ACTION_START);
        if (Build.VERSION.SDK_INT >= 26) {
            context.startForegroundService(intent);
        } else {
            context.startService(intent);
        }
    }

    public static void stop(Context context) {
        context.stopService(new Intent(context, ForgeService.class));
    }

    @Override
    public void onCreate() {
        super.onCreate();
        notificationManager = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        if (Build.VERSION.SDK_INT >= 26) {
            NotificationChannel channel = new NotificationChannel(CHANNEL, "LiteForge engine",
                    NotificationManager.IMPORTANCE_LOW);
            channel.setDescription("Keeps lane automation running in the background");
            channel.setShowBadge(false);
            notificationManager.createNotificationChannel(channel);
        }
        startForeground(NOTIFICATION_ID, buildNotification("starting engine"));
        try {
            PowerManager power = (PowerManager) getSystemService(POWER_SERVICE);
            wakeLock = power.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "LiteForge::engine");
            wakeLock.setReferenceCounted(false);
            wakeLock.acquire();
        } catch (Throwable ignored) {
        }
        handler.postDelayed(tick, 1500);
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        String action = intent == null ? null : intent.getAction();
        if (ACTION_STOP.equals(action)) {
            LaneManager.get().init(this);
            LaneManager.get().stopRun();
            stopSelf();
            return START_NOT_STICKY;
        }
        LaneManager.get().init(this);
        if (intent == null) {
            SharedPreferences prefs = getSharedPreferences("liteforge", MODE_PRIVATE);
            if (prefs.getBoolean("active", false) && !LaneManager.get().running()) {
                LaneManager.get().resumeFromService();
            }
        }
        return START_STICKY;
    }

    @Override
    public void onTaskRemoved(Intent rootIntent) {
        // Keep the engine alive when the task is swiped away.
    }

    @Override
    public void onDestroy() {
        handler.removeCallbacksAndMessages(null);
        if (wakeLock != null && wakeLock.isHeld()) {
            try {
                wakeLock.release();
            } catch (Throwable ignored) {
            }
        }
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    private String statusLine() {
        try {
            JSONObject stats = new JSONObject(NativeEngine.stats());
            int made = stats.optInt("created");
            int active = stats.optInt("active");
            int failed = stats.optInt("failed");
            return made + " made · " + active + " live · " + failed + " failed · "
                    + ProxyPool.summary();
        } catch (Throwable ignored) {
            return "engine running · " + ProxyPool.summary();
        }
    }

    private Notification buildNotification(String text) {
        Intent open = new Intent(this, MainActivity.class);
        open.setFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        PendingIntent content = PendingIntent.getActivity(this, 1, open,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        Intent stop = new Intent(this, ForgeService.class).setAction(ACTION_STOP);
        PendingIntent stopIntent = PendingIntent.getService(this, 2, stop,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        Notification.Builder builder;
        if (Build.VERSION.SDK_INT >= 26) {
            builder = new Notification.Builder(this, CHANNEL);
        } else {
            builder = new Notification.Builder(this);
        }
        builder.setSmallIcon(R.drawable.ic_stat_forge)
                .setContentTitle("LiteForge running in background")
                .setContentText(text)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setContentIntent(content)
                .addAction(0, "STOP", stopIntent);
        return builder.build();
    }
}
