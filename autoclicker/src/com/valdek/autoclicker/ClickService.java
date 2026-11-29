package com.valdek.autoclicker;

import android.accessibilityservice.AccessibilityService;
import android.accessibilityservice.GestureDescription;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.drawable.GradientDrawable;
import android.os.Handler;
import android.os.Looper;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowManager;
import android.view.accessibility.AccessibilityEvent;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;

/**
 * Taps the screen through accessibility gestures. Floating controls: a panel (play/stop, add/remove a target,
 * settings, close) and numbered targets you drag onto the spots to tap. Targets are tapped in order, round and round.
 *
 * Speed: each dispatched gesture carries up to 20 taps (the platform's stroke limit), spaced by the hold time
 * plus the interval, so the per-gesture overhead is paid once per 20 taps instead of once per tap.
 */
public class ClickService extends AccessibilityService {
    static ClickService instance;

    static final String PREFS = "settings";
    static final int MAX_TARGETS = 10;
    private static final int MAX_STROKES = 20;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Random random = new Random();
    private WindowManager wm;
    private LinearLayout panel;
    private WindowManager.LayoutParams panelParams;
    private TextView playButton, counter;
    private final List<View> targets = new ArrayList<>();
    private final List<WindowManager.LayoutParams> targetParams = new ArrayList<>();

    private boolean running;
    private int nextTarget;
    private long clicks, limit;
    private int intervalMs, holdMs, jitterPx;
    private long stopAt;
    private int generation; // bumped on every start/stop so stale gesture callbacks are ignored

    @Override
    protected void onServiceConnected() {
        instance = this;
        wm = (WindowManager) getSystemService(WINDOW_SERVICE);
        showOverlay();
    }

    @Override public void onAccessibilityEvent(AccessibilityEvent event) { }

    @Override public void onInterrupt() { stop(); }

    @Override
    public boolean onUnbind(Intent intent) {
        stop();
        hideOverlay();
        instance = null;
        return super.onUnbind(intent);
    }

    @Override
    public void onDestroy() {
        stop();
        hideOverlay();
        instance = null;
        super.onDestroy();
    }

    // ---------------------------------------------------------------- overlay

