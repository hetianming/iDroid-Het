// SPDX-License-Identifier: GPL-3.0-or-later
package dev.idroid.panel;

import android.content.Context;
import android.content.SharedPreferences;
import android.net.Uri;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedInputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.RandomAccessFile;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Application-scoped download engine for the App Store. Downloads run on a private executor
 * that lives for the whole process, so leaving or rotating the UI never interrupts them.
 *
 * Features: resumable downloads (HTTP Range), pause / resume / cancel / retry / remove, live
 * speed and ETA sampling, and SharedPreferences persistence. On process restart an in-flight
 * task is restored as PAUSED so the user can resume it from the partial file.
 *
 * Added by this build on top of the official tree; nothing here alters official sources.
 */
public final class StoreDownloader {

    public static final int ST_QUEUED = 0, ST_DOWNLOADING = 1, ST_PAUSED = 2,
            ST_DONE = 3, ST_FAILED = 4, ST_CANCELED = 5;

    public static final class Task {
        public String id;
        public String name;
        public String url;
        public String iconUrl;
        public String file;      // final local path once complete
        public String part;      // partial file path while downloading
        public int status;
        public long done;
        public long total;
        public long speed;       // bytes / second (sampled)
        public String error;

        transient volatile boolean paused;
        transient volatile boolean canceled;
        transient volatile HttpURLConnection connection;

        Task(String name, String url, String iconUrl) {
            this.id = String.valueOf(System.currentTimeMillis())
                    + Integer.toHexString((int) (Math.random() * 0xffff));
            this.name = name;
            this.url = url;
            this.iconUrl = iconUrl;
            this.status = ST_QUEUED;
        }
    }

    public interface Listener { void onChanged(); }

    private static final StoreDownloader INSTANCE = new StoreDownloader();
    public static StoreDownloader get() { return INSTANCE; }

    private final ExecutorService pool = Executors.newFixedThreadPool(3);
    private final CopyOnWriteArrayList<Task> tasks = new CopyOnWriteArrayList<>();
    private final CopyOnWriteArrayList<Listener> listeners = new CopyOnWriteArrayList<>();
    private Context app;
    private boolean loaded;

    private static final String PREFS = "store_prefs";
    private static final String KEY = "dl_tasks_v2";

    private StoreDownloader() { }

    public void init(Context c) {
        app = c.getApplicationContext();
        if (!loaded) { load(); loaded = true; }
    }

    public List<Task> tasks() { return tasks; }

    public void addListener(Listener l) { if (l != null) listeners.add(l); }
    public void removeListener(Listener l) { if (l != null) listeners.remove(l); }

    private File dir() {
        File d = new File(app.getFilesDir(), "store-dl");
        if (!d.isDirectory()) d.mkdirs();
        return d;
    }

    /** Add a download; if an active task for the same URL already exists, return it. */
    public Task enqueue(String name, String url, String iconUrl) {
        if (url == null || url.isEmpty()) return null;
        synchronized (tasks) {
            for (Task t : tasks) {
                if (url.equals(t.url) && (t.status == ST_QUEUED || t.status == ST_DOWNLOADING
                        || t.status == ST_PAUSED)) return t;
            }
        }
        Task t = new Task(name, url, iconUrl);
        File base = new File(dir(), t.id + ".ipa");
        t.file = base.getAbsolutePath();
        t.part = (base.getAbsolutePath() + ".part");
        t.total = 0;
        t.done = 0;
        synchronized (tasks) { tasks.add(0, t); }
        save();
        notifyChanged();
        start(t);
        return t;
    }

    public void pause(Task t) {
        if (t == null) return;
        t.paused = true;
        stopConnection(t);
        if (t.status == ST_DOWNLOADING || t.status == ST_QUEUED) {
            t.status = ST_PAUSED;
            t.speed = 0;
        }
        save(); notifyChanged();
    }

    public void resume(Task t) {
        if (t == null) return;
        t.paused = false;
        t.canceled = false;
        if (t.status == ST_PAUSED || t.status == ST_FAILED || t.status == ST_CANCELED) start(t);
    }

    public void cancel(Task t) {
        if (t == null) return;
        t.canceled = true;
        stopConnection(t);
        t.status = ST_CANCELED;
        t.speed = 0;
        deleteFile(t.part);
        save(); notifyChanged();
    }

    public void retry(Task t) {
        if (t == null) return;
        t.paused = false;
        t.canceled = false;
        t.error = null;
        t.status = ST_QUEUED;
        deleteFile(t.part);
        t.done = 0;
        save(); notifyChanged();
        start(t);
    }

    public void remove(Task t) {
        if (t == null) return;
        t.canceled = true;
        stopConnection(t);
        tasks.remove(t);
        deleteFile(t.part);
        deleteFile(t.file);
        save(); notifyChanged();
    }

    public void install(Task t) {
        if (t == null || t.file == null) return;
        File f = new File(t.file);
        if (!f.exists()) return;
        Installer.installQuietly(app, Uri.fromFile(f));
    }

    private void stopConnection(Task t) {
        HttpURLConnection c = t.connection;
        if (c != null) { try { c.disconnect(); } catch (Exception ignored) { } }
    }

    private void start(final Task t) {
        t.status = ST_DOWNLOADING;
        t.speed = 0;
        notifyChanged();
        pool.execute(() -> run(t));
    }

