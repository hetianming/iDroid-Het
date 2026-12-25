// SPDX-License-Identifier: GPL-3.0-or-later

package dev.idroid.panel;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.Dialog;
import android.content.ClipData;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageInfo;
import android.provider.Settings;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ColorFilter;
import android.graphics.drawable.ColorDrawable;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RadialGradient;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.StateListDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.Window;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.channels.FileChannel;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.TimeUnit;

/**
 * ColorOS-17-inspired software update screen for AndmiOS.
 *
 * - Auto-checks the GitHub latest Release on every Home launch (via UpdateChecker).
 * - Ranks domestic acceleration routes by 1KB Range latency (GitAria2 NodeSpeed style),
 *   then hammers the single best line with 16 parallel resume-capable ranged workers so
 *   TCP can reach full speed; degrades only on real failures.
 * - Full download progress (percent, speed, size, ETA, active route) and silent root install.
 */
public final class UpdateActivity extends Activity {
    private static final String TAG = "AndmiOSUpdate";
    static final String REPO_API = "https://api.github.com/repos/hetianming/iDroid-Android/releases/latest";
    static final String RAW_RELEASE = "https://github.com/hetianming/iDroid-Android/releases/download/";

    // Domestic acceleration prefixes. Each is prepended verbatim to the raw GitHub
    // release URL; "?url=" form works because rawUrl itself starts with "https://".
    // Order is only the manual-picker order; automatic selection ranks by real throughput.
    private static final String[] MIRRORS = {
            "https://gh-proxy.cc/",
            "https://gh-proxy.org/",
            "https://ghproxy.net/",
            "https://ghfast.top/",
            "https://hub.gitmirror.com/?url=",
            "https://gh-proxy.com/",
            "" // direct GitHub CDN as final fallback
    };
    private static final String PROBE_UA = "Mozilla/5.0 GitAria2/1.0";

    static final class Release {
        String tag = "";
        String name = "";
        String body = "";
        String downloadUrl = "";
        long size = -1;
    }

    private int BLUE, LABEL, SECONDARY, SEPARATOR, GLASS, GLASS_STROKE;
    private boolean night;

    private TextView statusTitle, statusSub, detailText, pathText, percentText, speedText, routeText, actionBtn;
    private LinearLayout progressShell;
    private LinearLine progressActions, infoActions;
    private View progressFill;
    private FrameLayout barBox;
    private TextView pauseBtn, cancelBtn;
    private LinearLayout card;

    private volatile boolean busy = false;
    private volatile boolean canceled = false;
    private volatile boolean paused = false;
    private volatile Thread worker;
    private Release release;
    private String chosenRoute = "";
    private boolean speedTestMode = false;

    @Override
    protected void attachBaseContext(Context base) {
        super.attachBaseContext(AppLanguage.wrap(base));
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        palette();
        // Lock the window background to the deep aurora base so the light-mode
        // Theme.Home windowBackground (#FFF2F2F7) can never leak through.
        getWindow().setBackgroundDrawable(new ColorDrawable(0xFF0D0B24));
        if (Build.VERSION.SDK_INT >= 23) {
            // Backdrop is always a deep violet aurora, so status bar icons stay light
            // regardless of the system light/dark setting.
            int flags = View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN | View.SYSTEM_UI_FLAG_LAYOUT_STABLE;
            getWindow().getDecorView().setSystemUiVisibility(flags);
            getWindow().setStatusBarColor(Color.TRANSPARENT);
            getWindow().setNavigationBarColor(Color.TRANSPARENT);
            if (Build.VERSION.SDK_INT >= 28) {
                getWindow().getAttributes().layoutInDisplayCutoutMode =
                        WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_NEVER;
            }
        }
        buildUi();
        check(true);
    }

    @Override
    protected void onDestroy() {
        canceled = true;
        Thread t = worker;
        if (t != null) t.interrupt();
        super.onDestroy();
    }

    private void palette() {
        // The backdrop is a fixed deep-violet aurora, so the card and all its text
        // always use the dark semantic palette in both system light and dark modes.
        // Otherwise light mode turns the card pale while its labels stay white.
        night = (getResources().getConfiguration().uiMode & android.content.res.Configuration.UI_MODE_NIGHT_MASK)
                == android.content.res.Configuration.UI_MODE_NIGHT_YES;
        BLUE = 0xFF2997FF; // iOS high-brightness accent blue
        LABEL = 0xFFFFFFFF;
        SECONDARY = 0xFF98989E;
        SEPARATOR = 0x40FFFFFF;
        GLASS = 0xD92C2C2E;
        GLASS_STROKE = 0x38FFFFFF;
    }

    private int dp(float v) {
        return (int) (v * getResources().getDisplayMetrics().density + 0.5f);
    }

    private void buildUi() {
        FrameLayout frame = new FrameLayout(this);
        frame.addView(new Backdrop(this), new FrameLayout.LayoutParams(-1, -1));

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(20), dp(16), dp(20), dp(24));
        root.setOnApplyWindowInsetsListener((v, insets) -> {
            int top;
            if (Build.VERSION.SDK_INT >= 30) {
                top = insets.getInsets(android.view.WindowInsets.Type.statusBars()).top;
                if (insets.getDisplayCutout() != null)
                    top = Math.max(top, insets.getDisplayCutout().getSafeInsetTop());
            } else {
                top = insets.getSystemWindowInsetTop();
            }
            root.setPadding(dp(20), top + dp(12), dp(20), dp(24));
            return insets;
        });
        frame.addView(root, new FrameLayout.LayoutParams(-1, -1));

        // Top bar: back circle + title + overflow circle
        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setLayoutParams(new LinearLayout.LayoutParams(-1, -2));

