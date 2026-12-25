// SPDX-License-Identifier: GPL-3.0-or-later
package dev.idroid.panel;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Rect;
import android.graphics.Typeface;
import android.graphics.drawable.BitmapDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.text.InputType;
import android.util.LruCache;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.GridView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * App Store — an iOS App Store-style catalogue of IPA apps that can be downloaded and
 * installed straight into iDroid's iOS. Added on top of the official tree.
 *
 * Data sources:
 *  - a built-in curated catalogue of stable, verified public IPA direct links;
 *  - user-added AltStore / SideStore format JSON sources (persisted in prefs).
 * Nothing here alters the official sources; it is an additive Activity + entry point.
 */
public final class StoreActivity extends Activity {

    // ---- semantic palette (resolved from values / values-night) ----
    private int BG, CARD, CARD_STROKE, LABEL, SECONDARY, TERTIARY, SEPARATOR;
    private int BLUE, GREEN, INDIGO, ON_COLOR;

    private final ExecutorService io = Executors.newFixedThreadPool(4);
    private final LruCache<String, Bitmap> iconCache = new LruCache<>(120);

    private final List<App> allApps = new ArrayList<>();
    private final List<App> filtered = new ArrayList<>();
    private final List<String> sources = new ArrayList<>();
    private String query = "";
    private int tab = TAB_FEATURED;

    private static final int TAB_FEATURED = 0, TAB_APPS = 1, TAB_SEARCH = 2, TAB_SOURCES = 3,
            TAB_DOWNLOADS = 4;

    private static final String PREFS = "store_prefs";
    private static final String KEY_SOURCES = "sources_json";
    private static final String KEY_DOWNLOADS = "downloads_json";

    // Built-in sources (verified reachable, AltStore/SideStore JSON format).
    private static final String[] BUILTIN_SOURCES = {
            "https://apps.sidestore.io/",
            "https://raw.githubusercontent.com/The-Brotherhood-of-SCU/Bugaoshan-sidestore/main/stable.json",
            "https://raw.githubusercontent.com/jaunce/Feather/main/app-repo.json"
    };

