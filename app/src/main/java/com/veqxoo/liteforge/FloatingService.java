package com.veqxoo.liteforge;

import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.PixelFormat;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.provider.Settings;
import android.util.DisplayMetrics;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

import org.json.JSONObject;

// Floating control panel: draggable by the header, resizable from the corner grip.
public final class FloatingService extends Service implements LaneManager.Listener {

    private static final String CHANNEL_ID = "floating";
    private static final int NOTIFICATION_ID = 4108;

    private WindowManager windowManager;
    private FrameLayout root;
    private WindowManager.LayoutParams params;
    private TextView statusView;
    private TextView detailView;
    private TextView stopView;
    private final Handler handler = new Handler(Looper.getMainLooper());

    private final Runnable tick = new Runnable() {
        @Override
        public void run() {
            refresh();
            handler.postDelayed(this, 1000);
        }
    };

    public static void start(Context context) {
        context.startService(new Intent(context, FloatingService.class));
    }

    public static void stop(Context context) {
        context.stopService(new Intent(context, FloatingService.class));
    }

    @Override
    public void onCreate() {
        super.onCreate();
        if (!Settings.canDrawOverlays(this)) {
            stopSelf();
            return;
        }
        LaneManager.get().init(this);
        LaneManager.get().addListener(this);
        windowManager = (WindowManager) getSystemService(WINDOW_SERVICE);
        buildPanel();
        try {
            windowManager.addView(root, params);
        } catch (Throwable error) {
            stopSelf();
            return;
        }
        handler.post(tick);
    }

    private void buildPanel() {
        DisplayMetrics metrics = getResources().getDisplayMetrics();
        int width = Math.min(metrics.widthPixels - dp(16), dp(250));
        int height = dp(150);

        root = new FrameLayout(this);
        root.setBackgroundResource(R.drawable.panel);

        LinearLayout content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setPadding(dp(14), dp(12), dp(14), dp(12));
        FrameLayout.LayoutParams contentParams = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT);
        root.addView(content, contentParams);

        LinearLayout header = new LinearLayout(this);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        content.addView(header, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        TextView title = new TextView(this);
        title.setText("LITEFORGE");
        title.setTextSize(10);
        title.setLetterSpacing(0.16f);
        title.setTextColor(Color.parseColor("#E06A3F"));
        header.addView(title, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView close = new TextView(this);
        close.setText("×");
        close.setTextSize(18);
        close.setTextColor(Color.parseColor("#9C9083"));
        close.setPadding(dp(10), dp(2), dp(4), dp(4));
        close.setOnClickListener(v -> stopSelf());
        header.addView(close);

        statusView = new TextView(this);
        statusView.setTextSize(13);
        statusView.setTextColor(Color.parseColor("#F1E7D8"));
        statusView.setPadding(0, dp(8), 0, 0);
        content.addView(statusView);

        detailView = new TextView(this);
        detailView.setTextSize(9);
        detailView.setTextColor(Color.parseColor("#9C9083"));
        detailView.setPadding(0, dp(3), 0, 0);
        content.addView(detailView);

        LinearLayout actions = new LinearLayout(this);
        actions.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams actionParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        actionParams.topMargin = dp(10);
        content.addView(actions, actionParams);

        stopView = new TextView(this);
        stopView.setText("STOP");
        stopView.setTextSize(10);
        stopView.setLetterSpacing(0.10f);
        stopView.setGravity(Gravity.CENTER);
        stopView.setTextColor(Color.parseColor("#1A120E"));
        stopView.setBackgroundResource(R.drawable.btn_primary);
        stopView.setPadding(dp(8), dp(9), dp(8), dp(9));
        stopView.setOnClickListener(v -> LaneManager.get().stopRun());
        actions.addView(stopView, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView open = new TextView(this);
        open.setText("OPEN");
        open.setTextSize(10);
        open.setLetterSpacing(0.10f);
        open.setGravity(Gravity.CENTER);
        open.setTextColor(Color.parseColor("#C9A36A"));
        open.setBackgroundResource(R.drawable.btn_ghost);
        open.setPadding(dp(8), dp(9), dp(8), dp(9));
        open.setOnClickListener(v -> {
            Intent intent = new Intent(this, MainActivity.class);
            intent.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP);
            try {
                startActivity(intent);
            } catch (Throwable ignored) {
            }
        });
        LinearLayout.LayoutParams openParams = new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        openParams.leftMargin = dp(8);
        actions.addView(open, openParams);

        TextView grip = new TextView(this);
        grip.setText("◢");
        grip.setTextSize(14);
        grip.setTextColor(Color.parseColor("#6E6459"));
        grip.setPadding(dp(10), dp(4), dp(6), dp(4));
        FrameLayout.LayoutParams gripParams = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM | Gravity.END);
        root.addView(grip, gripParams);

        int type = Build.VERSION.SDK_INT >= 26
                ? WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
                : WindowManager.LayoutParams.TYPE_PHONE;
        params = new WindowManager.LayoutParams(width, height, type,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                        | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
                PixelFormat.TRANSLUCENT);
        params.gravity = Gravity.TOP | Gravity.START;
        params.x = dp(16);
        params.y = dp(120);

        header.setOnTouchListener(new DragListener());
        grip.setOnTouchListener(new ResizeListener());
    }

