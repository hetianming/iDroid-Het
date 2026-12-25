// SPDX-License-Identifier: GPL-3.0-or-later

package dev.idroid.panel;

import android.Manifest;
import android.content.ContentUris;
import android.content.ContentValues;
import android.content.Context;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.os.ParcelFileDescriptor;
import android.provider.MediaStore;

import java.io.File;
import java.io.FileNotFoundException;
import java.io.FileOutputStream;
import java.io.RandomAccessFile;
import java.nio.channels.FileChannel;

/** Public, user-visible APK storage. Never use the app's private cache.
 *  Parameterised by file name so the AndmiOS update and the Harmony firmware
 *  never overwrite each other's download or resume tag. */
final class PublicApkFile {
    static final String NAME = "AndmiOS-update.apk";
    static final String HARMONY_NAME = "rootfs.tar.xz";
    private static final String DIRECTORY = "AndmiOS";
    private static final String PREFS = "andmios-public-apk";
    private static final String KEY_TAG = "tag";

    static final class Output implements AutoCloseable {
        final Context context;
        final File file;
        final Uri uri;
        final String path;
        ParcelFileDescriptor descriptor;

        Output(Context context, File file, Uri uri, String path) {
            this.context = context;
            this.file = file;
            this.uri = uri;
            this.path = path;
        }

        long size() throws Exception {
            if (file != null) return file.length();
            try (ParcelFileDescriptor pfd = file(null)) {
                return pfd.getStatSize();
            }
        }

        ParcelFileDescriptor file(String mode) throws FileNotFoundException {
            return file != null
                    ? ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_WRITE)
                    : context.getContentResolver().openFileDescriptor(uri, mode == null ? "rw" : mode);
        }

        FileChannel openChannel() throws Exception {
            if (file != null) return new RandomAccessFile(file, "rw").getChannel();
            descriptor = file("rw");
            return new FileOutputStream(descriptor.getFileDescriptor()).getChannel();
        }

