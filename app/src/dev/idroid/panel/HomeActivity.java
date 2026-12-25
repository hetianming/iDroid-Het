// SPDX-License-Identifier: GPL-3.0-or-later

package dev.idroid.panel;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.Dialog;
import android.content.Context;
import android.content.Intent;
import android.content.res.Configuration;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ColorFilter;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RadialGradient;
import android.graphics.Rect;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.graphics.drawable.BitmapDrawable;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.InsetDrawable;
import android.graphics.drawable.StateListDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.text.InputType;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.Window;
import android.view.WindowManager;
import android.view.animation.AlphaAnimation;
import android.view.animation.AnimationSet;
import android.view.animation.DecelerateInterpolator;
import android.view.animation.TranslateAnimation;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.io.BufferedInputStream;
import java.io.BufferedReader;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.Locale;
import java.util.concurrent.TimeUnit;

/**
 * The refined home screen shown on launch (desktop-app-grid layout). Original design:
 * a soft layered aurora backdrop, a real Apple vector mark on a dark disc with a blue glow
 * ring, a slim status pill carrying the firmware version, four desktop-style gradient app
 * icons with centred labels floating directly on the backdrop (no enclosing cards), and a
 * primary action docked fixed at the bottom. Only common vector icon assets are reused.
 */
public final class HomeActivity extends Activity {
    private static final int PICK_IPA = 1001;
    private static final int PICK_FIRMWARE = 1002;
    private static final String NAVBAR_PKG = "com.idroid.nonavbar";
    private static final String NAVBAR_ASSET = "nonavbar_hook.apk";

    private int BG, GLOW1, GLOW2, GLOW3, GLOW4, CARD, CARD_STROKE;
    private int LABEL, SECONDARY, TERTIARY, SEPARATOR;
    private int BLUE, GREEN, ORANGE, RED, SKY, PURPLE, INDIGO, PRESSED, ICON_GRAY, ON_COLOR, STATUS_BG;
    private boolean night;

    // status pill
    private TextView statusText;
    private View statusDot;
    // docked primary action
    private TextView startButton;
    // launch effect overlay (Genshin-style: deep space + bloom logo + light sweep + particles)
    private FrameLayout launchFx;
    private View fxHalo, fxWave, fxFlash;
    private ImageView fxLogo;
    private TextView fxTitle, fxSub;
    private View[] fxParticles;
    private boolean launching = false;
    private volatile boolean fxCanceled = false;

    private volatile boolean downloadCanceled;

    private void palette() {
        BG = getColor(R.color.home_bg);
        GLOW1 = getColor(R.color.home_glow_1);
        GLOW2 = getColor(R.color.home_glow_2);
        GLOW3 = getColor(R.color.home_glow_3);
        GLOW4 = getColor(R.color.home_glow_4);
        CARD = getColor(R.color.home_card);
        CARD_STROKE = getColor(R.color.home_card_stroke);
        LABEL = getColor(R.color.home_label);
        SECONDARY = getColor(R.color.home_secondary);
        TERTIARY = getColor(R.color.home_tertiary);
        SEPARATOR = getColor(R.color.home_separator);
        BLUE = getColor(R.color.home_blue);
        GREEN = getColor(R.color.home_green);
        ORANGE = getColor(R.color.home_orange);
        RED = getColor(R.color.home_red);
        SKY = getColor(R.color.home_sky);
        PURPLE = getColor(R.color.home_purple);
        INDIGO = getColor(R.color.home_indigo);
        PRESSED = getColor(R.color.home_pressed);
        ICON_GRAY = getColor(R.color.home_icon_gray);
        ON_COLOR = getColor(R.color.home_on_color);
        STATUS_BG = getColor(R.color.home_status_bg);
        night = (getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK)
                == Configuration.UI_MODE_NIGHT_YES;
    }

    @Override
    protected void attachBaseContext(Context base) {
        super.attachBaseContext(AppLanguage.wrap(base));
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        palette();
        BootAnimation.bind(this);

        // Added by this build: default to Auto display size + Immersive on. Applied once so
        // an existing installation also picks up the new defaults, while the user can still
        // change either setting freely afterwards.
        android.content.SharedPreferences pd = getSharedPreferences("phone-display", MODE_PRIVATE);
        if (!pd.getBoolean("het_defaults_v1", false)) {
            pd.edit().putBoolean("het_defaults_v1", true)
                    .putInt("points", -1)      // PhoneDisplay.AUTO
                    .putBoolean("immersive", true).apply();
        }
        // Opening the app always lands on Home first. Home lives in its own task, so
        // bringing it forward never disturbs MainActivity / the guest boot in progress.
        // Do NOT finish a lingering MainActivity here: doing so during iOS startup would
        // tear down its panel link and drop the guest before the desktop appears.

        if (Build.VERSION.SDK_INT >= 23) {
            int flags = View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN | View.SYSTEM_UI_FLAG_LAYOUT_STABLE;
            if (!night) flags |= View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR;
            getWindow().getDecorView().setSystemUiVisibility(flags);
            getWindow().setStatusBarColor(Color.TRANSPARENT);
            getWindow().setNavigationBarColor(BG);
            // Never let content (the logo) draw into the front-camera cutout area.
            if (Build.VERSION.SDK_INT >= 28) {
                getWindow().getAttributes().layoutInDisplayCutoutMode =
                        android.view.WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_NEVER;
            }
        }

        // Root: aurora behind, weighted content in the middle, fixed dock at the bottom.
        // Content uses layout weights (no ScrollView) so everything fits one screen.
        FrameLayout frame = new FrameLayout(this);
        frame.setBackgroundColor(BG);
        frame.addView(new AuroraView(this), new FrameLayout.LayoutParams(-1, -1));

        final LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        final int side = dp(21);
        root.setPadding(side, dp(30), side, dp(6));
        // Push content below the real status bar / camera cutout so the logo never
        // overlaps the front camera. Fall back to a safe inset if insets arrive late.
        root.setOnApplyWindowInsetsListener((v, insets) -> {
            int top;
            if (Build.VERSION.SDK_INT >= 30) {
                top = insets.getInsets(android.view.WindowInsets.Type.statusBars()).top;
                if (insets.getDisplayCutout() != null) {
                    top = Math.max(top, insets.getDisplayCutout().getSafeInsetTop());
                }
            } else {
                top = insets.getSystemWindowInsetTop();
                if (Build.VERSION.SDK_INT >= 28 && insets.getDisplayCutout() != null) {
                    top = Math.max(top, insets.getDisplayCutout().getSafeInsetTop());
                }
            }
            root.setPadding(side, top + dp(10), side, dp(6));
            return insets;
        });
        FrameLayout.LayoutParams rootLp = new FrameLayout.LayoutParams(-1, -1);
        rootLp.bottomMargin = dp(78);
        frame.addView(root, rootLp);

        buildHeader(root);
        spacer(root, dp(8));
        buildStatusPill(root);
        spacer(root, dp(11));
        buildGrid(root);

        setContentView(frame);

        // Fixed bottom dock with the single primary action.
        LinearLayout dock = buildDock();
        FrameLayout.LayoutParams dockLp = new FrameLayout.LayoutParams(-1, -2);
        dockLp.gravity = Gravity.BOTTOM;
        frame.addView(dock, dockLp);

        // Full-screen launch effect, added last so it covers everything; hidden until tapped.
        buildLaunchFx(frame);

        animateIn(root);
        refresh();

        // Auto-check GitHub latest Release on every launch; badge the update icon if newer.
        UpdateChecker.checkOnLaunch(this, () -> {
            if (updateBadge != null)
                updateBadge.setVisibility(UpdateChecker.hasUpdate(this) ? View.VISIBLE : View.GONE);
        });
    }
    private View updateBadge;

