package com.valdek.livetranslator;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.util.LinkedHashMap;
import java.util.Map;

import org.json.JSONArray;
import org.json.JSONObject;

/** Text translation through Google Translate's public web endpoint, with MyMemory as a fallback. Blocking: call off the main thread. */
final class Translator {
    private static final Map<String, String> CACHE = new LinkedHashMap<String, String>(64, 0.75f, true) {
        @Override protected boolean removeEldestEntry(Map.Entry<String, String> e) { return size() > 300; }
    };

    /** While Google is rate-limiting us, live (partial) translations are skipped so finished sentences still get through. */
    private static volatile long limitedUntil;

    static boolean limited() { return System.currentTimeMillis() < limitedUntil; }

    static String translate(String text, String from, String to) {
        text = text.trim();
        if (text.isEmpty()) return "";
        if (from.equals(to)) return text;
        String key = from + "|" + to + "|" + text;
        synchronized (CACHE) { String hit = CACHE.get(key); if (hit != null) return hit; }
        String out = null;
        String q;
        try { q = URLEncoder.encode(text, "UTF-8"); } catch (Exception e) { return null; }
        try {
            String json = get("https://translate.googleapis.com/translate_a/single?client=gtx&dt=t&sl=" + from + "&tl=" + to + "&q=" + q);
            JSONArray parts = new JSONArray(json).getJSONArray(0);
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < parts.length(); i++) {
                JSONArray p = parts.optJSONArray(i);
                if (p != null && !p.isNull(0)) sb.append(p.getString(0));
            }
            out = sb.toString();
        } catch (Exception e) {
            limitedUntil = System.currentTimeMillis() + 30000;
        }
        if (out == null || out.isEmpty()) {
            try {   // second Google endpoint (the one Chrome's translate extension uses)
                String json = get("https://clients5.google.com/translate_a/t?client=dict-chrome-ex&sl=" + from + "&tl=" + to + "&q=" + q);
                JSONArray a = new JSONArray(json);
                Object first = a.get(0);
                out = first instanceof JSONArray ? ((JSONArray) first).getString(0) : String.valueOf(first);
            } catch (Exception ignored) { }
        }
        if (out == null || out.isEmpty()) {
            try {
                String json = get("https://api.mymemory.translated.net/get?langpair=" + from + "|" + to + "&q=" + q);
                out = new JSONObject(json).getJSONObject("responseData").getString("translatedText");
            } catch (Exception ignored) { }
        }
        if (out == null || out.isEmpty()) return null;
        synchronized (CACHE) { CACHE.put(key, out); }
        return out;
    }

    private static String get(String url) throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        c.setConnectTimeout(4000);
        c.setReadTimeout(5000);
        c.setRequestProperty("User-Agent", "Mozilla/5.0");
        c.setInstanceFollowRedirects(false);   // a redirect means Google's "too many requests" page: treat as failure
        int code;
        try {
            code = c.getResponseCode();
        } catch (Exception e) {
            c.disconnect();
            throw e;
        }
        // read the body fully and don't disconnect: the connection is then kept alive and reused,
        // which skips a new TLS handshake for every sentence (much faster)
        InputStream in = code == 200 ? c.getInputStream() : c.getErrorStream();
        ByteArrayOutputStream bo = new ByteArrayOutputStream();
        if (in != null) {
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) bo.write(buf, 0, n);
            in.close();
        }
        if (code != 200) throw new Exception("HTTP " + code);
        return bo.toString("UTF-8");
    }

    private Translator() { }
}