    private LinearLayout content;      // scrollable page body
    private TextView[] tabViews = new TextView[5];

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        if (Build.VERSION.SDK_INT >= 21) {
            getWindow().setStatusBarColor(Color.TRANSPARENT);
            boolean dark = (getResources().getConfiguration().uiMode
                    & android.content.res.Configuration.UI_MODE_NIGHT_MASK)
                    == android.content.res.Configuration.UI_MODE_NIGHT_YES;
            int flags = View.SYSTEM_UI_FLAG_LAYOUT_STABLE | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN;
            // Light background needs dark status-bar glyphs, otherwise the clock /
            // signal / battery (white) are invisible against the pale surface.
            if (!dark && Build.VERSION.SDK_INT >= 23)
                flags |= View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR;
            getWindow().getDecorView().setSystemUiVisibility(flags);
        }
        palette();
        loadSources();
        StoreDownloader.get().init(this);
        buildBuiltinCatalogue();
        buildUi();
        renderTab();
        refreshSourcesAsync();
    }

    private void palette() {
        BG = resolveColor(R.color.home_bg);
        CARD = resolveColor(R.color.home_card);
        CARD_STROKE = resolveColor(R.color.home_card_stroke);
        LABEL = resolveColor(R.color.home_label);
        SECONDARY = resolveColor(R.color.home_secondary);
        TERTIARY = resolveColor(R.color.home_tertiary);
        SEPARATOR = resolveColor(R.color.home_separator);
        BLUE = resolveColor(R.color.home_blue);
        GREEN = resolveColor(R.color.home_green);
        INDIGO = resolveColor(R.color.home_indigo);
        ON_COLOR = resolveColor(R.color.home_on_color);
    }

    private int resolveColor(int res) {
        if (Build.VERSION.SDK_INT >= 23) return getResources().getColor(res, getTheme());
        return getResources().getColor(res);
    }

    private int dp(float v) {
        return Math.round(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v,
                getResources().getDisplayMetrics()));
    }

    // =====================================================================
    // Data model + built-in catalogue
    // =====================================================================

    static final class App {
        String name, bundleId, developer, desc, iconUrl, downloadUrl;
        long size;
        String category;
        boolean featured;

        App(String name, String bundleId, String developer, String desc,
            String iconUrl, String downloadUrl, long size, String category, boolean featured) {
            this.name = name; this.bundleId = bundleId; this.developer = developer;
            this.desc = desc; this.iconUrl = iconUrl; this.downloadUrl = downloadUrl;
            this.size = size; this.category = category; this.featured = featured;
        }
    }

    private void buildBuiltinCatalogue() {
        allApps.clear();
        String base = "https://github.com/xiyan-99/ipa/releases/download/ipa/";
        // Stable GitHub Releases direct links (verified). Domestic-friendly apps first.
        // Sizes are the real Content-Length so the download manager can show accurate progress.
        allApps.add(new App("哔哩哔哩", "tv.danmaku.bili", "bilibili",
                "国内知名视频弹幕社区，动漫、影视、纪录片海量内容（去广告版）。",
                "", base + "bilibili_7.57.0_noAd.ipa", 182137150L, "media", true));
        allApps.add(new App("Infuse", "com.firecore.infuse", "Firecore",
                "强大的视频播放器，支持几乎所有视频格式与刮削海报墙。",
                "", base + "Infuse.Plus.8.2.7.ipa", 70383066L, "media", true));
        allApps.add(new App("Shadowrocket", "com. shadowrocket", "Shadowrocket",
                "网络工具，支持多协议代理与规则管理。",
                "", base + "Shadowrocket_2.2.72.ipa", 43777281L, "utilities", true));
        allApps.add(new App("Asspp", "com.asspp.app", "Asspp Team",
                "第三方应用商店，发现与安装更多精彩应用。",
                "", base + "Asspp_3.0.25.ipa", 10917639L, "utilities", true));
        allApps.add(new App("Dopamine", "com.opa334.Dopamine", "opa334",
                "越狱工具，支持 rootless 环境安装插件与增强。",
                "", base + "Dopamine.ipa", 53241819L, "utilities", false));
        allApps.add(new App("VidHub", "com.robovm.vidhub", "VidHub",
                "精美的影音播放与管理工具，支持相册与网盘媒体库。",
                "", base + "VidHub_2.1.3.ipa", 88621810L, "media", false));
        allApps.add(new App("Filza", "com.tigivera.filza", "TigiRivera",
                "强大的 iOS 文件管理器，浏览、解压、编辑系统文件。",
                "", base + "Filza_4.0.ipa", 14701877L, "utilities", false));
        allApps.add(new App("iBox", "com.ibox.app", "iBox",
                "多功能工具箱，集合常用系统增强与实用功能。",
                "", base + "iBox_2.3.8.ipa", 82408780L, "utilities", false));
        allApps.add(new App("起小去广告", "com.qishui.app", "qishui",
                "视频去广告与增强工具，提升观看体验。",
                "", base + "qishui_13.5.1_noad.ipa", 178564302L, "media", false));
        allApps.add(new App("TrollFools", "com.opa334.TrollFools", "opa334",
                "注入工具，为已安装应用注入插件与动态库。",
                "", base + "TrollFools_4.2-227.tipa", 6036848L, "utilities", false));
        allApps.add(new App("TrollSpeed", "com.opa334.TrollSpeed", "opa334",
                "轻量级网络测速与流量监控工具。",
                "", base + "TrollSpeed_1.12.1.tipa", 451840L, "utilities", false));
        allApps.add(new App("AppStoreTools", "com.appstore.tools", "AppStoreTools",
                "应用管理与实用工具集合。",
                "", base + "AppStoreTools_1.0.1.ipa", 3L * 1024 * 1024, "utilities", false));
        allApps.add(new App("UZ", "com.uz.app", "UZ",
                "轻量级实用工具，简洁高效。",
                "", base + "uz_1.6.66_.ipa", 6L * 1024 * 1024, "utilities", false));
        // Official sideloaders from their own stable releases.
        allApps.add(new App("SideStore", "com.SideStore.SideStore", "SideStore Team",
                "免电脑侧载商店，可安装并刷新 IPA。",
                "https://apps.sidestore.io/apps/sidestore/v0.1.1/icon.png",
                "https://github.com/SideStore/SideStore/releases/download/0.6.2/SideStore.ipa",
                25L * 1024 * 1024, "utilities", false));
    }

    // =====================================================================
    // Sources persistence + online parsing (AltStore / SideStore JSON)
    // =====================================================================

    private void loadSources() {
        sources.clear();
        try {
            SharedPreferences p = getSharedPreferences(PREFS, MODE_PRIVATE);
            String json = p.getString(KEY_SOURCES, "[]");
            JSONArray arr = new JSONArray(json);
            for (int i = 0; i < arr.length(); i++) sources.add(arr.getString(i));
        } catch (Exception ignored) { }
    }

    private void saveSources() {
        try {
            JSONArray arr = new JSONArray();
            for (String s : sources) arr.put(s);
            getSharedPreferences(PREFS, MODE_PRIVATE).edit()
                    .putString(KEY_SOURCES, arr.toString()).apply();
        } catch (Exception ignored) { }
    }

    /** Fetch all sources on a background thread and merge their apps into the catalogue. */
    private void refreshSourcesAsync() {
        io.execute(() -> {
            final Set<String> seen = new HashSet<>();
            synchronized (allApps) {
                for (App a : allApps) if (a.downloadUrl != null) seen.add(a.downloadUrl);
            }
            List<String> urls = new ArrayList<>();
            for (String s : BUILTIN_SOURCES) urls.add(s);
            synchronized (sources) { urls.addAll(sources); }

            for (String url : urls) {
                try {
                    String body = httpGet(url, 200_000);
                    if (body == null || body.length() < 2) continue;
                    JSONObject root = new JSONObject(body);
                    JSONArray apps = root.optJSONArray("apps");
                    if (apps == null) continue;
                    for (int i = 0; i < apps.length(); i++) {
                        JSONObject o = apps.optJSONObject(i);
                        if (o == null) continue;
                        String name = o.optString("name", "");
                        String dl = o.optString("downloadURL", "");
                        if (name.isEmpty() || dl.isEmpty()) continue;
                        synchronized (seen) {
                            if (seen.contains(dl)) continue;
                            seen.add(dl);
                        }
                        long size = o.optLong("size", 0);
                        String dev = o.optString("developerName", "");
                        String desc = o.optString("localizedDescription", "");
                        String icon = o.optString("iconURL", "");
                        String cat = categorize(name + " " + desc);
                        synchronized (allApps) {
                            allApps.add(new App(name, o.optString("bundleIdentifier", ""),
                                    dev, desc, icon, dl, size, cat, false));
                        }
                    }
                } catch (Exception ignored) { }
            }
            runOnUiThread(() -> { if (tab != TAB_SOURCES) renderTab(); });
        });
    }

    private String categorize(String s) {
        s = s.toLowerCase();
        if (s.contains("game") || s.contains("游戏")) return "games";
        if (s.contains("video") || s.contains("player") || s.contains("music")
                || s.contains("影音") || s.contains("视频") || s.contains("音乐")) return "media";
        return "utilities";
    }

    private String httpGet(String urlStr, int maxBytes) throws Exception {
        HttpURLConnection conn = (HttpURLConnection) new URL(urlStr).openConnection();
        conn.setConnectTimeout(12000);
        conn.setReadTimeout(20000);
        conn.setInstanceFollowRedirects(true);
        try {
            int code = conn.getResponseCode();
            if (code != 200) return null;
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            try (InputStream in = new BufferedInputStream(conn.getInputStream())) {
                byte[] buf = new byte[8192];
                int n, total = 0;
                while ((n = in.read(buf)) > 0) {
                    total += n;
                    if (total > maxBytes) break;
                    out.write(buf, 0, n);
                }
            }
            return new String(out.toByteArray(), "UTF-8");
        } finally {
            conn.disconnect();
        }
    }

    // =====================================================================
    // UI construction — iOS App Store style
    // =====================================================================

    private void buildUi() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(BG);
        int side = dp(18);
        // Edge-to-edge content: reserve the status bar / cutout height at the top so the
        // large title never renders underneath the status icons.
        root.setOnApplyWindowInsetsListener((v, insets) -> {
            int top;
            if (Build.VERSION.SDK_INT >= 30) {
                top = insets.getInsets(android.view.WindowInsets.Type.statusBars()).top;
                if (insets.getDisplayCutout() != null)
                    top = Math.max(top, insets.getDisplayCutout().getSafeInsetTop());
            } else {
                top = insets.getSystemWindowInsetTop();
                if (Build.VERSION.SDK_INT >= 28 && insets.getDisplayCutout() != null)
                    top = Math.max(top, insets.getDisplayCutout().getSafeInsetTop());
            }
            root.setPadding(0, top, 0, 0);
            return insets;
        });

        // Large title header.
        TextView title = new TextView(this);
        title.setText(R.string.store_title);
        title.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 34);
        title.setTypeface(Typeface.create(Typeface.DEFAULT, Typeface.BOLD));
        title.setTextColor(LABEL);
        title.setPadding(side, dp(16), side, dp(6));
        root.addView(title);

        // Search bar (its own tab reuses the same field).
        LinearLayout searchBar = new LinearLayout(this);
        searchBar.setOrientation(LinearLayout.HORIZONTAL);
        searchBar.setGravity(Gravity.CENTER_VERTICAL);
        GradientDrawable sbg = new GradientDrawable();
        sbg.setShape(GradientDrawable.RECTANGLE);
        sbg.setColor(withAlpha(SECONDARY, 0.16f));
        sbg.setCornerRadius(dp(11));
        searchBar.setBackground(sbg);
        searchBar.setPadding(dp(12), 0, dp(12), 0);
        LinearLayout.LayoutParams sbLp = new LinearLayout.LayoutParams(-1, dp(36));
        sbLp.leftMargin = side; sbLp.rightMargin = side; sbLp.topMargin = dp(8);
        searchBar.setLayoutParams(sbLp);

        ImageView mag = new ImageView(this);
        mag.setImageResource(android.R.drawable.ic_menu_search);
        mag.setColorFilter(SECONDARY);
        mag.setLayoutParams(new LinearLayout.LayoutParams(dp(18), dp(18)));
        searchBar.addView(mag);

        final EditText search = new EditText(this);
        search.setHint(R.string.store_search_hint);
        search.setHintTextColor(SECONDARY);
        search.setTextColor(LABEL);
        search.setBackgroundColor(Color.TRANSPARENT);
        search.setInputType(InputType.TYPE_CLASS_TEXT);
        search.setSingleLine(true);
        search.setLayoutParams(new LinearLayout.LayoutParams(0, -1, 1f));
        search.setPadding(dp(8), 0, 0, 0);
        searchBar.addView(search);
        root.addView(searchBar);

        final Runnable doSearch = () -> {
            query = search.getText().toString().trim();
            tab = TAB_SEARCH;
            updateTabs();
            renderTab();
        };
        search.setOnEditorActionListener((v, actionId, event) -> { doSearch.run(); return true; });
        search.setOnClickListener(v -> {
            if (tab != TAB_SEARCH) { tab = TAB_SEARCH; updateTabs(); renderTab(); }
        });
        // Live filter while typing in the Search tab.
        search.addTextChangedListener(new android.text.TextWatcher() {
            public void beforeTextChanged(CharSequence s, int a, int b, int c) { }
            public void onTextChanged(CharSequence s, int a, int b, int c) {
                if (tab == TAB_SEARCH) { query = s.toString().trim(); renderTab(); }
            }
            public void afterTextChanged(android.text.Editable s) { }
        });

        // Scrollable body.
        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setPadding(side, dp(14), side, dp(26));
        scroll.addView(content, new ViewGroup.LayoutParams(-1, -2));
        LinearLayout.LayoutParams scrollLp = new LinearLayout.LayoutParams(-1, 0, 1f);
        root.addView(scroll, scrollLp);

        // Bottom tab bar. Opaque background + hairline separator so scrolled content
        // never bleeds through / looks clipped behind the bar.
        LinearLayout tabs = new LinearLayout(this);
        tabs.setOrientation(LinearLayout.VERTICAL);
        tabs.setBackgroundColor(BG);
        View hairline = new View(this);
        hairline.setBackgroundColor(withAlpha(SEPARATOR, 1f));
        tabs.addView(hairline, new LinearLayout.LayoutParams(-1, 1));
        LinearLayout tabRow = new LinearLayout(this);
        tabRow.setOrientation(LinearLayout.HORIZONTAL);
        tabRow.setPadding(0, dp(6), 0, dp(10));
        int[] icons = { android.R.drawable.star_big_on, android.R.drawable.ic_menu_sort_by_size,
                android.R.drawable.ic_menu_search, android.R.drawable.ic_menu_manage,
                android.R.drawable.ic_menu_save };
        int[] labels = { R.string.store_tab_featured, R.string.store_tab_apps,
                R.string.store_tab_search, R.string.store_tab_sources,
                R.string.store_tab_downloads };
        for (int i = 0; i < 5; i++) {
            LinearLayout t = new LinearLayout(this);
            t.setOrientation(LinearLayout.VERTICAL);
            t.setGravity(Gravity.CENTER);
            t.setLayoutParams(new LinearLayout.LayoutParams(0, -2, 1f));
            t.setClickable(true);
            final int idx = i;
            t.setOnClickListener(v -> {
                if (idx == TAB_DOWNLOADS) {
                    // Downloads is now a standalone full-screen manager, not an inline tab.
                    startActivity(new Intent(this, DownloadsActivity.class));
                    return;
                }
                tab = idx; updateTabs(); renderTab();
            });

            ImageView iv = new ImageView(this);
            iv.setImageResource(icons[i]);
            iv.setColorFilter(SECONDARY);
            iv.setLayoutParams(new LinearLayout.LayoutParams(dp(22), dp(22)));
            t.addView(iv);

            TextView tv = new TextView(this);
            tv.setText(labels[i]);
            tv.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 10);
            tv.setTextColor(SECONDARY);
            tv.setGravity(Gravity.CENTER);
            t.addView(tv);
            tabViews[i] = tv;
            tabRow.addView(t);
        }
        tabs.addView(tabRow, new LinearLayout.LayoutParams(-1, -2));
        root.addView(tabs);
        updateTabs();
        setContentView(root);
    }

    private void updateTabs() {
        for (int i = 0; i < 5; i++) {
            if (tabViews[i] == null) continue;
            boolean on = (i == tab);
            tabViews[i].setTextColor(on ? BLUE : SECONDARY);
            tabViews[i].setTypeface(Typeface.create(Typeface.DEFAULT,
                    on ? Typeface.BOLD : Typeface.NORMAL));
        }
    }

    private void renderTab() {
        if (content == null) return;
        content.removeAllViews();
        switch (tab) {
            case TAB_FEATURED: renderFeatured(); break;
            case TAB_APPS: renderApps(); break;
            case TAB_SEARCH: renderSearch(); break;
            case TAB_SOURCES: renderSources(); break;
            case TAB_DOWNLOADS: break; // Downloads opens the standalone manager directly
        }
    }

    // ---- Featured tab: big hero card + horizontal-ish grid of featured apps ----
    private void renderFeatured() {
        TextView heading = sectionTitle(getString(R.string.store_featured_heading));
        content.addView(heading);
        TextView sub = new TextView(this);
        sub.setText(R.string.store_featured_sub);
        sub.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 13);
        sub.setTextColor(SECONDARY);
        sub.setPadding(0, 0, 0, dp(12));
        content.addView(sub);

        List<App> featured = new ArrayList<>();
        synchronized (allApps) {
            for (App a : allApps) if (a.featured) featured.add(a);
        }
        if (featured.isEmpty()) {
            TextView empty = new TextView(this);
            empty.setText(R.string.store_empty_featured);
            empty.setTextColor(SECONDARY);
            content.addView(empty);
            return;
        }
        // First featured app as a large hero card.
        App hero = featured.get(0);
        content.addView(heroCard(hero));
        content.addView(sectionTitle(getString(R.string.store_section_recommended)));
        for (int i = 0; i < featured.size(); i += 2) {
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setWeightSum(2);
            row.setLayoutParams(new LinearLayout.LayoutParams(-1, -2));
            row.addView(appTile(featured.get(i), 1f));
            if (i + 1 < featured.size()) row.addView(appTile(featured.get(i + 1), 1f));
            else row.addView(emptyTile(1f));
            content.addView(row);
        }
    }

    private View heroCard(App app) {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackground(cardBg());
        card.setPadding(dp(16), dp(16), dp(16), dp(16));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.bottomMargin = dp(16);
        card.setLayoutParams(lp);

        ImageView art = new ImageView(this);
        art.setLayoutParams(new LinearLayout.LayoutParams(-1, dp(120)));
        art.setScaleType(ImageView.ScaleType.FIT_CENTER);
        // No rectangular colour block behind the icon: a pale square frame looked
        // boxed-in and cheap. Keep it clean so the artwork floats like the App Store.
        loadIcon(app, art, dp(84));
        card.addView(art);

        TextView name = new TextView(this);
        name.setText(app.name);
        name.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 18);
        name.setTypeface(Typeface.create(Typeface.DEFAULT, Typeface.BOLD));
        name.setTextColor(LABEL);
        name.setPadding(0, dp(10), 0, 0);
        card.addView(name);

        TextView dev = new TextView(this);
        dev.setText(app.developer);
        dev.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 12);
        dev.setTextColor(SECONDARY);
        card.addView(dev);

        TextView desc = new TextView(this);
        desc.setText(app.desc);
        desc.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 12);
        desc.setTextColor(SECONDARY);
        desc.setMaxLines(2);
        desc.setPadding(0, dp(6), 0, dp(10));
        card.addView(desc);

        TextView get = getButton(app);
        get.setLayoutParams(new LinearLayout.LayoutParams(-1, dp(38)));
        card.addView(get);
        card.setOnClickListener(v -> showDetail(app));
        return card;
    }

    private View appTile(App app, float weight) {
        LinearLayout tile = new LinearLayout(this);
        tile.setOrientation(LinearLayout.VERTICAL);
        tile.setGravity(Gravity.CENTER_HORIZONTAL);
        tile.setBackground(cardBg());
        tile.setPadding(dp(10), dp(14), dp(10), dp(12));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, -2, weight);
        lp.leftMargin = dp(5); lp.rightMargin = dp(5); lp.bottomMargin = dp(10);
        tile.setLayoutParams(lp);

        ImageView icon = new ImageView(this);
        icon.setLayoutParams(new LinearLayout.LayoutParams(dp(56), dp(56)));
        icon.setScaleType(ImageView.ScaleType.FIT_CENTER);
        loadIcon(app, icon, dp(56));
        tile.addView(icon);

        TextView name = new TextView(this);
        name.setText(app.name);
        name.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 12);
        name.setTypeface(Typeface.create(Typeface.DEFAULT, Typeface.BOLD));
        name.setTextColor(LABEL);
        name.setGravity(Gravity.CENTER);
        name.setPadding(0, dp(6), 0, 2);
        name.setMaxLines(1);
        tile.addView(name);

        TextView dev = new TextView(this);
        dev.setText(app.developer);
        dev.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 10);
        dev.setTextColor(SECONDARY);
        dev.setGravity(Gravity.CENTER);
        dev.setMaxLines(1);
        tile.addView(dev);

        TextView get = getButton(app);
        get.setLayoutParams(new LinearLayout.LayoutParams(-1, dp(30)));
        LinearLayout.LayoutParams glp = (LinearLayout.LayoutParams) get.getLayoutParams();
        glp.topMargin = dp(8);
        get.setLayoutParams(glp);
        tile.addView(get);
        tile.setOnClickListener(v -> showDetail(app));
        return tile;
    }

    private View emptyTile(float weight) {
        View v = new View(this);
        v.setLayoutParams(new LinearLayout.LayoutParams(0, 1, weight));
        return v;
    }

    // ---- Apps tab: grouped sections as vertical app rows ----
    private void renderApps() {
        renderGroups(false);
    }

    private void renderSearch() {
        if (query.isEmpty()) {
            TextView hint = new TextView(this);
            hint.setText(R.string.store_search_hint);
            hint.setTextColor(SECONDARY);
            hint.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 14);
            hint.setPadding(0, dp(20), 0, 0);
            content.addView(hint);
            return;
        }
        List<App> res = new ArrayList<>();
        String q = query.toLowerCase();
        synchronized (allApps) {
            for (App a : allApps) {
                if ((a.name != null && a.name.toLowerCase().contains(q))
                        || (a.developer != null && a.developer.toLowerCase().contains(q))
                        || (a.desc != null && a.desc.toLowerCase().contains(q))
                        || (a.bundleId != null && a.bundleId.toLowerCase().contains(q))) res.add(a);
            }
        }
        if (res.isEmpty()) {
            TextView none = new TextView(this);
            none.setText(R.string.store_no_results);
            none.setTextColor(SECONDARY);
            none.setPadding(0, dp(20), 0, 0);
            content.addView(none);
            return;
        }
        content.addView(sectionTitle(query));
        for (App a : res) content.addView(appRow(a));
    }

    private void renderGroups(boolean unused) {
        Map<String, List<App>> groups = new LinkedHashMap<>();
        groups.put("recom", new ArrayList<>());
        groups.put("games", new ArrayList<>());
        groups.put("utilities", new ArrayList<>());
        groups.put("media", new ArrayList<>());
        synchronized (allApps) {
            for (App a : allApps) {
                String cat = a.category == null ? "utilities" : a.category;
                List<App> list = groups.get(cat);
                if (list == null) { list = groups.get("utilities"); }
                list.add(a);
            }
        }
        int[] titles = { R.string.store_section_recommended, R.string.store_section_recommended,
                R.string.store_section_utilities, R.string.store_section_media };
        String[] keys = { "recom", "games", "utilities", "media" };
        // recomend = all apps not in a specific category; show all categories instead
        boolean any = false;
        for (int i = 1; i < keys.length; i++) {
            List<App> list = groups.get(keys[i]);
            if (list == null || list.isEmpty()) continue;
            any = true;
            content.addView(sectionTitle(getString(titles[i])));
            for (App a : list) content.addView(appRow(a));
        }
        if (!any) {
            TextView none = new TextView(this);
            none.setText(R.string.store_no_results);
            none.setTextColor(SECONDARY);
            content.addView(none);
        }
    }

    private View appRow(App app) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(4), dp(8), dp(4), dp(8));

        ImageView icon = new ImageView(this);
        icon.setLayoutParams(new LinearLayout.LayoutParams(dp(50), dp(50)));
        icon.setScaleType(ImageView.ScaleType.FIT_CENTER);
        loadIcon(app, icon, dp(50));
        row.addView(icon);

        LinearLayout mid = new LinearLayout(this);
        mid.setOrientation(LinearLayout.VERTICAL);
        mid.setLayoutParams(new LinearLayout.LayoutParams(0, -2, 1f));
        mid.setPadding(dp(12), 0, dp(8), 0);

        TextView name = new TextView(this);
        name.setText(app.name);
        name.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 15);
        name.setTypeface(Typeface.create(Typeface.DEFAULT, Typeface.BOLD));
        name.setTextColor(LABEL);
        name.setMaxLines(1);
        mid.addView(name);

        TextView dev = new TextView(this);
        dev.setText(app.developer + (app.size > 0 ? "  ·  " + getString(R.string.store_size_mb,
                (int) (app.size / 1024 / 1024)) : ""));
        dev.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 11);
        dev.setTextColor(SECONDARY);
        dev.setMaxLines(1);
        mid.addView(dev);

        TextView desc = new TextView(this);
        desc.setText(app.desc);
        desc.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 11);
        desc.setTextColor(TERTIARY);
        desc.setMaxLines(1);
        mid.addView(desc);
        row.addView(mid);

        TextView get = getButton(app);
        get.setLayoutParams(new LinearLayout.LayoutParams(dp(66), dp(30)));
        row.addView(get);
        row.setOnClickListener(v -> showDetail(app));
        return row;
    }

    private TextView sectionTitle(String text) {
        TextView t = new TextView(this);
        t.setText(text);
        t.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 20);
        t.setTypeface(Typeface.create(Typeface.DEFAULT, Typeface.BOLD));
        t.setTextColor(LABEL);
        t.setPadding(0, dp(14), 0, dp(8));
        return t;
    }

    private TextView getButton(App app) {
        // Use a TextView (not the framework Button) so the label is a single, clean line:
        // the stock Button applies an all-caps transform + letter spacing that made the
        // two CJK glyphs collide into one unreadable blob.
        TextView b = new TextView(this);
        b.setText(R.string.store_get);
        b.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 12);
        b.setTypeface(Typeface.create(Typeface.DEFAULT, Typeface.BOLD));
        b.setGravity(Gravity.CENTER);
        b.setIncludeFontPadding(false);
        b.setTextColor(ON_COLOR);
        GradientDrawable bg = new GradientDrawable();
        bg.setShape(GradientDrawable.RECTANGLE);
        bg.setColor(BLUE);
        bg.setCornerRadius(dp(15));
        b.setBackground(bg);
        b.setClickable(true);
        b.setOnClickListener(v -> { downloadApp(app); });
        return b;
    }

    private Drawable cardBg() {
        GradientDrawable g = new GradientDrawable();
        g.setShape(GradientDrawable.RECTANGLE);
        g.setColor(CARD);
        g.setCornerRadius(dp(14));
        g.setStroke(dp(1), CARD_STROKE);
        return g;
    }

    private int withAlpha(int color, float a) {
        return Color.argb((int) (Color.alpha(color) * a), Color.red(color),
                Color.green(color), Color.blue(color));
    }

    // =====================================================================
    // Icon loading (async, cached) with a generated letter placeholder
    // =====================================================================

    private void loadIcon(App app, ImageView view, int sizePx) {
        Bitmap cached = app.iconUrl == null ? null : iconCache.get(app.iconUrl);
        if (cached != null) { view.setImageBitmap(cached); view.setColorFilter(null); return; }
        view.setImageBitmap(placeholder(app, sizePx));
        view.setColorFilter(null);
        if (app.iconUrl == null || app.iconUrl.isEmpty()) return;
        final String url = app.iconUrl;
        io.execute(() -> {
            Bitmap bmp = null;
            try {
                byte[] data = httpGetBytes(url, 2_000_000);
                if (data != null) bmp = BitmapFactory.decodeByteArray(data, 0, data.length);
            } catch (Exception ignored) { }
            final Bitmap result = bmp;
            if (result != null) iconCache.put(url, result);
            runOnUiThread(() -> {
                if (result != null && view.isAttachedToWindow()) {
                    view.setImageBitmap(result);
                    view.setColorFilter(null);
                }
            });
        });
    }

    private byte[] httpGetBytes(String urlStr, int maxBytes) throws Exception {
        HttpURLConnection conn = (HttpURLConnection) new URL(urlStr).openConnection();
        conn.setConnectTimeout(10000);
        conn.setReadTimeout(15000);
        conn.setInstanceFollowRedirects(true);
        try {
            if (conn.getResponseCode() != 200) return null;
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            try (InputStream in = new BufferedInputStream(conn.getInputStream())) {
                byte[] buf = new byte[8192];
                int n, total = 0;
                while ((n = in.read(buf)) > 0) {
                    total += n;
                    if (total > maxBytes) break;
                    out.write(buf, 0, n);
                }
            }
            return out.toByteArray();
        } finally {
            conn.disconnect();
        }
    }

    private Bitmap placeholder(App app, int size) {
        Bitmap bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(bmp);
        GradientDrawable g = new GradientDrawable();
        g.setShape(GradientDrawable.RECTANGLE);
        float r = size * 0.23f;
        g.setCornerRadius(r);
        int hue = Math.abs((app.name == null ? "A" : app.name).hashCode()) % 360;
        int col = Color.HSVToColor(new float[]{hue, 0.45f, 0.75f});
        g.setColor(col);
        g.setBounds(0, 0, size, size);
        g.draw(c);
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setColor(Color.WHITE);
        p.setTextAlign(Paint.Align.CENTER);
        p.setTextSize(size * 0.5f);
        p.setTypeface(Typeface.create(Typeface.DEFAULT, Typeface.BOLD));
        String ch = (app.name == null || app.name.isEmpty()) ? "?" : app.name.substring(0, 1);
        c.drawText(ch, size / 2f, size / 2f + size * 0.18f, p);
        return bmp;
    }

    // =====================================================================
    // Detail sheet
    // =====================================================================

    private void showDetail(App app) {
        ScrollView scroll = new ScrollView(this);
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(20), dp(14), dp(20), dp(8));

        ImageView icon = new ImageView(this);
        icon.setLayoutParams(new LinearLayout.LayoutParams(dp(72), dp(72), Gravity.CENTER_HORIZONTAL));
        icon.setScaleType(ImageView.ScaleType.FIT_CENTER);
        loadIcon(app, icon, dp(72));
        box.addView(icon);

        TextView name = new TextView(this);
        name.setText(app.name);
        name.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 20);
        name.setTypeface(Typeface.create(Typeface.DEFAULT, Typeface.BOLD));
        name.setTextColor(LABEL);
        name.setGravity(Gravity.CENTER);
        name.setPadding(0, dp(10), 0, 0);
        box.addView(name);

        TextView dev = new TextView(this);
        dev.setText(app.developer);
        dev.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 13);
        dev.setTextColor(SECONDARY);
        dev.setGravity(Gravity.CENTER);
        box.addView(dev);

        TextView about = new TextView(this);
        about.setText(app.desc);
        about.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 13);
        about.setTextColor(LABEL);
        about.setPadding(0, dp(18), 0, dp(8));
        box.addView(about);

        if (app.size > 0) {
            TextView size = new TextView(this);
            size.setText(getString(R.string.store_size_mb, (int) (app.size / 1024 / 1024)));
            size.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 12);
            size.setTextColor(SECONDARY);
            box.addView(size);
        }
        scroll.addView(box);

        new AlertDialog.Builder(this)
                .setTitle(R.string.store_about_title)
                .setView(scroll)
                .setPositiveButton(R.string.store_get, (d, w) -> downloadApp(app))
                .setNegativeButton(R.string.store_detail_close, null)
                .show();
    }

    // =====================================================================
    // Download — queued into the application-scoped StoreDownloader engine.
    // No blocking dialog: downloads run in the background and are managed in
    // the standalone DownloadsActivity (speed / size / ETA / file actions).
    // =====================================================================

    private void downloadApp(final App app) {
        if (app.downloadUrl == null || app.downloadUrl.isEmpty()) {
            toast(R.string.store_failed);
            return;
        }
        StoreDownloader.get().enqueue(app.name, app.downloadUrl, app.iconUrl);
        toast(R.string.store_dl_added);
    }

    private void installUri(Uri uri) {
        if (uri == null) return;
        Installer.installQuietly(this, uri);
    }

    private TextView smallButton(String text, int color, View.OnClickListener click) {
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

    // =====================================================================
    // Sources tab
    // =====================================================================

    private void renderSources() {
        TextView title = sectionTitle(getString(R.string.store_sources_title));
        content.addView(title);
        TextView desc = new TextView(this);
        desc.setText(R.string.store_sources_desc);
        desc.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 12);
        desc.setTextColor(SECONDARY);
        desc.setPadding(0, 0, 0, dp(12));
        content.addView(desc);

        // Built-in sources (always on, not removable).
        TextView builtLabel = new TextView(this);
        builtLabel.setText("Built-in");
        builtLabel.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 13);
        builtLabel.setTypeface(Typeface.create(Typeface.DEFAULT, Typeface.BOLD));
        builtLabel.setTextColor(SECONDARY);
        builtLabel.setPadding(0, dp(6), 0, dp(4));
        content.addView(builtLabel);
        for (String s : BUILTIN_SOURCES) content.addView(sourceRow(s, false));

        TextView customLabel = new TextView(this);
        customLabel.setText("My sources");
        customLabel.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 13);
        customLabel.setTypeface(Typeface.create(Typeface.DEFAULT, Typeface.BOLD));
        customLabel.setTextColor(SECONDARY);
        customLabel.setPadding(0, dp(14), 0, dp(4));
        content.addView(customLabel);
        synchronized (sources) {
            if (sources.isEmpty()) {
                TextView none = new TextView(this);
                none.setText(R.string.store_no_results);
                none.setTextColor(TERTIARY);
                content.addView(none);
            } else {
                for (String s : sources) content.addView(sourceRow(s, true));
            }
        }

        Button add = new Button(this);
        add.setText(R.string.store_add_source);
        add.setTextColor(ON_COLOR);
        add.setAllCaps(false);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(BLUE);
        bg.setCornerRadius(dp(10));
        add.setBackground(bg);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, dp(42));
        lp.topMargin = dp(16);
        add.setLayoutParams(lp);
        add.setOnClickListener(v -> promptAddSource());
        content.addView(add);
    }

    private View sourceRow(String url, boolean removable) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setBackground(cardBg());
        row.setPadding(dp(12), dp(10), dp(12), dp(10));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.bottomMargin = dp(8);
        row.setLayoutParams(lp);

        TextView t = new TextView(this);
        t.setText(url);
        t.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 11);
        t.setTextColor(LABEL);
        t.setLayoutParams(new LinearLayout.LayoutParams(0, -2, 1f));
        t.setMaxLines(2);
        row.addView(t);
        if (removable) {
            Button del = new Button(this);
            del.setText(R.string.store_source_remove);
            del.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 11);
            del.setAllCaps(false);
            del.setTextColor(BLUE);
            del.setBackgroundColor(Color.TRANSPARENT);
            del.setOnClickListener(v -> {
                new AlertDialog.Builder(this)
                        .setMessage(R.string.store_remove_confirm)
                        .setPositiveButton(R.string.store_yes, (d, w) -> {
                            sources.remove(url);
                            saveSources();
                            renderTab();
                        })
                        .setNegativeButton(R.string.store_no, null)
                        .show();
            });
            row.addView(del);
        }
        return row;
    }

    private void promptAddSource() {
        final EditText input = new EditText(this);
        input.setHint(R.string.store_source_hint);
        input.setInputType(InputType.TYPE_TEXT_VARIATION_URI);
        input.setTextColor(LABEL);
        input.setHintTextColor(SECONDARY);
        input.setBackgroundTintList(android.content.res.ColorStateList.valueOf(withAlpha(LABEL, 0.6f)));
        new AlertDialog.Builder(this)
                .setTitle(R.string.store_add_source)
                .setView(input)
                .setPositiveButton(R.string.store_yes, (d, w) -> {
                    String url = input.getText().toString().trim();
                    if (!url.startsWith("http://") && !url.startsWith("https://")) {
                        toast(R.string.store_source_invalid);
                        return;
                    }
                    synchronized (sources) {
                        if (!sources.contains(url)) sources.add(url);
                    }
                    saveSources();
                    toast(R.string.store_source_added);
                    refreshSourcesAsync();
                    renderTab();
                })
                .setNegativeButton(R.string.store_no, null)
                .show();
    }

    private void toast(int res) { Toast.makeText(this, res, Toast.LENGTH_SHORT).show(); }
    private void toast(String s) { Toast.makeText(this, s, Toast.LENGTH_SHORT).show(); }
}
