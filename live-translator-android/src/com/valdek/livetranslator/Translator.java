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

    static String translate(String text, String from, String to) {
        text = text.trim();
        if (text.isEmpty()) return "";
        if (from.equals(to)) return text;
        String key = from + "|" + to + "|" + text;
        synchronized (CACHE) { String hit = CACHE.get(key); if (hit != null) return hit; }
        String out = null;
        try {
            String json = get("https://translate.googleapis.com/translate_a/single?client=gtx&dt=t&sl=" + from + "&tl=" + to
                    + "&q=" + URLEncoder.encode(text, "UTF-8"));
            JSONArray parts = new JSONArray(json).getJSONArray(0);
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < parts.length(); i++) {
                JSONArray p = parts.optJSONArray(i);
                if (p != null && !p.isNull(0)) sb.append(p.getString(0));
            }
            out = sb.toString();
        } catch (Exception e) {
            try {
                String json = get("https://api.mymemory.translated.net/get?langpair=" + from + "|" + to
                        + "&q=" + URLEncoder.encode(text, "UTF-8"));
                out = new JSONObject(json).getJSONObject("responseData").getString("translatedText");
            } catch (Exception ignored) { }
        }
        if (out == null || out.isEmpty()) return null;
        synchronized (CACHE) { CACHE.put(key, out); }
        return out;
    }

    private static String get(String url) throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        c.setConnectTimeout(6000);
        c.setReadTimeout(8000);
        c.setRequestProperty("User-Agent", "Mozilla/5.0");
        try {
            if (c.getResponseCode() != 200) throw new Exception("HTTP " + c.getResponseCode());
            InputStream in = c.getInputStream();
            ByteArrayOutputStream bo = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) bo.write(buf, 0, n);
            return bo.toString("UTF-8");
        } finally {
            c.disconnect();
        }
    }

    private Translator() { }
}
