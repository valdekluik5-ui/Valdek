package com.valdek.autoclicker;

import android.app.Activity;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.provider.Settings;
import android.text.InputType;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

/** Settings screen: speed and limits, plus the switch to the accessibility settings and the floating controls. */
public class MainActivity extends Activity {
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

    private int dp(float v) {
        return (int) TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, getResources().getDisplayMetrics());
    }

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        prefs = getSharedPreferences(ClickService.PREFS, MODE_PRIVATE);

        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setPadding(dp(20), dp(28), dp(20), dp(28));

        TextView title = text("⚡ Fast Clicker", 28, Color.WHITE);
        title.setTypeface(title.getTypeface(), android.graphics.Typeface.BOLD);
        col.addView(title);
        status = text("", 14, 0xFFB0BAC4);
        status.setPadding(0, dp(6), 0, dp(14));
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
            e.setHintTextColor(0xFF6B7580);
            e.setHint(FIELDS[i][2]);
            e.setText(String.valueOf(prefs.getInt(FIELDS[i][0], Integer.parseInt(FIELDS[i][3]))));
            e.setSelectAllOnFocus(true);
            inputs[i] = e;
            col.addView(e);
            TextView hint = text(FIELDS[i][2], 12, 0xFF8A949E);
            col.addView(hint);
        }

        TextView help = text(
                "How to use\n\n"
                        + "1. Tap the orange button and turn on Fast Clicker in Accessibility (Android may show a warning: "
                        + "the app needs this to tap for you; it does not read the screen).\n"
                        + "2. A floating panel appears. Drag the numbered circle onto the spot to tap. "
                        + "+ adds more targets (tapped in order), − removes the last one.\n"
                        + "3. Press ▶ to start and ■ to stop. ⠿ moves the panel, ⚙ opens this screen, ✕ hides the panel.\n\n"
                        + "Fastest settings: interval 0 and tap length 1. Some games and apps ignore taps that come "
                        + "too fast; if taps are missed, raise the interval to 10–30 ms or the tap length to 5–20 ms.",
                14, 0xFFB0BAC4);
        help.setPadding(0, dp(28), 0, 0);
        help.setLineSpacing(dp(2), 1f);
        col.addView(help);

        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        scroll.addView(col);
        setContentView(scroll);
    }

    private TextView text(String s, int sp, int color) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        t.setTextColor(color);
        t.setGravity(Gravity.START);
        return t;
    }

    @Override
    protected void onResume() {
        super.onResume();
        refresh();
    }

    @Override
    protected void onPause() {
        super.onPause();
        save();
    }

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

    private void refresh() {
        ClickService s = ClickService.instance;
        if (s == null) {
            status.setText("Accessibility service is off: turn it on to start clicking.");
            mainButton.setText("Turn on in Accessibility settings");
        } else {
            status.setText("Ready. Settings are used the next time you press ▶.");
            mainButton.setText(s.isOverlayShown() ? "Back to the floating controls" : "Show floating controls");
        }
    }

    private void onMainButton() {
        save();
        ClickService s = ClickService.instance;
        if (s == null) {
            startActivity(new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS));
        } else {
            s.showOverlay();
            moveTaskToBack(true);
        }
    }
}