    private void run(Task t) {
        HttpURLConnection conn = null;
        try {
            File part = new File(t.part);
            long resumeFrom = part.isFile() ? part.length() : 0;
            conn = (HttpURLConnection) new URL(t.url).openConnection();
            t.connection = conn;
            conn.setConnectTimeout(20000);
            conn.setReadTimeout(30000);
            conn.setInstanceFollowRedirects(true);
            conn.setRequestProperty("User-Agent", "iDroid-Store/1.0");
            if (resumeFrom > 0) conn.setRequestProperty("Range", "bytes=" + resumeFrom + "-");
            conn.connect();
            int code = conn.getResponseCode();
            if (code != 200 && code != 206) {
                fail(t, "HTTP " + code);
                return;
            }
            long contentLen = conn.getContentLengthLong();
            boolean resumed = code == 206 && resumeFrom > 0;
            if (!resumed) { resumeFrom = 0; deleteFile(t.part); part = new File(t.part); }
            t.total = resumed ? resumeFrom + contentLen : contentLen;
            t.done = resumeFrom;

            RandomAccessFile raf = new RandomAccessFile(part, "rw");
            try {
                raf.setLength(resumeFrom);
                raf.seek(resumeFrom);
                InputStream in = new BufferedInputStream(conn.getInputStream(), 1 << 16);
                byte[] buf = new byte[1 << 16];
                int n;
                long windowBytes = 0;
                long windowStart = System.currentTimeMillis();
                while ((n = in.read(buf)) > 0) {
                    if (t.canceled || t.paused) return;
                    raf.write(buf, 0, n);
                    t.done += n;
                    windowBytes += n;
                    long now = System.currentTimeMillis();
                    if (now - windowStart >= 500) {
                        t.speed = windowBytes * 1000L / (now - windowStart);
                        windowBytes = 0;
                        windowStart = now;
                        save();
                        notifyChanged();
                    }
                }
            } finally {
                try { raf.close(); } catch (Exception ignored) { }
            }

            if (t.canceled || t.paused) return;
            File finalFile = new File(t.file);
            deleteFile(finalFile.getAbsolutePath());
            if (!part.renameTo(finalFile)) {
                fail(t, "Cannot save file");
                return;
            }
            t.status = ST_DONE;
            t.done = finalFile.length();
            t.total = t.done;
            t.speed = 0;
        } catch (Exception e) {
            if (!t.canceled && !t.paused) fail(t, e.getMessage() == null ? "Error" : e.getMessage());
        } finally {
            t.connection = null;
            if (conn != null) { try { conn.disconnect(); } catch (Exception ignored) { } }
            save();
            notifyChanged();
        }
    }

    private void fail(Task t, String err) {
        t.status = ST_FAILED;
        t.error = err;
        t.speed = 0;
    }

    private void deleteFile(String path) {
        if (path == null) return;
        File f = new File(path);
        if (f.exists()) f.delete();
    }

    private void notifyChanged() {
        for (Listener l : listeners) {
            try { l.onChanged(); } catch (Exception ignored) { }
        }
    }

    private void save() {
        if (app == null) return;
        try {
            JSONArray arr = new JSONArray();
            synchronized (tasks) {
                for (Task t : tasks) {
                    JSONObject o = new JSONObject();
                    o.put("id", t.id);
                    o.put("name", t.name == null ? "" : t.name);
                    o.put("url", t.url == null ? "" : t.url);
                    o.put("iconUrl", t.iconUrl == null ? "" : t.iconUrl);
                    o.put("file", t.file == null ? "" : t.file);
                    o.put("part", t.part == null ? "" : t.part);
                    o.put("status", t.status);
                    o.put("done", t.done);
                    o.put("total", t.total);
                    o.put("error", t.error == null ? "" : t.error);
                    arr.put(o);
                }
            }
            SharedPreferences sp = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
            sp.edit().putString(KEY, arr.toString()).apply();
        } catch (Exception ignored) { }
    }

    private void load() {
        if (app == null) return;
        try {
            SharedPreferences sp = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
            String raw = sp.getString(KEY, "");
            if (raw == null || raw.isEmpty()) return;
            JSONArray arr = new JSONArray(raw);
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.getJSONObject(i);
                Task t = new Task(o.optString("name", "App"), o.optString("url", ""),
                        o.optString("iconUrl", ""));
                t.id = o.optString("id", t.id);
                t.file = o.optString("file", "");
                t.part = o.optString("part", "");
                t.done = o.optLong("done", 0);
                t.total = o.optLong("total", 0);
                t.error = o.optString("error", "");
                int st = o.optInt("status", ST_FAILED);
                // A download interrupted by process death cannot continue automatically.
                t.status = (st == ST_QUEUED || st == ST_DOWNLOADING) ? ST_PAUSED : st;
                tasks.add(t);
            }
        } catch (Exception ignored) { }
    }

    // ---- formatting helpers shared by the UI ----

    public static String humanSize(long bytes) {
        if (bytes <= 0) return "0 B";
        if (bytes < 1024) return bytes + " B";
        if (bytes < 1024 * 1024) return String.format(java.util.Locale.US, "%.1f KB", bytes / 1024f);
        if (bytes < 1024L * 1024 * 1024) return String.format(java.util.Locale.US, "%.1f MB", bytes / 1048576f);
        return String.format(java.util.Locale.US, "%.2f GB", bytes / 1073741824f);
    }

    public static String humanSpeed(long bytesPerSec) {
        if (bytesPerSec <= 0) return "—";
        return humanSize(bytesPerSec) + "/s";
    }

    public static String humanEta(long remainingBytes, long speed) {
        if (speed <= 0 || remainingBytes <= 0) return "—";
        long sec = remainingBytes / speed;
        if (sec >= 3600) return String.format(java.util.Locale.US, "%dh %02dm", sec / 3600, (sec % 3600) / 60);
        if (sec >= 60) return String.format(java.util.Locale.US, "%dm %02ds", sec / 60, sec % 60);
        return sec + "s";
    }
}