    /**
     * Brand header: the real Apple vector mark in white on a dark circular disc with a soft
     * blue glow ring, then a large "iDroid" title and a tagline. Centred, no frame around logo.
     */
    private void buildHeader(LinearLayout root) {
        LinearLayout header = new LinearLayout(this);
        header.setOrientation(LinearLayout.VERTICAL);
        header.setGravity(Gravity.CENTER_HORIZONTAL);
        header.setLayoutParams(new LinearLayout.LayoutParams(-1, -2));

        // Bare Apple mark at 50dp — no disc, no glow, no rim.
        FrameLayout badge = new FrameLayout(this);
        badge.setLayoutParams(new LinearLayout.LayoutParams(dp(50), dp(50)));

        ImageView logo = new ImageView(this);
        logo.setImageResource(R.drawable.ic_apple_logo);
        logo.setColorFilter(LABEL); // semantic: dark on light, light on dark
        logo.setLayoutParams(new FrameLayout.LayoutParams(dp(50), dp(50), Gravity.CENTER));
        badge.addView(logo);

        // A little breathing room so the mark sits lower, clear of the status bar.
        spacer(header, dp(6));
        header.addView(badge);

        spacer(header, dp(8));
        TextView title = new TextView(this);
        title.setText("AndmiOS");
        title.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 34);
        title.setTypeface(Typeface.create(Typeface.DEFAULT, Typeface.BOLD));
        title.setTextColor(LABEL);
        title.setLetterSpacing(0.02f);
        title.setGravity(Gravity.CENTER);
        header.addView(title);

