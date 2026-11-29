package com.valdek.livetranslator;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.media.projection.MediaProjectionManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.app.PictureInPictureParams;
import android.content.res.Configuration;
import android.util.Rational;
import android.provider.Settings;
import android.speech.SpeechRecognizer;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.widget.AdapterView;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.LinearLayout;
import android.widget.RadioButton;
import android.widget.RadioGroup;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.Spinner;
import android.widget.TextView;
import android.widget.Toast;

import java.io.ByteArrayOutputStream;
import java.io.FileInputStream;
import java.util.ArrayList;
import java.util.List;

public class MainActivity extends Activity {
    private static final int REQ_PERMS = 1, REQ_CAPTURE = 2;
    private static final String[] TIKTOK_PACKAGES = { "com.zhiliaoapp.musically", "com.ss.android.ugc.trill", "com.zhiliaoapp.musically.go" };

    private static final String[][] SPEAK = {
            { "Ukrainian", "uk-UA" }, { "Russian", "ru-RU" }, { "English", "en-US" }, { "Polish", "pl-PL" },
            { "German", "de-DE" }, { "Estonian", "et-EE" }, { "Spanish", "es-ES" }, { "French", "fr-FR" } };
    private static final String[][] TARGET = {
            { "Estonian", "et" }, { "English", "en" }, { "Ukrainian", "uk" }, { "Russian", "ru" }, { "Polish", "pl" }, { "German", "de" }, { "Spanish", "es" }, { "French", "fr" } };

