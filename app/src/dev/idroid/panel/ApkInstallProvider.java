// SPDX-License-Identifier: GPL-3.0-or-later

package dev.idroid.panel;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.database.Cursor;
import android.net.Uri;
import android.os.ParcelFileDescriptor;

import java.io.FileNotFoundException;

/**
 * Shares downloaded APKs (AndmiOS update + Harmony firmware) with the Android system
 * installer through a content:// URI. On Android 7+ a file:// URI throws
 * FileUriExposedException, and this app does not ship androidx.core FileProvider, so a
 * minimal SDK-only provider serves the public APKs from /sdcard/AndmiOS or
 * /sdcard/Download/AndmiOS.
 */
public final class ApkInstallProvider extends ContentProvider {
    public static final String AUTHORITY = "com.AndtmiOS.He.installer";
    public static final String NAME = "AndmiOS-update.apk";
    public static final String HARMONY_NAME = "MMSpace_1.7.1_arm64.apk";

    public static Uri uri() { return uri(NAME); }
    public static Uri uri(String name) {
        return new Uri.Builder().scheme("content").authority(AUTHORITY).appendPath(name).build();
    }

    @Override public boolean onCreate() { return true; }

    @Override public ParcelFileDescriptor openFile(Uri uri, String mode) throws FileNotFoundException {
        String name = uri.getLastPathSegment();
        if ((!NAME.equals(name) && !HARMONY_NAME.equals(name)) || getContext() == null)
            throw new FileNotFoundException("not a public apk");
        try {
            PublicApkFile.Output apk = PublicApkFile.findPublished(getContext(), name);
            return apk.file("r");
        } catch (Exception e) {
            throw new FileNotFoundException("公共目录中未找到安装包: " + e.getMessage());
        }
    }

    @Override public String getType(Uri uri) { return "application/vnd.android.package-archive"; }
    @Override public Cursor query(Uri uri, String[] projection, String selection,
                                  String[] args, String sortOrder) { return null; }
    @Override public Uri insert(Uri uri, ContentValues values) { return null; }
    @Override public int delete(Uri uri, String selection, String[] args) { return 0; }
    @Override public int update(Uri uri, ContentValues values, String selection, String[] args) { return 0; }
}