        TextView back = circleButton("‹");
        back.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 28);
        back.setOnClickListener(v -> finish());
        bar.addView(back);

        TextView title = new TextView(this);
        title.setText("软件更新");
        title.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 18);
        title.setTypeface(Typeface.create(Typeface.DEFAULT, Typeface.BOLD));
        title.setTextColor(Color.WHITE);
        title.setPadding(dp(14), 0, 0, 0);
        LinearLayout.LayoutParams tp = new LinearLayout.LayoutParams(0, -2, 1f);
        bar.addView(title, tp);

        TextView more = circleButton("⋮");
        more.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 20);
        more.setOnClickListener(v -> showMenu());
        bar.addView(more);
        root.addView(bar);

        // Center: ColorOS-17-style hero number + brand + device line
        LinearLayout hero = new LinearLayout(this);
        hero.setOrientation(LinearLayout.VERTICAL);
        hero.setGravity(Gravity.CENTER_HORIZONTAL);
        hero.setLayoutParams(new LinearLayout.LayoutParams(-1, 0, 1f));
        hero.setGravity(Gravity.CENTER);

        TextView big = new TextView(this);
        String ver = localVersionName();
        String major = majorNumber(ver);
        big.setText(major);
        big.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 108);
        big.setTypeface(Typeface.create(Typeface.DEFAULT, Typeface.BOLD));
        big.setTextColor(BLUE);
        big.setShadowLayer(dp(22), 0, 0, 0x662997FF);
        big.setLetterSpacing(-0.03f);
        hero.addView(big);

        TextView brand = new TextView(this);
        brand.setText("AndmiOS");
        brand.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 38);
        brand.setTypeface(Typeface.create(Typeface.DEFAULT, Typeface.NORMAL));
        brand.setTextColor(BLUE);
        brand.setShadowLayer(dp(12), 0, 0, 0x442997FF);
        hero.addView(brand);

        TextView device = new TextView(this);
        device.setText("在手机上原生运行 iOS · " + ver);
        device.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 13);
        device.setTextColor(0xCCFFFFFF);
        device.setPadding(0, dp(6), 0, 0);
        hero.addView(device);
        root.addView(hero);

        // Bottom frosted glass card
        card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        GradientDrawable surface = new GradientDrawable();
        surface.setShape(GradientDrawable.RECTANGLE);
        surface.setColor(GLASS);
        surface.setCornerRadius(dp(24));
        surface.setStroke(dp(1), GLASS_STROKE);
        card.setBackground(surface);
        card.setPadding(dp(22), dp(22), dp(22), dp(22));
        root.addView(card);

        statusTitle = new TextView(this);
        statusTitle.setText("正在检查更新…");
        statusTitle.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 22);
        statusTitle.setTypeface(Typeface.create(Typeface.DEFAULT, Typeface.BOLD));
        statusTitle.setTextColor(Color.WHITE);
        card.addView(statusTitle);

        statusSub = new TextView(this);
        statusSub.setText("正在连接 GitHub 发布服务器");
        statusSub.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 13.5f);
        statusSub.setTextColor(0xC8FFFFFF);
        statusSub.setPadding(0, dp(6), 0, 0);
        card.addView(statusSub);

        // Download progress block (hidden unless downloading)
        progressShell = new LinearLayout(this);
        progressShell.setOrientation(LinearLayout.VERTICAL);
        progressShell.setVisibility(View.GONE);
        progressShell.setPadding(0, dp(16), 0, 0);
        card.addView(progressShell);

        LinearLayout pctRow = new LinearLayout(this);
        pctRow.setOrientation(LinearLayout.HORIZONTAL);
        pctRow.setGravity(Gravity.CENTER_VERTICAL);
        percentText = new TextView(this);
        percentText.setText("0%");
        percentText.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 26);
        percentText.setTypeface(Typeface.create(Typeface.DEFAULT, Typeface.BOLD));
        percentText.setTextColor(Color.WHITE);
        pctRow.addView(percentText);
        View sp = new View(this);
        pctRow.addView(sp, new LinearLayout.LayoutParams(0, 1, 1f));
        routeText = new TextView(this);
        routeText.setText("测速选线中");
        routeText.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 11);
        routeText.setTextColor(0xB0FFFFFF);
        pctRow.addView(routeText);
        progressShell.addView(pctRow);

        progressFill = new View(this);
        progressFill.setBackground(gradientPill(0xFF5AC8FA, 0xFF0A84FF));
        barBox = new FrameLayout(this);
        barBox.setBackground(rounded(0x33FFFFFF, dp(6)));
        barBox.setLayoutParams(new LinearLayout.LayoutParams(-1, dp(8)));
        barBox.addView(progressFill, new FrameLayout.LayoutParams(0, -1));
        progressShell.addView(barBox, new LinearLayout.LayoutParams(-1, dp(8)));

        detailText = new TextView(this);
        detailText.setText("准备下载…");
        detailText.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 12);
        detailText.setTextColor(0xB8FFFFFF);

        pathText = new TextView(this);
        pathText.setText("保存位置：/sdcard/AndmiOS/（系统限制时使用 Download/AndmiOS）");
        pathText.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 11);
        pathText.setTextColor(0xA8FFFFFF);
        pathText.setTextIsSelectable(true);
        progressShell.addView(pathText);
        detailText.setPadding(0, dp(8), 0, 0);
        progressShell.addView(detailText);

        speedText = new TextView(this);
        speedText.setText("");
        speedText.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 11.5f);
        speedText.setTextColor(0x90FFFFFF);
        speedText.setPadding(0, dp(3), 0, 0);
        progressShell.addView(speedText);

        LinearLine progressActions = new LinearLine(this);
        progressActions.setPadding(0, dp(10), 0, 0);
        pauseBtn = pillButton("暂停", false);
        cancelBtn = pillButton("取消", false);
        progressActions.addView(pauseBtn, new LinearLayout.LayoutParams(0, -2, 1f));
        progressActions.addSpace(dp(10));
        progressActions.addView(cancelBtn, new LinearLayout.LayoutParams(0, -2, 1f));
        progressShell.addView(progressActions);
        this.progressActions = progressActions;

        // Info actions: 亮点功能 / 查看更新说明 / 立即更新
        infoActions = new LinearLine(this);
        infoActions.setPadding(0, dp(18), 0, 0);
        card.addView(infoActions);

        TextView highlight = pillButton("亮点功能", false);
        TextView notes = pillButton("查看更新说明", false);
        actionBtn = pillButton("立即更新", true);
        infoActions.addView(highlight, new LinearLayout.LayoutParams(-1, -2));
        infoActions.addSpace(dp(10));
        infoActions.addView(notes, new LinearLayout.LayoutParams(-1, -2));
        infoActions.addSpace(dp(10));
        infoActions.addView(actionBtn, new LinearLayout.LayoutParams(-1, -2));
        actionBtn.setOnClickListener(v -> {
            if (busy) return;
            if (release == null || TextUtils.isEmpty(release.downloadUrl)) {
                check(true);
            } else {
                startDownload();
            }
        });
        highlight.setOnClickListener(v -> showHighlights());
        notes.setOnClickListener(v -> showNotes());

        setContentView(frame);
    }

    /** Simple vertical stack with even spacing. */
    private static final class LinearLine extends LinearLayout {
        LinearLine(Context c) { super(c); setOrientation(VERTICAL); }
        void addSpace(int px) { View s = new View(getContext()); s.setLayoutParams(new LayoutParams(-1, px)); addView(s); }
    }

    private TextView circleButton(String text) {
        TextView t = new TextView(this);
        t.setText(text);
        t.setTextColor(Color.WHITE);
        t.setGravity(Gravity.CENTER);
        t.setBackground(rounded(0x2BFFFFFF, dp(20)));
        t.setLayoutParams(new LinearLayout.LayoutParams(dp(40), dp(40)));
        return t;
    }

    private TextView pillButton(String text, boolean primary) {
        TextView t = new TextView(this);
        t.setText(text);
        t.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 15);
        t.setTypeface(Typeface.create(Typeface.DEFAULT, primary ? Typeface.BOLD : Typeface.NORMAL));
        t.setGravity(Gravity.CENTER);
        t.setPadding(dp(12), dp(12), dp(12), dp(12));
        StateListDrawable bg = new StateListDrawable();
        GradientDrawable normal = rounded(primary ? 0xFFE8E8ED : 0x3DFFFFFF, dp(22));
        GradientDrawable pressed = rounded(primary ? 0xFFD1D1D6 : 0x66FFFFFF, dp(22));
        bg.addState(new int[]{android.R.attr.state_pressed}, pressed);
        bg.addState(new int[]{}, normal);
        t.setBackground(bg);
        t.setTextColor(primary ? 0xFF1C1C1E : Color.WHITE);
        return t;
    }

    private GradientDrawable rounded(int color, float radius) {
        GradientDrawable d = new GradientDrawable();
        d.setShape(GradientDrawable.RECTANGLE);
        d.setColor(color);
        d.setCornerRadius(radius);
        return d;
    }

    private GradientDrawable gradientPill(int c1, int c2) {
        GradientDrawable d = new GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT,
                new int[]{c1, c2});
        d.setShape(GradientDrawable.RECTANGLE);
        d.setCornerRadius(dp(6));
        return d;
    }

    /** ColorOS-17-style flowing aurora backdrop (deep violet + orange/pink glow arcs). */
    private static final class Backdrop extends View {
        private Paint p;
        Backdrop(Context c) { super(c); p = new Paint(Paint.ANTI_ALIAS_FLAG); }
        @Override
        protected void onDraw(Canvas c) {
            int w = getWidth(), h = getHeight();
            if (w <= 0 || h <= 0) return;
            // Always fill the deep base first; glow layers are additive polish only,
            // so a shader issue on any device can never leave a pale/blank screen.
            c.drawColor(0xFF0D0B24);
            try {
                p.setShader(new LinearGradient(0, 0, w * 0.4f, h,
                        new int[]{0xFF0D0B24, 0xFF1A1240, 0xFF2B1446, 0xFF120C2A},
                        new float[]{0f, 0.42f, 0.75f, 1f}, Shader.TileMode.CLAMP));
                c.drawRect(0, 0, w, h, p);
            } catch (Throwable ignored) { }
            try {
                p.setShader(new RadialGradient(w * 0.82f, h * 0.62f, w * 0.52f,
                        new int[]{0x99FF7A59, 0x55FF4E8B, 0x00000000},
                        new float[]{0f, 0.45f, 1f}, Shader.TileMode.CLAMP));
                c.drawRect(0, 0, w, h, p);
            } catch (Throwable ignored) { }
            try {
                p.setShader(new RadialGradient(w * 0.15f, h * 0.72f, w * 0.45f,
                        new int[]{0x80FF9B3D, 0x30FF6A5E, 0x00000000},
                        new float[]{0f, 0.5f, 1f}, Shader.TileMode.CLAMP));
                c.drawRect(0, 0, w, h, p);
            } catch (Throwable ignored) { }
            try {
                p.setShader(new RadialGradient(w * 0.55f, h * 0.18f, w * 0.6f,
                        new int[]{0x558A6BFF, 0x00000000},
                        new float[]{0f, 1f}, Shader.TileMode.CLAMP));
                c.drawRect(0, 0, w, h, p);
            } catch (Throwable ignored) { }
            try {
                p.setShader(null);
                p.setColor(0x1AFFFFFF);
                Path arc = new Path();
                arc.addOval(new RectF(w * 0.35f, h * 0.42f, w * 1.35f, h * 1.18f),
                        Path.Direction.CW);
                c.drawPath(arc, p);
            } catch (Throwable ignored) { }
        }
    }

    // ---------- iOS-style frosted glass sheets (heavily blurred live backdrop) ----------

    /** Capture the current screen and heavily blur it (downscale + 2x separable box blur). */
    private Bitmap backdropBlur() {
        try {
            View v = getWindow().getDecorView();
            int w = v.getWidth(), h = v.getHeight();
            if (w <= 0 || h <= 0) return null;
            Bitmap full = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
            v.draw(new Canvas(full));
            int sw = Math.max(1, w / 8), sh = Math.max(1, h / 8);
            Bitmap small = Bitmap.createScaledBitmap(full, sw, sh, true);
            full.recycle();
            Bitmap b = boxBlur(small, 5);
            small.recycle();
            b = boxBlur(b, 5);
            return b;
        } catch (Throwable e) { return null; }
    }

    private static Bitmap boxBlur(Bitmap src, int r) {
        int w = src.getWidth(), h = src.getHeight();
        int[] px = new int[w * h], tmp = new int[w * h];
        src.getPixels(px, 0, w, 0, 0, w, h);
        for (int y = 0; y < h; y++) {
            int row = y * w;
            for (int x = 0; x < w; x++) {
                int x0 = Math.max(0, x - r), x1 = Math.min(w - 1, x + r);
                int cnt = x1 - x0 + 1, a = 0, rr = 0, g = 0, b = 0;
                for (int k = x0; k <= x1; k++) {
                    int c = px[row + k];
                    a += (c >>> 24) & 255; rr += (c >> 16) & 255;
                    g += (c >> 8) & 255; b += c & 255;
                }
                tmp[row + x] = (a / cnt << 24) | (rr / cnt << 16) | (g / cnt << 8) | (b / cnt);
            }
        }
        for (int x = 0; x < w; x++) {
            for (int y = 0; y < h; y++) {
                int y0 = Math.max(0, y - r), y1 = Math.min(h - 1, y + r);
                int cnt = y1 - y0 + 1, a = 0, rr = 0, g = 0, b = 0;
                for (int k = y0; k <= y1; k++) {
                    int c = tmp[k * w + x];
                    a += (c >>> 24) & 255; rr += (c >> 16) & 255;
                    g += (c >> 8) & 255; b += c & 255;
                }
                px[y * w + x] = (a / cnt << 24) | (rr / cnt << 16) | (g / cnt << 8) | (b / cnt);
            }
        }
        Bitmap out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        out.setPixels(px, 0, w, 0, 0, w, h);
        return out;
    }

    /**
     * Frosted glass background for the sheet card only: samples the already-blurred
     * full-screen snapshot at the card's own screen rectangle, so ONLY the small card
     * is blurred while the rest of the UI stays crisp and untouched (no dim, no shade).
     */
    private final class FrostedCardDrawable extends android.graphics.drawable.Drawable {
        private final Bitmap blur;
        private final float scale;
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        private int offX, offY;
        private final float radius;
        private final Path clip = new Path();

        FrostedCardDrawable(Bitmap blur, int fullW, int fullH) {
            this.blur = blur;
            this.scale = (blur != null && fullW > 0) ? blur.getWidth() / (float) fullW : 1f;
            this.radius = dp(24);
        }

        void setOffset(int x, int y) { offX = x; offY = y; }

        private Path rounded(float l, float t, float r, float b) {
            Path path = new Path();
            float rad = Math.min(radius, Math.min(r - l, b - t) / 2f);
            path.moveTo(l + rad, t);
            path.lineTo(r - rad, t);
            path.quadTo(r, t, r, t + rad);
            path.lineTo(r, b - rad);
            path.quadTo(r, b, r - rad, b);
            path.lineTo(l + rad, b);
            path.quadTo(l, b, l, b - rad);
            path.lineTo(l, t + rad);
            path.quadTo(l, t, l + rad, t);
            path.close();
            return path;
        }

        @Override
        public void draw(Canvas canvas) {
            Rect b = getBounds();
            if (b.width() <= 0 || b.height() <= 0) return;
            clip.set(rounded(b.left, b.top, b.right, b.bottom));
            canvas.save();
            canvas.clipPath(clip);
            // Dark base (also covers the case where no snapshot was available).
            p.setShader(null);
            p.setColor(0xE01C1C1E);
            canvas.drawRect(b, p);
            if (blur != null) {
                // Map screen coords to the downscaled blur bitmap at the card's position.
                android.graphics.Matrix m = new android.graphics.Matrix();
                m.setScale(scale, scale);
                m.postTranslate(-offX * scale, -offY * scale);
                p.setShader(null);
                canvas.drawBitmap(blur, m, p);
                // Subtle dark tint keeps white labels legible over the blurred content.
                p.setColor(0xB01C1C1E);
                canvas.drawRect(b, p);
            }
            canvas.restore();
            // Fine glass rim.
            p.setShader(null);
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(dp(1));
            p.setColor(GLASS_STROKE);
            canvas.drawPath(clip, p);
            p.setStyle(Paint.Style.FILL);
        }

        @Override public void setAlpha(int a) { p.setAlpha(a); }
        @Override public void setColorFilter(ColorFilter cf) { p.setColorFilter(cf); }
        @Override public int getOpacity() { return android.graphics.PixelFormat.TRANSLUCENT; }
    }

    /** Centred frosted card; everything outside the card is left completely unchanged. */
    private Dialog glassSheet(LinearLayout card) {
        card.setClickable(true);
        Bitmap blur = backdropBlur();
        final FrostedCardDrawable fd = new FrostedCardDrawable(
                blur, getResources().getDisplayMetrics().widthPixels,
                getResources().getDisplayMetrics().heightPixels);
        card.setBackground(fd);

        FrameLayout wrap = new FrameLayout(this);
        wrap.addView(card, new FrameLayout.LayoutParams(
                Math.min(dp(320), getResources().getDisplayMetrics().widthPixels - dp(40)),
                WindowManager.LayoutParams.WRAP_CONTENT, Gravity.CENTER));

        final Dialog dlg = new Dialog(this, R.style.Home_IOSDialog);
        dlg.setContentView(wrap);
        dlg.setCancelable(true);
        wrap.setOnClickListener(v -> dlg.dismiss());
        Window w = dlg.getWindow();
        if (w != null) {
            w.setDimAmount(0f);
            w.setLayout(-1, -1);
        }
        dlg.show();
        // Locate the card after layout so the frosted background samples the exact
        // region behind it, then redraw.
        card.post(() -> {
            int[] loc = new int[2];
            card.getLocationOnScreen(loc);
            fd.setOffset(loc[0], loc[1]);
            card.invalidate();
        });
        return dlg;
    }

    private LinearLayout sheetCard() {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(0, dp(16), 0, 0);
        return card;
    }

    private void sheetTitle(LinearLayout card, String text) {
        TextView t = new TextView(this);
        t.setText(text);
        t.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 17);
        t.setTypeface(Typeface.create(Typeface.DEFAULT, Typeface.BOLD));
        t.setTextColor(Color.WHITE);
        t.setGravity(Gravity.CENTER);
        t.setPadding(dp(18), 0, dp(18), dp(12));
        card.addView(t);
    }

    private View sheetDivider(int topDp) {
        View v = new View(this);
        v.setBackgroundColor(SEPARATOR);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, dp(1));
        lp.topMargin = dp(topDp);
        v.setLayoutParams(lp);
        return v;
    }

    private TextView sheetRow(LinearLayout card, String text, boolean action) {
        card.addView(sheetDivider(0));
        TextView t = new TextView(this);
        t.setText(text);
        t.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 16);
        t.setTypeface(Typeface.create(Typeface.DEFAULT, action ? Typeface.BOLD : Typeface.NORMAL));
        t.setGravity(Gravity.CENTER);
        t.setTextColor(action ? BLUE : Color.WHITE);
        t.setPadding(dp(16), dp(13), dp(16), dp(13));
        card.addView(t);
        return t;
    }

    private void showMenu() {
        String[] items = {"高速下载测速", "重新检测更新", "查看更新说明", "手动选择下载线路"};
        LinearLayout card = sheetCard();
        sheetTitle(card, "软件更新");
        final Dialog[] ref = new Dialog[1];
        for (int i = 0; i < items.length; i++) {
            final int which = i;
            TextView row = sheetRow(card, items[i], false);
            row.setOnClickListener(v -> {
                if (ref[0] != null) ref[0].dismiss();
                if (which == 0) startSpeedTest();
                else if (which == 1) check(true);
                else if (which == 2) showNotes();
                else showRoutePicker();
            });
        }
        ref[0] = glassSheet(card);
    }

    private void showRoutePicker() {
        LinearLayout card = sheetCard();
        sheetTitle(card, "选择下载线路");
        final Dialog[] ref = new Dialog[1];
        for (int i = 0; i < MIRRORS.length; i++) {
            final int which = i;
            TextView row = sheetRow(card, routeLabel(MIRRORS[i]), false);
            row.setOnClickListener(v -> {
                if (ref[0] != null) ref[0].dismiss();
                if (release == null || TextUtils.isEmpty(release.downloadUrl)) {
                    toast("请先检测更新");
                    return;
                }
                chosenRoute = MIRRORS[which];
                startDownload();
            });
        }
        ref[0] = glassSheet(card);
    }

    private static String routeLabel(String prefix) {
        if (TextUtils.isEmpty(prefix)) return "GitHub 官方直连";
        if (prefix.contains("?url=")) return "gitmirror.com";
        return prefix.replace("https://", "").replace("/", "");
    }

    /** iOS-style frosted sheet listing the highlights, instead of a transient toast. */
    private void showHighlights() {
        LinearLayout card = sheetCard();
        sheetTitle(card, "亮点功能");
        TextView body = new TextView(this);
        body.setText("• 原生 iOS / 鸿蒙手势 · 上滑回主屏、顶部下拉通知与控制中心；iOS 长按右上角电池图标 1.5 秒返回首页，鸿蒙空间点 MMSpace 控制中心的「返回桌面」返回首页\n\n"
                + "• 鸿蒙空间 · 内置官方引擎，1080P 默认、仅下载 rootfs，全屏手势与隐藏状态栏\n\n"
                + "• 导航隔离模块 · 进 iOS / 鸿蒙自动隐藏宿主机状态栏与导航条，锁屏保留时钟\n\n"
                + "• 应用商店 · 稳定下载源，后台静默安装 IPA\n\n"
                + "• 独立音量调节 · 进 iOS 自动拉满，回首页恢复记忆值\n\n"
                + "• 下载管理与文件管理 · 断点续传、批量安装\n\n"
                + "• 电影推镜开机动画 · 眨眼特效与原声配音\n\n"
                + "• 软件更新 · 启动自动检测，国内最快线路加速下载");
        body.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 13);
        body.setTextColor(0xE6FFFFFF);
        body.setLineSpacing(0, 1.32f);
        body.setPadding(dp(20), 0, dp(20), dp(14));
        card.addView(body);
        final Dialog[] ref = new Dialog[1];
        sheetRow(card, "知道了", true).setOnClickListener(v -> {
            if (ref[0] != null) ref[0].dismiss();
        });
        ref[0] = glassSheet(card);
    }

    private void showNotes() {
        String body = (release == null || TextUtils.isEmpty(release.body))
                ? "AndmiOS 跟随 tiann/iDroid 官方最新版本，叠加 iOS 风格首页、内置鸿蒙空间、App Store、文件管理、独立音量与导航隔离等定制；进 iOS / 鸿蒙自动隐藏宿主机状态栏与导航条；iOS 长按右上角电池图标 1.5 秒返回首页，鸿蒙空间点 MMSpace 控制中心的「返回桌面」返回首页。"
                : release.body;
        LinearLayout card = sheetCard();
        sheetTitle(card, "更新说明");
        TextView t = new TextView(this);
        t.setText(body);
        t.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 13.5f);
        t.setTextColor(0xE6FFFFFF);
        t.setLineSpacing(0, 1.4f);
        t.setPadding(dp(20), 0, dp(20), dp(14));
        card.addView(t);
        final Dialog[] ref = new Dialog[1];
        sheetRow(card, "知道了", true).setOnClickListener(v -> {
            if (ref[0] != null) ref[0].dismiss();
        });
        ref[0] = glassSheet(card);
    }

    private String localVersionName() {
        try {
            PackageInfo pi = getPackageManager().getPackageInfo(getPackageName(), 0);
            return pi.versionName == null ? "" : pi.versionName;
        } catch (Throwable e) { return ""; }
    }

    /** Big hero number: "17"-style display from the semantic version, e.g. 0.12.0 -> 0.12. */
    private static String majorNumber(String ver) {
        String[] parts = ver.split("-");
        String head = parts.length > 0 ? parts[0] : ver;
        String[] seg = head.split("\\.");
        if (seg.length >= 2) return seg[0] + "." + seg[1];
        return head.isEmpty() ? "17" : head;
    }

    /**
     * Compare upstream release tag against the installed versionCode.
     * Our custom releases embed the code as "-c<versionCode>" in the tag, so each
     * iteration on the same official baseline is detected as a new version.
     * Fall back to upstream short commit hash for legacy tags without a code.
     */
    static boolean isNewer(String tag, String localVer, int localCode) {
        if (TextUtils.isEmpty(tag)) return false;
        int remoteCode = tagCode(tag);
        if (remoteCode > 0 && localCode > 0) return remoteCode > localCode;
        String remoteHash = commitHash(tag);
        String localHash = commitHash(localVer);
        if (!TextUtils.isEmpty(remoteHash) && !TextUtils.isEmpty(localHash))
            return !localHash.equals(remoteHash);
        return !tag.equals(localVer);
    }

    /** Extract the versionCode encoded in our release tag, e.g. "...-c1694" -> 1694. */
    static int tagCode(String tag) {
        if (TextUtils.isEmpty(tag)) return -1;
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("(?:^|[-_])c(\\d{3,})(?:$|[-_])")
                .matcher(tag);
        if (m.find()) {
            try { return Integer.parseInt(m.group(1)); } catch (Throwable ignored) { }
        }
        return -1;
    }

    private static String commitHash(String s) {
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("(g[0-9a-f]{7,})").matcher(s);
        return m.find() ? m.group(1) : "";
    }

    static int localVersionCode(android.content.Context ctx) {
        try {
            return ctx.getPackageManager().getPackageInfo(ctx.getPackageName(), 0).versionCode;
        } catch (Throwable e) { return -1; }
    }

    private void check(boolean showProgress) {
        if (busy) return;
        busy = true;
        actionBtn.setEnabled(false);
        if (showProgress) {
            statusTitle.setText("正在检查更新…");
            statusSub.setText("正在连接 GitHub 发布服务器");
        }
        Thread t = new Thread(() -> {
            Release fetched = fetchLatest();
            final Release r = fetched != null ? fetched : UpdateChecker.lastRelease();
            runOnUiThread(() -> {
                busy = false;
                actionBtn.setEnabled(true);
                release = r;
                if (r == null || TextUtils.isEmpty(r.downloadUrl)) {
                    statusTitle.setText("检查更新失败");
                    statusSub.setText("无法连接发布服务器，稍后重试或切换网络");
                    actionBtn.setText("重新检测");
                    actionBtn.setOnClickListener(v -> check(true));
                    return;
                }
                String ver = localVersionName();
                int code = localVersionCode(this);
                UpdateChecker.remember(r);
                if (isNewer(r.tag, ver, code)) {
                    statusTitle.setText("发现新版本");
                    statusSub.setText(r.tag + (r.size > 0 ? " · " + humanSize(r.size) : ""));
                    actionBtn.setText("立即更新");
                    actionBtn.setOnClickListener(v -> { if (!busy) startDownload(); });
                    chosenRoute = "";
                } else {
                    statusTitle.setText("已是最新版本");
                    statusSub.setText(ver);
                    actionBtn.setText("重新检测");
                    actionBtn.setOnClickListener(v -> check(true));
                }
            });
        }, "andmios-check-update");
        worker = t;
        t.start();
    }

    /** Download the latest APK purely to measure real multi-route throughput (no install). */
    private void startSpeedTest() {
        if (busy) { toast("正在下载中，请先等待或取消"); return; }
        Release r = release;
        if (r == null || TextUtils.isEmpty(r.downloadUrl)) {
            r = fetchLatest();
            release = r;
        }
        if (r == null || TextUtils.isEmpty(r.downloadUrl)) {
            toast("无法获取下载源，请稍后重试");
            return;
        }
        speedTestMode = true;
        chosenRoute = "";
        startDownload();
    }

    private void startDownload() {
        if (release == null || busy) return;
        final Release target = release;
        canceled = false;
        paused = false;
        busy = true;
        actionBtn.setEnabled(false);
        statusTitle.setText(speedTestMode ? "高速下载测速" : "正在下载更新");
        statusSub.setText(target.tag + (target.size > 0 ? " · " + humanSize(target.size) : ""));
        progressShell.setVisibility(View.VISIBLE);
        percentText.setText("0%");
        detailText.setText("正在优选线路并 16 线程满速下载…");
        speedText.setText("");
        routeText.setText("优选线路中");
        progressFill.setLayoutParams(new FrameLayout.LayoutParams(0, -1));

        pauseBtn.setText("暂停");
        pauseBtn.setOnClickListener(v -> {
            paused = !paused;
            pauseBtn.setText(paused ? "继续" : "暂停");
            detailText.setText(paused ? "已暂停" : "继续下载…");
        });
        cancelBtn.setOnClickListener(v -> {
            canceled = true;
            paused = false;
            worker = null;
            busy = false;
            progressShell.setVisibility(View.GONE);
            statusTitle.setText("已取消下载");
            statusSub.setText(target.tag);
            speedTestMode = false;
            actionBtn.setEnabled(true);
            actionBtn.setText("立即更新");
        });

        Thread t = new Thread(() -> downloadWithBestRoute(target), "andmios-download-update");
        worker = t;
        t.start();
    }

    /** Result of a lightweight 1KB Range latency probe (GitAria2 NodeSpeed style). */
    private static final class ProbeResult {
        final String[] urls;
        ProbeResult(String[] urls) { this.urls = urls; }
        String[] urls() { return urls; }
    }

    /**
     * Single-active-node pool ordered by measured sustained throughput (fastest first).
     * All 16 workers hammer ONE line so its TCP window can ramp to full speed; we never
     * split traffic across lines or break a starting connection on low speed. We only
     * step down to the next (slower-ranked) line on real HTTP/IO errors, or when a tail
     * segment is genuinely stalled after the download has already ramped up.
     */
    private static final class RoutePool {
        static final int FAILS_TO_DEGRADE = 3;
        final String[] urls;
        int idx = 0;
        int fails = 0;

        RoutePool(String[] urls) { this.urls = urls.length > 0 ? urls : new String[] { "" }; }

        synchronized String pick() { return urls[idx]; }

        /** Immediate step-down on a real failure or a stalled tail segment. */
        synchronized boolean degrade(String url) {
            if (!url.equals(urls[idx])) return idx + 1 < urls.length;
            if (idx + 1 >= urls.length) return false;
            idx++;
            fails = 0;
            android.util.Log.i(TAG, "degrade route -> " + routeLabel(urls[idx]));
            return true;
        }

        synchronized boolean bad(String url) {
            if (!url.equals(urls[idx])) return false;
            if (++fails < FAILS_TO_DEGRADE) return false;
            return degrade(url);
        }

        synchronized void good() { fails = 0; }

        synchronized String activeName() { return routeLabel(urls[idx]); }
    }

    /**
     * GitAria2-faithful parallel downloader with tail-stall rescue:
     *  - 512KB sustained-throughput probe RANKS nodes fastest-first (never uses 1KB ping,
     *    which picked gh-proxy.cc and left the last MB crawling at 410 B/s).
     *  - ALL 16 workers stay on ONE active node so its TCP window can ramp to full speed;
     *    no low-throughput breaker during ramp-up, no cooldown, no multi-line splitting.
     *  - After ramp-up (>15s), a tail segment stuck <8KB/s steps down to the next line
     *    and resumes in place, so 97% never turns into a 40-minute wait.
     *  - Block size = clamp(total / (threads * 20), 256KB, 2MB), absolute-offset segments
     *    in a shared queue; each worker owns its own FileChannel (no shared write lock).
     *  - Redirects preserve the Range header and User-Agent across cross-host 302 hops.
     */
    private void downloadWithBestRoute(final Release target) {
        PublicApkFile.Output storage = null;
        try {
            ProbeResult probed = probeRoutes(target.downloadUrl);
            if (probed.urls.length == 0) {
                ui(() -> failDownload("全部线路探测失败，请检查网络"));
                return;
            }
            // Manual route selection wins: force it as the sole active node.
            final RoutePool pool = new RoutePool(
                    !TextUtils.isEmpty(chosenRoute) ? new String[] { chosenRoute } : probed.urls);
            ui(() -> routeText.setText(pool.activeName() + " · 16 线程满速"));

            long total = target.size > 0 ? target.size : probeSize(probed.urls, target.downloadUrl);
            if (total <= 0) {
                ui(() -> failDownload("无法获取更新包大小，请重试"));
                return;
            }

            // Save to public storage so the user can always find and install the APK.
            storage = PublicApkFile.openForDownload(this, target.tag, total);
            final String publicPath = storage.path;
            ui(() -> {
                pathText.setText("保存位置：" + publicPath);
                detailText.setText("安装包保存在公共目录，可随时用文件管理器找到");
            });
            long existingSize = storage.size();
            if (existingSize == total) {
                finishDownload(storage, total, pool.activeName());
                return;
            }
            try (FileChannel initialChannel = storage.openChannel()) {
                initialChannel.truncate(0);
                initialChannel.position(total - 1);
                // Preallocate the public file so all range writers see the final size.
                java.nio.ByteBuffer zero = java.nio.ByteBuffer.allocate(1);
                initialChannel.write(zero);
            }

            final long totalSize = total;
            final int nWorkers = 16; // GitAria2 default
            long blk = totalSize / (nWorkers * 20L);
            blk = Math.min(2 * 1024 * 1024L, Math.max(256 * 1024L, blk));
            final long segSize = Math.min(blk, totalSize);
            final int nSegs = (int) ((totalSize + segSize - 1) / segSize);
            final java.util.concurrent.atomic.AtomicLongArray segDone =
                    new java.util.concurrent.atomic.AtomicLongArray(nSegs);
            final java.util.concurrent.atomic.AtomicIntegerArray segFails =
                    new java.util.concurrent.atomic.AtomicIntegerArray(nSegs);
            final java.util.concurrent.ConcurrentLinkedQueue<Integer> pending =
                    new java.util.concurrent.ConcurrentLinkedQueue<>();
            for (int i = 0; i < nSegs; i++) pending.add(i);
            final java.util.concurrent.atomic.AtomicInteger inFlight =
                    new java.util.concurrent.atomic.AtomicInteger(0);
            final java.util.concurrent.atomic.AtomicBoolean rangeBroken =
                    new java.util.concurrent.atomic.AtomicBoolean(false);

            // Progress reporter (smoothed aggregate speed across all connections).
            final java.util.concurrent.atomic.AtomicBoolean reportStop =
                    new java.util.concurrent.atomic.AtomicBoolean(false);
            Thread reporter = new Thread(() -> {
                long lastTick = System.currentTimeMillis();
                long lastDone = 0;
                double smooth = 0;
                while (!canceled && !reportStop.get()) {
                    try { Thread.sleep(300); } catch (InterruptedException ignored) { }
                    if (paused) { lastTick = System.currentTimeMillis(); lastDone = completedBytes(segDone, nSegs, segSize, totalSize); continue; }
                    long now = System.currentTimeMillis();
                    long d = completedBytes(segDone, nSegs, segSize, totalSize);
                    long dt = now - lastTick;
                    if (dt >= 300) {
                        double inst = (d - lastDone) * 1000.0 / dt;
                        smooth = smooth <= 0 ? inst : smooth * 0.6 + inst * 0.4;
                        final long dd = d, tt = totalSize, bb = (long) smooth;
                        final String lbl = pool.activeName() + " · " + nWorkers + " 线程";
                        ui(() -> updateProgress(dd, tt, bb, lbl));
                        lastTick = now;
                        lastDone = d;
                    }
                }
            }, "andmios-progress");
            reporter.start();

            final long deadline = System.currentTimeMillis() + 10 * 60 * 1000L;
            final long downloadStart = System.currentTimeMillis();
            final PublicApkFile.Output out = storage;
            Thread[] workers = new Thread[nWorkers];
            for (int t = 0; t < nWorkers; t++) {
                workers[t] = new Thread(() -> {
                    try (FileChannel raf = out.openChannel()) {
                        while (!canceled && System.currentTimeMillis() < deadline && !rangeBroken.get()) {
                            if (paused) { Thread.sleep(120); continue; }
                            Integer si = pending.poll();
                            if (si == null) {
                                if (pending.isEmpty() && inFlight.get() == 0) return;
                                try { Thread.sleep(80); } catch (InterruptedException ignored) { }
                                continue;
                            }
                            inFlight.incrementAndGet();
                            try {
                                final int idx = si;
                                final long start = idx * segSize;
                                final long end = Math.min(totalSize - 1, start + segSize - 1);
                                boolean segOk = false;
                                boolean requeued = false;
                                for (int attempt = 0; attempt < 24 && !canceled && !rangeBroken.get(); attempt++) {
                                    String node = pool.pick();
                                    try {
                                        long pos = start + segDone.get(idx);
                                        if (pos > end) { segOk = true; break; }
                                        // Only rescue stalled tail segments once TCP had time to ramp up.
                                        boolean rescue = System.currentTimeMillis() - downloadStart > 15000L;
                                        downloadRange(node, target.downloadUrl,
                                                pos, end, raf, idx, start, segDone, rescue);
                                        pool.good();
                                        if (start + segDone.get(idx) > end) { segOk = true; break; }
                                    } catch (RangeUnsupportedException e) {
                                        if (!pool.degrade(node)) { rangeBroken.set(true); pending.offer(idx); requeued = true; break; }
                                        try { Thread.sleep(150); } catch (InterruptedException ignored) { }
                                    } catch (StalledSegmentException e) {
                                        // Last 1-2 segments stuck at ~410B/s: step down to next line
                                        // and immediately resume this segment's remainder in-place,
                                        // so no worker ever goes idle waiting on a dead connection.
                                        pool.degrade(node);
                                        try { Thread.sleep(150); } catch (InterruptedException ignored) { }
                                    } catch (Throwable e) {
                                        pool.bad(node); // real connection/HTTP failure -> degrade one step
                                        try { Thread.sleep(250); } catch (InterruptedException ignored) { }
                                    }
                                }
                                if (!segOk && !requeued && !canceled && !rangeBroken.get()) {
                                    if (segFails.incrementAndGet(idx) < 8) pending.offer(idx);
                                }
                            } finally {
                                inFlight.decrementAndGet();
                            }
                        }
                    } catch (Throwable ignored) {
                    }
                }, "andmios-worker-" + t);
                workers[t].start();
            }
            for (Thread t : workers) t.join();

            // Fallback: a node that ignores Range cannot be split; stream whole file once.
            if (rangeBroken.get() && !canceled) {
                rangeFallback(pool.pick(), target.downloadUrl, totalSize, storage, segDone, nSegs, segSize);
            }
            reportStop.set(true);
            reporter.interrupt();

            if (canceled) { ui(this::cancelDone); return; }
            long got = completedBytes(segDone, nSegs, segSize, totalSize);
            if (got >= totalSize) {
                finishDownload(storage, totalSize, pool.activeName());
            } else {
                ui(() -> failDownload("下载不完整（" + humanSize(got) + " / " + humanSize(totalSize) + "），请重试"));
            }
        } catch (Throwable e) {
            ui(() -> failDownload("下载异常：" + (e.getMessage() == null ? e.toString() : e.getMessage())));
        } finally {
            if (storage != null) storage.close();
        }
    }

    /** Single sequential stream for a proxy that does not honour Range at all. */
    private void rangeFallback(String prefix, String rawUrl, long totalSize,
                               PublicApkFile.Output storage,
                               java.util.concurrent.atomic.AtomicLongArray segDone,
                               int nSegs, long segSize) throws Exception {
        HttpURLConnection conn = openRangeConnection(prefix + rawUrl, 0, totalSize - 1);
        try (FileChannel raf = storage.openChannel(); InputStream in = conn.getInputStream()) {
            byte[] buf = new byte[1 << 16];
            long pos = 0;
            int n;
            while (!canceled && pos < totalSize && (n = in.read(buf)) > 0) {
                long prev = pos;
                raf.position(pos);
                raf.write(java.nio.ByteBuffer.wrap(buf, 0, n));
                pos += n;
                int first = (int) (prev / segSize);
                int last = (int) Math.min(nSegs - 1, (pos - 1) / segSize);
                for (int i = first; i <= last; i++) {
                    segDone.set(i, Math.min(segSize, pos - i * segSize));
                }
            }
        } finally {
            conn.disconnect();
        }
    }

    /** Sum of each segment's absolute completed bytes, clamped to its real length. */
    private static long completedBytes(java.util.concurrent.atomic.AtomicLongArray segDone,
                                       int nSegs, long segSize, long totalSize) {
        long sum = 0;
        for (int i = 0; i < nSegs; i++) {
            long segLen = Math.min(segSize, totalSize - i * segSize);
            long d = segDone.get(i);
            sum += d > segLen ? segLen : Math.max(0, d);
        }
        return sum;
    }

    /** Thrown when a proxy ignores Range and returns the whole file (200) instead of 206. */
    private static final class RangeUnsupportedException extends Exception {
        RangeUnsupportedException() { super("proxy ignored Range"); }
    }

    /** Thrown when a tail segment is genuinely stuck (e.g. 410 B/s) after ramp-up. */
    private static final class StalledSegmentException extends Exception {
        StalledSegmentException() { super("tail segment stalled"); }
    }

    /**
     * Open an HTTP connection following redirects manually so the Range header and
     * User-Agent survive cross-host 302 hops (HttpURLConnection drops them otherwise).
     */
    private static HttpURLConnection openRangeConnection(String url, long from, long to) throws Exception {
        for (int hop = 0; hop < 6; hop++) {
            HttpURLConnection conn = (HttpURLConnection) new URL(url).openConnection();
            conn.setConnectTimeout(12000);
            conn.setReadTimeout(20000);
            conn.setInstanceFollowRedirects(false);
            conn.setRequestProperty("User-Agent", PROBE_UA);
            conn.setRequestProperty("Range", "bytes=" + from + "-" + to);
            conn.connect();
            int code = conn.getResponseCode();
            if (code == 301 || code == 302 || code == 303 || code == 307 || code == 308) {
                String loc = conn.getHeaderField("Location");
                conn.disconnect();
                if (TextUtils.isEmpty(loc)) throw new IllegalStateException("redirect without Location");
                url = new URL(new URL(url), loc).toString();
                continue;
            }
            return conn;
        }
        throw new IllegalStateException("too many redirects");
    }

    private static final long STALL_WINDOW_MS = 6000L;
    private static final long STALL_MIN_BPS = 8 * 1024L; // 410 B/s is 20x below this

    /**
     * Download [from, to] into this worker's own FileChannel (no shared lock).
     * segDone stores the segment's absolute completed bytes (pos - segStart), so a
     * retried segment resumes at the right offset and progress can never double-count.
     * During ramp-up (rescue=false) low speed is ignored so TCP can climb; once ramped
     * up, a tail segment stuck below STALL_MIN_BPS throws StalledSegmentException so the
     * caller can step down to another line and finish the last MB in seconds.
     */
    private void downloadRange(String prefix, String rawUrl, long from, long to,
                               FileChannel raf, int segIdx, long segStart,
                               java.util.concurrent.atomic.AtomicLongArray segDone,
                               boolean rescue) throws Exception {
        HttpURLConnection conn = openRangeConnection(prefix + rawUrl, from, to);
        try {
            int code = conn.getResponseCode();
            if (code == 200) throw new RangeUnsupportedException();
            if (code != 206) throw new IllegalStateException("HTTP " + code);
            long pos = from;
            long winStart = System.currentTimeMillis();
            long winBytes = 0;
            try (InputStream in = conn.getInputStream()) {
                byte[] buf = new byte[1 << 16];
                int n;
                while (!canceled && pos <= to) {
                    if (paused) { Thread.sleep(120); winStart = System.currentTimeMillis(); winBytes = 0; continue; }
                    n = in.read(buf, 0, (int) Math.min(buf.length, to - pos + 1));
                    if (n < 0) break;
                    raf.position(pos);
                    raf.write(java.nio.ByteBuffer.wrap(buf, 0, n));
                    pos += n;
                    segDone.set(segIdx, pos - segStart);
                    if (rescue) {
                        winBytes += n;
                        long now = System.currentTimeMillis();
                        long dt = now - winStart;
                        if (dt >= STALL_WINDOW_MS) {
                            if (pos <= to && winBytes * 1000L / dt < STALL_MIN_BPS) {
                                throw new StalledSegmentException();
                            }
                            winStart = now;
                            winBytes = 0;
                        }
                    }
                }
            }
        } finally {
            conn.disconnect();
        }
    }

    private long probeSize(String[] routes, String rawUrl) {
        for (String r : routes) {
            HttpURLConnection conn = null;
            try {
                conn = openRangeConnection(r + rawUrl, 0, 0);
                if (conn.getResponseCode() == 206) {
                    String cr = conn.getHeaderField("Content-Range");
                    if (cr != null && cr.indexOf('/') >= 0) {
                        return Long.parseLong(cr.substring(cr.lastIndexOf('/') + 1).trim());
                    }
                }
                long cl = conn.getContentLengthLong();
                if (cl > 0) return cl;
            } catch (Throwable ignored) {
            } finally {
                if (conn != null) conn.disconnect();
            }
        }
        return -1;
    }

    private void finishDownload(PublicApkFile.Output out, long size, String route) {
        PublicApkFile.markPublished(this);
        final String publicPath = out.path;
        final long finalDone = size;
        final boolean test = speedTestMode;
        speedTestMode = false;
        if (test) {
            ui(() -> {
                percentText.setText("100%");
                progressFill.setLayoutParams(new FrameLayout.LayoutParams(-1, -1));
                detailText.setText("测速完成 · " + humanSize(finalDone));
                pathText.setText("保存位置：" + publicPath);
                speedText.setText("");
                routeText.setText("线路：" + route);
                pauseBtn.setEnabled(false);
                actionBtn.setEnabled(true);
            });
            ui(() -> {
                statusTitle.setText("测速完成");
                statusSub.setText("已验证高速下载，未安装此包\n安装包：" + publicPath);
                actionBtn.setText("重新检测");
                actionBtn.setOnClickListener(v -> { if (!busy) check(true); });
                toast("测速完成 · " + humanSize(finalDone) + " · " + route);
            });
            return;
        }
        ui(() -> {
            percentText.setText("100%");
            progressFill.setLayoutParams(new FrameLayout.LayoutParams(-1, -1));
            detailText.setText("下载完成 · " + humanSize(finalDone));
            pathText.setText("保存位置：" + publicPath);
            speedText.setText("");
            routeText.setText("线路：" + route);
            pauseBtn.setEnabled(false);
            actionBtn.setEnabled(true);
        });
        installApk(out.file);
    }

    /**
     * Real-throughput probe: pull a 512KB Range sample from each node and rank by actual
     * bytes/second. A 1KB latency probe picked gh-proxy.cc (low ping, then 410 B/s tail);
     * sustained throughput is what matters. Cached in SP; dead nodes are skipped, slow
     * nodes stay in the ranking as later degrade fallbacks. No scoring/throttling is
     * applied during download itself.
     */
    private static final long PROBE_BYTES = 512 * 1024L;
    private static final long PROBE_MS = 3500L;

    private ProbeResult probeRoutes(String rawUrl) {
        final long[] bps = new long[MIRRORS.length];
        android.content.SharedPreferences sp =
                getSharedPreferences("andmios-route-bps", android.content.Context.MODE_PRIVATE);
        for (int i = 0; i < MIRRORS.length; i++) bps[i] = sp.getLong("bps_" + i, 0L);
        Thread[] ts = new Thread[MIRRORS.length];
        for (int i = 0; i < MIRRORS.length; i++) {
            final int idx = i;
            ts[i] = new Thread(() -> {
                HttpURLConnection conn = null;
                long t0 = System.currentTimeMillis();
                try {
                    conn = openRangeConnection(MIRRORS[idx] + rawUrl, 0, PROBE_BYTES - 1);
                    int code = conn.getResponseCode();
                    if (code != 200 && code != 206) { bps[idx] = 0; sp.edit().remove("bps_" + idx).apply(); return; }
                    long got = 0;
                    try (InputStream in = conn.getInputStream()) {
                        byte[] b = new byte[16384];
                        int n;
                        while (got < PROBE_BYTES && System.currentTimeMillis() - t0 < PROBE_MS
                                && (n = in.read(b)) > 0) got += n;
                    }
                    if (got < 16384) { bps[idx] = 0; sp.edit().remove("bps_" + idx).apply(); return; }
                    long ms = Math.max(1, System.currentTimeMillis() - t0);
                    long rate = got * 1000L / ms;
                    bps[idx] = rate;
                    sp.edit().putLong("bps_" + idx, rate).apply();
                } catch (Throwable ignored) {
                    bps[idx] = 0;
                } finally {
                    if (conn != null) conn.disconnect();
                }
            }, "probe-" + idx);
            ts[i].start();
        }
        for (Thread t : ts) {
            try { t.join(PROBE_MS + 800); } catch (InterruptedException ignored) { }
        }
        List<Integer> ok = new ArrayList<>();
        for (int i = 0; i < MIRRORS.length; i++) if (bps[i] > 0) ok.add(i);
        ok.sort((a, b) -> {
            boolean da = TextUtils.isEmpty(MIRRORS[a]), db = TextUtils.isEmpty(MIRRORS[b]);
            if (da != db) return da ? 1 : -1; // direct GitHub CDN is always last fallback
            return Long.compare(bps[b], bps[a]); // highest sustained throughput first
        });
        String[] urls = new String[ok.size()];
        for (int i = 0; i < ok.size(); i++) urls[i] = MIRRORS[ok.get(i)];
        return new ProbeResult(urls);
    }

    private void updateProgress(long done, long total, long bps, String route) {
        int pct = total > 0 ? (int) Math.min(99, done * 100 / total) : 0;
        percentText.setText(pct + "%");
        int barW = barBox.getWidth() > 0 ? barBox.getWidth() : getResources().getDisplayMetrics().widthPixels - dp(84);
        progressFill.setLayoutParams(new FrameLayout.LayoutParams(
                total > 0 ? (int) (barW * pct / 100f) : dp(40), -1));
        detailText.setText(humanSize(done) + (total > 0 ? " / " + humanSize(total) : "")
                + (total > 0 && bps > 0 ? " · 剩余 " + eta(done, total, bps) : ""));
        speedText.setText(bps > 0 ? "速度 " + humanSize(bps) + "/s" : "连接中…");
        routeText.setText("线路：" + route);
    }

    private void failDownload(String msg) {
        busy = false;
        actionBtn.setEnabled(true);
        actionBtn.setText("重试下载");
        actionBtn.setOnClickListener(v -> { if (!busy) startDownload(); });
        statusSub.setText(msg);
        toast(msg);
    }

    private void cancelDone() {
        busy = false;
        progressShell.setVisibility(View.GONE);
        statusTitle.setText("已取消下载");
        actionBtn.setEnabled(true);
        actionBtn.setText("立即更新");
        actionBtn.setOnClickListener(v -> { if (!busy) startDownload(); });
    }

    private void installApk(File apk) {
        if (apk == null || !apk.exists()) {
            askSystemInstall();
            return;
        }
        // Only devices without root use the system installer / unknown-app permission page.
        if (!hasRoot()) {
            askSystemInstall();
            return;
        }
        // Root device: silent install, never bounce the user to "install unknown apps".
        statusTitle.setText("正在安装更新…");
        statusSub.setText("已获取 root 权限，正在静默安装，请稍候");
        busy = true;
        actionBtn.setEnabled(false);
        Thread t = new Thread(() -> {
            RootResult res = rootInstall(apk);
            boolean ok = res != null && (res.code == 0 || res.out.toLowerCase(Locale.ROOT).contains("success"))
                    && !res.out.toLowerCase(Locale.ROOT).contains("failure")
                    && !res.out.toLowerCase(Locale.ROOT).contains("failed");
            ui(() -> {
                busy = false;
                actionBtn.setEnabled(true);
                if (ok) {
                    statusTitle.setText("安装完成");
                    statusSub.setText("更新已安装，可返回首页重新启动");
                    actionBtn.setText("重新开始检测");
                    actionBtn.setOnClickListener(v -> check(true));
                    toast("更新安装成功");
                } else {
                    String pathTmp;
                    try { pathTmp = PublicApkFile.findPublished(this).path; }
                    catch (Throwable e) { pathTmp = apk.getAbsolutePath(); }
                    final String path = pathTmp;
                    statusTitle.setText("root 静默安装未成功");
                    statusSub.setText("安装包已保存在：\n" + path
                            + "\n请用文件管理器打开安装（无需「安装未知应用」授权）");
                    actionBtn.setText("打开安装包所在目录");
                    actionBtn.setOnClickListener(v -> {
                        try {
                            Intent i = new Intent(Intent.ACTION_VIEW);
                            i.setDataAndType(ApkInstallProvider.uri(), "application/vnd.android.package-archive");
                            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_GRANT_READ_URI_PERMISSION);
                            i.setClipData(ClipData.newRawUri("", ApkInstallProvider.uri()));
                            startActivity(i);
                        } catch (Throwable ignored) {
                            toast("安装包：" + path);
                        }
                    });
                }
            });
        }, "andmios-install-update");
        worker = t;
        t.start();
    }

    /** Prompt the Android package installer directly, no root required. */
    private void askSystemInstall() {
        busy = false;
        actionBtn.setEnabled(true);
        String path = "公共目录 AndmiOS";
        try { path = PublicApkFile.findPublished(this).path; } catch (Throwable ignored) { }
        final String apkPath = path;
        statusTitle.setText("下载完成，请确认安装");
        statusSub.setText("安装包：" + apkPath + "\n请允许「安装未知应用」后确认安装");
        actionBtn.setText("用系统安装器");
        actionBtn.setOnClickListener(v -> openSystemInstaller());
        openSystemInstaller();
    }

    private void openSystemInstaller() {
        if (Build.VERSION.SDK_INT >= 26 && !getPackageManager().canRequestPackageInstalls()) {
            try {
                Intent permission = new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                        Uri.parse("package:" + getPackageName()));
                permission.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                startActivity(permission);
                statusSub.setText("请先允许 AndmiOS「安装未知应用」，返回后再次点「用系统安装器」");
                toast("请允许安装未知应用，然后返回重试");
            } catch (Throwable e) {
                showInstallHelp();
            }
            return;
        }
        try {
            Uri uri = ApkInstallProvider.uri();
            Intent i = new Intent(Intent.ACTION_VIEW);
            i.setDataAndType(uri, "application/vnd.android.package-archive");
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_GRANT_READ_URI_PERMISSION);
            i.setClipData(ClipData.newRawUri("", uri));
            if (i.resolveActivity(getPackageManager()) == null) throw new IllegalStateException("no package installer");
            startActivity(i);
        } catch (Throwable e) {
            android.util.Log.w(TAG, "cannot open system installer", e);
            showInstallHelp();
        }
    }

    private void showInstallHelp() {
        String path;
        try { path = PublicApkFile.findPublished(this).path; } catch (Throwable ignored) { path = "/sdcard/AndmiOS/AndmiOS-update.apk"; }
        statusTitle.setText("请手动安装更新");
        statusSub.setText("系统安装器未能打开。安装包已保存在：\n" + path + "\n请用文件管理器打开该 APK 安装。");
        new AlertDialog.Builder(this)
                .setTitle("找不到系统安装器")
                .setMessage("安装包没有被删除，保存在公共目录：\n" + path
                        + "\n\n请允许 AndmiOS「安装未知应用」后重试，或用文件管理器打开 APK。")
                .setPositiveButton("用系统安装器", (d, w) -> openSystemInstaller())
                .setNegativeButton("关闭", null)
                .show();
    }

    /** Root probe with a generous timeout; only cache positive results so a pending
     *  Magisk grant prompt can still succeed on the next attempt. */
    private static Boolean sRootAvailable = null;
    private static boolean hasRoot() {
        if (Boolean.TRUE.equals(sRootAvailable)) return true;
        Process p = null;
        try {
            p = new ProcessBuilder("su", "-c", "id").redirectErrorStream(true).start();
            StringBuilder sb = new StringBuilder();
            try (BufferedReader r = new BufferedReader(new InputStreamReader(p.getInputStream()))) {
                String line;
                while ((line = r.readLine()) != null) sb.append(line);
            }
            boolean done = p.waitFor(8, TimeUnit.SECONDS);
            String out = sb.toString();
            if (done && (out.contains("uid=0") || out.contains("root"))) {
                sRootAvailable = true;
                return true;
            }
            return false;
        } catch (Throwable e) {
            return false;
        } finally {
            if (p != null) try { p.destroy(); } catch (Throwable ignored) {}
        }
    }

    private static final class RootResult {
        final int code;
        final String out;
        RootResult(int code, String out) { this.code = code; this.out = out; }
    }

    /** Stage the public-directory APK to a root-local path before pm install:
     *  some ROMs refuse to install directly from /sdcard even as root. */
    private RootResult rootInstall(File apk) {
        String staged = "/data/local/tmp/andmios-install-staging.apk";
        String cmd = "cp -f '" + apk.getAbsolutePath() + "' " + staged
                + " && chmod 0644 " + staged
                + " && pm install -r -d " + staged
                + " ; rc=$?; rm -f " + staged + "; exit $rc";
        return runRootEx(cmd, 180);
    }

    private RootResult runRootEx(String cmd, long timeoutSec) {
        Process p = null;
        try {
            p = new ProcessBuilder("su", "-c", cmd).redirectErrorStream(true).start();
            StringBuilder sb = new StringBuilder();
            try (BufferedReader r = new BufferedReader(new InputStreamReader(p.getInputStream()))) {
                String line;
                while ((line = r.readLine()) != null) sb.append(line).append('\n');
            }
            if (!p.waitFor(timeoutSec, TimeUnit.SECONDS)) {
                p.destroy();
                return new RootResult(-1, "timeout");
            }
            return new RootResult(p.exitValue(), sb.toString().trim());
        } catch (Throwable e) {
            return new RootResult(-1, "root error: " + (e.getMessage() == null ? e.toString() : e.getMessage()));
        } finally {
            if (p != null) try { p.destroy(); } catch (Throwable ignored) {}
        }
    }

    private void ui(Runnable r) { runOnUiThread(() -> { if (!isFinishing() && !isDestroyed()) r.run(); }); }

    private void toast(String s) { Toast.makeText(this, s, Toast.LENGTH_SHORT).show(); }

    private static String humanSize(long bytes) {
        if (bytes < 1024) return bytes + " B";
        double v = bytes;
        String[] u = {"KB", "MB", "GB"};
        int i = -1;
        while (v >= 1024 && i < u.length - 1) { v /= 1024; i++; }
        return String.format(Locale.ROOT, "%.1f %s", v, u[i]);
    }

    private static String eta(long done, long total, long bps) {
        if (bps <= 0 || total <= done) return "--";
        long s = (total - done) / bps;
        if (s < 60) return s + " 秒";
        return (s / 60) + " 分 " + (s % 60) + " 秒";
    }

    private static byte[] readAll(File f) {
        try (InputStream in = new java.io.FileInputStream(f)) {
            java.io.ByteArrayOutputStream bo = new java.io.ByteArrayOutputStream();
            byte[] b = new byte[4096]; int n;
            while ((n = in.read(b)) > 0) bo.write(b, 0, n);
            return bo.toByteArray();
        } catch (Throwable e) { return new byte[0]; }
    }

    // ---------- lightweight GitHub Release API (no third-party deps) ----------

    static Release fetchLatest() {
        // Query all API routes concurrently and take the first valid JSON (fastest wins).
        final String[] apis = {
                "https://gh-proxy.com/" + REPO_API,
                "https://gh-proxy.org/" + REPO_API,
                "https://gh-proxy.cc/" + REPO_API,
                REPO_API
        };
        final java.util.concurrent.atomic.AtomicReference<String> result =
                new java.util.concurrent.atomic.AtomicReference<>(null);
        Thread[] ts = new Thread[apis.length];
        for (int i = 0; i < apis.length; i++) {
            final String url = apis[i];
            ts[i] = new Thread(() -> {
                try {
                    String j = get(url, 4500);
                    if (j != null && j.contains("\"tag_name\"")) result.compareAndSet(null, j);
                } catch (Throwable ignored) { }
            }, "andmios-api-" + i);
            ts[i].start();
        }
        for (Thread t : ts) {
            try { t.join(5000); } catch (InterruptedException ignored) { }
            if (result.get() != null) break;
        }
        String json = result.get();
        if (json == null) return null;
        try {
            Release r = new Release();
            r.tag = stringField(json, "tag_name");
            r.name = stringField(json, "name");
            r.body = unescape(stringField(json, "body"));
            int a = json.indexOf("\"assets\"");
            if (a >= 0) {
                String arr = json.substring(a);
                int first = arr.indexOf('[');
                int end = arr.indexOf(']', first);
                if (first >= 0 && end > first) {
                    String assets = arr.substring(first, end + 1);
                    // prefer .apk asset
                    String[] objs = assets.split("\\}\\s*,\\s*\\{");
                    for (String o : objs) {
                        String u = stringField(o, "browser_download_url");
                        if (u.endsWith(".apk")) {
                            r.downloadUrl = u;
                            String sz = numberField(o, "size");
                            if (!TextUtils.isEmpty(sz)) r.size = Long.parseLong(sz);
                            break;
                        }
                    }
                }
            }
            return TextUtils.isEmpty(r.tag) ? null : r;
        } catch (Throwable e) { return null; }
    }

    private static String get(String url, int timeout) throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        c.setConnectTimeout(timeout);
        c.setReadTimeout(timeout);
        c.setInstanceFollowRedirects(true);
        c.setRequestProperty("Accept", "application/vnd.github+json");
        c.setRequestProperty("User-Agent", "AndmiOS-Updater");
        c.connect();
        try (InputStream in = c.getInputStream()) {
            java.io.ByteArrayOutputStream bo = new java.io.ByteArrayOutputStream();
            byte[] b = new byte[8192]; int n;
            while ((n = in.read(b)) > 0) bo.write(b, 0, n);
            return bo.toString("UTF-8");
        } finally { c.disconnect(); }
    }

    private static String stringField(String json, String key) {
        String needle = "\"" + key + "\"";
        int i = json.indexOf(needle);
        if (i < 0) return "";
        int c = json.indexOf(':', i + needle.length());
        if (c < 0) return "";
        int q = json.indexOf('"', c + 1);
        if (q < 0) return "";
        int q2 = q + 1;
        while (q2 < json.length()) {
            char ch = json.charAt(q2);
            if (ch == '\\') { q2 += 2; continue; }
            if (ch == '"') return json.substring(q + 1, q2);
            q2++;
        }
        return "";
    }

    private static String numberField(String json, String key) {
        String needle = "\"" + key + "\"";
        int i = json.indexOf(needle);
        if (i < 0) return "";
        int c = json.indexOf(':', i + needle.length());
        if (c < 0) return "";
        int s = c + 1;
        while (s < json.length() && Character.isWhitespace(json.charAt(s))) s++;
        int e = s;
        while (e < json.length() && Character.isDigit(json.charAt(e))) e++;
        return e > s ? json.substring(s, e) : "";
    }

    private static String unescape(String s) {
        if (s == null || s.indexOf('\\') < 0) return s == null ? "" : s;
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c != '\\' || i + 1 >= s.length()) { b.append(c); continue; }
            char n = s.charAt(++i);
            switch (n) {
                case 'n': b.append('\n'); break;
                case 'r': b.append('\r'); break;
                case 't': b.append('\t'); break;
                case '"': b.append('"'); break;
                case '\\': b.append('\\'); break;
                case '/': b.append('/'); break;
                case 'u':
                    if (i + 4 < s.length()) {
                        try { b.append((char) Integer.parseInt(s.substring(i + 1, i + 5), 16)); i += 4; }
                        catch (Throwable e) { b.append(n); }
                    } else b.append(n);
                    break;
                default: b.append(n);
            }
        }
        return b.toString();
    }
}
