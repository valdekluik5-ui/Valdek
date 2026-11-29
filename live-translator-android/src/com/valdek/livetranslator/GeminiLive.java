package com.valdek.livetranslator;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Base64;
import java.util.List;

/**
 * Streams audio to the Gemini Live API and returns a live transcription of what is said (any language).
 * Only the input transcription is used; replies from the model are ignored.
 * Model names change over time, so a list is tried in order, each with a few setup variants, until one is accepted.
 */
final class GeminiLive {
    interface Callback {
        void onReady(String model);
        void onText(String chunk);      // incremental transcription text
        void onTurnComplete();
        void onFailed(String message);  // no model/setup accepted (bad key, no access, ...)
        void onStatus(String message);
    }

    static final String DEFAULT_MODELS = "gemini-3.5-transcribe-live, gemini-3.8-live, gemini-live-2.5-flash-preview, gemini-2.0-flash-live-001";
    static String URL = "wss://generativelanguage.googleapis.com/ws/"  // not final: tests point it at a local server
            + "google.ai.generativelanguage.v1beta.GenerativeService.BidiGenerateContent?key=";
    private static final int VARIANTS = 3;   // 0: TEXT replies, 1: AUDIO replies (native-audio models), 2: minimal setup

    private final String key;
    private final List<String> models = new ArrayList<>();
    private final Callback cb;
    private volatile WebSocketClient ws;
    private volatile boolean ready, stopped;
    private int modelIdx, variant, quickDrops;
    private long readyAt;
    private String lastError = "";

    GeminiLive(String key, String modelList, Callback cb) {
        this.key = key.trim();
        this.cb = cb;
        for (String m : (modelList == null || modelList.trim().isEmpty() ? DEFAULT_MODELS : modelList).split(",")) {
            m = m.trim();
            if (m.startsWith("models/")) m = m.substring(7);
            if (!m.isEmpty()) models.add(m);
        }
    }

    void start() { stopped = false; connect(); }

    void stop() {
        stopped = true;
        WebSocketClient w = ws;
        if (w != null) w.close();
    }

    /** 16 kHz mono 16-bit PCM. Dropped until the session is ready. */
    void sendAudio(byte[] buf, int n) {
        WebSocketClient w = ws;
        if (!ready || w == null) return;
        byte[] chunk = n == buf.length ? buf : java.util.Arrays.copyOf(buf, n);
        w.send("{\"realtimeInput\":{\"audio\":{\"data\":\"" + Base64.getEncoder().encodeToString(chunk)
                + "\",\"mimeType\":\"audio/pcm;rate=16000\"}}}");
    }

    private void connect() {
        if (stopped) return;
        ready = false;
        final String model = models.get(modelIdx);
        final WebSocketClient[] self = new WebSocketClient[1];
        self[0] = new WebSocketClient(URL + key, new WebSocketClient.Listener() {
            @Override public void onOpen() { self[0].send(setupMessage(model, variant)); }

            @Override public void onMessage(String text) { handle(model, text); }

            @Override public void onClose(int code, String reason) {
                if (ws != self[0] || stopped) return;
                boolean wasReady = ready;
                ready = false;
                if (wasReady) {
                    // session ended (time limit, network, server restart): reconnect with the same working setup
                    quickDrops = System.currentTimeMillis() - readyAt < 5000 ? quickDrops + 1 : 0;
                    if (quickDrops > 5) { cb.onFailed("Gemini keeps disconnecting: " + code + " " + reason); return; }
                    cb.onStatus("Reconnecting…");
                    sleep(quickDrops > 0 ? 1000L * quickDrops : 200);
                    connect();
                    return;
                }
                lastError = (reason == null || reason.isEmpty() ? "code " + code : reason);
                if (code == 1006 && lastError.contains("Server refused")) { cb.onFailed(lastError); return; }
                if (isKeyProblem(lastError)) { cb.onFailed(lastError); return; }
                if (code == 1006) {  // network: retry the same setup
                    cb.onStatus("No connection to Gemini — retrying…");
                    sleep(2000);
                    connect();
                    return;
                }
                // setup refused: try the next variant, then the next model
                if (++variant >= VARIANTS) { variant = 0; modelIdx++; }
                if (modelIdx >= models.size()) { modelIdx = 0; cb.onFailed(lastError); return; }
                connect();
            }
        });
        ws = self[0];
        self[0].connect();
    }

    private static boolean isKeyProblem(String r) {
        String s = r.toLowerCase();
        return s.contains("api key") || s.contains("api_key") || s.contains("permission") || s.contains("quota")
                || s.contains("billing") || s.contains("unauthenticated");
    }

    private void handle(String model, String text) {
        try {
            JSONObject m = new JSONObject(text);
            if (m.has("setupComplete")) {
                ready = true;
                readyAt = System.currentTimeMillis();
                cb.onReady(model);
                return;
            }
            JSONObject sc = m.optJSONObject("serverContent");
            if (sc != null) {
                JSONObject it = sc.optJSONObject("inputTranscription");
                if (it != null) {
                    String t = it.optString("text", "");
                    if (!t.isEmpty()) cb.onText(t);
                }
                if (sc.optBoolean("turnComplete", false) || sc.optBoolean("generationComplete", false)) cb.onTurnComplete();
                return;
            }
            if (m.has("goAway")) {
                // server will end this session soon: open a fresh one now
                WebSocketClient old = ws;
                ready = false;
                connect();
                if (old != null) old.close();
            }
        } catch (Exception ignored) { }
    }

    private static String setupMessage(String model, int variant) {
        try {
            JSONObject setup = new JSONObject();
            setup.put("model", "models/" + model);
            setup.put("inputAudioTranscription", new JSONObject());
            if (variant < 2) {
                setup.put("generationConfig", new JSONObject()
                        .put("responseModalities", new JSONArray().put(variant == 0 ? "TEXT" : "AUDIO")));
                setup.put("systemInstruction", new JSONObject().put("parts", new JSONArray().put(new JSONObject()
                        .put("text", "You are a silent listener in a live stream. Never answer or comment; if you must reply, reply with a single space."))));
                setup.put("contextWindowCompression", new JSONObject().put("slidingWindow", new JSONObject()));
                // react to speech quickly: short silences end a phrase, so its transcription is sent sooner
                setup.put("realtimeInputConfig", new JSONObject().put("automaticActivityDetection", new JSONObject()
                        .put("startOfSpeechSensitivity", "START_SENSITIVITY_HIGH")
                        .put("endOfSpeechSensitivity", "END_SENSITIVITY_HIGH")
                        .put("prefixPaddingMs", 20)
                        .put("silenceDurationMs", 300)));
            }
            return new JSONObject().put("setup", setup).toString();
        } catch (Exception e) {
            return "{}";
        }
    }

    private static void sleep(long ms) { try { Thread.sleep(ms); } catch (InterruptedException ignored) { } }
}
