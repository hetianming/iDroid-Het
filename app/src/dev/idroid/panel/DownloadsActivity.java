// SPDX-License-Identifier: GPL-3.0-or-later
package dev.idroid.panel;

import android.app.Activity;
import android.app.AlertDialog;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;

/**
 * Standalone download-manager screen for the App Store. Lists every task with live speed,
 * transferred/total size and estimated remaining time, and offers per-file actions
 * (pause / resume / retry / cancel / install / remove / details). Backed by
 * {@link StoreDownloader}, so downloads continue while this screen is closed.
 */
public final class DownloadsActivity extends Activity implements StoreDownloader.Listener {

    private int BG, SURFACE, CARD_STROKE, LABEL, SECONDARY, BLUE, GREEN, RED, ON_COLOR;

    private LinearLayout list;
    private final Handler handler = new Handler();
    private final Runnable ticker = new Runnable() {
        public void run() { render(); handler.postDelayed(this, 700); }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        if (Build.VERSION.SDK_INT >= 21) {
            getWindow().setStatusBarColor(resolveColor(R.color.home_bg));
            boolean dark = (getResources().getConfiguration().uiMode
                    & android.content.res.Configuration.UI_MODE_NIGHT_MASK)
                    == android.content.res.Configuration.UI_MODE_NIGHT_YES;
            int flags = View.SYSTEM_UI_FLAG_LAYOUT_STABLE;
            if (!dark && Build.VERSION.SDK_INT >= 23)
                flags |= View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR;
            getWindow().getDecorView().setSystemUiVisibility(flags);
        }
        palette();
        StoreDownloader.get().init(this);

        int side = dp(18);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(BG);

        TextView title = new TextView(this);
        title.setText(R.string.store_downloads_title);
        title.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 30);
        title.setTypeface(Typeface.create(Typeface.DEFAULT, Typeface.BOLD));
        title.setTextColor(LABEL);
        title.setPadding(side, dp(34), side, dp(6));
        root.addView(title);

