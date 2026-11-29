package com.valdek.autoclicker;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.ComponentName;
import android.content.Intent;
import android.content.ServiceConnection;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.graphics.PixelFormat;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowManager;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.List;

import rikka.shizuku.Shizuku;

/**
 * Floating controls (panel + numbered targets) drawn over other apps. The taps themselves are made by
 * {@link TapService} inside Shizuku; this service only tells it where and how fast, and shows the count.
 */
public class OverlayService extends Service {
    static OverlayService instance;
    static final String PREFS = "settings";
    static final int MAX_TARGETS = 10;
    private static final String CHANNEL = "controls";

    private final Handler handler = new Handler(Looper.getMainLooper());
    private WindowManager wm;
    private LinearLayout panel;
    private TextView playButton, counter;
    private final List<View> targets = new ArrayList<>();
    private final List<WindowManager.LayoutParams> targetParams = new ArrayList<>();

    private Shizuku.UserServiceArgs serviceArgs;
    private Tapper tapper;
    private boolean running, startWhenConnected;

    private final ServiceConnection connection = new ServiceConnection() {
        @Override public void onServiceConnected(ComponentName name, IBinder binder) {
            if (binder == null || !binder.pingBinder()) return;
            tapper = new Tapper(binder);
            if (startWhenConnected) { startWhenConnected = false; start(); }
        }
        @Override public void onServiceDisconnected(ComponentName name) {
            tapper = null;
            setStopped();
        }
    };

    private final Runnable poll = new Runnable() {
        @Override public void run() {
            if (!running) return;
            long[] s = tapper == null ? null : tapper.status();
            if (s == null) { setStopped(); return; }
            long c = s[0];
            counter.setText(c >= 10000 ? (c / 1000) + "k" : String.valueOf(c));
            if (s[1] == 0) { setStopped(); return; }
            handler.postDelayed(this, 250);
        }
    };

    @Override public IBinder onBind(Intent intent) { return null; }

    @Override
    public void onCreate() {
        super.onCreate();
        instance = this;
        wm = (WindowManager) getSystemService(WINDOW_SERVICE);
        startForeground(1, notification());
        showOverlay();
        bindTapService();
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        showOverlay();
        bindTapService();
        return START_NOT_STICKY;
    }

    @Override
    public void onDestroy() {
        stop();
        removeOverlay();
        try {
            if (serviceArgs != null && Shizuku.pingBinder()) Shizuku.unbindUserService(serviceArgs, connection, true);
        } catch (Throwable ignored) { }
        instance = null;
        super.onDestroy();
    }

    private Notification notification() {
        Notification.Builder b;
        if (Build.VERSION.SDK_INT >= 26) {
            NotificationManager nm = getSystemService(NotificationManager.class);
            nm.createNotificationChannel(new NotificationChannel(CHANNEL, "Floating controls", NotificationManager.IMPORTANCE_LOW));
            b = new Notification.Builder(this, CHANNEL);
        } else {
            b = new Notification.Builder(this);
        }
        PendingIntent open = PendingIntent.getActivity(this, 0, new Intent(this, MainActivity.class),
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        return b.setSmallIcon(R.drawable.ic_notif)
                .setContentTitle("Fast Clicker")
                .setContentText("Floating controls are on. Tap to open settings.")
                .setContentIntent(open)
                .setOngoing(true)
                .build();
    }

    private void bindTapService() {
        if (tapper != null && tapper.alive()) return;
        try {
            if (!Shizuku.pingBinder() || Shizuku.checkSelfPermission() != PackageManager.PERMISSION_GRANTED) return;
            int version = 1;
            try { version = getPackageManager().getPackageInfo(getPackageName(), 0).versionCode; } catch (Exception ignored) { }
            serviceArgs = new Shizuku.UserServiceArgs(new ComponentName(getPackageName(), TapService.class.getName()))
                    .daemon(false).processNameSuffix("taps").debuggable(false).version(version);
            Shizuku.bindUserService(serviceArgs, connection);
        } catch (Throwable t) {
            toast("Could not connect to Shizuku: " + t.getMessage());
        }
    }

    // ---------------------------------------------------------------- overlay

    private int dp(float v) {
        return (int) TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, getResources().getDisplayMetrics());
    }