        TextView sub = new TextView(this);
        sub.setText(R.string.home_welcome);
        sub.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 13);
        sub.setTextColor(SECONDARY);
        sub.setGravity(Gravity.CENTER);
        header.addView(sub);

        root.addView(header);
    }

    /** Slim status pill carrying the firmware / iOS version and live state. R8, no big card. */
    private void buildStatusPill(LinearLayout root) {
        LinearLayout pill = new LinearLayout(this);
        pill.setOrientation(LinearLayout.HORIZONTAL);
        pill.setGravity(Gravity.CENTER_VERTICAL);
        pill.setBackground(roundRect(STATUS_BG, dp(8), dp(1), CARD_STROKE));
        pill.setPadding(dp(14), dp(10), dp(14), dp(10));
        // Stretch the status pill across the full width. Gravity.CENTER_HORIZONTAL
        // does NOT centre children of a horizontal LinearLayout — they just stack
        // from the start. Two equal-weight spacers keep dot+text truly centred.
        pill.setLayoutParams(new LinearLayout.LayoutParams(-1, -2));
        if (Build.VERSION.SDK_INT >= 21) pill.setElevation(dp(3));

        View leftSpacer = new View(this);
        leftSpacer.setLayoutParams(new LinearLayout.LayoutParams(0, 1, 1f));
        pill.addView(leftSpacer);

        statusDot = new View(this);
        statusDot.setBackground(glowCircle(dp(9), GREEN, GREEN));
        statusDot.setLayoutParams(new LinearLayout.LayoutParams(dp(9), dp(9)));
        pill.addView(statusDot);

        statusText = new TextView(this);
        statusText.setText(R.string.home_hero_no_firmware);
        statusText.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 11.5f);
        statusText.setTypeface(Typeface.DEFAULT_BOLD);
        statusText.setTextColor(SECONDARY);
        statusText.setPadding(dp(9), 0, 0, 0);
        pill.addView(statusText);

        View rightSpacer = new View(this);
        rightSpacer.setLayoutParams(new LinearLayout.LayoutParams(0, 1, 1f));
        pill.addView(rightSpacer);

        root.addView(pill);
    }

    /**
     * App icons in two left-aligned rows, all using the same squircle + inset glyph style.
     *
     * IMPORTANT — every icon has its OWN bright, vivid background colour. Never put
     * multiple icons on a shared / neutral silver body, and never reuse a squircle
     * gradient that another icon already uses. Current palette (one distinct hue each):
     *   gesture = orange FFB340/FF6F00, install = violet AF6BFF/6A35D6,
     *   link = vivid cyan 22D3EE/0891B2, settings = bright slate-blue 94A3C4/5A6D99,
     *   store = iOS blue 3AA8FF/0062D8, files = white FFFFFF/F1F3F6 (keeps its own
     *   bright layered-blue folder via keepColors=true), update = vivid green 4ADE80/16A34A.
     * Glow strength is softened for all icons except Files, which keeps its exact look.
     */
    private void buildGrid(LinearLayout root) {
        // Row 1 — gesture guide, install IPA, install from link, settings.
        LinearLayout row = iconRow();
        View g1 = appIcon(R.drawable.ic_gesture_help, 0xFFFFB340, 0xFFFF6F00,
                R.string.home_row_gesture, 0.28f, v -> showGestureHelp());
        // Install IPA: violet instead of a second blue, so no two icons share a hue.
        View g2 = appIcon(R.drawable.ic_package, 0xFFAF6BFF, 0xFF6A35D6,
                R.string.home_row_install, 0.28f, v -> pickIpa());
        // Link: vivid cyan squircle + clean white embossed chain glyph.
        View g3 = appIcon(R.drawable.ic_row_link, 0xFF22D3EE, 0xFF0891B2,
                R.string.home_row_link, true, 0.28f, v -> installFromUrl());
        // Settings: bright slate-blue squircle + white 3D iOS gear (with recessed hole).
        View g4 = appIcon(R.drawable.ic_row_settings, 0xFF94A3C4, 0xFF5A6D99,
                R.string.home_row_settings, true, 0.28f, v -> {
                    startActivity(new Intent(this, SettingsActivity.class));
                    overridePendingTransition(0, 0);
                });
        weightRow(row, g1, g2, g3, g4);
        root.addView(row);

        spacer(root, dp(12));

        // Row 2 — App Store + File Manager, aligned to the left (columns 1 and 2).
        // Same squircle + inset glyph style: white glyph on an iOS-blue squircle background.
        LinearLayout row2 = iconRow();
        View s1 = appIcon(R.drawable.ic_store_glyph, 0xFF3AA8FF, 0xFF0062D8,
                R.string.home_store_entry, 0.28f, v -> {
                    startActivity(new Intent(this, StoreActivity.class));
                    overridePendingTransition(0, 0);
                });
        // Files: real iOS-style bright blue folder on a clean white squircle.
        // Uses the original appIcon overload with default glow — completely unchanged.
        View s2 = appIcon(R.drawable.ic_files_glyph, 0xFFFFFFFF, 0xFFF1F3F6,
                R.string.home_filemanager_entry, true, v -> {
                    startActivity(new Intent(this, FileManagerActivity.class));
                    overridePendingTransition(0, 0);
                });
        // Software Update: vivid green squircle + white update ring, red badge on new release.
        View s3 = appIcon(R.drawable.ic_app_update, 0xFF4ADE80, 0xFF16A34A,
                R.string.home_update_entry, true, 0.28f, v -> {
                    startActivity(new Intent(this, UpdateActivity.class));
                    overridePendingTransition(0, 0);
                });
        View badge = new View(this);
        badge.setBackground(roundRect(0xFFFF3B30, dp(5), 0, 0));
        FrameLayout stage3 = (FrameLayout) ((LinearLayout) s3).getChildAt(0);
        FrameLayout.LayoutParams bp = new FrameLayout.LayoutParams(dp(10), dp(10));
        bp.gravity = Gravity.TOP | Gravity.RIGHT;
        bp.rightMargin = dp(10);
        bp.topMargin = dp(10);
        stage3.addView(badge, bp);
        updateBadge = badge;
        badge.setVisibility(UpdateChecker.hasUpdate(this) ? View.VISIBLE : View.GONE);

        // Harmony Space: built-in OpenHarmony 7.0 engine with a ~520MB on-demand image.
        // Harmony blue (indigo-leaning) squircle, distinct from the App Store sky blue.
        View s4 = appIcon(R.drawable.ic_harmony_logo, 0xFF5E9CFF, 0xFF2D5BE8,
                R.string.home_harmony_entry, true, 0.28f, v -> {
                    Intent hi = new Intent(this, HarmonyActivity.class);
                    File rf = new File("/sdcard/AndmiOS/" + PublicApkFile.HARMONY_NAME);
                    if (!rf.isFile() || rf.length() < 500 * 1024 * 1024L)
                        rf = new File("/sdcard/Download/AndmiOS/" + PublicApkFile.HARMONY_NAME);
                    if (rf.isFile() && rf.length() >= 500 * 1024 * 1024L)
                        hi.putExtra("auto_boot", true);
                    startActivity(hi);
                    overridePendingTransition(0, 0);
                });
        weightRow(row2, s1, s2, s3, s4);
        root.addView(row2);
    }

    /** A horizontal, top-aligned row that fills the width. */
    private LinearLayout iconRow() {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.TOP);
        row.setLayoutParams(new LinearLayout.LayoutParams(-1, -2));
        return row;
    }

    /** Give every child an equal weight so the row is evenly distributed. */
    private void weightRow(LinearLayout row, View... views) {
        for (View v : views)
            row.addView(v, new LinearLayout.LayoutParams(0, -2, 1f));
    }

    /** A single desktop app icon: gradient square + real vector glyph + centred label, no card. */
    private View appIcon(int iconRes, int gradTop, int gradBottom, int labelRes,
                         float glow, View.OnClickListener click) {
        return appIcon(iconRes, gradTop, gradBottom, labelRes, false, glow, click);
    }

    /** Same as above; keepColors = true keeps the glyph's own colours (real iOS gear). */
    private View appIcon(int iconRes, int gradTop, int gradBottom, int labelRes,
                         boolean keepColors, View.OnClickListener click) {
        // Original signature — default glow 0.50f (used by Files, kept unchanged).
        return appIcon(iconRes, gradTop, gradBottom, labelRes, keepColors, 0.50f, click);
    }

    private View appIcon(int iconRes, int gradTop, int gradBottom, int labelRes,
                         boolean keepColors, float glow, View.OnClickListener click) {
        LinearLayout item = new LinearLayout(this);
        item.setOrientation(LinearLayout.VERTICAL);
        item.setGravity(Gravity.CENTER_HORIZONTAL);
        item.setClickable(true);
        item.setOnClickListener(click);

        // Stage holds a crystal glow tinted by this icon's own colour, so every icon
        // casts its own soft light instead of a flat black elevation shadow.
        FrameLayout stage = new FrameLayout(this);
        stage.setLayoutParams(new LinearLayout.LayoutParams(dp(74), dp(74)));
        stage.setBackground(new CrystalGlowDrawable(gradTop, glow));

        FrameLayout iconBox = new FrameLayout(this);
        iconBox.setBackground(new SquircleIconDrawable(gradTop, gradBottom));
        iconBox.setLayoutParams(new FrameLayout.LayoutParams(dp(56), dp(56), Gravity.CENTER));
        if (Build.VERSION.SDK_INT >= 21) iconBox.setElevation(dp(2));

        ImageView iv = new ImageView(this);
        iv.setImageResource(iconRes);
        if (!keepColors) iv.setColorFilter(Color.WHITE);
        iv.setPadding(dp(13), dp(13), dp(13), dp(13));
        iv.setLayoutParams(new FrameLayout.LayoutParams(-1, -1));
        iconBox.addView(iv);
        stage.addView(iconBox);
        item.addView(stage);

        TextView label = new TextView(this);
        label.setText(labelRes);
        label.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 11.5f);
        label.setTypeface(Typeface.DEFAULT_BOLD);
        label.setTextColor(LABEL);
        label.setGravity(Gravity.CENTER);
        label.setPadding(0, dp(4), 0, 0);
        item.addView(label);

        return item;
    }

    /**
     * Full-bleed real app icon for self-contained artwork (App Store / Files). The
     * drawable already draws its own iOS squircle body, so we show it edge-to-edge:
     * no white tint, no inner gradient square, no icon padding. Only a soft colour
     * glow behind it to match the other icons' lighting.
     */
    private View fullAppIcon(int iconRes, int glowColor, int labelRes,
                             View.OnClickListener click) {
        LinearLayout item = new LinearLayout(this);
        item.setOrientation(LinearLayout.VERTICAL);
        item.setGravity(Gravity.CENTER_HORIZONTAL);
        item.setClickable(true);
        item.setOnClickListener(click);

        FrameLayout stage = new FrameLayout(this);
        stage.setLayoutParams(new LinearLayout.LayoutParams(dp(74), dp(74)));
        stage.setBackground(new CrystalGlowDrawable(glowColor));

        ImageView iv = new ImageView(this);
        iv.setImageResource(iconRes);
        iv.setScaleType(ImageView.ScaleType.FIT_CENTER);
        iv.setLayoutParams(new FrameLayout.LayoutParams(dp(60), dp(60), Gravity.CENTER));
        if (Build.VERSION.SDK_INT >= 21) iv.setElevation(dp(2));
        stage.addView(iv);
        item.addView(stage);

        TextView label = new TextView(this);
        label.setText(labelRes);
        label.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 11.5f);
        label.setTypeface(Typeface.DEFAULT_BOLD);
        label.setTextColor(LABEL);
        label.setGravity(Gravity.CENTER);
        label.setPadding(0, dp(4), 0, 0);
        item.addView(label);

        return item;
    }

    /** Bottom dock: the single fixed primary action (install / launch / enter). */
    private LinearLayout buildDock() {
        LinearLayout dock = new LinearLayout(this);
        dock.setOrientation(LinearLayout.VERTICAL);
        GradientDrawable bg = new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                new int[]{Color.TRANSPARENT, withAlpha(BG, 0.96f)});
        dock.setBackground(bg);
        dock.setPadding(dp(21), dp(12), dp(21), dp(18));

        View hair = new View(this);
        hair.setBackgroundColor(withAlpha(CARD_STROKE, 0.7f));
        hair.setLayoutParams(new LinearLayout.LayoutParams(-1, 1));
        dock.addView(hair);

        // App Store / File Manager are now real icon entries in the home grid above;
        // the dock keeps only the single primary action (install firmware / enter iOS).

        startButton = new TextView(this);
        startButton.setText(R.string.home_button_install);
        startButton.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 15.5f);
        startButton.setTypeface(Typeface.create(Typeface.DEFAULT, Typeface.BOLD));
        startButton.setTextColor(ON_COLOR);
        startButton.setGravity(Gravity.CENTER);
        startButton.setClickable(true);
        startButton.setBackground(gradientButton(BLUE, INDIGO, dp(8)));
        startButton.setLayoutParams(new LinearLayout.LayoutParams(-1, dp(50)));
        startButton.setOnClickListener(v -> {
            if (launching) return;
            if (startButtonMode == 0) {
                // Firmware install goes straight to the setup guide; no launch effect.
                installFirmware();
            } else {
                // Entering iOS: play the bloom effect first, then transition at the flash peak.
                playLaunchEffect(this::enterIos);
            }
        });
        LinearLayout.LayoutParams blp = (LinearLayout.LayoutParams) startButton.getLayoutParams();
        blp.topMargin = dp(12);
        startButton.setLayoutParams(blp);
        dock.addView(startButton);
        return dock;
    }

    // 0 = install firmware, 1 = launch/enter iOS
    private int startButtonMode = 0;

    /**
     * Enter the official firmware setup guide (SetupActivity). This is the very first
     * step of setup, so it must never be gated by Setup.needed(): that method returns
     * true precisely while there is no firmware, which dead-locked the install button.
     * The guide offers the local IPSW picker (content Uri + read permission) and the
     * download path, and runs the install through DownloadService — same as upstream.
     */
    private void installFirmware() {
        startActivity(new Intent(this, SetupActivity.class));
        overridePendingTransition(0, 0);
    }

    // ---------- drawing helpers ----------

    private static int dp(Context c, float v) {
        return Math.round(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v,
                c.getResources().getDisplayMetrics()));
    }
    private int dp(float v) { return dp(this, v); }

    private void spacer(LinearLayout parent, int h) {
        View s = new View(this);
        s.setLayoutParams(new LinearLayout.LayoutParams(-1, h));
        parent.addView(s);
    }

    private GradientDrawable roundRect(int fill, float radiusDp, float strokeDp, int strokeColor) {
        GradientDrawable g = new GradientDrawable();
        g.setShape(GradientDrawable.RECTANGLE);
        g.setColor(fill);
        g.setCornerRadius(dp(radiusDp));
        if (strokeDp > 0) g.setStroke(dp(strokeDp), strokeColor);
        return g;
    }

    private Drawable gradientButton(int from, int to, float radiusDp) {
        GradientDrawable g = new GradientDrawable(GradientDrawable.Orientation.TL_BR,
                new int[]{lighten(from, 0.10f), to});
        g.setShape(GradientDrawable.RECTANGLE);
        g.setCornerRadius(dp(radiusDp));
        g.setStroke(dp(1), withAlpha(ON_COLOR, 0.16f));
        return g;
    }

    private Drawable glowCircle(float sizeDp, int center, int edge) {
        int s = dp(sizeDp);
        Bitmap bmp = Bitmap.createBitmap(s, s, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(bmp);
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setShader(new RadialGradient(s / 2f, s / 2f, s / 2f, center, withAlpha(edge, 0f),
                Shader.TileMode.CLAMP));
        c.drawCircle(s / 2f, s / 2f, s / 2f, p);
        return new BitmapDrawable(getResources(), bmp);
    }

    private static int withAlpha(int color, float alpha) {
        return Color.argb(Math.round(Color.alpha(color) * alpha),
                Color.red(color), Color.green(color), Color.blue(color));
    }

    private static int lighten(int color, float amount) {
        int r = Color.red(color), g = Color.green(color), b = Color.blue(color);
        r = Math.round(r + (255 - r) * amount);
        g = Math.round(g + (255 - g) * amount);
        b = Math.round(b + (255 - b) * amount);
        return Color.rgb(r, g, b);
    }

    private void animateIn(LinearLayout root) {
        // Hide children IMMEDIATELY (synchronously, before the first frame is drawn).
        // With AnimationSet + startOffset, a delayed child stays at its final visible
        // state during the offset, then snaps back to alpha=0 when its animation starts
        // — that is the "second flash". Setting alpha=0 up front makes both the first
        // frame and the whole delay window transparent, so there is only one fade-in.
        for (int i = 0; i < root.getChildCount(); i++) {
            View v = root.getChildAt(i);
            v.setAlpha(0f);
            v.setTranslationY(dp(10));
        }
        root.post(() -> {
            if (isFinishing() || isDestroyed()) return;
            int delay = 0;
            for (int i = 0; i < root.getChildCount(); i++) {
                View v = root.getChildAt(i);
                v.animate()
                        .alpha(1f)
                        .translationY(0f)
                        .setDuration(300)
                        .setStartDelay(delay)
                        .setInterpolator(new DecelerateInterpolator(1.2f))
                        .start();
                delay += 34;
            }
        });
    }

    private String versionName() {
        try {
            return getPackageManager().getPackageInfo(getPackageName(), 0).versionName;
        } catch (Exception e) {
            return "";
        }
    }

    /**
     * iOS 27 style app-icon background: a continuous-curvature squircle (superellipse, n≈4.6)
     * filled with a vertical gradient, then layered with a soft top light, a subtle inner glass
     * rim and a faint specular sweep — the Liquid-Glass look, drawn entirely with a Path/Canvas
     * because Android's stock drawable only supports circular corners.
     */
    private final class SquircleIconDrawable extends Drawable {
        private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint gloss = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint rim = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final int top, bottom;

        SquircleIconDrawable(int top, int bottom) {
            this.top = top;
            this.bottom = bottom;
            rim.setStyle(Paint.Style.STROKE);
            rim.setStrokeWidth(dp(1));
            rim.setColor(withAlpha(Color.WHITE, 0.38f));
        }

        @Override
        public void draw(Canvas canvas) {
            Rect b = getBounds();
            int w = b.width(), h = b.height();
            if (w <= 0 || h <= 0) return;

            Path p = squirclePath(b.left, b.top, w, h);
            // Base vertical gradient.
            fill.setShader(new LinearGradient(b.left, b.top, b.left, b.top + h,
                    lighten(top, 0.06f), bottom, Shader.TileMode.CLAMP));
            canvas.drawPath(p, fill);

            // Clip everything else to the squircle silhouette.
            canvas.save();
            canvas.clipPath(p);
            // Soft top light (translucent white fading downward).
            gloss.setShader(new LinearGradient(b.left, b.top, b.left, b.top + h * 0.62f,
                    withAlpha(Color.WHITE, 0.34f), Color.TRANSPARENT, Shader.TileMode.CLAMP));
            canvas.drawRect(b, gloss);
            // Faint diagonal specular sweep for a glassy sheen.
            Paint sweep = new Paint(Paint.ANTI_ALIAS_FLAG);
            sweep.setShader(new LinearGradient(b.left, b.top, b.left + w, b.top + h,
                    Color.TRANSPARENT, withAlpha(Color.WHITE, 0.10f), Shader.TileMode.CLAMP));
            canvas.drawRect(b, sweep);
            canvas.restore();

            // Inner glass rim just inside the edge.
            canvas.drawPath(squirclePath(b.left + dp(1), b.top + dp(1),
                    w - dp(2), h - dp(2)), rim);
        }

        /** Continuous-curvature superellipse path: |x/a|^n + |y/b|^n = 1, n ≈ 4.6. */
        private Path squirclePath(float left, float topPx, float w, float h) {
            Path path = new Path();
            final double n = 4.6;
            final double e = 2.0 / n;
            final float cx = left + w / 2f, cy = topPx + h / 2f;
            final float a = w / 2f, b = h / 2f;
            final int steps = 96;
            for (int i = 0; i <= steps; i++) {
                double t = 2.0 * Math.PI * i / steps;
                double c = Math.cos(t), s = Math.sin(t);
                float x = cx + a * (float) (Math.signum(c) * Math.pow(Math.abs(c), e));
                float y = cy + b * (float) (Math.signum(s) * Math.pow(Math.abs(s), e));
                if (i == 0) path.moveTo(x, y); else path.lineTo(x, y);
            }
            path.close();
            return path;
        }

        @Override public void setAlpha(int alpha) { fill.setAlpha(alpha); gloss.setAlpha(alpha); rim.setAlpha(alpha); }
        @Override public void setColorFilter(ColorFilter cf) { fill.setColorFilter(cf); }
        @Override public int getOpacity() { return android.graphics.PixelFormat.TRANSLUCENT; }
    }

    /** A soft, colour-matched halo behind an icon — its own "crystal" light/shadow. */
    private final class CrystalGlowDrawable extends Drawable {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final int color;
        private final float strength;
        CrystalGlowDrawable(int color) { this(color, 0.50f); }
        CrystalGlowDrawable(int color, float strength) { this.color = color; this.strength = strength; }
        @Override
        public void draw(Canvas canvas) {
            Rect b = getBounds();
            int cx = b.centerX(), cy = b.centerY() + dp(3);
            float r = Math.min(b.width(), b.height()) / 2f;
            paint.setShader(new RadialGradient(cx, cy, r * 0.32f,
                    withAlpha(color, strength), withAlpha(color, 0f), Shader.TileMode.CLAMP));
            canvas.drawCircle(cx, cy, r, paint);
            paint.setShader(null);
        }
        @Override public void setAlpha(int a) { paint.setAlpha(a); }
        @Override public void setColorFilter(ColorFilter cf) { paint.setColorFilter(cf); }
        @Override public int getOpacity() { return android.graphics.PixelFormat.TRANSLUCENT; }
    }

    private final class AuroraView extends View {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        // Gradients are built once per size change, never inside onDraw — allocating four
        // large RadialGradients every frame is the main source of jank during the entrance
        // animation. onDraw now only issues four cached drawCircle calls.
        private Shader s1, s2, s3, s4;
        private int c1x, c1y, r1, c2x, c2y, r2, c3x, c3y, r3, c4x, c4y, r4;
        AuroraView(Context c) { super(c); }

        @Override
        protected void onSizeChanged(int w, int h, int oldw, int oldh) {
            super.onSizeChanged(w, h, oldw, oldh);
            c1x = (int) (w * 0.10f); c1y = (int) -(h * 0.05f); r1 = (int) (w * 0.85f);
            c2x = (int) (w * 0.92f); c2y = (int) (h * 0.10f); r2 = (int) (w * 0.75f);
            c3x = (int) (w * 0.20f); c3y = (int) (h * 0.62f); r3 = (int) (w * 0.80f);
            c4x = (int) (w * 0.95f); c4y = (int) (h * 0.72f); r4 = (int) (w * 0.70f);
            s1 = new RadialGradient(c1x, c1y, r1, GLOW1, withAlpha(GLOW1, 0f), Shader.TileMode.CLAMP);
            s2 = new RadialGradient(c2x, c2y, r2, GLOW4, withAlpha(GLOW4, 0f), Shader.TileMode.CLAMP);
            s3 = new RadialGradient(c3x, c3y, r3, GLOW2, withAlpha(GLOW2, 0f), Shader.TileMode.CLAMP);
            s4 = new RadialGradient(c4x, c4y, r4, GLOW3, withAlpha(GLOW3, 0f), Shader.TileMode.CLAMP);
        }

        @Override
        protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            canvas.drawColor(BG);
            bloom(canvas, c1x, c1y, r1, s1);
            bloom(canvas, c2x, c2y, r2, s2);
            bloom(canvas, c3x, c3y, r3, s3);
            bloom(canvas, c4x, c4y, r4, s4);
        }
        private void bloom(Canvas canvas, int cx, int cy, int r, Shader shader) {
            paint.setShader(shader);
            canvas.drawCircle(cx, cy, r, paint);
            paint.setShader(null);
        }
    }

    // ---------- behaviour ----------

    @Override
    protected void onResume() {
        super.onResume();
        // Safety: make sure the launch effect is never left covering the home screen
        // when we come back from iOS (e.g. a very fast back gesture).
        if (launchFx != null && launchFx.getVisibility() != View.GONE) {
            fxCanceled = true;
            resetFx();
        }
        if (!isFinishing() && AppLanguage.needsRefresh(this)) {
            recreate();
            return;
        }
        refresh();
    }

    /** Refresh the status pill (colour + firmware text) and the docked primary action. */
    private void refresh() {
        if (statusText == null || startButton == null) return;
        final boolean fw = Kernel.hasFirmware(this);
        final boolean setup = Setup.needed(this);
        final Device dev = Device.current(this);
        final boolean running = Kernel.started();

        // Status dot colour follows live state: red dot when firmware is missing, green otherwise.
        if (running || fw) {
            statusDot.setBackground(glowCircle(dp(9), GREEN, GREEN));
        } else {
            statusDot.setBackground(glowCircle(dp(9), RED, RED));
        }

        // Pill text: firmware version plus state; or the "not installed" hint (sky blue).
        if (!fw) {
            statusText.setText(R.string.home_hero_no_firmware);
            statusText.setTextColor(SKY);
        } else {
            String v = dev.version == null ? "" : dev.version;
            String sys = dev.system == null ? "iOS" : dev.system;
            String ver = sys + (v.isEmpty() ? "" : " " + v);
            String state;
            if (running) state = getString(R.string.home_status_running);
            else if (setup) state = getString(R.string.home_status_setup);
            else state = getString(R.string.home_installed);
            statusText.setText(ver + " · " + state);
            statusText.setTextColor(SECONDARY);
        }

        if (!fw) {
            startButtonMode = 0;
            startButton.setText(R.string.home_button_install);
        } else if (running) {
            startButtonMode = 1;
            startButton.setText(R.string.home_button_enter);
        } else {
            startButtonMode = 1;
            startButton.setText(R.string.home_button_launch);
        }
    }

    private void enterIos() {
        if (Setup.needed(this)) {
            startActivity(new Intent(this, SetupActivity.class));
            overridePendingTransition(0, 0);
            return;
        }
        // Home and MainActivity share the same task, so the recent-apps list shows a
        // single card. The guest window is opened on top of Home without any NEW_TASK.
        startActivity(new Intent(this, MainActivity.class));
        overridePendingTransition(0, 0);
    }

    // ---------- launch effect (Logo bloom + light waves + white flash) ----------

    /** Build the full-screen launch overlay. It stays invisible until playLaunchEffect(). */
    private void buildLaunchFx(FrameLayout frame) {
        launchFx = new FrameLayout(this);
        // Deep-space radial backdrop, like an epic game boot screen.
        GradientDrawable space = new GradientDrawable(
                GradientDrawable.Orientation.TL_BR,
                new int[]{Color.rgb(11, 14, 28), Color.rgb(4, 5, 12), Color.rgb(2, 3, 8)});
        launchFx.setBackground(space);
        launchFx.setVisibility(View.GONE);
        launchFx.setClickable(true); // swallow touches while the effect plays

        // Soft blue halo behind the mark.
        fxHalo = new View(this);
        fxHalo.setBackground(glowCircle(280f, withAlpha(BLUE, 0.75f), BLUE));
        FrameLayout.LayoutParams haloLp = new FrameLayout.LayoutParams(dp(280), dp(280));
        haloLp.gravity = Gravity.CENTER;
        fxHalo.setLayoutParams(haloLp);
        launchFx.addView(fxHalo);

        // Expanding thin ring.
        fxWave = new View(this);
        GradientDrawable ring = new GradientDrawable();
        ring.setShape(GradientDrawable.OVAL);
        ring.setStroke(dp(2), withAlpha(INDIGO, 0.7f));
        fxWave.setBackground(ring);
        FrameLayout.LayoutParams waveLp = new FrameLayout.LayoutParams(dp(130), dp(130));
        waveLp.gravity = Gravity.CENTER;
        fxWave.setLayoutParams(waveLp);
        launchFx.addView(fxWave);

        // Centre group: Apple mark + iDroid title + tagline, sitting slightly above middle.
        LinearLayout centre = new LinearLayout(this);
        centre.setOrientation(LinearLayout.VERTICAL);
        centre.setGravity(Gravity.CENTER_HORIZONTAL);
        FrameLayout.LayoutParams centreLp = new FrameLayout.LayoutParams(-2, -2);
        centreLp.gravity = Gravity.CENTER;
        centreLp.bottomMargin = dp(40);
        centre.setLayoutParams(centreLp);

        fxLogo = new ImageView(this);
        fxLogo.setImageResource(R.drawable.ic_apple_logo);
        fxLogo.setColorFilter(Color.WHITE);
        fxLogo.setLayoutParams(new LinearLayout.LayoutParams(dp(58), dp(58)));
        centre.addView(fxLogo);

        fxTitle = new TextView(this);
        fxTitle.setText("AndmiOS");
        fxTitle.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 27);
        fxTitle.setTypeface(Typeface.create(Typeface.DEFAULT, Typeface.BOLD));
        fxTitle.setTextColor(Color.WHITE);
        fxTitle.setLetterSpacing(0.12f);
        fxTitle.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams titleLp = new LinearLayout.LayoutParams(-2, -2);
        titleLp.topMargin = dp(14);
        fxTitle.setLayoutParams(titleLp);
        centre.addView(fxTitle);

        fxSub = new TextView(this);
        fxSub.setText("NATIVE iOS ON ANDROID");
        fxSub.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 8);
        fxSub.setTextColor(withAlpha(Color.rgb(150, 175, 255), 0.85f));
        fxSub.setLetterSpacing(0.3f);
        fxSub.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams subLp = new LinearLayout.LayoutParams(-2, -2);
        subLp.topMargin = dp(8);
        fxSub.setLayoutParams(subLp);
        centre.addView(fxSub);
        launchFx.addView(centre);

        // Twinkling star particles scattered around.
        fxParticles = new View[8];
        int[] px = {24, 60, 180, 205, 110, 40, 200, 150};
        int[] py = {80, 150, 70, 200, 320, 380, 370, 120};
        for (int i = 0; i < fxParticles.length; i++) {
            View p = new View(this);
            p.setBackground(glowCircle(10f, withAlpha(Color.rgb(200, 224, 255), 0.95f),
                    Color.rgb(160, 200, 255)));
            FrameLayout.LayoutParams pp = new FrameLayout.LayoutParams(dp(10), dp(10));
            pp.leftMargin = dp(px[i]);
            pp.topMargin = dp(py[i]);
            p.setLayoutParams(pp);
            fxParticles[i] = p;
            launchFx.addView(p);
        }

        // White flash layer on top; fades in at the very end, then we transition.
        fxFlash = new View(this);
        fxFlash.setBackgroundColor(Color.WHITE);
        fxFlash.setLayoutParams(new FrameLayout.LayoutParams(-1, -1));
        launchFx.addView(fxFlash);

        frame.addView(launchFx, new FrameLayout.LayoutParams(-1, -1));
    }

    /** Play the Genshin-style launch sequence, then run {@code next} at the flash peak. */
    private void playLaunchEffect(final Runnable next) {
        if (launchFx == null || fxLogo == null) { next.run(); return; }
        launching = true;
        fxCanceled = false;
        launchFx.setVisibility(View.VISIBLE);
        resetFxVisualState();

        DecelerateInterpolator ease = new DecelerateInterpolator(1.2f);

        // Halo: bloom then gently expand, settling at a soft glow.
        fxHalo.animate().alpha(0.9f).scaleX(4.5f).scaleY(4.5f)
                .setDuration(1300).setStartDelay(300).setInterpolator(ease)
                .withEndAction(() -> fxHalo.animate().alpha(0.35f).setDuration(300).start())
                .start();

        // Expanding thin ring.
        fxWave.animate().alpha(0.7f).scaleX(6f).scaleY(6f)
                .setDuration(1200).setStartDelay(280).setInterpolator(ease)
                .withEndAction(() -> fxWave.animate().alpha(0f).setDuration(220).start())
                .start();

        // Apple mark: emerge from darkness, scale 0.8 -> 1.
        fxLogo.animate().alpha(1f).scaleX(1f).scaleY(1f)
                .setDuration(1000).setStartDelay(150).setInterpolator(ease).start();

        // Title: fade in while tightening letter spacing (via a small slide).
        fxTitle.setAlpha(0f);
        fxTitle.setTranslationX(dp(8));
        fxTitle.animate().alpha(1f).translationX(0f)
                .setDuration(1000).setStartDelay(400).setInterpolator(ease).start();

        // Tagline: fade in last.
        fxSub.setAlpha(0f);
        fxSub.animate().alpha(1f).setDuration(900).setStartDelay(600).start();

        // Twinkling particles: each blinks at its own pace.
        for (int i = 0; i < fxParticles.length; i++) {
            View p = fxParticles[i];
            p.setAlpha(0f);
            p.clearAnimation();
            AlphaAnimation twinkle = new AlphaAnimation(0.12f, 1f);
            twinkle.setDuration(620 + i * 47);
            twinkle.setStartOffset(300 + i * 90);
            twinkle.setRepeatMode(AlphaAnimation.REVERSE);
            twinkle.setRepeatCount(AlphaAnimation.INFINITE);
            twinkle.setInterpolator(new DecelerateInterpolator());
            p.startAnimation(twinkle);
        }

        // White flash at the end; transition to iOS at the flash peak.
        fxFlash.animate().alpha(1f).setDuration(350).setStartDelay(1500)
                .withEndAction(() -> {
                    if (fxCanceled) return;
                    next.run();
                    // Restore while iOS covers the home activity.
                    launchFx.postDelayed(this::resetFx, 260);
                })
                .start();
    }

    /** Reset all effect elements to their invisible start state (no animations). */
    private void resetFxVisualState() {
        fxLogo.setAlpha(0f);
        fxLogo.setScaleX(0.8f);
        fxLogo.setScaleY(0.8f);
        fxTitle.setAlpha(0f);
        fxTitle.setTranslationX(0f);
        fxSub.setAlpha(0f);
        fxHalo.setAlpha(0f);
        fxHalo.setScaleX(1f);
        fxHalo.setScaleY(1f);
        fxWave.setAlpha(0f);
        fxWave.setScaleX(1f);
        fxWave.setScaleY(1f);
        fxFlash.setAlpha(0f);
        if (fxParticles != null) for (View p : fxParticles) {
            p.clearAnimation();
            p.setAlpha(0f);
        }
    }

    /** Hide the effect layer and fully reset it. */
    private void resetFx() {
        if (launchFx == null) return;
        launchFx.setVisibility(View.GONE);
        launching = false;
        resetFxVisualState();
    }

    private void pickIpa() {
        if (!Kernel.hasFirmware(this)) { toast(R.string.home_hint_first); return; }
        if (Device.current(this) != Device.PHONE) { toast(R.string.home_switch_iphone); return; }
        Intent intent = new Intent(this, FileManagerActivity.class);
        intent.putExtra(FileManagerActivity.EXTRA_MODE, FileManagerActivity.MODE_PICK_IPA);
        startActivityForResult(intent, PICK_IPA);
        overridePendingTransition(0, 0);
    }

    private void installUri(Uri uri) {
        if (uri == null) return;
        // 后台安装：只把 IPA 解包进客体 inbox 并唤醒守护进程，不启动 MainActivity、
        // 不进入 iOS 界面。下次启动 iOS 时系统会自动安装队列中的应用。
        Installer.installQuietly(this, uri);
    }

    @Override
    protected void onActivityResult(int req, int res, Intent data) {
        super.onActivityResult(req, res, data);
        if (res != RESULT_OK || data == null) return;
        Uri uri = data.getData();
        if (uri == null && data.hasExtra(FileManagerActivity.EXTRA_RESULT_URI)) {
            try { uri = Uri.parse(data.getStringExtra(FileManagerActivity.EXTRA_RESULT_URI)); }
            catch (Exception ignored) { }
        }
        if (uri == null) return;
        if (req == PICK_IPA) {
            installUri(uri);
            toast(R.string.home_queued);
        } else if (req == PICK_FIRMWARE) {
            DownloadService.startLocal(this, uri);
            toast(R.string.home_queued);
        }
    }

    private void installFromUrl() {
        if (!Kernel.hasFirmware(this)) { toast(R.string.home_hint_first); return; }
        if (Device.current(this) != Device.PHONE) { toast(R.string.home_switch_iphone); return; }
        final EditText input = new EditText(this);
        input.setHint(R.string.home_input_url);
        input.setInputType(InputType.TYPE_TEXT_VARIATION_URI);
        // Explicit semantic colours so the field is visible on both light and dark dialogs.
        input.setTextColor(LABEL);
        input.setHintTextColor(SECONDARY);
        input.setBackgroundTintList(android.content.res.ColorStateList.valueOf(withAlpha(LABEL, 0.6f)));
        new AlertDialog.Builder(this)
                .setTitle(R.string.home_install_title)
                .setView(input)
                .setPositiveButton(R.string.home_download_install, (d, w) -> {
                    String url = input.getText().toString().trim();
                    if (!url.startsWith("http://") && !url.startsWith("https://")) {
                        toast(R.string.home_invalid_url);
                        return;
                    }
                    downloadIpa(url);
                })
                .setNegativeButton(R.string.home_cancel, null)
                .show();
    }

    private void downloadIpa(String url) {
        downloadCanceled = false;
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        int pad = dp(22);
        box.setPadding(pad, dp(10), pad, dp(4));
        TextView title = new TextView(this);
        title.setText(R.string.home_downloading);
        title.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 16);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        title.setTextColor(LABEL);
        box.addView(title);
        ProgressBar bar = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        bar.setMax(100);
        bar.setLayoutParams(new LinearLayout.LayoutParams(-1, dp(8)));
        box.addView(bar);
        AlertDialog dialog = new AlertDialog.Builder(this)
                .setTitle(R.string.home_install_title)
                .setView(box)
                .setCancelable(false)
                .setNegativeButton(R.string.home_cancel, (d, w) -> {
                    downloadCanceled = true;
                    toast(R.string.home_download_canceled);
                })
                .show();

        final AlertDialog dlg = dialog;
        final ProgressBar pb = bar;
        new Thread(() -> {
            HttpURLConnection conn = null;
            try {
                conn = (HttpURLConnection) new URL(url).openConnection();
                conn.setConnectTimeout(15000);
                conn.setReadTimeout(30000);
                conn.setInstanceFollowRedirects(true);
                conn.connect();
                int code = conn.getResponseCode();
                if (code != 200) {
                    runOnUiThread(() -> {
                        if (dlg.isShowing()) dlg.dismiss();
                        toast(getString(R.string.home_download_failed, code));
                    });
                    return;
                }
                long total = conn.getContentLengthLong();
                File out = new File(getCacheDir(), "home-" + System.currentTimeMillis() + ".ipa");
                long done = 0;
                try (InputStream in = new BufferedInputStream(conn.getInputStream());
                     FileOutputStream fo = new FileOutputStream(out)) {
                    byte[] buf = new byte[1 << 16];
                    int n;
                    while ((n = in.read(buf)) > 0) {
                        if (downloadCanceled) return;
                        fo.write(buf, 0, n);
                        done += n;
                        final int pct = total > 0 ? (int) (done * 100 / total) : 0;
                        runOnUiThread(() -> { if (dlg.isShowing()) pb.setProgress(pct); });
                    }
                }
                final File result = out;
                runOnUiThread(() -> {
                    if (dlg.isShowing()) dlg.dismiss();
                    if (!downloadCanceled) {
                        installUri(Uri.fromFile(result));
                        toast(R.string.home_queued);
                    }
                });
            } catch (Exception e) {
                runOnUiThread(() -> {
                    if (dlg.isShowing()) dlg.dismiss();
                    toast(R.string.home_download_error);
                });
            } finally {
                if (conn != null) conn.disconnect();
            }
        }, "home-download").start();
    }

    /** iOS UIAlertController-style gesture guide with built-in navigation module installer. */
    private void showGestureHelp() {
        final LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        GradientDrawable surface = new GradientDrawable();
        surface.setShape(GradientDrawable.RECTANGLE);
        surface.setColor(night ? 0xF22C2C2E : 0xF8FFFFFF);
        surface.setCornerRadius(dp(18));
        surface.setStroke(dp(1), withAlpha(CARD_STROKE, night ? 0.45f : 0.25f));
        card.setBackground(surface);
        card.setPadding(0, dp(14), 0, 0);

        TextView title = new TextView(this);
        title.setText(R.string.home_gesture_title);
        title.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 17);
        title.setTypeface(Typeface.create(Typeface.DEFAULT, Typeface.BOLD));
        title.setTextColor(LABEL);
        title.setGravity(Gravity.CENTER);
        title.setPadding(dp(18), 0, dp(18), 0);
        card.addView(title);

        TextView tip = new TextView(this);
        tip.setText(R.string.home_gesture_tip);
        tip.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 13.5f);
        tip.setTextColor(LABEL);
        tip.setLineSpacing(0, 1.35f);
        tip.setPadding(dp(18), dp(6), dp(18), 0);
        card.addView(tip);

        card.addView(iosDivider(dp(8), 0));

        TextView sec = new TextView(this);
        sec.setText(R.string.home_navbar_section);
        sec.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 14.5f);
        sec.setTypeface(Typeface.create(Typeface.DEFAULT, Typeface.BOLD));
        sec.setTextColor(LABEL);
        sec.setPadding(dp(18), dp(8), dp(18), 0);
        card.addView(sec);

        TextView desc = new TextView(this);
        desc.setText(R.string.home_navbar_desc);
        desc.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 13);
        desc.setTextColor(LABEL);
        desc.setLineSpacing(0, 1.35f);
        desc.setPadding(dp(18), dp(5), dp(18), 0);
        card.addView(desc);

        TextView setup = new TextView(this);
        setup.setText(R.string.home_navbar_setup);
        setup.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 12.5f);
        setup.setTextColor(SECONDARY);
        setup.setLineSpacing(0, 1.3f);
        setup.setPadding(dp(18), dp(6), dp(18), dp(10));
        card.addView(setup);

        card.addView(iosDivider(0, 0));

        final TextView install = iosActionRow(navBarButtonLabel(), true, false);
        card.addView(install);
        install.setOnClickListener(v -> installBuiltInNavBar(install));

        card.addView(iosDivider(0, 0));

        TextView ok = iosActionRow(getString(R.string.home_got_it), false, true);
        card.addView(ok);

        final Dialog dlg = new Dialog(this, R.style.Home_IOSDialog);
        dlg.setContentView(card);
        dlg.setCancelable(true);
        ok.setOnClickListener(v -> dlg.dismiss());
        Window w = dlg.getWindow();
        if (w != null) {
            WindowManager.LayoutParams lp = new WindowManager.LayoutParams();
            lp.copyFrom(w.getAttributes());
            lp.width = Math.min(dp(312), getResources().getDisplayMetrics().widthPixels - dp(40));
            lp.height = WindowManager.LayoutParams.WRAP_CONTENT;
            lp.gravity = Gravity.CENTER;
            w.setAttributes(lp);
        }
        dlg.show();
    }

    private View iosDivider(int topDp, int bottomDp) {
        View v = new View(this);
        v.setBackgroundColor(withAlpha(SEPARATOR, night ? 0.9f : 1.0f));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, dp(1));
        lp.topMargin = dp(topDp);
        lp.bottomMargin = dp(bottomDp);
        v.setLayoutParams(lp);
        return v;
    }

    /** Full-width iOS alert action row: blue label, hairline separators, subtle press tint. */
    private TextView iosActionRow(String text, boolean bold, boolean last) {
        TextView row = new TextView(this);
        row.setText(text);
        row.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 16);
        row.setTypeface(Typeface.create(Typeface.DEFAULT, bold ? Typeface.BOLD : Typeface.NORMAL));
        row.setTextColor(BLUE);
        row.setGravity(Gravity.CENTER);
        row.setPadding(dp(12), 0, dp(12), 0);
        row.setLayoutParams(new LinearLayout.LayoutParams(-1, dp(46)));

        StateListDrawable bg = new StateListDrawable();
        GradientDrawable pressed = new GradientDrawable();
        pressed.setColor(withAlpha(PRESSED, night ? 0.8f : 0.55f));
        pressed.setCornerRadius(dp(4));
        bg.addState(new int[]{android.R.attr.state_pressed},
                new InsetDrawable(pressed, dp(8), 0, dp(8), last ? dp(6) : 0));
        bg.addState(new int[]{}, new ColorDrawable(Color.TRANSPARENT));
        row.setBackground(bg);
        return row;
    }

    /** Button label reflects whether the built-in navigation module is already installed. */
    private String navBarButtonLabel() {
        try {
            android.content.pm.PackageInfo pi = getPackageManager().getPackageInfo(NAVBAR_PKG, 0);
            return getString(R.string.home_navbar_reinstall,
                    pi.versionName == null ? "" : pi.versionName);
        } catch (Exception e) {
            return getString(R.string.home_navbar_install);
        }
    }

    /** Extract the bundled NoNavBar Xposed module and install it silently via root. */
    private void installBuiltInNavBar(final TextView btn) {
        btn.setEnabled(false);
        btn.setText(R.string.home_navbar_installing);
        new Thread(() -> {
            String err = null;
            boolean replaced = false;
            try {
                File out = new File(getCacheDir(), NAVBAR_ASSET);
                try (InputStream in = getAssets().open(NAVBAR_ASSET);
                     FileOutputStream fo = new FileOutputStream(out)) {
                    byte[] buf = new byte[1 << 16];
                    int n;
                    while ((n = in.read(buf)) > 0) fo.write(buf, 0, n);
                }
                out.setReadable(true, false);
                String cmd = "pm install -r -d '" + out.getAbsolutePath() + "'";
                String res = runRoot(cmd);
                // Older module builds were signed by a different key: replace cleanly.
                if (res.contains("UPDATE_INCOMPATIBLE")) {
                    runRoot("pm uninstall " + NAVBAR_PKG);
                    res = runRoot(cmd);
                    replaced = true;
                }
                if (!res.toLowerCase(Locale.ROOT).contains("success")) {
                    err = res.isEmpty() ? "pm install failed" : res;
                }
            } catch (Throwable e) {
                err = e.getMessage() == null ? e.toString() : e.getMessage();
            }
            final String error = err;
            final boolean didReplace = replaced;
            runOnUiThread(() -> {
                if (error == null) {
                    toast(didReplace ? R.string.home_navbar_conflict : R.string.home_navbar_ok);
                } else if (error.contains("Permission denied") || error.contains("root error")
                        || error.contains("not found")) {
                    toast(R.string.home_navbar_no_root);
                } else {
                    toast(getString(R.string.home_navbar_fail, error));
                }
                btn.setText(navBarButtonLabel());
                btn.setEnabled(true);
            });
        }, "install-navbar-module").start();
    }

    private String runRoot(String cmd) {
        try {
            Process p = new ProcessBuilder("su", "-c", cmd)
                    .redirectErrorStream(true).start();
            StringBuilder sb = new StringBuilder();
            try (BufferedReader r = new BufferedReader(new InputStreamReader(p.getInputStream()))) {
                String line;
                while ((line = r.readLine()) != null) sb.append(line).append('\n');
            }
            if (!p.waitFor(30, TimeUnit.SECONDS)) {
                p.destroy();
                return "timeout";
            }
            return sb.toString().trim();
        } catch (Throwable e) {
            return "root error: " + (e.getMessage() == null ? e.toString() : e.getMessage());
        }
    }

    private void toast(int res) { Toast.makeText(this, res, Toast.LENGTH_SHORT).show(); }
    private void toast(String s) { Toast.makeText(this, s, Toast.LENGTH_SHORT).show(); }
}