        @Override public void close() {
            if (descriptor != null) {
                try { descriptor.close(); } catch (Exception ignored) { }
                descriptor = null;
            }
        }
    }

    private static String tagKey(String name) { return KEY_TAG + "_" + name; }

    static String savedTag(Context context) { return savedTag(context, NAME); }
    static String savedTag(Context context, String name) {
        return context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(tagKey(name), "");
    }

    static void saveTag(Context context, String tag) { saveTag(context, NAME, tag); }
    static void saveTag(Context context, String name, String tag) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(tagKey(name), tag).apply();
    }

    static Output open(Context context, String tag, boolean reset) throws Exception {
        return open(context, NAME, tag, reset);
    }
    static Output open(Context context, String name, String tag, boolean reset) throws Exception {
        // Never resume a partial file left by another release.
        if (!reset && !savedTag(context, name).equals(tag)) reset = true;
        File direct = directFile(context, name);
        boolean canUseDirect = direct != null;
        if (canUseDirect) {
            if (reset || !direct.exists()) {
                File dir = direct.getParentFile();
                if (!dir.exists() && !dir.mkdirs()) {
                    canUseDirect = false;
                } else if (reset && direct.exists() && !direct.delete()) {
                    canUseDirect = false;
                }
            }
            if (canUseDirect && direct.exists()) {
                if (!reset && !savedTag(context, name).equals(tag)) {
                    // A leftover package from another release is not resumable.
                    if (!direct.delete()) throw new Exception("无法替换公共目录中的旧安装包");
                } else {
                    return new Output(context,direct, null, "/sdcard/" + DIRECTORY + "/" + name);
                }
            }
            if (canUseDirect && reset && direct.createNewFile()) {
                saveTag(context, name, tag);
                return new Output(context,direct, null, "/sdcard/" + DIRECTORY + "/" + name);
            }
        }
        return openMediaStore(context, name, tag, reset);
    }

    static Output openForDownload(Context context, String tag, long expectedSize) throws Exception {
        return openForDownload(context, NAME, tag, expectedSize);
    }
    static Output openForDownload(Context context, String name, String tag, long expectedSize) throws Exception {
        Output out = open(context, name, tag, false);
        try {
            if (out.size() == expectedSize && savedTag(context, name).equals(tag)) return out;
        } catch (Exception ignored) { }
        out.close();
        return open(context, name, tag, true);
    }

    private static File directFile(Context context, String name) {
        if (Build.VERSION.SDK_INT >= 30 && !Environment.isExternalStorageManager()) return null;
        if (Build.VERSION.SDK_INT < 30) {
            if (context.checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE)
                    != PackageManager.PERMISSION_GRANTED) return null;
        }
        return new File(Environment.getExternalStorageDirectory(), DIRECTORY + "/" + name);
    }

    private static Output openMediaStore(Context context, String name, String tag, boolean reset) throws Exception {
        if (Build.VERSION.SDK_INT < 29) {
            throw new Exception("请允许 AndmiOS 访问存储空间，以便把安装包保存到 /sdcard/AndmiOS");
        }
        Uri collection = MediaStore.Downloads.EXTERNAL_CONTENT_URI;
        String[] projection = {MediaStore.MediaColumns._ID};
        String selection = MediaStore.MediaColumns.DISPLAY_NAME + "=?";
        Uri existing = null;
        try (Cursor cursor = context.getContentResolver().query(collection, projection,
                selection, new String[]{name}, null)) {
            if (cursor != null && cursor.moveToFirst()) {
                existing = ContentUris.withAppendedId(collection, cursor.getLong(0));
            }
        }
        if (existing != null) {
            if (reset || !savedTag(context, name).equals(tag)) {
                context.getContentResolver().delete(existing, null, null);
                existing = null;
            } else {
                return new Output(context,null, existing,
                        "/sdcard/Download/" + DIRECTORY + "/" + name);
            }
        }
        ContentValues values = new ContentValues();
        values.put(MediaStore.MediaColumns.DISPLAY_NAME, name);
        values.put(MediaStore.MediaColumns.MIME_TYPE,
                name.endsWith(".xz") ? "application/x-xz" : "application/vnd.android.package-archive");
        values.put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/" + DIRECTORY);
        values.put(MediaStore.MediaColumns.IS_PENDING, 1);
        Uri created = context.getContentResolver().insert(collection, values);
        if (created == null) throw new Exception("无法在公共目录 Download/AndmiOS 中创建安装包");
        saveTag(context, name, tag);
        return new Output(context,null, created, "/sdcard/Download/" + DIRECTORY + "/" + name);
    }

    static Output findPublished(Context context) throws Exception {
        return findPublished(context, NAME);
    }
    static Output findPublished(Context context, String name) throws Exception {
        File direct = directFile(context, name);
        if (direct != null && direct.exists()) {
            return new Output(context,direct, null, "/sdcard/" + DIRECTORY + "/" + name);
        }
        if (Build.VERSION.SDK_INT >= 29) {
            Uri collection = MediaStore.Downloads.EXTERNAL_CONTENT_URI;
            try (Cursor cursor = context.getContentResolver().query(collection,
                    new String[]{MediaStore.MediaColumns._ID},
                    MediaStore.MediaColumns.DISPLAY_NAME + "=?", new String[]{name}, null)) {
                if (cursor != null && cursor.moveToFirst()) {
                    return new Output(context,null, ContentUris.withAppendedId(collection, cursor.getLong(0)),
                            "/sdcard/Download/" + DIRECTORY + "/" + name);
                }
            }
        }
        throw new FileNotFoundException("公共目录中未找到 " + name);
    }

    static void markPublished(Context context) { markPublished(context, NAME); }
    static void markPublished(Context context, String name) {
        if (Build.VERSION.SDK_INT >= 29) {
            try {
                Output out = findPublished(context, name);
                if (out.uri != null) {
                    ContentValues values = new ContentValues();
                    values.put(MediaStore.MediaColumns.IS_PENDING, 0);
                    context.getContentResolver().update(out.uri, values, null, null);
                }
            } catch (Exception ignored) { }
        }
    }
}
