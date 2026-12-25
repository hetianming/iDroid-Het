// SPDX-License-Identifier: GPL-3.0-or-later

package dev.idroid.panel;

import android.content.Context;
import android.content.res.AssetFileDescriptor;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.media.AudioAttributes;
import android.media.MediaPlayer;
import android.media.PlaybackParams;

import java.io.InputStream;

/**
 * The panel shown while iOS is not up yet: a clean cutout of the 3D mint-green Android robot
 * holding a bitten red apple on plain black (no background glow, ring, particles or breathing).
 *
 * Plan 3 - "steady cinematic dolly-in": the character zooms smoothly from 0.30x to 1.00x over
 * 3 seconds (small to large), then holds. One eye winks each second, alternating left/right,
 * using pre-baked closed-eye sprites cross-faded onto the open-eye base so there is never a
 * skin-colour patch or leftover pupil. The smile is fixed (no breathing). The original clip's
 * sound effect plays in sync.
 *
 * Keeps the exact geometry contract of the upstream BootAnimation
 * (INTRO / WIDTH / TOP / BOTTOM / draw signature) so PanelView needs no changes.
 */
final class BootAnimation {
    static final float INTRO = 5.2f;
    private static final float SOURCE_DURATION = 8.096f;
    /** Settings toggle for the boot-animation sound effect; off by default. */
    static final String SOUND_PREFS = "andmios-boot";
    static final String SOUND_KEY = "boot_sound";
    static final float WIDTH = 232, TOP = -150, BOTTOM = 74;

    private static final float SPR_W = 720f, SPR_H = 580f;
    private static final float CENTER_Y = -66f;   // fixed centre of the dolly-in

    private static Context sApp;
    private static MediaPlayer sSound;
    private static long sSoundStartedAt;
    private static Bitmap sOpen, sWinkL, sWinkR;

    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
    private final RectF dst = new RectF();

    /** Called once from HomeActivity so we can locate our packaged assets. */
    static void bind(Context ctx) {
        if (ctx != null) sApp = ctx.getApplicationContext();
    }

    private static Context app() {
        if (sApp != null) return sApp;
        try {
            Context ctx = (Context) Class.forName("android.app.ActivityThread")
                    .getMethod("currentApplication").invoke(null);
            if (ctx != null) sApp = ctx.getApplicationContext();
        } catch (Throwable ignored) {
        }
        return sApp;
    }

    private static Bitmap sprite(String name, Bitmap cache) {
        if (cache != null) return cache;
        Context ctx = app();
        if (ctx == null) return null;
        InputStream is = null;
        try {
            is = ctx.getAssets().open(name);
            return BitmapFactory.decodeStream(is);
        } catch (Throwable ignored) {
            return null;
        } finally {
            if (is != null) try { is.close(); } catch (Throwable ignored) {}
        }
    }

    private static Bitmap open() {
        if (sOpen == null) sOpen = sprite("boot_char.webp", sOpen);
        return sOpen;
    }
    private static Bitmap winkL() {
        if (sWinkL == null) sWinkL = sprite("boot_char_winkL.webp", sWinkL);
        return sWinkL;
    }
    private static Bitmap winkR() {
        if (sWinkR == null) sWinkR = sprite("boot_char_winkR.webp", sWinkR);
        return sWinkR;
    }

    private static void playSound() {
        long now = System.currentTimeMillis();
        // One playback per boot animation: draw() calls this on every early frame.
        if (sSoundStartedAt != 0 && now - sSoundStartedAt < 1000) return;
        Context ctx = app();
        if (ctx == null) return;
        // Honour the in-settings toggle (default off): no sound unless explicitly enabled.
        if (!ctx.getSharedPreferences(SOUND_PREFS, Context.MODE_PRIVATE)
                .getBoolean(SOUND_KEY, false)) return;
        if (sSound != null) {
            try { sSound.release(); } catch (Throwable ignored) {}
            sSound = null;
        }
        AssetFileDescriptor afd = null;
        try {
            afd = ctx.getAssets().openFd("boot_sound.mp3");
            MediaPlayer mp = new MediaPlayer();
            mp.setAudioAttributes(new AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                    .setFlags(AudioAttributes.FLAG_AUDIBILITY_ENFORCED)
                    .build());
            mp.setDataSource(afd.getFileDescriptor(), afd.getStartOffset(), afd.getLength());
            mp.setVolume(1f, 1f);
            // Without prepare() start() throws IllegalStateException and the sound never plays.
            mp.prepare();
            mp.setLooping(false);
            mp.start();
            // Stretch the 8.096 s source to the 5.2 s dolly-in so audio and animation end together.
            try {
                mp.setPlaybackParams(new PlaybackParams().setSpeed(SOURCE_DURATION / INTRO));
            } catch (Throwable e) {
                android.util.Log.w("BootAnimation", "playback speed unavailable", e);
            }
            sSound = mp;
            sSoundStartedAt = now;
        } catch (Throwable e) {
            android.util.Log.w("BootAnimation", "cannot play boot sound", e);
        } finally {
            if (afd != null) try { afd.close(); } catch (Throwable ignored) {}
        }
    }

    /** Draws the picture at `t` seconds, its origin at (cx, cy), `unit` pixels to a unit. */
    void draw(Canvas c, float cx, float cy, float unit, float t) {
        // Never let a drawing error escape into PanelView's Choreographer callback: an
        // uncaught exception there kills the host process and takes the guest ikernel
        // child down with it mid-boot.
        int saved = c.getSaveCount();
        try {
            if (t < 0.35f) playSound();
            if (t >= INTRO && sSound != null) {
                try {
                    if (!sSound.isPlaying()) {
                        sSound.release();
                        sSound = null;
                    }
                } catch (Throwable ignored) {}
            }
            c.save();
            c.translate(cx, cy);
            c.scale(unit, unit);

            final float fade = smooth(seg(t, 0, 0.45f));
            // Plan 3: steady dolly-in, 0.30x -> 1.00x over 3.0s, then hold. No breathing.
            final float zoom = .30f + .70f * smooth(seg(t, 0, 3.0f));
            final float h = WIDTH * 2.1f * zoom;
            final float w = h * (SPR_W / SPR_H);
            dst.set(-w / 2f, CENTER_Y - h / 2f, w / 2f, CENTER_Y + h / 2f);

            Bitmap open = open();
            if (open != null) {
                paint.setAlpha((int) (255 * fade));
                c.drawBitmap(open, null, dst, paint);
            }

            // One eye winks each second, alternating left (even sec) / right (odd sec).
            int sec = (int) Math.floor(t);
            float ph = t - sec;
            final float start = .66f, dur = .22f;
            if (ph > start && ph < start + dur) {
                float b = (float) Math.sin((ph - start) / dur * Math.PI);
                Bitmap closed = (sec % 2 == 0) ? winkL() : winkR();
                if (closed != null && b > .01f) {
                    paint.setAlpha((int) (255 * fade * b));
                    c.drawBitmap(closed, null, dst, paint);
                }
            }
            paint.setAlpha(255);
        } catch (Throwable ignored) {
            // Keep the frame harmless: the boot must never be aborted by a paint call.
        } finally {
            c.restoreToCount(saved);
        }
    }

    private static float seg(float t, float from, float to) {
        return Math.max(0, Math.min(1, (t - from) / (to - from)));
    }
    private static float smooth(float u) { return u * u * (3 - 2 * u); }
}
