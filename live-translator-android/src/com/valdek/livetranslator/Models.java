package com.valdek.livetranslator;

import android.content.Context;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/** Offline speech models (Vosk) for listening to app sound directly. Downloaded once per language into the app's storage. */
final class Models {
    interface Progress { void update(long done, long total); }

    private static final String BASE = "https://alphacephei.com/vosk/models/";

    /** Candidate model archives per language, smallest good one first. Null: no offline model, use the phone's recognizer. */
    static String[] urls(String lang) {
        switch (lang) {
            case "uk": return new String[] { BASE + "vosk-model-small-uk-v3-small.zip", BASE + "vosk-model-small-uk-v3-nano.zip" };
            case "ru": return new String[] { BASE + "vosk-model-small-ru-0.22.zip" };
            case "en": return new String[] { BASE + "vosk-model-small-en-us-0.15.zip" };
            case "pl": return new String[] { BASE + "vosk-model-small-pl-0.22.zip" };
            case "de": return new String[] { BASE + "vosk-model-small-de-0.15.zip" };
            case "es": return new String[] { BASE + "vosk-model-small-es-0.42.zip" };
            case "fr": return new String[] { BASE + "vosk-model-small-fr-0.22.zip" };
            default: return null;
        }
    }

    static String sizeHint(String lang) { return "uk".equals(lang) ? "about 130 MB" : "about 45 MB"; }

    static File dir(Context c, String lang) { return new File(c.getFilesDir(), "vosk-" + lang); }

    static boolean ready(Context c, String lang) { return new File(dir(c, lang), ".ready").exists(); }

    /** Blocking download + unzip. Throws with a readable message if every candidate fails. */
    static void download(Context c, String lang, Progress p) throws IOException {
        String[] urls = urls(lang);
        if (urls == null) throw new IOException("No offline model for this language");
        IOException last = null;
        for (String u : urls) {
            File tmp = new File(c.getFilesDir(), "vosk-" + lang + ".tmp");
            deleteTree(tmp);
            try {
                fetch(u, tmp, p);
                File target = dir(c, lang);
                deleteTree(target);
                if (!tmp.renameTo(target)) throw new IOException("Could not save the model");
                new FileOutputStream(new File(target, ".ready")).close();
                return;
            } catch (IOException e) {
                last = e;
                deleteTree(tmp);
            }
        }
        throw last != null ? last : new IOException("Download failed");
    }

    private static void fetch(String url, File out, Progress p) throws IOException {
        HttpURLConnection con = (HttpURLConnection) new URL(url).openConnection();
        con.setConnectTimeout(15000);
        con.setReadTimeout(30000);
        try {
            if (con.getResponseCode() != 200) throw new IOException("Server said " + con.getResponseCode());
            final long total = con.getContentLengthLong();
            final long[] done = { 0 };
            InputStream raw = con.getInputStream();
            InputStream counting = new java.io.FilterInputStream(raw) {
                long lastReport;
                @Override public int read(byte[] b, int off, int len) throws IOException {
                    int n = super.read(b, off, len);
                    if (n > 0) {
                        done[0] += n;
                        if (done[0] - lastReport > 512 * 1024) { lastReport = done[0]; p.update(done[0], total); }
                    }
                    return n;
                }
            };
            out.mkdirs();
            boolean any = false;
            try (ZipInputStream zin = new ZipInputStream(counting)) {
                ZipEntry e;
                byte[] buf = new byte[64 * 1024];
                while ((e = zin.getNextEntry()) != null) {
                    String name = e.getName();
                    int slash = name.indexOf('/');
                    if (slash < 0) continue;                 // files are inside one top folder: strip it
                    name = name.substring(slash + 1);
                    if (name.isEmpty() || name.contains("..")) continue;
                    File f = new File(out, name);
                    if (e.isDirectory()) { f.mkdirs(); continue; }
                    f.getParentFile().mkdirs();
                    try (FileOutputStream fo = new FileOutputStream(f)) {
                        int n;
                        while ((n = zin.read(buf)) > 0) fo.write(buf, 0, n);
                    }
                    any = true;
                }
            }
            if (!any || !new File(out, "am").exists() && !new File(out, "conf").exists()) throw new IOException("The model archive looks broken");
        } finally {
            con.disconnect();
        }
    }

    private static void deleteTree(File f) {
        File[] kids = f.listFiles();
        if (kids != null) for (File k : kids) deleteTree(k);
        f.delete();
    }

    private Models() { }
}
