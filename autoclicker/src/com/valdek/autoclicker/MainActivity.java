package com.valdek.autoclicker;

import android.app.Activity;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.provider.Settings;
import android.text.InputType;
import android.util.TypedValue;
import android.view.Gravity;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import rikka.shizuku.Shizuku;

/** Setup checklist (Shizuku, Shizuku permission, draw over apps) plus the speed settings. */
public class MainActivity extends Activity {
    private static final String SHIZUKU_PKG = "moe.shizuku.privileged.api";
    private static final String[][] FIELDS = {
            // key, label, hint, default
            { "interval", "Interval between taps (ms)", "0 = as fast as possible", "10" },
            { "hold", "Tap length (ms)", "1 is a quick tap; raise it if an app misses taps", "1" },
            { "count", "Stop after this many taps", "0 = never", "0" },
            { "minutes", "Stop after this many minutes", "0 = never", "0" },
            { "jitter", "Random offset (px)", "Moves each tap a little around the target; 0 = off", "0" },
    };

    private SharedPreferences prefs;
    private final EditText[] inputs = new EditText[FIELDS.length];
    private TextView status;
    private Button mainButton;

    private final Shizuku.OnBinderReceivedListener binderReceived = () -> runOnUiThread(this::refresh);
    private final Shizuku.OnBinderDeadListener binderDead = () -> runOnUiThread(this::refresh);
    private final Shizuku.OnRequestPermissionResultListener permissionResult = (code, result) -> runOnUiThread(this::refresh);