    private final class DragListener implements View.OnTouchListener {
        private float downX;
        private float downY;
        private int startX;
        private int startY;

        @Override
        public boolean onTouch(View view, MotionEvent event) {
            switch (event.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    downX = event.getRawX();
                    downY = event.getRawY();
                    startX = params.x;
                    startY = params.y;
                    return true;
                case MotionEvent.ACTION_MOVE: {
                    DisplayMetrics metrics = getResources().getDisplayMetrics();
                    int maxX = Math.max(0, metrics.widthPixels - params.width);
                    int maxY = Math.max(0, metrics.heightPixels - params.height);
                    params.x = Math.max(0, Math.min(maxX,
                            startX + Math.round(event.getRawX() - downX)));
                    params.y = Math.max(0, Math.min(maxY,
                            startY + Math.round(event.getRawY() - downY)));
                    try {
                        windowManager.updateViewLayout(root, params);
                    } catch (Throwable ignored) {
                    }
                    return true;
                }
                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL:
                    return true;
                default:
                    return false;
            }
        }
    }

    private final class ResizeListener implements View.OnTouchListener {
        private float downX;
        private float downY;
        private int startWidth;
        private int startHeight;

        @Override
        public boolean onTouch(View view, MotionEvent event) {
            switch (event.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    downX = event.getRawX();
                    downY = event.getRawY();
                    startWidth = params.width;
                    startHeight = params.height;
                    return true;
                case MotionEvent.ACTION_MOVE: {
                    DisplayMetrics metrics = getResources().getDisplayMetrics();
                    int minWidth = dp(180);
                    int minHeight = dp(112);
                    int maxWidth = Math.max(minWidth, metrics.widthPixels - params.x);
                    int maxHeight = Math.max(minHeight, metrics.heightPixels - params.y);
                    int width = startWidth + Math.round(event.getRawX() - downX);
                    int height = startHeight + Math.round(event.getRawY() - downY);
                    params.width = Math.max(minWidth, Math.min(maxWidth, width));
                    params.height = Math.max(minHeight, Math.min(maxHeight, height));
                    try {
                        windowManager.updateViewLayout(root, params);
                    } catch (Throwable ignored) {
                    }
                    return true;
                }
                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL:
                    return true;
                default:
                    return false;
            }
        }
    }

    private void refresh() {
        if (statusView == null || detailView == null || stopView == null) return;
        LaneManager manager = LaneManager.get();
        boolean running = manager.running();
        statusView.setText(running ? "RUNNING" : "IDLE");
        statusView.setTextColor(Color.parseColor(running ? "#8FA97A" : "#9C9083"));
        stopView.setAlpha(running ? 1f : 0.45f);
        try {
            JSONObject stats = new JSONObject(NativeEngine.stats());
            detailView.setText(stats.optInt("created") + " made · "
                    + stats.optInt("active") + " live · " + stats.optInt("failed")
                    + " fail · " + ProxyPool.summary());
        } catch (Throwable ignored) {
            detailView.setText(ProxyPool.summary());
        }
    }

    @Override
    public void onRunningChanged(boolean running) {
        refresh();
    }

    @Override
    public void onProxyStatus(String status) {
        refresh();
    }

    @Override
    public void onDestroy() {
        handler.removeCallbacksAndMessages(null);
        LaneManager.get().removeListener(this);
        if (root != null && windowManager != null) {
            try {
                windowManager.removeView(root);
            } catch (Throwable ignored) {
            }
        }
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    private int dp(int value) {
        return Math.round(getResources().getDisplayMetrics().density * value);
    }
}
