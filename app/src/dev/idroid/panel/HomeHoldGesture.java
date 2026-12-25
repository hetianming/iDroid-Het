// SPDX-License-Identifier: GPL-3.0-or-later
package dev.idroid.panel;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.os.Handler;
import android.os.Vibrator;
import android.util.DisplayMetrics;
import android.view.MotionEvent;
import android.view.ViewConfiguration;

/**
 * Hold the battery icon in the TOP-RIGHT corner of the guest status bar for 1.5s
 * to return to the app's Home screen. Added by this build on top of the official
 * tree.
 *
 * WHY THIS IS WIRED THROUGH MainActivity.dispatchTouchEvent():
 * The full-screen guest view (PanelView) consumes every touch it receives, so an
 * OnTouchListener attached to a parent/child View never gets ACTION_DOWN/MOVE/UP
 * for touches that land on the guest view. Activity.dispatchTouchEvent() is the
 * top-most entry point and always sees the events before they are dispatched,
 * which makes the gesture actually work. This class never consumes the event —
 * iOS still receives every touch exactly as before.
 */
final class HomeHoldGesture {
    private static final long HOLD_MS = 1500;

    private final Activity activity;
    private final int slop;
    private final Handler handler = new Handler();

    private float downX, downY;
    private boolean tracking, fired;

    private final Runnable hold;

    private HomeHoldGesture(Activity activity) {
        this.activity = activity;
        slop = ViewConfiguration.get(activity).getScaledTouchSlop();
        hold = new Runnable() {
            @Override
            public void run() {
                if (!tracking || fired) return;
                fired = true;
                tracking = false;
                if (activity.isFinishing() || activity.isDestroyed()) return;
                try {
                    Vibrator v = (Vibrator) activity.getSystemService(Context.VIBRATOR_SERVICE);
                    if (v != null) v.vibrate(60);
                } catch (Throwable ignored) { }
                Intent i = new Intent(activity, HomeActivity.class);
                // Home (singleTask) and MainActivity share one task: CLEAR_TOP clears the
                // guest window off the top and returns to Home without creating a second card.
                i.addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP);
                activity.startActivity(i);
                activity.overridePendingTransition(0, 0);
                activity.finish();
            }
        };
    }

    /** Create the gesture controller for an Activity. */
    static HomeHoldGesture create(Activity activity) {
        return new HomeHoldGesture(activity);
    }

    /**
     * Feed touch events from {@code MainActivity.dispatchTouchEvent()} (before super).
     * This method never consumes the event.
     */
    void onTouch(MotionEvent e) {
        final int action = e.getActionMasked();
        final float x = e.getRawX();
        final float y = e.getRawY();

        if (action == MotionEvent.ACTION_DOWN) {
            handler.removeCallbacks(hold);
            fired = false;
            if (inBatteryArea(x, y)) {
                tracking = true;
                downX = x;
                downY = y;
                handler.postDelayed(hold, HOLD_MS);
            } else {
                tracking = false;
            }
        } else if (action == MotionEvent.ACTION_MOVE) {
            if (tracking) {
                float dx = x - downX;
                float dy = y - downY;
                if (dx * dx + dy * dy > slop * slop) {
                    tracking = false;
                    handler.removeCallbacks(hold);
                }
            }
        } else if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
            tracking = false;
            handler.removeCallbacks(hold);
        }
    }

    /**
     * Top-right battery-icon hit area, in screen (raw) coordinates. Generous on
     * purpose so a normal press on the battery icon reliably registers.
     */
    private boolean inBatteryArea(float x, float y) {
        DisplayMetrics m = activity.getResources().getDisplayMetrics();
        int w = m.widthPixels;
        // ONLY the marked top-right status-bar strip (Wi-Fi + battery) triggers Home.
        // Any touch outside this exact strip is ignored — no other location returns Home.
        float left = w - dp(150);   // right ~150dp: the Wi-Fi + battery cluster
        float bottom = dp(58);      // status-bar strip height + small tolerance
        return x >= left && x <= w && y >= -dp(6) && y <= bottom;
    }

    private int dp(float value) {
        return Math.round(value * activity.getResources().getDisplayMetrics().density);
    }
}