    private int dp(float v) {
        return (int) TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, getResources().getDisplayMetrics());
    }

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        prefs = getSharedPreferences(OverlayService.PREFS, MODE_PRIVATE);

        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setPadding(dp(20), dp(28), dp(20), dp(28));

        TextView title = text("⚡ Fast Clicker", 28, Color.WHITE);
        title.setTypeface(title.getTypeface(), Typeface.BOLD);
        col.addView(title);
        status = text("", 15, 0xFFB0BAC4);
        status.setPadding(0, dp(8), 0, dp(14));
        status.setLineSpacing(dp(2), 1f);
        col.addView(status);

        mainButton = new Button(this);
        mainButton.setAllCaps(false);
        mainButton.setTextSize(TypedValue.COMPLEX_UNIT_SP, 17);
        mainButton.setTextColor(Color.WHITE);
        GradientDrawable bb = new GradientDrawable();
        bb.setColor(0xFFFF5A36);
        bb.setCornerRadius(dp(12));
        mainButton.setBackground(bb);
        mainButton.setOnClickListener(v -> onMainButton());
        col.addView(mainButton, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(54)));

        for (int i = 0; i < FIELDS.length; i++) {
            TextView label = text(FIELDS[i][1], 15, Color.WHITE);
            label.setPadding(0, dp(20), 0, dp(2));
            col.addView(label);
            EditText e = new EditText(this);
            e.setInputType(InputType.TYPE_CLASS_NUMBER);
            e.setTextColor(Color.WHITE);
            e.setText(String.valueOf(prefs.getInt(FIELDS[i][0], Integer.parseInt(FIELDS[i][3]))));
            e.setSelectAllOnFocus(true);
            inputs[i] = e;
            col.addView(e);
            col.addView(text(FIELDS[i][2], 12, 0xFF8A949E));
        }

        TextView help = text(
                "How to set up (once)\n\n"
                        + "1. Install Shizuku from the Play Store (free).\n"
                        + "2. Open Shizuku and start it with \"Wireless debugging\" (Shizuku shows the steps; you need "
                        + "Wi-Fi and Developer options on). After a phone restart, press Start in Shizuku again.\n"
                        + "3. Come back here and press the orange button until it says \"Start floating controls\".\n\n"
                        + "How to use\n\n"
                        + "Drag the numbered circle onto the spot to tap. + adds more targets (tapped in order), "
                        + "− removes the last one. ▶ starts, ■ stops, ⠿ moves the panel, ⚙ opens this screen, ✕ closes.\n\n"
                        + "Fastest: interval 0 and tap length 1. If an app misses taps, raise the interval to 10–30 ms.",
                14, 0xFFB0BAC4);
        help.setPadding(0, dp(28), 0, 0);
        help.setLineSpacing(dp(2), 1f);
        col.addView(help);

        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        scroll.addView(col);
        setContentView(scroll);

        Shizuku.addBinderReceivedListenerSticky(binderReceived);
        Shizuku.addBinderDeadListener(binderDead);
        Shizuku.addRequestPermissionResultListener(permissionResult);
    }

    @Override
    protected void onDestroy() {
        Shizuku.removeBinderReceivedListener(binderReceived);
        Shizuku.removeBinderDeadListener(binderDead);
        Shizuku.removeRequestPermissionResultListener(permissionResult);
        super.onDestroy();
    }

    private TextView text(String s, int sp, int color) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        t.setTextColor(color);
        t.setGravity(Gravity.START);
        return t;
    }

    @Override protected void onResume() { super.onResume(); refresh(); }

    @Override protected void onPause() { super.onPause(); save(); }

    private void save() {
        SharedPreferences.Editor ed = prefs.edit();
        for (int i = 0; i < FIELDS.length; i++) {
            int v;
            try { v = Integer.parseInt(inputs[i].getText().toString().trim()); }
            catch (NumberFormatException ex) { v = Integer.parseInt(FIELDS[i][3]); }
            ed.putInt(FIELDS[i][0], Math.max(0, Math.min(v, 1_000_000)));
        }
        ed.apply();
    }

    private enum Step { INSTALL_SHIZUKU, START_SHIZUKU, OLD_SHIZUKU, ALLOW_SHIZUKU, ALLOW_OVERLAY, READY }

    private boolean shizukuInstalled() {
        try { getPackageManager().getPackageInfo(SHIZUKU_PKG, 0); return true; }
        catch (PackageManager.NameNotFoundException e) { return false; }
    }

    private Step step() {
        if (!Shizuku.pingBinder()) return shizukuInstalled() ? Step.START_SHIZUKU : Step.INSTALL_SHIZUKU;
        if (Shizuku.isPreV11()) return Step.OLD_SHIZUKU;
        if (Shizuku.checkSelfPermission() != PackageManager.PERMISSION_GRANTED) return Step.ALLOW_SHIZUKU;
        if (Build.VERSION.SDK_INT >= 23 && !Settings.canDrawOverlays(this)) return Step.ALLOW_OVERLAY;
        return Step.READY;
    }

    private void refresh() {
        switch (step()) {
            case INSTALL_SHIZUKU:
                status.setText("Step 1 of 3: install Shizuku (free, from the Play Store). Fast Clicker taps through it.");
                mainButton.setText("Get Shizuku on the Play Store");
                break;
            case START_SHIZUKU:
                status.setText("Step 1 of 3: Shizuku is installed but not running. Open it and press Start "
                        + "(\"Start via Wireless debugging\").");
                mainButton.setText("Open Shizuku");
                break;
            case OLD_SHIZUKU:
                status.setText("Your Shizuku is too old. Update it from the Play Store.");
                mainButton.setText("Update Shizuku");
                break;
            case ALLOW_SHIZUKU:
                status.setText("Step 2 of 3: allow Fast Clicker to use Shizuku.");
                mainButton.setText("Allow in Shizuku");
                break;
            case ALLOW_OVERLAY:
                status.setText("Step 3 of 3: allow Fast Clicker to display over other apps (for the floating buttons).");
                mainButton.setText("Allow display over other apps");
                break;
            default:
                status.setText("Ready ✓  Settings are used the next time you press ▶.");
                mainButton.setText(OverlayService.instance != null ? "Back to the floating controls" : "Start floating controls");
        }
    }

    private void onMainButton() {
        save();
        switch (step()) {
            case INSTALL_SHIZUKU:
            case OLD_SHIZUKU:
                openStore();
                break;
            case START_SHIZUKU: {
                Intent i = getPackageManager().getLaunchIntentForPackage(SHIZUKU_PKG);
                if (i != null) startActivity(i); else openStore();
                break;
            }
            case ALLOW_SHIZUKU:
                Shizuku.requestPermission(1);
                break;
            case ALLOW_OVERLAY:
                startActivity(new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:" + getPackageName())));
                break;
            default:
                Intent svc = new Intent(this, OverlayService.class);
                if (Build.VERSION.SDK_INT >= 26) startForegroundService(svc); else startService(svc);
                moveTaskToBack(true);
        }
    }

    private void openStore() {
        try {
            startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse("market://details?id=" + SHIZUKU_PKG)));
        } catch (Exception e) {
            startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse("https://play.google.com/store/apps/details?id=" + SHIZUKU_PKG)));
        }
    }
}