    private int dp(float v) {
        return (int) TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, getResources().getDisplayMetrics());
    }

    private WindowManager.LayoutParams overlayParams() {
        WindowManager.LayoutParams p = new WindowManager.LayoutParams(
                WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                PixelFormat.TRANSLUCENT);
        p.gravity = Gravity.TOP | Gravity.LEFT;
        return p;
    }

    boolean isOverlayShown() { return panel != null; }

    void showOverlay() {
        if (panel != null || wm == null) return;
        panel = new LinearLayout(this);
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setGravity(Gravity.CENTER_HORIZONTAL);
        panel.setPadding(dp(4), dp(4), dp(4), dp(4));
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(0xE6101418);
        bg.setCornerRadius(dp(14));
        bg.setStroke(dp(1), 0x55FFFFFF);
        panel.setBackground(bg);

        TextView handle = button("⠿", 0xFF8A949E);
        playButton = button("▶", 0xFF3DDC84);
        TextView add = button("+", Color.WHITE);
        TextView remove = button("−", Color.WHITE);
        TextView settings = button("⚙", Color.WHITE);
        TextView close = button("✕", 0xFFFF6B6B);
        counter = new TextView(this);
        counter.setTextColor(0xFFB0BAC4);
        counter.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10);
        counter.setGravity(Gravity.CENTER);
        counter.setText("0");

        playButton.setOnClickListener(v -> { if (running) stop(); else start(); });
        add.setOnClickListener(v -> { if (!running) addTarget(); });
        remove.setOnClickListener(v -> { if (!running) removeTarget(); });
        settings.setOnClickListener(v -> {
            stop();
            startActivity(new Intent(this, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        });
        close.setOnClickListener(v -> hideOverlay());

        panel.addView(handle);
        panel.addView(playButton);
        panel.addView(counter);
        panel.addView(add);
        panel.addView(remove);
        panel.addView(settings);
        panel.addView(close);

        panelParams = overlayParams();
        panelParams.x = 0;
        panelParams.y = getResources().getDisplayMetrics().heightPixels / 4;
        makeDraggable(handle, panel, panelParams);
        wm.addView(panel, panelParams);
        addTarget();
    }

    void hideOverlay() {
        stop();
        if (wm == null) return;
        for (View t : targets) safeRemove(t);
        targets.clear();
        targetParams.clear();
        if (panel != null) safeRemove(panel);
        panel = null;
    }

    private void safeRemove(View v) {
        try { wm.removeView(v); } catch (RuntimeException ignored) { }
    }

    private TextView button(String label, int color) {
        TextView b = new TextView(this);
        b.setText(label);
        b.setTextColor(color);
        b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 20);
        b.setGravity(Gravity.CENTER);
        b.setLayoutParams(new LinearLayout.LayoutParams(dp(44), dp(44)));
        return b;
    }

    private void addTarget() {
        if (targets.size() >= MAX_TARGETS) return;
        int size = dp(56);
        TextView t = new TextView(this);
        t.setText(String.valueOf(targets.size() + 1));
        t.setTextColor(Color.WHITE);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
        t.setGravity(Gravity.CENTER);
        GradientDrawable ring = new GradientDrawable();
        ring.setShape(GradientDrawable.OVAL);
        ring.setColor(0x55FF5A36);
        ring.setStroke(dp(3), 0xFFFF5A36);
        t.setBackground(ring);

        WindowManager.LayoutParams p = overlayParams();
        p.width = size;
        p.height = size;
        int w = getResources().getDisplayMetrics().widthPixels;
        int h = getResources().getDisplayMetrics().heightPixels;
        int n = targets.size();
        p.x = w / 2 - size / 2 + (n % 3 - 1) * dp(70);
        p.y = h / 2 - size / 2 + (n / 3) * dp(70);
        makeDraggable(t, t, p);
        wm.addView(t, p);
        targets.add(t);
        targetParams.add(p);
    }

    private void removeTarget() {
        if (targets.size() <= 1) return;
        int last = targets.size() - 1;
        safeRemove(targets.remove(last));
        targetParams.remove(last);
    }

    private void makeDraggable(View grip, View window, WindowManager.LayoutParams p) {
        grip.setOnTouchListener(new View.OnTouchListener() {
            float downX, downY; int startX, startY;
            @Override public boolean onTouch(View v, MotionEvent e) {
                switch (e.getActionMasked()) {
                    case MotionEvent.ACTION_DOWN:
                        downX = e.getRawX(); downY = e.getRawY(); startX = p.x; startY = p.y;
                        return true;
                    case MotionEvent.ACTION_MOVE:
                        p.x = startX + (int) (e.getRawX() - downX);
                        p.y = startY + (int) (e.getRawY() - downY);
                        try { wm.updateViewLayout(window, p); } catch (RuntimeException ignored) { }
                        return true;
                    default:
                        return true;
                }
            }
        });
    }

    /** While clicking, taps must pass through the targets to the app below, so they stop catching touches. */
    private void setTargetsTouchable(boolean touchable) {
        for (int i = 0; i < targets.size(); i++) {
            WindowManager.LayoutParams p = targetParams.get(i);
            if (touchable) p.flags &= ~WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE;
            else p.flags |= WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE;
            targets.get(i).setAlpha(touchable ? 1f : 0.45f);
            try { wm.updateViewLayout(targets.get(i), p); } catch (RuntimeException ignored) { }
        }
    }

    // ---------------------------------------------------------------- clicking

    void start() {
        if (running || targets.isEmpty()) return;
        SharedPreferences sp = getSharedPreferences(PREFS, MODE_PRIVATE);
        intervalMs = Math.max(0, sp.getInt("interval", 10));
        holdMs = Math.max(1, sp.getInt("hold", 1));
        limit = Math.max(0, sp.getInt("count", 0));
        jitterPx = Math.max(0, sp.getInt("jitter", 0));
        int minutes = Math.max(0, sp.getInt("minutes", 0));
        stopAt = minutes > 0 ? System.currentTimeMillis() + minutes * 60_000L : 0;

        running = true;
        generation++;
        clicks = 0;
        nextTarget = 0;
        counter.setText("0");
        playButton.setText("■");
        playButton.setTextColor(0xFFFF6B6B);
        setTargetsTouchable(false);
        final int gen = generation;
        handler.postDelayed(() -> dispatchBatch(gen), 150); // let the layout change settle before the first tap
    }

    void stop() {
        if (!running) return;
        running = false;
        generation++;
        handler.removeCallbacksAndMessages(null);
        if (playButton != null) {
            playButton.setText("▶");
            playButton.setTextColor(0xFF3DDC84);
        }
        setTargetsTouchable(true);
    }

    private void dispatchBatch(final int gen) {
        if (!running || gen != generation) return;
        if (stopAt > 0 && System.currentTimeMillis() >= stopAt) { stop(); return; }

        int[][] points = new int[targets.size()][];
        int[] loc = new int[2];
        for (int i = 0; i < targets.size(); i++) {
            View t = targets.get(i);
            t.getLocationOnScreen(loc);
            points[i] = new int[] { loc[0] + t.getWidth() / 2, loc[1] + t.getHeight() / 2 };
        }

        int strokes = MAX_STROKES;
        if (limit > 0) strokes = (int) Math.min(strokes, limit - clicks);
        // with long intervals one tap per gesture keeps stop instant and the gesture well under the length limit
        if (intervalMs >= 250) strokes = 1;
        if (strokes <= 0) { stop(); return; }

        GestureDescription.Builder g = new GestureDescription.Builder();
        long period = holdMs + Math.max(1, intervalMs); // at least 1 ms between one tap's lift and the next press
        for (int s = 0; s < strokes; s++) {
            int[] pt = points[nextTarget];
            nextTarget = (nextTarget + 1) % points.length;
            float x = pt[0], y = pt[1];
            if (jitterPx > 0) {
                x += random.nextInt(2 * jitterPx + 1) - jitterPx;
                y += random.nextInt(2 * jitterPx + 1) - jitterPx;
            }
            Path path = new Path();
            path.moveTo(Math.max(0, x), Math.max(0, y));
            g.addStroke(new GestureDescription.StrokeDescription(path, s * period, holdMs));
        }
        final int sent = strokes;
        GestureResultCallback cb = new GestureResultCallback() {
            @Override public void onCompleted(GestureDescription d) { afterBatch(gen, sent); }
            @Override public void onCancelled(GestureDescription d) { afterBatch(gen, 0); }
        };
        if (!dispatchGesture(g.build(), cb, null)) stop();
    }

    private void afterBatch(int gen, int sent) {
        if (!running || gen != generation) return;
        clicks += sent;
        counter.setText(clicks >= 10000 ? (clicks / 1000) + "k" : String.valueOf(clicks));
        if (limit > 0 && clicks >= limit) { stop(); return; }
        handler.postDelayed(() -> dispatchBatch(gen), intervalMs);
    }
}