    @SuppressWarnings("deprecation")
    private WindowManager.LayoutParams overlayParams() {
        int type = Build.VERSION.SDK_INT >= 26 ? WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
                : WindowManager.LayoutParams.TYPE_PHONE;
        WindowManager.LayoutParams p = new WindowManager.LayoutParams(
                WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.WRAP_CONTENT, type,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                PixelFormat.TRANSLUCENT);
        p.gravity = Gravity.TOP | Gravity.LEFT;
        return p;
    }

    private void showOverlay() {
        if (panel != null) return;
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
        close.setOnClickListener(v -> stopSelf());

        panel.addView(handle);
        panel.addView(playButton);
        panel.addView(counter);
        panel.addView(add);
        panel.addView(remove);
        panel.addView(settings);
        panel.addView(close);

        WindowManager.LayoutParams pp = overlayParams();
        pp.x = 0;
        pp.y = getResources().getDisplayMetrics().heightPixels / 4;
        makeDraggable(handle, panel, pp);
        wm.addView(panel, pp);
        addTarget();
    }

    private void removeOverlay() {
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
                    case MotionEvent.ACTION_UP:
                        v.performClick();
                        return true;
                    default:
                        return true;
                }
            }
        });
    }

    /**
     * While tapping, taps must reach the app under the targets: the target windows stop catching touches and
     * drop to half opacity (Android 12+ blocks touches that pass through overlays more opaque than 80%).
     */
    private void setTargetsTouchable(boolean touchable) {
        for (int i = 0; i < targets.size(); i++) {
            WindowManager.LayoutParams p = targetParams.get(i);
            if (touchable) p.flags &= ~WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE;
            else p.flags |= WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE;
            p.alpha = touchable ? 1f : 0.5f;
            try { wm.updateViewLayout(targets.get(i), p); } catch (RuntimeException ignored) { }
        }
    }

    // ---------------------------------------------------------------- tapping

    private void start() {
        if (running || targets.isEmpty()) return;
        if (tapper == null || !tapper.alive()) {
            tapper = null;
            if (!Shizuku.pingBinder()) { toast("Shizuku is not running. Open Shizuku and press Start."); return; }
            if (Shizuku.checkSelfPermission() != PackageManager.PERMISSION_GRANTED) {
                toast("Allow Fast Clicker in Shizuku first (open Fast Clicker settings).");
                return;
            }
            startWhenConnected = true;
            bindTapService();
            toast("Connecting to Shizuku…");
            return;
        }
        SharedPreferences sp = getSharedPreferences(PREFS, MODE_PRIVATE);
        int interval = Math.max(0, sp.getInt("interval", 10));
        int hold = Math.max(0, sp.getInt("hold", 1));
        int jitter = Math.max(0, sp.getInt("jitter", 0));
        long limit = Math.max(0, sp.getInt("count", 0));
        long duration = Math.max(0, sp.getInt("minutes", 0)) * 60_000L;

        int[] xy = new int[targets.size() * 2];
        int[] loc = new int[2];
        for (int i = 0; i < targets.size(); i++) {
            View t = targets.get(i);
            t.getLocationOnScreen(loc);
            xy[2 * i] = loc[0] + t.getWidth() / 2;
            xy[2 * i + 1] = loc[1] + t.getHeight() / 2;
        }

        running = true;
        counter.setText("0");
        playButton.setText("■");
        playButton.setTextColor(0xFFFF6B6B);
        setTargetsTouchable(false);
        // give the window change a moment to apply before the first tap lands
        final Tapper tp = tapper;
        handler.postDelayed(() -> {
            if (!running) return;
            if (!tp.start(xy, interval, hold, jitter, limit, duration)) {
                toast("Shizuku could not tap. Restart Shizuku and try again.");
                setStopped();
                return;
            }
            handler.postDelayed(poll, 250);
        }, 150);
    }

    private void stop() {
        if (!running) return;
        if (tapper != null) tapper.stop();
        setStopped();
    }

    private void setStopped() {
        running = false;
        handler.removeCallbacks(poll);
        if (playButton != null) {
            playButton.setText("▶");
            playButton.setTextColor(0xFF3DDC84);
        }
        setTargetsTouchable(true);
    }

    private void toast(String s) {
        Toast.makeText(this, s, Toast.LENGTH_LONG).show();
    }
}
