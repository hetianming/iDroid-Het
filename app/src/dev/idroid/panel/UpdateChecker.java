// SPDX-License-Identifier: GPL-3.0-or-later

package dev.idroid.panel;

import android.content.Context;
import android.content.SharedPreferences;

/**
 * Auto-checks the GitHub latest Release on every Home launch (silent, background).
 * Caches the last successful result so UpdateActivity can show it offline, and records
 * whether an update is available so HomeActivity can badge the software-update icon.
 */
final class UpdateChecker {
    private static volatile UpdateActivity.Release cached;

    private UpdateChecker() { }

    static UpdateActivity.Release lastRelease() { return cached; }

    static void remember(UpdateActivity.Release r) {
        cached = r;
    }

    /** Fire-and-forget check; never blocks the UI thread. onResult may be null. */
    static void checkOnLaunch(final Context ctx, final Runnable onResult) {
        new Thread(() -> {
            boolean newer = false;
            try {
                UpdateActivity.Release r = UpdateActivity.fetchLatest();
                if (r != null) {
                    cached = r;
                    SharedPreferences sp = ctx.getSharedPreferences("andmios-update", Context.MODE_PRIVATE);
                    String localVer = "";
                    int localCode = -1;
                    try {
                        android.content.pm.PackageInfo pi =
                                ctx.getPackageManager().getPackageInfo(ctx.getPackageName(), 0);
                        localVer = pi.versionName == null ? "" : pi.versionName;
                        localCode = pi.versionCode;
                    } catch (Throwable ignored) { }
                    newer = UpdateActivity.isNewer(r.tag, localVer, localCode);
                    sp.edit().putBoolean("has_update", newer)
                            .putString("latest_tag", r.tag)
                            .putLong("checked_at", System.currentTimeMillis()).apply();
                }
            } catch (Throwable ignored) { }
            final boolean result = newer;
            if (onResult != null) {
                new android.os.Handler(android.os.Looper.getMainLooper())
                        .post(() -> onResult.run());
            }
        }, "andmios-launch-check").start();
    }

    static boolean hasUpdate(Context ctx) {
        try {
            SharedPreferences sp = ctx.getSharedPreferences("andmios-update", Context.MODE_PRIVATE);
            return sp.getBoolean("has_update", false);
        } catch (Throwable e) { return false; }
    }
}