    private SharedPreferences prefs;
    private RadioButton directBtn, micBtn;
    private Spinner speakSpin, targetSpin;
    private SeekBar size;
    private TextView sizeLabel, linesLabel;
    private SeekBar linesBar;
    private Button startBtn, setupBtn, tiktokBtn;
    private android.widget.EditText keyField, modelField;
    private boolean pendingStart, resumed;
    private ScrollView mainView;
    private LinearLayout pipView;
    private TextView pipCaptions, pipStatus;
    private ScrollView liveView;
    private TextView liveText;
    private boolean showingLive, gotText;

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        prefs = getSharedPreferences("settings", MODE_PRIVATE);
        buildUi();
    }

    @Override protected void onPause() { super.onPause(); resumed = false; }

    @Override protected void onResume() {
        super.onResume();
        resumed = true;
        if (CaptionService.running && !showingLive && !isInPictureInPictureMode()) showLive();
        updateButton();
        if (pendingStart && Settings.canDrawOverlays(this)) { pendingStart = false; begin(); }
    }

    // ---------------------------------------------------------------- UI

    private int dp(float v) { return (int) TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, getResources().getDisplayMetrics()); }

    private TextView text(String s, float sp, int color) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(sp);
        t.setTextColor(color);
        return t;
    }

    private TextView label(LinearLayout parent, String s) {
        TextView t = text(s, 13, 0xFF9AA3B2);
        t.setPadding(0, dp(14), 0, dp(4));
        parent.addView(t);
        return t;
    }

    private Spinner spinner(String[][] items, String selected) {
        List<String> names = new ArrayList<>();
        int sel = 0;
        for (int i = 0; i < items.length; i++) { names.add(items[i][0]); if (items[i][1].equals(selected)) sel = i; }
        ArrayAdapter<String> a = new ArrayAdapter<>(this, android.R.layout.simple_spinner_dropdown_item, names);
        Spinner s = new Spinner(this);
        s.setAdapter(a);
        s.setSelection(sel);
        return s;
    }

    private Button button(String s, int color) {
        Button btn = new Button(this);
        btn.setText(s);
        btn.setAllCaps(false);
        btn.setTextColor(Color.WHITE);
        btn.setTextSize(16);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(color);
        bg.setCornerRadius(dp(12));
        btn.setBackground(bg);
        return btn;
    }

    private void buildUi() {
        ScrollView scroll = new ScrollView(this);
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setPadding(dp(18), dp(22), dp(18), dp(28));
        scroll.addView(col);

        TextView title = text("Live Translator", 26, Color.WHITE);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        col.addView(title);
        col.addView(text("English subtitles over Ukrainian TikTok LIVE streams", 14, 0xFF9AA3B2));

        label(col, "Listen to");
        RadioGroup group = new RadioGroup(this);
        directBtn = new RadioButton(this);
        directBtn.setText(Build.VERSION.SDK_INT >= 33 ? "TikTok sound directly — no microphone (best)" : "TikTok sound directly (needs Android 13+)");
        directBtn.setTextColor(Color.WHITE);
        directBtn.setEnabled(Build.VERSION.SDK_INT >= 33);
        micBtn = new RadioButton(this);
        micBtn.setText("Microphone (play TikTok out loud)");
        micBtn.setTextColor(Color.WHITE);
        group.addView(micBtn);
        group.addView(directBtn);
        boolean direct = Build.VERSION.SDK_INT >= 33 && "direct".equals(prefs.getString("mode2", "mic"));
        directBtn.setId(View.generateViewId());
        micBtn.setId(View.generateViewId());
        group.check(direct ? directBtn.getId() : micBtn.getId());
        col.addView(group);

        label(col, "Gemini API key (free) — fast word-by-word recognition, any language");
        keyField = new android.widget.EditText(this);
        keyField.setSingleLine(true);
        keyField.setInputType(android.text.InputType.TYPE_CLASS_TEXT | android.text.InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD);
        keyField.setHint("Paste your key here (starts with AIza…)");
        keyField.setHintTextColor(0xFF6B7280);
        keyField.setTextColor(Color.WHITE);
        keyField.setText(prefs.getString("geminiKey", ""));
        col.addView(keyField);
        Button getKey = button("Get a free key (Google AI Studio)", 0xFF1F6FEB);
        getKey.setTextSize(14);
        LinearLayout.LayoutParams gk = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(44));
        gk.topMargin = dp(6);
        col.addView(getKey, gk);
        getKey.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse("https://aistudio.google.com/apikey")));
            }
        });
        label(col, "Gemini model (advanced — leave as is)");
        modelField = new android.widget.EditText(this);
        modelField.setSingleLine(true);
        modelField.setTextColor(0xFFB8C0CC);
        modelField.setTextSize(12);
        modelField.setText(prefs.getString("geminiModels", GeminiLive.DEFAULT_MODELS));
        col.addView(modelField);

        label(col, "Language spoken in the live");
        speakSpin = spinner(SPEAK, prefs.getString("lang", "uk-UA"));
        col.addView(speakSpin);

        label(col, "Translate to");
        targetSpin = spinner(TARGET, prefs.getString("to2", "et"));
        col.addView(targetSpin);


        sizeLabel = label(col, "");
        size = new SeekBar(this);
        size.setMax(36);  // 12..48 sp
        size.setProgress(prefs.getInt("size2", 15) - 12);
        col.addView(size);

        linesLabel = label(col, "");
        linesBar = new SeekBar(this);
        linesBar.setMax(4); // 1..5
        linesBar.setProgress(prefs.getInt("lines", 2) - 1);
        col.addView(linesBar);
        SeekBar.OnSeekBarChangeListener sl = new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar s, int p, boolean u) { updateLabels(); }
            @Override public void onStartTrackingTouch(SeekBar s) { }
            @Override public void onStopTrackingTouch(SeekBar s) { }
        };
        size.setOnSeekBarChangeListener(sl);
        linesBar.setOnSeekBarChangeListener(sl);
        updateLabels();

        startBtn = button("Start", 0xFFFE2C55);
        startBtn.setTextSize(18);
        LinearLayout.LayoutParams big = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(58));
        big.topMargin = dp(22);
        col.addView(startBtn, big);
        startBtn.setOnLongClickListener(new View.OnLongClickListener() {
            @Override public boolean onLongClick(View v) {
                prefs.edit().putBoolean("usePip", false).apply();
                if (!CaptionService.running) overlaySetup();
                return true;
            }
        });
        startBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                if (CaptionService.running) {
                    stopTranslating();
                } else {
                    saveSettings();
                    begin();
                }
            }
        });

        tiktokBtn = button("Open TikTok", 0xFF2A2F3A);
        Button tiktok = tiktokBtn;
        LinearLayout.LayoutParams row = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(48));
        row.topMargin = dp(10);
        col.addView(tiktok, row);
        tiktok.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { if (CaptionService.running) showLive(); else openTikTok(); }
        });

        setupBtn = button("Optional: movable subtitle box (needs permission)", 0xFF2A2F3A);
        setupBtn.setTextSize(14);
        LinearLayout.LayoutParams sp = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(48));
        sp.topMargin = dp(10);
        col.addView(setupBtn, sp);
        setupBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { prefs.edit().putBoolean("usePip", false).apply(); overlaySetup(); }
        });

        LinearLayout tr = new LinearLayout(this);
        Button share = button("Share transcript", 0xFF2A2F3A), clear = button("Clear transcript", 0xFF2A2F3A);
        share.setTextSize(14); clear.setTextSize(14);
        LinearLayout.LayoutParams half = new LinearLayout.LayoutParams(0, dp(44), 1);
        LinearLayout.LayoutParams half2 = new LinearLayout.LayoutParams(0, dp(44), 1);
        half2.leftMargin = dp(8);
        tr.addView(share, half);
        tr.addView(clear, half2);
        LinearLayout.LayoutParams trp = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        trp.topMargin = dp(10);
        col.addView(tr, trp);
        share.setOnClickListener(new View.OnClickListener() { @Override public void onClick(View v) { shareTranscript(); } });
        clear.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { deleteFile(CaptionService.TRANSCRIPT); toast("Transcript cleared"); }
        });

        TextView help = text(
                "How to use\n\n"
                + "1. Tap Start and allow what the phone asks: microphone, \"display over other apps\" and notifications.\n"
                + "2. With \"TikTok sound directly\", Android asks to record or cast your screen. Choose \"A single app\" → TikTok "
                + "if offered, or \"Entire screen\". Only the sound is used — nothing is recorded or saved.\n"
                + "3. Open the TikTok LIVE. English subtitles appear in a black subtitle bar over TikTok. Drag it to the bottom, pinch with two fingers to make it wider (the text grows with it), swipe it off the screen to stop.\n\n"
                + "Above the subtitles you'll see where the app is listening: \"● LIVE · TikTok sound\" means it hears TikTok directly; \"● LIVE · MIC\" means it uses the microphone. "
                + "When the microphone is in use, Android also shows a green dot at the top right of the screen.\n\n"
                + "If it says no sound is reaching the app, TikTok is blocking direct capture on your phone: stop, choose "
                + "\"Microphone\", turn the TikTok volume up (no headphones) and start again.\n\n"
                + "Speech recognition uses your phone's Google speech service. If Ukrainian isn't recognised, install or update the "
                + "Google app and add Ukrainian under Settings → Google → Voice. Translation uses Google Translate, so you need internet. "
                + "Machine translation can make mistakes, especially with names, slang and loud music.",
                13, 0xFF9AA3B2);
        help.setPadding(0, dp(24), 0, 0);
        help.setLineSpacing(0, 1.15f);
        col.addView(help);

        mainView = scroll;
        setContentView(scroll);
        buildPipView();
        buildLiveView();
    }

    // ---------------------------------------------------------------- translation-only screen (for split screen)

    private static final String SPLIT_HELP = "Put TikTok above this:\n\nOpen Recent apps, tap the menu (⋮) on the TikTok "
            + "card → Split screen, then choose Live Translator for the other half.\n\nThen drag the divider down so this part is "
            + "a thin strip at the bottom — the subtitles appear here.";

    private void buildLiveView() {
        liveView = new ScrollView(this);
        liveView.setBackgroundColor(0xFF000000);
        liveView.setFillViewport(true);
        liveText = text(SPLIT_HELP, prefs.getInt("liveSize2", 15), Color.WHITE);
        // movie-style subtitles: the newest one or two lines, centred at the bottom
        liveText.setLineSpacing(0, 1.08f);
        liveText.setPadding(dp(14), dp(6), dp(14), dp(10));
        liveText.setGravity(Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
        liveText.setTypeface(Typeface.DEFAULT_BOLD);
        liveView.addView(liveText, new ScrollView.LayoutParams(ScrollView.LayoutParams.MATCH_PARENT, ScrollView.LayoutParams.MATCH_PARENT));
        liveText.setOnLongClickListener(new View.OnLongClickListener() {
            @Override public boolean onLongClick(View v) {
                new AlertDialog.Builder(MainActivity.this)
                        .setItems(new String[] { "Stop translating", "Settings", "Bigger text", "Smaller text" },
                                new android.content.DialogInterface.OnClickListener() {
                                    @Override public void onClick(android.content.DialogInterface d, int which) {
                                        if (which == 0) stopTranslating();
                                        else if (which == 1) showSettings();
                                        else {
                                            int sp = Math.max(12, Math.min(40, prefs.getInt("liveSize2", 15) + (which == 2 ? 2 : -2)));
                                            prefs.edit().putInt("liveSize2", sp).apply();
                                            liveText.setTextSize(sp);
                                        }
                                    }
                                })
                        .show();
                return true;
            }
        });
    }

    private void showLive() {
        showingLive = true;
        setContentView(liveView);
        CaptionService.attach(sink);
    }

    private void showSettings() {
        showingLive = false;
        setContentView(mainView);
        updateButton();
    }

    private void stopTranslating() {
        startService(new Intent(this, CaptionService.class).setAction(CaptionService.ACTION_STOP));
        showSettings();
        startBtn.postDelayed(new Runnable() { @Override public void run() { updateButton(); } }, 300);
    }

    @Override public void onBackPressed() {
        if (showingLive) showSettings(); else super.onBackPressed();
    }

    // ---------------------------------------------------------------- picture-in-picture subtitles

    private void buildPipView() {
        pipView = new LinearLayout(this);
        pipView.setOrientation(LinearLayout.VERTICAL);
        pipView.setBackgroundColor(0xFF000000);
        pipView.setGravity(Gravity.CENTER);
        pipView.setPadding(dp(6), dp(4), dp(6), dp(4));
        pipStatus = text("", 9, 0x99FFFFFF);
        pipStatus.setGravity(Gravity.CENTER_HORIZONTAL);
        pipView.addView(pipStatus);
        pipCaptions = text("", 15, Color.WHITE);
        pipCaptions.setGravity(Gravity.CENTER);
        pipCaptions.setTypeface(Typeface.DEFAULT_BOLD);
        // text grows/shrinks to fill the bar as the user pinches it bigger or smaller
        pipCaptions.setAutoSizeTextTypeUniformWithConfiguration(7, 16, 1, TypedValue.COMPLEX_UNIT_SP);
        pipView.addView(pipCaptions, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1));
    }

    private final CaptionService.Sink sink = new CaptionService.Sink() {
        @Override public void show(final CharSequence captions, final CharSequence transcript, final String status) {
            runOnUiThread(new Runnable() {
                @Override public void run() {
                    pipCaptions.setText(captions);
                    pipStatus.setText(status == null ? "" : status);
                    if (captions.length() > 0) gotText = true;
                    if (gotText) liveText.setText(captions);
                }
            });
        }
    };

    private PictureInPictureParams pipParams() {
        return new PictureInPictureParams.Builder().setAspectRatio(new Rational(239, 100)).build();
    }

    private boolean enterPip() {
        try {
            return enterPictureInPictureMode(pipParams());
        } catch (Exception e) {
            toast("This phone doesn't allow picture-in-picture for the app: " + e.getMessage());
            return false;
        }
    }

    @Override public void onPictureInPictureModeChanged(boolean inPip, Configuration cfg) {
        super.onPictureInPictureModeChanged(inPip, cfg);
        if (inPip) {
            setContentView(pipView);
            CaptionService.attach(sink);
        } else {
            if (CaptionService.running) showLive(); else { CaptionService.attach(null); showSettings(); }
            // closing the picture-in-picture window (instead of expanding it) stops the subtitles
            mainView.postDelayed(new Runnable() {
                @Override public void run() {
                    if (!resumed && CaptionService.running)
                        startService(new Intent(MainActivity.this, CaptionService.class).setAction(CaptionService.ACTION_STOP));
                }
            }, 700);
        }
    }

    @Override protected void onUserLeaveHint() {
        super.onUserLeaveHint();
        // going Home while subtitles run without the overlay: keep them visible in picture-in-picture
        if (CaptionService.running && !Settings.canDrawOverlays(this) && !isInMultiWindowMode()) enterPip();
    }

    private void updateLabels() {
        sizeLabel.setText("Subtitle size: " + (size.getProgress() + 12));
        linesLabel.setText("Subtitle lines: " + (linesBar.getProgress() + 1));
    }

    private void updateButton() {
        if (startBtn == null) return;
        setupBtn.setVisibility(Settings.canDrawOverlays(this) ? View.GONE : View.VISIBLE);
        tiktokBtn.setText(CaptionService.running ? "Show translation" : "Open TikTok");
        boolean on = CaptionService.running;
        startBtn.setText(on ? "Stop" : "Start");
        ((GradientDrawable) startBtn.getBackground()).setColor(on ? 0xFF3A4150 : 0xFFFE2C55);
    }

    private void saveSettings() {
        prefs.edit()
                .putString("mode2", directBtn.isChecked() ? "direct" : "mic")
                .putString("geminiKey", keyField.getText().toString().trim())
                .putString("geminiModels", modelField.getText().toString().trim())
                .putString("lang", SPEAK[speakSpin.getSelectedItemPosition()][1])
                .putString("to2", TARGET[targetSpin.getSelectedItemPosition()][1])
                .putInt("size2", size.getProgress() + 12)
                .putInt("lines", linesBar.getProgress() + 1)
                .apply();
    }

    private void toast(String s) { Toast.makeText(this, s, Toast.LENGTH_LONG).show(); }

    // ---------------------------------------------------------------- start flow

    private void begin() {
        List<String> need = new ArrayList<>();
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) need.add(Manifest.permission.RECORD_AUDIO);
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
                && !prefs.getBoolean("askedNotif", false)) {
            need.add(Manifest.permission.POST_NOTIFICATIONS);
            prefs.edit().putBoolean("askedNotif", true).apply();
        }
        if (!need.isEmpty()) { requestPermissions(need.toArray(new String[0]), REQ_PERMS); return; }


        final String lang = SPEAK[speakSpin.getSelectedItemPosition()][1].split("-")[0];
        boolean gemini = !prefs.getString("geminiKey", "").isEmpty();
        if (!gemini && Models.urls(lang) != null && !Models.ready(this, lang) && !prefs.getBoolean("skipModel-" + lang, false)) {
            askModelDownload(lang);
            return;
        }

        if (!gemini && !Models.ready(this, lang) && !SpeechRecognizer.isRecognitionAvailable(this)) {
            new AlertDialog.Builder(this)
                    .setTitle("No speech recognizer")
                    .setMessage("This phone has no speech recognition service. Install or update the Google app from the Play Store, then try again.")
                    .setPositiveButton("OK", null)
                    .show();
            return;
        }

        if (directBtn.isChecked() && Build.VERSION.SDK_INT >= 33) {
            MediaProjectionManager mpm = (MediaProjectionManager) getSystemService(MEDIA_PROJECTION_SERVICE);
            startActivityForResult(mpm.createScreenCaptureIntent(), REQ_CAPTURE);
        } else {
            launchService("mic", 0, null);
        }
    }

    private void askModelDownload(final String lang) {
        new AlertDialog.Builder(this)
                .setTitle("Download speech model (once)")
                .setMessage("To follow the live accurately the app recognises speech itself, straight from TikTok's sound — "
                        + "no microphone. It needs a speech model for this language: " + Models.sizeHint(lang)
                        + ", downloaded once and kept on the phone. Wi-Fi recommended.")
                .setPositiveButton("Download", new android.content.DialogInterface.OnClickListener() {
                    @Override public void onClick(android.content.DialogInterface d, int w) { downloadModel(lang); }
                })
                .setNegativeButton("Skip", new android.content.DialogInterface.OnClickListener() {
                    @Override public void onClick(android.content.DialogInterface d, int w) {
                        prefs.edit().putBoolean("skipModel-" + lang, true).apply();
                        begin();
                    }
                })
                .show();
    }

    private void downloadModel(final String lang) {
        final android.widget.ProgressBar bar = new android.widget.ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        bar.setMax(1000);
        final TextView info = text("Starting…", 14, Color.WHITE);
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(22), dp(12), dp(22), 0);
        box.addView(bar);
        box.addView(info);
        final AlertDialog dlg = new AlertDialog.Builder(this).setTitle("Downloading speech model").setView(box).setCancelable(false).show();
        new Thread(new Runnable() {
            @Override public void run() {
                try {
                    Models.download(MainActivity.this, lang, new Models.Progress() {
                        @Override public void update(final long done, final long total) {
                            runOnUiThread(new Runnable() {
                                @Override public void run() {
                                    if (total > 0) bar.setProgress((int) (done * 1000 / total));
                                    info.setText((done >> 20) + (total > 0 ? " / " + (total >> 20) : "") + " MB");
                                }
                            });
                        }
                    });
                    runOnUiThread(new Runnable() {
                        @Override public void run() { dlg.dismiss(); toast("Speech model ready"); begin(); }
                    });
                } catch (final Exception e) {
                    runOnUiThread(new Runnable() {
                        @Override public void run() {
                            dlg.dismiss();
                            new AlertDialog.Builder(MainActivity.this)
                                    .setTitle("Download failed")
                                    .setMessage(e.getMessage() + "\n\nCheck the internet connection and try again.")
                                    .setPositiveButton("OK", null).show();
                        }
                    });
                }
            }
        }).start();
    }

    /** Guides the user through unlocking "Display over other apps", which Android restricts for apps not from the Play Store. */
    private void overlaySetup() {
        new AlertDialog.Builder(this)
                .setTitle("Subtitles over TikTok — one-time setup")
                .setMessage("Android blocks \"Display over other apps\" for apps installed from a file. Unlock it once:\n\n"
                        + "1. Tap \"Allow display\" below and try to switch it on. If it says \"App was denied access\" / "
                        + "\"Restricted setting\", tap Close and come back here.\n\n"
                        + "2. Tap \"App info\". On that screen tap ⋮ (top right corner) → \"Allow restricted settings\" "
                        + "and confirm with your PIN or fingerprint.\n\n"
                        + "3. Tap \"Allow display\" again and switch it on. Then tap Start.")
                .setPositiveButton("Allow display", new android.content.DialogInterface.OnClickListener() {
                    @Override public void onClick(android.content.DialogInterface d, int w) {
                        pendingStart = true;
                        startActivity(new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:" + getPackageName())));
                    }
                })
                .setNeutralButton("App info", new android.content.DialogInterface.OnClickListener() {
                    @Override public void onClick(android.content.DialogInterface d, int w) {
                        startActivity(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:" + getPackageName())));
                    }
                })
                .setNegativeButton("Use small window", new android.content.DialogInterface.OnClickListener() {
                    @Override public void onClick(android.content.DialogInterface d, int w) {
                        prefs.edit().putBoolean("usePip", true).apply();
                        begin();
                    }
                })
                .show();
    }

    @Override public void onRequestPermissionsResult(int req, String[] perms, int[] results) {
        if (req != REQ_PERMS) return;
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            toast("The microphone permission is needed — Android also uses it for capturing app sound.");
            return;
        }
        begin();
    }

    @Override protected void onActivityResult(int req, int result, Intent data) {
        if (req != REQ_CAPTURE) return;
        if (result != RESULT_OK || data == null) { toast("Sound capture was not allowed."); return; }
        launchService("direct", result, data);
    }

    private void launchService(String mode, int code, Intent data) {
        Intent i = new Intent(this, CaptionService.class).putExtra(CaptionService.EXTRA_MODE, mode);
        if (data != null) i.putExtra(CaptionService.EXTRA_RESULT_CODE, code).putExtra(CaptionService.EXTRA_RESULT_DATA, data);
        startForegroundService(i);
        gotText = false;
        liveText.setText(SPLIT_HELP);
        showLive();
        // with the overlay allowed, subtitles float over TikTok; otherwise use split screen: TikTok + this translation screen
        final boolean overlay = Settings.canDrawOverlays(this);
        startBtn.postDelayed(new Runnable() {
            @Override public void run() {
                updateButton();
                if (!CaptionService.running) return;
                if (overlay) openTikTok(); else openTikTokSplit();
            }
        }, 1200);
    }

    /** Asks Android to open TikTok next to this app in split screen (works on most phones with Android 12+). */
    private void openTikTokSplit() {
        for (String pkg : TIKTOK_PACKAGES) {
            Intent i = getPackageManager().getLaunchIntentForPackage(pkg);
            if (i == null) continue;
            i.addFlags(Intent.FLAG_ACTIVITY_LAUNCH_ADJACENT | Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_MULTIPLE_TASK);
            try { startActivity(i); } catch (Exception ignored) { }
            return;
        }
    }

    private void openTikTok() {
        for (String pkg : TIKTOK_PACKAGES) {
            Intent i = getPackageManager().getLaunchIntentForPackage(pkg);
            if (i != null) { startActivity(i); return; }
        }
        startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse("https://www.tiktok.com/live")));
    }

    private void shareTranscript() {
        String t;
        try (FileInputStream in = openFileInput(CaptionService.TRANSCRIPT)) {
            ByteArrayOutputStream bo = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) bo.write(buf, 0, n);
            t = bo.toString("UTF-8");
        } catch (Exception e) {
            t = "";
        }
        if (t.trim().isEmpty()) { toast("The transcript is empty."); return; }
        Intent s = new Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, t)
                .putExtra(Intent.EXTRA_SUBJECT, "Live transcript");
        startActivity(Intent.createChooser(s, "Share transcript"));
    }
}
