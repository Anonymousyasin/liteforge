package com.veqxoo.liteforge;

import android.app.Activity;
import android.app.Dialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.os.Handler;
import android.os.Looper;
import android.text.InputType;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.view.animation.DecelerateInterpolator;
import android.view.animation.OvershootInterpolator;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.Locale;

// Animated access-key gate: key field, device chips and a slide-to-verify thumb.
public final class AccessGate {

    public interface Listener {
        void onResult(boolean granted);
    }

    private final Activity activity;
    private final Listener listener;
    private final Handler handler = new Handler(Looper.getMainLooper());

    private Dialog dialog;
    private LinearLayout card;
    private EditText keyInput;
    private TextView status;
    private TextView thumb;
    private TextView trackLabel;
    private FrameLayout track;
    private boolean busy;
    private float dragStartX;
    private float downRawX;
    private int maxTravel;

    public AccessGate(Activity activity, Listener listener) {
        this.activity = activity;
        this.listener = listener;
    }

    public void show() {
        dialog = new Dialog(activity);
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);
        dialog.setCancelable(false);

        FrameLayout root = new FrameLayout(activity);
        root.setBackgroundColor(Color.parseColor("#F2080608"));
        int pad = dp(22);
        root.setPadding(pad, pad, pad, pad);

        card = new LinearLayout(activity);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackgroundResource(R.drawable.gate_panel);
        card.setPadding(dp(20), dp(18), dp(20), dp(18));
        FrameLayout.LayoutParams cardParams = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.CENTER);
        root.addView(card, cardParams);

        // header
        LinearLayout header = new LinearLayout(activity);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        card.addView(header, matchWrap());

        TextView brand = text("LITEFORGE", 12, "#E06A3F", Typeface.BOLD);
        brand.setLetterSpacing(0.20f);
        header.addView(brand);

        TextView smart = pill("SMART ACCESS", "#C9A36A");
        LinearLayout.LayoutParams smartParams = wrapWrap();
        smartParams.leftMargin = dp(8);
        header.addView(smart, smartParams);

        View spacer = new View(activity);
        header.addView(spacer, new LinearLayout.LayoutParams(0, 1, 1f));

        TextView close = text("×", 22, "#9C9083", Typeface.NORMAL);
        close.setGravity(Gravity.CENTER);
        close.setPadding(dp(8), dp(2), dp(2), dp(6));
        close.setOnClickListener(v -> exit());
        header.addView(close);

        // hero key
        FrameLayout hero = new FrameLayout(activity);
        hero.setBackgroundResource(R.drawable.gate_accent);
        LinearLayout.LayoutParams heroParams = new LinearLayout.LayoutParams(dp(58), dp(58));
        heroParams.gravity = Gravity.CENTER_HORIZONTAL;
        heroParams.topMargin = dp(20);
        card.addView(hero, heroParams);
        TextView keyIcon = text("⚿", 26, "#1A120E", Typeface.BOLD);
        keyIcon.setGravity(Gravity.CENTER);
        hero.addView(keyIcon, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        hero.setScaleX(0.86f);
        hero.setScaleY(0.86f);
        hero.animate().scaleX(1f).scaleY(1f).setDuration(420)
                .setInterpolator(new OvershootInterpolator(1.6f)).start();

        TextView title = text("Access key", 22, "#F1E7D8", Typeface.BOLD);
        title.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams titleParams = wrapWrap();
        titleParams.gravity = Gravity.CENTER_HORIZONTAL;
        titleParams.topMargin = dp(14);
        card.addView(title, titleParams);

        TextView subtitle = text("Enter your key to unlock the forge.", 11, "#9C9083",
                Typeface.NORMAL);
        subtitle.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams subParams = wrapWrap();
        subParams.gravity = Gravity.CENTER_HORIZONTAL;
        subParams.topMargin = dp(4);
        card.addView(subtitle, subParams);

        // device chips
        LinearLayout chips = new LinearLayout(activity);
        chips.setOrientation(LinearLayout.HORIZONTAL);
        chips.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams chipsParams = matchWrap();
        chipsParams.topMargin = dp(14);
        card.addView(chips, chipsParams);

        TextView idChip = pill("ID · " + AccessKeys.shortHwid(activity), "#9C9083");
        chips.addView(idChip);
        TextView modelChip = pill(AccessKeys.model(), "#9C9083");
        LinearLayout.LayoutParams modelParams = wrapWrap();
        modelParams.leftMargin = dp(7);
        chips.addView(modelChip, modelParams);

        // key field
        LinearLayout field = new LinearLayout(activity);
        field.setOrientation(LinearLayout.HORIZONTAL);
        field.setGravity(Gravity.CENTER_VERTICAL);
        field.setBackgroundResource(R.drawable.gate_field);
        field.setPadding(dp(12), dp(2), dp(10), dp(2));
        LinearLayout.LayoutParams fieldParams = matchWrap();
        fieldParams.topMargin = dp(14);
        card.addView(field, fieldParams);

        keyInput = new EditText(activity);
        keyInput.setHint("LF-XXXX-XXXX-XXXX");
        keyInput.setHintTextColor(Color.parseColor("#6E6459"));
        keyInput.setTextColor(Color.parseColor("#F1E7D8"));
        keyInput.setTextSize(13);
        keyInput.setTypeface(Typeface.MONOSPACE);
        keyInput.setBackground(null);
        keyInput.setSingleLine(true);
        keyInput.setInputType(InputType.TYPE_CLASS_TEXT
                | InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS
                | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        field.addView(keyInput, new LinearLayout.LayoutParams(0,
                dp(46), 1f));

        TextView paste = text("PASTE", 9, "#E06A3F", Typeface.BOLD);
        paste.setLetterSpacing(0.10f);
        paste.setPadding(dp(8), dp(10), dp(4), dp(10));
        paste.setOnClickListener(v -> pasteKey());
        field.addView(paste);

        // slide track
        track = new FrameLayout(activity);
        track.setBackgroundResource(R.drawable.gate_track);
        LinearLayout.LayoutParams trackParams = matchWrap();
        trackParams.height = dp(54);
        trackParams.topMargin = dp(12);
        card.addView(track, trackParams);

        trackLabel = text("Slide to verify", 11, "#9C9083", Typeface.NORMAL);
        trackLabel.setGravity(Gravity.CENTER);
        track.addView(trackLabel, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        thumb = text("→", 18, "#1A120E", Typeface.BOLD);
        thumb.setGravity(Gravity.CENTER);
        thumb.setBackgroundResource(R.drawable.gate_accent);
        FrameLayout.LayoutParams thumbParams = new FrameLayout.LayoutParams(
                dp(46), dp(46), Gravity.START | Gravity.CENTER_VERTICAL);
        thumbParams.leftMargin = dp(4);
        track.addView(thumb, thumbParams);
        thumb.setOnTouchListener(this::onThumbTouch);
        track.post(() -> maxTravel = Math.max(1, track.getWidth() - thumb.getWidth() - dp(8)));

        // status
        status = text("", 10, "#9C9083", Typeface.NORMAL);
        status.setGravity(Gravity.CENTER);
        status.setMinLines(2);
        LinearLayout.LayoutParams statusParams = matchWrap();
        statusParams.topMargin = dp(10);
        card.addView(status, statusParams);

        LinearLayout footer = new LinearLayout(activity);
        footer.setOrientation(LinearLayout.HORIZONTAL);
        footer.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams footerParams = matchWrap();
        footerParams.topMargin = dp(16);
        card.addView(footer, footerParams);

        TextView admin = text("ADMIN", 8, "#6E6459", Typeface.BOLD);
        admin.setLetterSpacing(0.18f);
        admin.setPadding(dp(2), dp(6), dp(2), dp(6));
        admin.setOnClickListener(v -> activity.startActivity(
                new android.content.Intent(activity, AdminKeysActivity.class)));
        footer.addView(admin);

        View footerSpacer = new View(activity);
        footer.addView(footerSpacer, new LinearLayout.LayoutParams(0, 1, 1f));

        TextView dev = text("DEV · VANTA", 8, "#6E6459", Typeface.NORMAL);
        dev.setLetterSpacing(0.18f);
        footer.addView(dev);

        dialog.setContentView(root);
        Window window = dialog.getWindow();
        if (window != null) {
            window.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
            window.setLayout(WindowManager.LayoutParams.MATCH_PARENT,
                    WindowManager.LayoutParams.MATCH_PARENT);
            window.addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
            WindowManager.LayoutParams attrs = window.getAttributes();
            attrs.dimAmount = 0f;
            window.setAttributes(attrs);
        }
        dialog.setOnKeyListener((d, keyCode, event) -> {
            if (keyCode == android.view.KeyEvent.KEYCODE_BACK
                    && event.getAction() == android.view.KeyEvent.ACTION_UP) {
                exit();
                return true;
            }
            return false;
        });

        card.setAlpha(0f);
        card.setScaleX(0.92f);
        card.setScaleY(0.92f);
        card.setTranslationY(dp(26));
        dialog.show();
        card.animate().alpha(1f).scaleX(1f).scaleY(1f).translationY(0f)
                .setDuration(280).setInterpolator(new DecelerateInterpolator()).start();
    }

    private boolean onThumbTouch(View view, MotionEvent event) {
        if (busy) return true;
        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                downRawX = event.getRawX();
                dragStartX = thumb.getX();
                return true;
            case MotionEvent.ACTION_MOVE: {
                float x = dragStartX + (event.getRawX() - downRawX);
                x = Math.max(0f, Math.min(maxTravel, x));
                thumb.setX(x);
                float progress = maxTravel <= 0 ? 0f : x / maxTravel;
                trackLabel.setAlpha(1f - progress);
                return true;
            }
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL: {
                float progress = maxTravel <= 0 ? 0f : thumb.getX() / maxTravel;
                if (progress > 0.72f && event.getActionMasked() == MotionEvent.ACTION_UP) {
                    thumb.animate().x(maxTravel).setDuration(120).start();
                    authenticate();
                } else {
                    thumb.animate().x(0f).setDuration(180).start();
                    trackLabel.animate().alpha(1f).setDuration(180).start();
                }
                return true;
            }
            default:
                return false;
        }
    }

    private void authenticate() {
        String key = keyInput.getText().toString().trim().toUpperCase(Locale.ROOT);
        if (key.isEmpty()) {
            fail("Enter a key first.");
            return;
        }
        busy = true;
        keyInput.setEnabled(false);
        setStatus("Verifying key…", "#C9A36A");
        AccessKeys.validate(activity, key, (ok, data, message) -> {
            if (ok) {
                long expiry = AccessKeys.parseIso(data == null ? "" : data.optString("expires_at", ""));
                String until = expiry > 0 ? " until " + AccessKeys.date(expiry) : "";
                setStatus("Access granted" + until, "#8FA97A");
                thumb.setText("✓");
                handler.postDelayed(this::grant, 620);
            } else {
                fail(message);
            }
        });
    }

    private void grant() {
        card.animate().alpha(0f).scaleX(1.04f).scaleY(1.04f).setDuration(240)
                .setInterpolator(new DecelerateInterpolator())
                .withEndAction(() -> {
                    if (dialog != null && dialog.isShowing()) dialog.dismiss();
                    listener.onResult(true);
                }).start();
    }

    private void fail(String message) {
        busy = false;
        keyInput.setEnabled(true);
        setStatus(message, "#C05B4A");
        thumb.animate().x(0f).setDuration(200).start();
        trackLabel.animate().alpha(1f).setDuration(200).start();
        card.animate().translationX(-14f).setDuration(60).withEndAction(() ->
                card.animate().translationX(14f).setDuration(60).withEndAction(() ->
                        card.animate().translationX(-8f).setDuration(60).withEndAction(() ->
                                card.animate().translationX(8f).setDuration(60).withEndAction(() ->
                                        card.animate().translationX(0f).setDuration(60).start()
                                ).start()
                        ).start()
                ).start()
        ).start();
    }

    private void setStatus(String message, String color) {
        status.setText(message);
        status.setTextColor(Color.parseColor(color));
    }

    private void pasteKey() {
        try {
            ClipboardManager clipboard = (ClipboardManager) activity
                    .getSystemService(Context.CLIPBOARD_SERVICE);
            ClipData clip = clipboard.getPrimaryClip();
            if (clip != null && clip.getItemCount() > 0) {
                CharSequence value = clip.getItemAt(0).coerceToText(activity);
                if (value != null) {
                    keyInput.setText(value.toString().trim().toUpperCase(Locale.ROOT));
                    keyInput.setSelection(keyInput.length());
                }
            }
        } catch (Throwable ignored) {
        }
    }

    private void exit() {
        if (dialog != null && dialog.isShowing()) dialog.dismiss();
        listener.onResult(false);
    }

    private TextView text(String value, int size, String color, int style) {
        TextView view = new TextView(activity);
        view.setText(value);
        view.setTextSize(size);
        view.setTextColor(Color.parseColor(color));
        view.setTypeface(Typeface.create("sans-serif-medium", style));
        return view;
    }

    private TextView pill(String value, String color) {
        TextView view = text(value, 8, color, Typeface.NORMAL);
        view.setLetterSpacing(0.08f);
        view.setBackgroundResource(R.drawable.gate_pill);
        view.setPadding(dp(9), dp(5), dp(9), dp(5));
        view.setMaxLines(1);
        return view;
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
        return Math.round(activity.getResources().getDisplayMetrics().density * value);
    }
}