        TextView sub = new TextView(this);
        sub.setText(R.string.store_dl_subtitle);
        sub.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 12.5f);
        sub.setTextColor(SECONDARY);
        sub.setPadding(side, 0, side, dp(12));
        root.addView(sub);

        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        list = new LinearLayout(this);
        list.setOrientation(LinearLayout.VERTICAL);
        list.setPadding(side, dp(4), side, dp(26));
        scroll.addView(list, new ViewGroup.LayoutParams(-1, -2));
        root.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1f));

        setContentView(root);
    }

    @Override
    protected void onResume() {
        super.onResume();
        StoreDownloader.get().addListener(this);
        render();
        handler.postDelayed(ticker, 700);
    }

    @Override
    protected void onPause() {
        super.onPause();
        StoreDownloader.get().removeListener(this);
        handler.removeCallbacks(ticker);
    }

    @Override
    public void onChanged() { render(); }

    private void palette() {
        BG = resolveColor(R.color.home_bg);
        SURFACE = resolveColor(R.color.home_card);
        CARD_STROKE = resolveColor(R.color.home_card_stroke);
        LABEL = resolveColor(R.color.home_label);
        SECONDARY = resolveColor(R.color.home_secondary);
        BLUE = resolveColor(R.color.home_blue);
        GREEN = resolveColor(R.color.home_green);
        RED = 0xFFFF453A;
        ON_COLOR = resolveColor(R.color.home_on_color);
    }

    private int resolveColor(int res) {
        if (Build.VERSION.SDK_INT >= 23) return getResources().getColor(res, getTheme());
        //noinspection deprecation
        return getResources().getColor(res);
    }

    private int dp(float v) {
        return Math.round(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v,
                getResources().getDisplayMetrics()));
    }

    private void render() {
        if (list == null) return;
        list.removeAllViews();
        java.util.List<StoreDownloader.Task> tasks = StoreDownloader.get().tasks();
        if (tasks.isEmpty()) {
            TextView empty = new TextView(this);
            empty.setText(R.string.store_downloads_empty);
            empty.setTextColor(SECONDARY);
            empty.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 14);
            empty.setGravity(Gravity.CENTER);
            empty.setPadding(0, dp(60), 0, 0);
            list.addView(empty);
            return;
        }
        for (StoreDownloader.Task t : tasks) list.addView(row(t));
    }

    private View row(final StoreDownloader.Task t) {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        GradientDrawable bg = new GradientDrawable();
        bg.setShape(GradientDrawable.RECTANGLE);
        bg.setColor(SURFACE);
        bg.setCornerRadius(dp(14));
        bg.setStroke(dp(1), CARD_STROKE);
        card.setBackground(bg);
        card.setPadding(dp(14), dp(12), dp(14), dp(12));
        LinearLayout.LayoutParams cp = new LinearLayout.LayoutParams(-1, -2);
        cp.bottomMargin = dp(12);
        card.setLayoutParams(cp);

        LinearLayout top = new LinearLayout(this);
        top.setOrientation(LinearLayout.HORIZONTAL);
        top.setGravity(Gravity.CENTER_VERTICAL);

        ImageView icon = new ImageView(this);
        icon.setImageBitmap(letterIcon(t.name));
        icon.setLayoutParams(new LinearLayout.LayoutParams(dp(42), dp(42)));
        top.addView(icon);

        LinearLayout meta = new LinearLayout(this);
        meta.setOrientation(LinearLayout.VERTICAL);
        meta.setLayoutParams(new LinearLayout.LayoutParams(0, -2, 1f));
        meta.setPadding(dp(10), 0, dp(6), 0);

        TextView name = new TextView(this);
        name.setText(t.name);
        name.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 14);
        name.setTypeface(Typeface.create(Typeface.DEFAULT, Typeface.BOLD));
        name.setTextColor(LABEL);
        name.setSingleLine(true);
        name.setEllipsize(android.text.TextUtils.TruncateAt.MIDDLE);
        meta.addView(name);

        TextView status = new TextView(this);
        status.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 11.5f);
        status.setTextColor(statusColor(t.status));
        status.setText(statusText(t));
        meta.addView(status);
        top.addView(meta);
        card.addView(top);

        // Detail line: speed · transferred/total · remaining time
        TextView detail = new TextView(this);
        detail.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 11);
        detail.setTextColor(SECONDARY);
        detail.setPadding(dp(52), dp(4), 0, 0);
        detail.setText(detailText(t));
        card.addView(detail);

        if (t.status == StoreDownloader.ST_DOWNLOADING || t.status == StoreDownloader.ST_QUEUED
                || t.status == StoreDownloader.ST_PAUSED) {
            ProgressBar bar = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
            bar.setMax(10000);
            int pct = t.total > 0 ? (int) (t.done * 10000 / t.total) : 0;
            bar.setProgress(pct);
            LinearLayout.LayoutParams bp = new LinearLayout.LayoutParams(-1, dp(6));
            bp.topMargin = dp(8);
            bar.setLayoutParams(bp);
            card.addView(bar);
        }

        LinearLayout actions = new LinearLayout(this);
        actions.setOrientation(LinearLayout.HORIZONTAL);
        actions.setGravity(Gravity.END);
        LinearLayout.LayoutParams ap = new LinearLayout.LayoutParams(-1, -2);
        ap.topMargin = dp(10);
        actions.setLayoutParams(ap);

        switch (t.status) {
            case StoreDownloader.ST_DOWNLOADING:
            case StoreDownloader.ST_QUEUED:
                actions.addView(action(getString(R.string.store_dl_pause), SECONDARY, v -> StoreDownloader.get().pause(t)));
                actions.addView(action(getString(R.string.store_cancel), RED, v -> StoreDownloader.get().cancel(t)));
                break;
            case StoreDownloader.ST_PAUSED:
                actions.addView(action(getString(R.string.store_dl_resume), BLUE, v -> StoreDownloader.get().resume(t)));
                actions.addView(action(getString(R.string.store_dl_retry), SECONDARY, v -> StoreDownloader.get().retry(t)));
                actions.addView(action(getString(R.string.store_dl_remove), RED, v -> confirmRemove(t)));
                break;
            case StoreDownloader.ST_DONE:
                if (t.file != null && new File(t.file).exists()) {
                    actions.addView(action(getString(R.string.store_dl_install), BLUE, v -> {
                        StoreDownloader.get().install(t);
                        toast(R.string.store_queued);
                    }));
                }
                actions.addView(action(getString(R.string.store_dl_details), SECONDARY, v -> showDetails(t)));
                actions.addView(action(getString(R.string.store_dl_remove), RED, v -> confirmRemove(t)));
                break;
            case StoreDownloader.ST_FAILED:
            case StoreDownloader.ST_CANCELED:
                actions.addView(action(getString(R.string.store_dl_retry), BLUE, v -> StoreDownloader.get().retry(t)));
                actions.addView(action(getString(R.string.store_dl_remove), RED, v -> confirmRemove(t)));
                break;
        }
        card.addView(actions);
        return card;
    }

    private String statusText(StoreDownloader.Task t) {
        switch (t.status) {
            case StoreDownloader.ST_DOWNLOADING: return getString(R.string.store_dl_downloading_pct, pct(t));
            case StoreDownloader.ST_PAUSED: return getString(R.string.store_dl_paused);
            case StoreDownloader.ST_DONE: return getString(R.string.store_dl_done);
            case StoreDownloader.ST_FAILED: return getString(R.string.store_dl_failed)
                    + (t.error == null || t.error.isEmpty() ? "" : " · " + t.error);
            case StoreDownloader.ST_CANCELED: return getString(R.string.store_dl_canceled);
            default: return getString(R.string.store_loading);
        }
    }

    private int pct(StoreDownloader.Task t) {
        return t.total > 0 ? (int) (t.done * 100 / t.total) : 0;
    }

    private String detailText(StoreDownloader.Task t) {
        String size = StoreDownloader.humanSize(t.done) + " / "
                + (t.total > 0 ? StoreDownloader.humanSize(t.total) : "?");
        if (t.status == StoreDownloader.ST_DOWNLOADING) {
            String eta = getString(R.string.store_dl_eta, StoreDownloader.humanEta(t.total - t.done, t.speed));
            return StoreDownloader.humanSpeed(t.speed) + "   ·   " + size + "   ·   " + eta;
        }
        if (t.status == StoreDownloader.ST_DONE) {
            return size;
        }
        return size;
    }

    private int statusColor(int status) {
        switch (status) {
            case StoreDownloader.ST_DONE: return GREEN;
            case StoreDownloader.ST_FAILED: case StoreDownloader.ST_CANCELED: return RED;
            default: return SECONDARY;
        }
    }

    private void showDetails(StoreDownloader.Task t) {
        String msg = getString(R.string.store_dl_detail_size) + ": " + StoreDownloader.humanSize(t.done) + "\n"
                + getString(R.string.store_dl_detail_path) + ": " + (t.file == null ? "-" : t.file);
        new AlertDialog.Builder(this)
                .setTitle(t.name)
                .setMessage(msg)
                .setPositiveButton(R.string.store_detail_close, null)
                .show();
    }

    private void confirmRemove(final StoreDownloader.Task t) {
        new AlertDialog.Builder(this)
                .setTitle(R.string.store_downloads_title)
                .setMessage(R.string.store_dl_remove_confirm)
                .setPositiveButton(R.string.store_yes, (d, w) -> StoreDownloader.get().remove(t))
                .setNegativeButton(R.string.store_no, null)
                .show();
    }

    private TextView action(String text, int color, View.OnClickListener click) {
        TextView t = new TextView(this);
        t.setText(text);
        t.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 12);
        t.setTextColor(color);
        t.setTypeface(Typeface.create(Typeface.DEFAULT, Typeface.BOLD));
        t.setPadding(dp(12), dp(6), dp(12), dp(6));
        GradientDrawable g = new GradientDrawable();
        g.setShape(GradientDrawable.RECTANGLE);
        g.setColor(withAlpha(color, 0.12f));
        g.setCornerRadius(dp(14));
        t.setBackground(g);
        t.setClickable(true);
        t.setOnClickListener(click);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, -2);
        lp.leftMargin = dp(8);
        t.setLayoutParams(lp);
        return t;
    }

    private Bitmap letterIcon(String name) {
        int size = dp(42);
        Bitmap bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(bmp);
        GradientDrawable g = new GradientDrawable();
        g.setShape(GradientDrawable.RECTANGLE);
        g.setCornerRadius(size * 0.23f);
        int hue = Math.abs((name == null ? "A" : name).hashCode()) % 360;
        g.setColor(Color.HSVToColor(new float[]{hue, 0.45f, 0.72f}));
        g.setBounds(0, 0, size, size);
        g.draw(c);
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setColor(Color.WHITE);
        p.setTextAlign(Paint.Align.CENTER);
        p.setTextSize(size * 0.5f);
        p.setTypeface(Typeface.create(Typeface.DEFAULT, Typeface.BOLD));
        String ch = (name == null || name.isEmpty()) ? "?" : name.substring(0, 1);
        c.drawText(ch, size / 2f, size / 2f + size * 0.18f, p);
        return bmp;
    }

    private int withAlpha(int color, float a) {
        return Color.argb((int) (Color.alpha(color) * a), Color.red(color),
                Color.green(color), Color.blue(color));
    }

    private void toast(int res) { Toast.makeText(this, res, Toast.LENGTH_SHORT).show(); }
}
