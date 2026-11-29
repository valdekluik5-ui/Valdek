package com.valdek.livetranslator;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.ServiceInfo;
import android.graphics.Color;
import android.graphics.PixelFormat;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.media.AudioAttributes;
import android.media.AudioFormat;
import android.media.AudioPlaybackCaptureConfiguration;
import android.media.AudioRecord;
import android.media.MediaRecorder;
import android.media.projection.MediaProjection;
import android.media.projection.MediaProjectionManager;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.ParcelFileDescriptor;
import android.speech.RecognitionListener;
import android.speech.RecognizerIntent;
import android.speech.SpeechRecognizer;
import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.text.style.ForegroundColorSpan;
import android.text.style.RelativeSizeSpan;
import android.text.style.StyleSpan;
import android.util.DisplayMetrics;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowManager;
import android.widget.LinearLayout;
import android.widget.TextView;

import android.system.ErrnoException;
import android.system.Os;
import android.system.OsConstants;

import java.io.FileDescriptor;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Foreground service that listens (to another app's sound via MediaProjection playback capture, or to the microphone),
 * runs the phone's speech recognizer on it, translates each sentence and shows it in a floating window over other apps.
 */
public class CaptionService extends Service {
    static final String ACTION_STOP = "com.valdek.livetranslator.STOP";
    static final String EXTRA_MODE = "mode";          // "direct" or "mic"
    static final String EXTRA_RESULT_CODE = "code";
    static final String EXTRA_RESULT_DATA = "data";
    static final String TRANSCRIPT = "transcript.txt";
    static volatile boolean running;

    /** Receives the subtitles when they are shown in the app's picture-in-picture window instead of the overlay. */
    interface Sink { void show(CharSequence captions, CharSequence transcript, String status); }
    static volatile Sink sink;
    private static CharSequence lastCaptions = "", lastTranscript = "";
    private static String lastStatus = "Starting…";
    static void attach(Sink s) { sink = s; if (s != null) s.show(lastCaptions, lastTranscript, lastStatus); }

    private static final int SAMPLE_RATE = 16000;
    private static final int NOTIF_ID = 1;

    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService net = Executors.newSingleThreadExecutor();      // live (partial) translations
    private final ExecutorService netFinal = Executors.newSingleThreadExecutor(); // finished sentences, never wait behind partials

    // settings
    private String recLang = "uk-UA", from = "uk", to = "en";
    private boolean direct;
    private int maxLines = 2, fadeSec = 8;
    private float textSp = 22;

    // audio
    private MediaProjection projection;
    private AudioRecord record;
    private Thread captureThread;
    private volatile FileDescriptor pipeFd;   // where captured app sound goes; null between sessions (then it's buffered)
    private ParcelFileDescriptor pipeWrite, pipeRead;
    private volatile long pipeFullSince;       // >0 while the recognizer isn't reading the sound we give it

    // which recognizer: the phone's on-device one accepts app sound most reliably; the online one may ignore it and use the mic
    private boolean onDevice, mediaIgnored;

    // built-in offline recognizer (Vosk): hears exactly the audio we capture, continuously
    private boolean useVosk;
    private org.vosk.Model voskModel;
    private volatile org.vosk.Recognizer vosk;
    private String lastPartial = "";

    // Gemini Live: cloud speech recognition streamed word by word (needs the user's free API key)
    private boolean useGemini;
    private GeminiLive gemini;
    private String geminiModel = "";
    private final StringBuilder gSentence = new StringBuilder();
    private final Runnable gFlush = new Runnable() { @Override public void run() { flushGemini(); } };
    private int chunk;
    private volatile long lastSoundAt;

    // recognition
    private SpeechRecognizer recognizer;
    private boolean listening;
    private int quickErrors;
    private long sessionStart;

    // captions
    private static final class Line { String src, dst; }
    private final List<Line> lines = new ArrayList<>();
    private final List<Line> history = new ArrayList<>();   // not cleared after silence
    private Line interim;
    private String hint;
    private long interimSeq;
    private boolean interimQueued;

    // overlay
    private WindowManager wm;
    private LinearLayout overlay;
    private TextView captionView, statusView;
    private WindowManager.LayoutParams lp;

    @Override public IBinder onBind(Intent intent) { return null; }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent == null || ACTION_STOP.equals(intent.getAction())) { stopSelf(); return START_NOT_STICKY; }
        if (running) return START_NOT_STICKY;

        SharedPreferences p = getSharedPreferences("settings", MODE_PRIVATE);
        recLang = p.getString("lang", "uk-UA");
        from = recLang.split("-")[0];
        to = p.getString("to2", "et");
        textSp = p.getInt("size2", 15);
        maxLines = p.getInt("lines", 2);
        fadeSec = p.getInt("fade", 8);
        direct = "direct".equals(intent.getStringExtra(EXTRA_MODE)) && Build.VERSION.SDK_INT >= 33;

        int type = ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE;
        if (direct) type |= ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION;
        try {
            startForeground(NOTIF_ID, buildNotification(), type);
        } catch (Exception e) {
            stopSelf();
            return START_NOT_STICKY;
        }
        running = true;
        lastTranscript = "";
        muteBeeps(true);
        if (android.provider.Settings.canDrawOverlays(this)) showOverlay();

        String gemKey = p.getString("geminiKey", "").trim();
        useGemini = !gemKey.isEmpty();
        useVosk = !useGemini && direct && Models.ready(this, from);
        if (direct) {
            Intent data = intent.getParcelableExtra(EXTRA_RESULT_DATA);
            int code = intent.getIntExtra(EXTRA_RESULT_CODE, 0);
            try {
                MediaProjectionManager mpm = (MediaProjectionManager) getSystemService(MEDIA_PROJECTION_SERVICE);
                projection = mpm.getMediaProjection(code, data);
                projection.registerCallback(new MediaProjection.Callback() {
                    @Override public void onStop() { stopSelf(); }
                }, main);
                startCapture(false);
            } catch (Exception e) {
                setHint("Could not capture app sound (" + e.getMessage() + "). Use Microphone mode.");
                direct = false;
            }
        }
        if (useGemini) {
            if (!direct) {
                try { startCapture(true); }
                catch (Exception e) { setHint("Microphone failed: " + e.getMessage()); }
            }
            setStatus("Connecting to Gemini…");
            gemini = new GeminiLive(gemKey, p.getString("geminiModels", ""), geminiCallback);
            gemini.start();
        } else if (useVosk) {
            if (!direct) {
                try { startCapture(true); }
                catch (Exception e) { setHint("Microphone failed: " + e.getMessage()); }
            }
            setStatus("Loading speech model…");
            new Thread(new Runnable() {
                @Override public void run() {
                    try {
                        voskModel = new org.vosk.Model(Models.dir(CaptionService.this, from).getAbsolutePath());
                        org.vosk.Recognizer r = new org.vosk.Recognizer(voskModel, SAMPLE_RATE);
                        if (!running) { r.close(); return; }
                        vosk = r;
                        main.post(new Runnable() { @Override public void run() { setStatus("●"); } });
                    } catch (final Throwable t) {
                        main.post(new Runnable() {
                            @Override public void run() {
                                setHint("Speech model failed to load (" + t.getMessage() + "). Using the phone's recognizer.");
                                useVosk = false;
                                onDevice = direct && SpeechRecognizer.isOnDeviceRecognitionAvailable(CaptionService.this);
                                recognizer = newRecognizer();
                                startSession();
                            }
                        });
                    }
                }
            }, "vosk-load").start();
        } else {
            onDevice = direct && SpeechRecognizer.isOnDeviceRecognitionAvailable(this);
            recognizer = newRecognizer();
            startSession();
        }
        main.postDelayed(watchdog, 3000);
        return START_NOT_STICKY;
    }

    @Override public void onDestroy() {
        running = false;
        muteBeeps(false);
        main.removeCallbacksAndMessages(null);
        lastCaptions = ""; lastStatus = "Stopped";
        Sink k = sink;
        if (k != null) k.show("", lastTranscript, "Stopped");
        endSession();
        if (recognizer != null) { try { recognizer.destroy(); } catch (Exception ignored) { } recognizer = null; }
        if (captureThread != null) captureThread.interrupt();
        if (captureThread != null) { try { captureThread.join(500); } catch (InterruptedException ignored) { } }
        if (record != null) { try { record.stop(); } catch (Exception ignored) { } record.release(); record = null; }
        if (gemini != null) { gemini.stop(); gemini = null; }
        org.vosk.Recognizer r = vosk;
        vosk = null;
        if (r != null) { try { r.close(); } catch (Throwable ignored) { } }
        if (voskModel != null) { try { voskModel.close(); } catch (Throwable ignored) { } voskModel = null; }
        if (projection != null) { projection.stop(); projection = null; }
        if (overlay != null) { try { wm.removeView(overlay); } catch (Exception ignored) { } overlay = null; }
        net.shutdownNow();
        netFinal.shutdownNow();
        super.onDestroy();
    }

    private boolean beepsMuted;

    /** The speech recognizer beeps on the notification/system streams each time it starts; mute those (not media). */
    private void muteBeeps(boolean mute) {
        if (mute == beepsMuted) return;
        android.media.AudioManager am = (android.media.AudioManager) getSystemService(AUDIO_SERVICE);
        int dir = mute ? android.media.AudioManager.ADJUST_MUTE : android.media.AudioManager.ADJUST_UNMUTE;
        for (int stream : new int[] { android.media.AudioManager.STREAM_NOTIFICATION, android.media.AudioManager.STREAM_SYSTEM }) {
            try { am.adjustStreamVolume(stream, dir, 0); } catch (Exception ignored) { }
        }
        beepsMuted = mute;
    }

    // ---------------------------------------------------------------- notification

    private Notification buildNotification() {
        NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        nm.createNotificationChannel(new NotificationChannel("captions", "Live subtitles", NotificationManager.IMPORTANCE_LOW));
        PendingIntent stop = PendingIntent.getService(this, 1, new Intent(this, CaptionService.class).setAction(ACTION_STOP),
                PendingIntent.FLAG_IMMUTABLE);
        PendingIntent open = PendingIntent.getActivity(this, 2, new Intent(this, MainActivity.class), PendingIntent.FLAG_IMMUTABLE);
        return new Notification.Builder(this, "captions")
                .setSmallIcon(android.R.drawable.ic_btn_speak_now)
                .setContentTitle("Live Translator is on")
                .setContentText("Translating " + from.toUpperCase(Locale.ROOT) + " → " + to.toUpperCase(Locale.ROOT))
                .setContentIntent(open)
                .setOngoing(true)
                .addAction(new Notification.Action.Builder(null, "Stop", stop).build())
                .build();
    }

    // ---------------------------------------------------------------- app sound capture

    /** Records app sound (MediaProjection playback capture) or, with mic=true, the microphone. */
    private void startCapture(boolean mic) {
        AudioFormat fmt = new AudioFormat.Builder()
                .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                .setSampleRate(SAMPLE_RATE)
                .setChannelMask(AudioFormat.CHANNEL_IN_MONO)
                .build();
        int min = AudioRecord.getMinBufferSize(SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT);
        AudioRecord.Builder rb = new AudioRecord.Builder()
                .setAudioFormat(fmt)
                .setBufferSizeInBytes(Math.max(min * 4, SAMPLE_RATE * 2));
        if (mic) {
            rb.setAudioSource(MediaRecorder.AudioSource.VOICE_RECOGNITION);
        } else {
            rb.setAudioPlaybackCaptureConfig(new AudioPlaybackCaptureConfiguration.Builder(projection)
                    .addMatchingUsage(AudioAttributes.USAGE_MEDIA)
                    .addMatchingUsage(AudioAttributes.USAGE_GAME)
                    .addMatchingUsage(AudioAttributes.USAGE_UNKNOWN)
                    .build());
        }
        record = rb.build();
        record.startRecording();
        lastSoundAt = System.currentTimeMillis();
        captureThread = new Thread(new Runnable() {
            @Override public void run() {
                byte[] buf = new byte[3200]; // 100 ms
                byte[] ring = new byte[SAMPLE_RATE * 2 * 2]; // last 2 s (fits the 64 KB pipe without blocking) heard while no session was reading
                int ringPos = 0, ringLen = 0;
                FileDescriptor lastFd = null;
                while (running && !Thread.currentThread().isInterrupted()) {
                    int n = record.read(buf, 0, buf.length);
                    if (n <= 0) continue;
                    int peak = 0;
                    for (int i = 0; i + 1 < n; i += 2) {
                        int s = Math.abs((short) ((buf[i] & 0xff) | (buf[i + 1] << 8)));
                        if (s > peak) peak = s;
                    }
                    if (peak > 300) lastSoundAt = System.currentTimeMillis();
                    if (useGemini) { GeminiLive g = gemini; if (g != null) g.sendAudio(buf, n); continue; }
                    if (useVosk) { voskFeed(buf, n); continue; }
                    FileDescriptor fd = pipeFd;
                    if (fd == null) {
                        for (int i = 0; i < n; i++) { ring[ringPos] = buf[i]; ringPos = (ringPos + 1) % ring.length; }
                        ringLen = Math.min(ring.length, ringLen + n);
                    } else {
                        if (fd != lastFd && ringLen > 0) {   // new session: first feed it what it missed
                            int start = (ringPos - ringLen + ring.length) % ring.length;
                            int first = Math.min(ringLen, ring.length - start);
                            feed(fd, ring, start, first);
                            if (ringLen > first) feed(fd, ring, 0, ringLen - first);
                        }
                        ringLen = 0;
                        feed(fd, buf, 0, n);
                    }
                    lastFd = fd;
                }
            }
        }, "capture");
        captureThread.start();
    }

    /** Runs on the capture thread: feeds audio to the offline recognizer and posts partial/final text. */
    private void voskFeed(byte[] buf, int n) {
        org.vosk.Recognizer r = vosk;
        if (r == null) return;
        try {
            if (r.acceptWaveForm(buf, n)) {
                postFinal(json(r.getResult(), "text"));
                return;
            }
            if (++chunk % 2 != 0) return;               // partial text every 200 ms
            String partial = json(r.getPartialResult(), "partial");
            if (partial.isEmpty() || partial.equals(lastPartial)) return;
            lastPartial = partial;
            if (partial.split(" ").length > 22) {        // long monologue: cut it into a sentence so it keeps flowing
                postFinal(json(r.getFinalResult(), "text"));
                r.reset();
                return;
            }
            final String t = partial;
            main.post(new Runnable() { @Override public void run() { handlePartial(t); } });
        } catch (Throwable ignored) { }
    }

    private void postFinal(final String text) {
        lastPartial = "";
        main.post(new Runnable() {
            @Override public void run() {
                if (!text.isEmpty()) onFinal(text); else { interim = null; render(); }
            }
        });
    }

    private static String json(String s, String key) {
        try { return new org.json.JSONObject(s).optString(key, "").trim(); } catch (Exception e) { return ""; }
    }

    private final GeminiLive.Callback geminiCallback = new GeminiLive.Callback() {
        @Override public void onReady(final String model) {
            main.post(new Runnable() { @Override public void run() { geminiModel = model; setHint(null); setStatus("●"); } });
        }
        @Override public void onText(final String chunk) {
            main.post(new Runnable() { @Override public void run() { onGeminiText(chunk); } });
        }
        @Override public void onTurnComplete() {
            main.post(new Runnable() { @Override public void run() { flushGemini(); } });
        }
        @Override public void onFailed(final String message) {
            main.post(new Runnable() {
                @Override public void run() { setStatus("Gemini error"); setHint("Gemini: " + message + " — check the API key in the app."); }
            });
        }
        @Override public void onStatus(final String message) {
            main.post(new Runnable() { @Override public void run() { setStatus(message); } });
        }
    };

    /** Gemini sends the transcription in small pieces: build sentences, show them live, finish them at punctuation/pauses. */
    private void onGeminiText(String chunk) {
        gSentence.append(chunk);
        String cur = gSentence.toString().trim();
        if (cur.isEmpty()) return;
        main.removeCallbacks(gFlush);
        String tail = chunk.trim();
        boolean end = tail.endsWith(".") || tail.endsWith("?") || tail.endsWith("!") || tail.endsWith("…");
        if (end || cur.split("\\s+").length >= 12) { flushGemini(); return; }
        handlePartial(cur);
        main.postDelayed(gFlush, 700);    // a short pause also ends the sentence
    }

    private void flushGemini() {
        main.removeCallbacks(gFlush);
        String cur = gSentence.toString().trim();
        gSentence.setLength(0);
        if (!cur.isEmpty()) onFinal(cur);
    }

    private void handlePartial(String t) {
        if (t == null || t.trim().isEmpty()) return;
        if (interim == null) interim = new Line();
        interim.src = t.trim();
        render();
        queueInterimTranslation();
    }

    /** Non-blocking write into the recognizer's pipe. A pipe that stays full means the recognizer isn't using our sound. */
    private void feed(FileDescriptor fd, byte[] b, int off, int len) {
        while (len > 0) {
            try {
                int w = Os.write(fd, b, off, len);
                off += w; len -= w;
                pipeFullSince = 0;
            } catch (ErrnoException e) {
                if (e.errno == OsConstants.EAGAIN) { if (pipeFullSince == 0) pipeFullSince = System.currentTimeMillis(); }
                else if (pipeFd == fd) pipeFd = null;
                return;
            } catch (IOException e) {
                return;
            }
        }
    }

    /** Called when the recognizer ignores the app sound we hand it (it is listening to the microphone instead). */
    private void recognizerIgnoresMedia() {
        pipeFullSince = 0;
        if (onDevice) {                 // try the other recognizer
            switchRecognizer(false);
        } else if (!mediaIgnored) {
            mediaIgnored = true;
            setHint("Your phone's speech recognizer won't take TikTok sound, so it's listening with the MIC. Turn TikTok volume up.");
            setStatus("●");
        }
    }

    private void switchRecognizer(boolean useOnDevice) {
        try { recognizer.cancel(); } catch (Exception ignored) { }
        try { recognizer.destroy(); } catch (Exception ignored) { }
        endSession();
        onDevice = useOnDevice;
        recognizer = newRecognizer();
        restart(50);
    }

    private final Runnable watchdog = new Runnable() {
        @Override public void run() {
            if (!running) return;
            long full = pipeFullSince;
            if (!useVosk && direct && listening && full > 0 && System.currentTimeMillis() - full > 2500) recognizerIgnoresMedia();
            if (direct && record != null) {
                boolean silent = System.currentTimeMillis() - lastSoundAt > 12000;
                if (silent && hint == null) setHint("No sound is reaching the app. Is the live playing? If TikTok blocks it, stop and use Microphone mode.");
                else if (!silent && hint != null && hint.startsWith("No sound")) setHint(null);
            }
            main.postDelayed(this, 1000);
        }
    };

    // ---------------------------------------------------------------- speech recognition

    private SpeechRecognizer newRecognizer() {
        SpeechRecognizer r = onDevice ? SpeechRecognizer.createOnDeviceSpeechRecognizer(this)
                : SpeechRecognizer.createSpeechRecognizer(this);
        r.setRecognitionListener(listener);
        return r;
    }

    private void startSession() {
        if (!running || listening) return;
        Intent i = new Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH);
        i.putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM);
        i.putExtra(RecognizerIntent.EXTRA_LANGUAGE, recLang);
        i.putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true);
        i.putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1);
        i.putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, getPackageName());
        i.putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 900L);
        if (!direct && Build.VERSION.SDK_INT >= 33) {
            // one long continuous session (results per sentence via onSegmentResults): no restarts, no beeps, no lost words
            i.putExtra(RecognizerIntent.EXTRA_SEGMENTED_SESSION, RecognizerIntent.EXTRA_SPEECH_INPUT_MINIMUM_LENGTH_MILLIS);
            i.putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_MINIMUM_LENGTH_MILLIS, 60L * 60 * 1000);
        }
        if (direct && record != null) {
            try {
                ParcelFileDescriptor[] pipe = ParcelFileDescriptor.createPipe();
                pipeRead = pipe[0];
                pipeWrite = pipe[1];
                FileDescriptor wfd = pipe[1].getFileDescriptor();
                try { Os.fcntlInt(wfd, OsConstants.F_SETFL, Os.fcntlInt(wfd, OsConstants.F_GETFL, 0) | OsConstants.O_NONBLOCK); }
                catch (ErrnoException ignored) { }
                pipeFullSince = 0;
                pipeFd = wfd;
                i.putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE, pipe[0]);
                i.putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_ENCODING, AudioFormat.ENCODING_PCM_16BIT);
                i.putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_CHANNEL_COUNT, 1);
                i.putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_SAMPLING_RATE, SAMPLE_RATE);
            } catch (IOException e) {
                setHint("Audio pipe failed: " + e.getMessage());
            }
        }
        listening = true;
        sessionStart = System.currentTimeMillis();
        try {
            recognizer.startListening(i);
        } catch (Exception e) {
            listening = false;
            restart(1000);
        }
    }

    private void endSession() {
        listening = false;
        pipeFd = null;
        pipeFullSince = 0;
        if (pipeWrite != null) { try { pipeWrite.close(); } catch (IOException ignored) { } pipeWrite = null; }
        if (pipeRead != null) { try { pipeRead.close(); } catch (IOException ignored) { } pipeRead = null; }
    }

    private void restart(long delay) {
        main.postDelayed(new Runnable() { @Override public void run() { startSession(); } }, delay);
    }

    private final RecognitionListener listener = new RecognitionListener() {
        @Override public void onReadyForSpeech(Bundle b) { setStatus(direct ? "● Listening to app sound" : "● Listening (microphone)"); }
        @Override public void onBeginningOfSpeech() { }
        @Override public void onRmsChanged(float v) { }
        @Override public void onBufferReceived(byte[] b) { }
        @Override public void onEndOfSpeech() { pipeFd = null; pipeFullSince = 0; }
        @Override public void onEvent(int t, Bundle b) { }

        @Override public void onPartialResults(Bundle b) { handlePartial(first(b)); }

        // continuous (segmented) session: one result per sentence, the session keeps listening
        @Override public void onSegmentResults(Bundle b) {
            quickErrors = 0;
            String t = first(b);
            if (t != null && !t.trim().isEmpty()) onFinal(t.trim());
            else { interim = null; render(); }
        }

        @Override public void onEndOfSegmentedSession() {
            endSession();
            restart(0);
        }

        @Override public void onResults(Bundle b) {
            endSession();
            quickErrors = 0;
            String t = first(b);
            if (t != null && !t.trim().isEmpty()) onFinal(t.trim());
            else interim = null;
            restart(0);
        }

        @Override public void onError(int error) {
            endSession();
            if (error == SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS) {
                setHint("Microphone permission is missing. Open the app and allow it.");
                return;
            }
            if (onDevice && (error == 12 /* ERROR_LANGUAGE_NOT_SUPPORTED */ || error == 13 /* ERROR_LANGUAGE_UNAVAILABLE */)) {
                // the on-device recognizer lacks this language: ask the phone to download it, use the online one meanwhile
                if (error == 13) {
                    try {
                        Intent dl = new Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).putExtra(RecognizerIntent.EXTRA_LANGUAGE, recLang);
                        recognizer.triggerModelDownload(dl);
                    } catch (Exception ignored) { }
                }
                switchRecognizer(false);
                return;
            }
            if (error == 12 /* ERROR_LANGUAGE_NOT_SUPPORTED */ || error == 13 /* ERROR_LANGUAGE_UNAVAILABLE */) {
                setHint("Your phone's speech recognizer doesn't have this language. Install it: Settings → Google → "
                        + "Voice / Speech recognition → Languages, or install the Google app.");
            }
            if (error == SpeechRecognizer.ERROR_RECOGNIZER_BUSY || error == SpeechRecognizer.ERROR_CLIENT
                    || error == 11 /* ERROR_SERVER_DISCONNECTED */) {
                try { recognizer.destroy(); } catch (Exception ignored) { }
                recognizer = newRecognizer();
            }
            boolean quick = System.currentTimeMillis() - sessionStart < 1500
                    && error != SpeechRecognizer.ERROR_NO_MATCH && error != SpeechRecognizer.ERROR_SPEECH_TIMEOUT;
            quickErrors = quick ? quickErrors + 1 : 0;
            if (onDevice && quickErrors >= 3) { quickErrors = 0; switchRecognizer(false); return; }
            if (error == SpeechRecognizer.ERROR_NETWORK || error == SpeechRecognizer.ERROR_NETWORK_TIMEOUT) setStatus("Network problem — retrying…");
            restart(quickErrors > 3 ? Math.min(2000, 300L * quickErrors) : 30);
        }
    };

    private static String first(Bundle b) {
        if (b == null) return null;
        ArrayList<String> r = b.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION);
        return r == null || r.isEmpty() ? null : r.get(0);
    }

    // ---------------------------------------------------------------- translation

    private boolean interimInFlight, interimDirty;

    private void queueInterimTranslation() {
        interimDirty = true;
        if (interimInFlight || interimQueued) return;
        interimQueued = true;
        main.postDelayed(runInterim, 150);
    }

    private final Runnable runInterim = new Runnable() {
        @Override public void run() {
            interimQueued = false;
            if (interim == null || interim.src == null) return;
            if (Translator.limited()) return;       // Google is limiting us: keep requests for finished sentences
            interimDirty = false;
            interimInFlight = true;
            final Line target = interim;
            final String text = target.src;
            net.execute(new Runnable() {
                @Override public void run() {
                    final String out = Translator.translate(text, useGemini ? "auto" : from, to);
                    main.post(new Runnable() {
                        @Override public void run() {
                            interimInFlight = false;
                            if (out != null && interim == target) { target.dst = out; render(); }
                            if (interimDirty && interim != null) queueInterimTranslation();
                        }
                    });
                }
            });
        }
    };

    private void onFinal(final String text) {
        interimSeq++;
        final Line line = new Line();
        line.src = text;
        line.dst = interim != null ? interim.dst : null;
        interim = null;
        lines.add(line);
        while (lines.size() > 10) lines.remove(0);
        history.add(line);
        while (history.size() > 60) history.remove(0);
        render();
        netFinal.execute(new Runnable() {
            @Override public void run() {
                String o = Translator.translate(text, useGemini ? "auto" : from, to);
                if (o == null) { try { Thread.sleep(700); } catch (InterruptedException e) { return; } o = Translator.translate(text, useGemini ? "auto" : from, to); }
                final String out = o;
                main.post(new Runnable() {
                    @Override public void run() {
                        if (out != null) line.dst = out;
                        else setStatus("Translation failed — check internet");
                        render();
                        saveTranscript(text, out);
                    }
                });
            }
        });
    }

    private void saveTranscript(String src, String dst) {
        String time = new SimpleDateFormat("HH:mm:ss", Locale.ROOT).format(new Date());
        try (FileOutputStream f = openFileOutput(TRANSCRIPT, Context.MODE_APPEND)) {
            f.write(("[" + time + "]\n" + src + "\n" + (dst == null ? "" : dst) + "\n\n").getBytes("UTF-8"));
        } catch (IOException ignored) { }
    }

    // ---------------------------------------------------------------- overlay

    private final Runnable fade = new Runnable() {
        @Override public void run() { lines.clear(); interim = null; render(); }
    };

    private void setStatus(String s) {
        if (s != null && s.startsWith("●") && useGemini)
            s = "● LIVE · Gemini · " + (direct ? "TikTok sound" : "MIC");
        else if (s != null && s.startsWith("●"))
            s = !direct ? "● LIVE · MIC" : mediaIgnored ? "● LIVE · MIC (phone won't take TikTok sound)" : "● LIVE · TikTok sound";
        lastStatus = s;
        if (statusView != null) statusView.setText(s);
        Sink k = sink;
        if (k != null) k.show(lastCaptions, lastTranscript, s);
    }

    private void setHint(String h) { hint = h; render(); }

    private void render() {
        StringBuilder text = new StringBuilder();
        List<Line> shown = new ArrayList<>(lines);
        if (interim != null) shown.add(interim);
        int startAt = Math.max(0, shown.size() - Math.max(1, maxLines));
        for (int k = startAt; k < shown.size(); k++) {
            String d = shown.get(k).dst;
            if (d == null || d.trim().isEmpty()) continue;
            if (text.length() > 0) text.append(' ');
            text.append(d.trim());
        }
        // keep only the newest words (about the chosen number of lines), so long speech scrolls like live captions
        int max = maxChars();
        if (text.length() > max) {
            int cut = text.length() - max;
            int sp = text.indexOf(" ", cut);
            text.delete(0, sp > 0 && sp < text.length() - 1 ? sp + 1 : cut);
            text.insert(0, "…");
        }
        SpannableStringBuilder sb = new SpannableStringBuilder(text);
        sb.setSpan(new StyleSpan(Typeface.BOLD), 0, sb.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        if (hint != null) {
            if (sb.length() > 0) sb.append("\n");
            int s = sb.length();
            sb.append(hint);
            sb.setSpan(new ForegroundColorSpan(0xFFFF8A8A), s, sb.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            sb.setSpan(new RelativeSizeSpan(0.6f), s, sb.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        }
        lastCaptions = sb;
        if (captionView != null) captionView.setText(sb);
        Sink k = sink;
        lastTranscript = transcriptText();
        if (k != null) k.show(sb, lastTranscript, lastStatus);
        main.removeCallbacks(fade);
        if (fadeSec > 0 && (!lines.isEmpty() || interim != null)) main.postDelayed(fade, fadeSec * 1000L);
    }

    /** The running translation for the full-screen (split screen) view: recent sentences, newest last. */
    private CharSequence transcriptText() {
        StringBuilder t = new StringBuilder();
        List<Line> all = new ArrayList<>(history);
        if (interim != null) all.add(interim);
        for (Line l : all) {
            if (l.dst == null || l.dst.trim().isEmpty()) continue;
            if (t.length() > 0) t.append(' ');
            t.append(l.dst.trim());
        }
        if (hint != null) t.append(t.length() > 0 ? "\n\n" : "").append("⚠ ").append(hint);
        return t.toString();
    }

    private int maxChars() {
        DisplayMetrics dm = getResources().getDisplayMetrics();
        float px = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, textSp, dm);
        int perLine = (int) (dm.widthPixels * 0.9f / (px * 0.55f));
        return Math.max(30, perLine * Math.max(1, maxLines));
    }

    private int dp(float v) { return (int) TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, getResources().getDisplayMetrics()); }

    private void showOverlay() {
        wm = (WindowManager) getSystemService(WINDOW_SERVICE);
        DisplayMetrics dm = getResources().getDisplayMetrics();

        overlay = new LinearLayout(this);
        overlay.setOrientation(LinearLayout.VERTICAL);
        overlay.setPadding(dp(12), dp(6), dp(12), dp(10));

        LinearLayout header = new LinearLayout(this);
        header.setGravity(Gravity.CENTER_VERTICAL);
        statusView = new TextView(this);
        statusView.setTextColor(0xCCFFFFFF);
        statusView.setShadowLayer(3, 0, 1, Color.BLACK);
        statusView.setTextSize(11);
        statusView.setText("Starting…  (drag to move)");
        header.addView(statusView, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1));
        TextView smaller = headerButton("A−"), bigger = headerButton("A+"), close = headerButton("✕");
        smaller.setOnClickListener(new View.OnClickListener() { @Override public void onClick(View v) { resize(-2); } });
        bigger.setOnClickListener(new View.OnClickListener() { @Override public void onClick(View v) { resize(2); } });
        close.setOnClickListener(new View.OnClickListener() { @Override public void onClick(View v) { stopSelf(); } });
        header.addView(smaller); header.addView(bigger); header.addView(close);
        overlay.addView(header);

        captionView = new OutlineTextView(this, dp(4));
        captionView.setTextColor(Color.WHITE);
        captionView.setTextSize(textSp);
        captionView.setGravity(Gravity.CENTER_HORIZONTAL);
        captionView.setShadowLayer(6, 0, 2, Color.BLACK);
        captionView.setLineSpacing(0, 1.05f);
        overlay.addView(captionView);

        lp = new WindowManager.LayoutParams(
                (int) (dm.widthPixels * 0.94f), WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                PixelFormat.TRANSLUCENT);
        lp.gravity = Gravity.TOP | Gravity.START;
        SharedPreferences p = getSharedPreferences("settings", MODE_PRIVATE);
        lp.x = p.getInt("x", (int) (dm.widthPixels * 0.03f));
        lp.y = p.getInt("y2", (int) (dm.heightPixels * 0.80f));   // bottom of the screen, like film subtitles

        View.OnTouchListener drag = new View.OnTouchListener() {
            float sx, sy; int ox, oy;
            @Override public boolean onTouch(View v, MotionEvent e) {
                switch (e.getActionMasked()) {
                    case MotionEvent.ACTION_DOWN: sx = e.getRawX(); sy = e.getRawY(); ox = lp.x; oy = lp.y; return true;
                    case MotionEvent.ACTION_MOVE:
                        lp.x = ox + (int) (e.getRawX() - sx); lp.y = oy + (int) (e.getRawY() - sy);
                        wm.updateViewLayout(overlay, lp); return true;
                    case MotionEvent.ACTION_UP:
                        getSharedPreferences("settings", MODE_PRIVATE).edit().putInt("x", lp.x).putInt("y2", lp.y).apply();
                        return true;
                }
                return false;
            }
        };
        overlay.setOnTouchListener(drag);
        captionView.setOnTouchListener(drag);
        statusView.setOnTouchListener(drag);
        try {
            wm.addView(overlay, lp);
        } catch (Exception e) {
            overlay = null; captionView = null; statusView = null;
        }
        render();
    }

    private TextView headerButton(String label) {
        TextView t = new TextView(this);
        t.setText(label);
        t.setTextColor(Color.WHITE);
        t.setTextSize(15);
        t.setShadowLayer(4, 0, 1, Color.BLACK);
        t.setAlpha(0.75f);
        t.setPadding(dp(10), dp(4), dp(10), dp(4));
        return t;
    }

    private void resize(int delta) {
        textSp = Math.max(12, Math.min(48, textSp + delta));
        captionView.setTextSize(textSp);
        getSharedPreferences("settings", MODE_PRIVATE).edit().putInt("size2", (int) textSp).apply();
    }
}
