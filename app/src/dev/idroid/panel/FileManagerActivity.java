// SPDX-License-Identifier: GPL-3.0-or-later
package dev.idroid.panel;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.provider.Settings;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.io.BufferedReader;
import java.io.File;
import java.io.InputStreamReader;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.Date;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.TimeUnit;

/**
 * Built-in single-pane file manager (MT Manager feel) for the shared storage root (/sdcard).
 * Hidden (dot) files are hidden by default and can be revealed from the toolbar.
 *
 * All file actions live in pop-up menus instead of a bottom action bar: long-press a file or
 * folder for its item menu (open/install, copy, move, rename, delete, details, selection), and
 * long-press empty space (or tap "Actions" in the toolbar) for the directory menu (paste here,
 * new folder, up, refresh, hidden toggle). Copy/move uses a clipboard: copy/move the selection,
 * navigate to the target folder, then paste here.
 *
 * Also acts as a picker: with {@link #EXTRA_MODE} = {@link #MODE_PICK_IPA} / {@link #MODE_PICK_FW},
 * tapping a matching file returns its Uri through {@link #EXTRA_RESULT_URI}.
 */
public final class FileManagerActivity extends Activity {

    /** Result mode. */
    public static final String EXTRA_MODE = "fm_mode";
    public static final String EXTRA_RESULT_URI = "fm_uri";
    public static final int MODE_BROWSE = 0;
    public static final int MODE_PICK_IPA = 1;
    public static final int MODE_PICK_FW = 2;

    // Semantic palette (follows system light/dark like the rest of the home).
    private int BG, SURFACE, STROKE, LABEL, SECONDARY, BLUE, GREEN, ORANGE, RED;
    private boolean night;

    private int mode = MODE_BROWSE;
    private boolean showHidden = false; // hidden files hidden by default; toggle in the toolbar

    private File dir;
    private final List<File> visibleFiles = new ArrayList<>();
    private final Set<File> selected = new LinkedHashSet<>();
    private boolean multi = false;

    // Clipboard for copy / move (paste lands in the current directory).
    private final List<File> clipboard = new ArrayList<>();
    private boolean clipboardCut = false;

    private LinearLayout root;
    private TextView path;
    private LinearLayout list;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        palette();
        mode = getIntent().getIntExtra(EXTRA_MODE, MODE_BROWSE);
        if (Build.VERSION.SDK_INT >= 23) {
            int flags = View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN | View.SYSTEM_UI_FLAG_LAYOUT_STABLE;
            if (!night) flags |= View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR;
            getWindow().getDecorView().setSystemUiVisibility(flags);
            getWindow().setStatusBarColor(BG);
            getWindow().setNavigationBarColor(BG);
        }
        setTitle(mode == MODE_PICK_IPA ? getString(R.string.fm_pick_ipa)
                : mode == MODE_PICK_FW ? getString(R.string.fm_pick_fw)
                : getString(R.string.fm_title));

        root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(BG);
        // We draw edge-to-edge (LAYOUT_FULLSCREEN): push all content below the real
        // status bar / camera cutout so the toolbar never collides with the status icons.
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
        root.addView(buildToolbar());
        if (mode != MODE_BROWSE) root.addView(buildPickHint());
        else root.addView(buildBrowseHint());
        root.addView(buildPathBar());

        ScrollView sv = new ScrollView(this);
        sv.setBackgroundColor(BG);
        list = new LinearLayout(this);
        list.setOrientation(LinearLayout.VERTICAL);
        sv.addView(list, new ViewGroup.LayoutParams(-1, -2));
        sv.setOnLongClickListener(v -> { showDirectoryMenu(); return true; });
        root.addView(sv, new LinearLayout.LayoutParams(-1, 0, 1f));

        setContentView(root);

        dir = storageRoot();
        render();
        checkStorageAccess();
    }

    private void palette() {
        night = (getResources().getConfiguration().uiMode & android.content.res.Configuration.UI_MODE_NIGHT_MASK)
                == android.content.res.Configuration.UI_MODE_NIGHT_YES;
        BG = resolveColor(R.color.home_bg);
        SURFACE = resolveColor(R.color.home_card);
        STROKE = resolveColor(R.color.home_card_stroke);
        LABEL = resolveColor(R.color.home_label);
        SECONDARY = resolveColor(R.color.home_secondary);
        BLUE = resolveColor(R.color.home_blue);
        GREEN = resolveColor(R.color.home_green);
        ORANGE = resolveColor(R.color.home_orange);
        RED = 0xFFFF453A;
    }

    private int resolveColor(int res) {
        //noinspection deprecation
        return getResources().getColor(res);
    }

    private File storageRoot() {
        return new File(Environment.getExternalStorageDirectory().getAbsolutePath());
    }

    private void checkStorageAccess() {
        if (Build.VERSION.SDK_INT >= 30) {
            if (Environment.isExternalStorageManager()) return;
            // This app runs on rooted devices (it boots iOS). Try to grant the special
            // MANAGE_EXTERNAL_STORAGE app-op silently via root first so there is no prompt.
            new Thread(() -> {
                boolean granted = silentGrantAllFilesAccess();
                runOnUiThread(() -> {
                    if (isFinishing()) return;
                    if (granted) { render(); return; }
                    new AlertDialog.Builder(this)
                            .setTitle(R.string.fm_title)
                            .setMessage(R.string.fm_need_permission)
                            .setPositiveButton(R.string.fm_grant, (d, w) -> {
                                try {
                                    Intent i = new Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                                            Uri.parse("package:" + getPackageName()));
                                    startActivity(i);
                                } catch (Exception e) {
                                    try {
                                        startActivity(new Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION));
                                    } catch (Exception ignored) { }
                                }
                            })
                            .setNegativeButton(R.string.fm_cancel, null)
                            .show();
                });
            }, "fm-grant-storage").start();
        } else if (Build.VERSION.SDK_INT >= 23
                && checkSelfPermission(android.Manifest.permission.READ_EXTERNAL_STORAGE)
                != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{android.Manifest.permission.READ_EXTERNAL_STORAGE,
                    android.Manifest.permission.WRITE_EXTERNAL_STORAGE}, 7);
        }
    }

    /** Try to auto-grant "all files access" using root appops; no-op on unrooted devices. */
    private boolean silentGrantAllFilesAccess() {
        String pkg = getPackageName();
        String[] cmds = {
                "appops set " + pkg + " MANAGE_EXTERNAL_STORAGE allow",
                "cmd appops set " + pkg + " MANAGE_EXTERNAL_STORAGE allow"
        };
        for (String cmd : cmds) {
            try {
                Process p = new ProcessBuilder("su", "-c", cmd)
                        .redirectErrorStream(true).start();
                BufferedReader r = new BufferedReader(new InputStreamReader(p.getInputStream()));
                while (r.readLine() != null) { /* drain */ }
                r.close();
                if (!p.waitFor(4, TimeUnit.SECONDS)) p.destroy();
                if (Environment.isExternalStorageManager()) return true;
            } catch (Throwable ignored) { }
        }
        return false;
    }

    @Override
    public void onRequestPermissionsResult(int req, String[] perms, int[] grants) {
        super.onRequestPermissionsResult(req, perms, grants);
        render();
    }

    @Override
    public void onBackPressed() {
        if (multi) { exitMulti(); return; }
        File parent = dir.getParentFile();
        if (parent != null && !dir.equals(storageRoot())) { enter(parent); return; }
        super.onBackPressed();
    }

    // ---------- toolbar & path ----------

    private View buildToolbar() {
        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setBackgroundColor(SURFACE);
        bar.setPadding(dp(10), dp(10), dp(10), dp(10));

        TextView title = new TextView(this);
        title.setText(R.string.fm_title);
        title.setTextColor(LABEL);
        title.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 16);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        bar.addView(title, new LinearLayout.LayoutParams(0, -2, 1f));

        TextView hidden = new TextView(this);
        hidden.setText(R.string.fm_show_hidden);
        hidden.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 12.5f);
        hidden.setTextColor(showHidden ? BLUE : SECONDARY);
        hidden.setPadding(dp(10), dp(6), dp(10), dp(6));
        hidden.setBackground(textPill(withAlpha(showHidden ? BLUE : SECONDARY, 0.12f)));
        hidden.setOnClickListener(v -> {
            showHidden = !showHidden;
            hidden.setTextColor(showHidden ? BLUE : SECONDARY);
            hidden.setBackground(textPill(withAlpha(showHidden ? BLUE : SECONDARY, 0.12f)));
            render();
        });
        bar.addView(hidden, new LinearLayout.LayoutParams(-2, -2));

        TextView actions = new TextView(this);
        actions.setText(R.string.fm_actions);
        actions.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 12.5f);
        actions.setTextColor(BLUE);
        actions.setPadding(dp(10), dp(6), dp(2), dp(6));
        actions.setOnClickListener(v -> showDirectoryMenu());
        bar.addView(actions, new LinearLayout.LayoutParams(-2, -2));
        return bar;
    }

    private View buildPickHint() {
        TextView hint = new TextView(this);
        hint.setText(mode == MODE_PICK_IPA ? R.string.fm_pick_hint_ipa : R.string.fm_pick_hint_fw);
        hint.setTextColor(SECONDARY);
        hint.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 12);
        hint.setBackgroundColor(withAlpha(BLUE, 0.08f));
        hint.setPadding(dp(12), dp(8), dp(12), dp(8));
        return hint;
    }

    private View buildBrowseHint() {
        TextView hint = new TextView(this);
        hint.setText(R.string.fm_browse_tip);
        hint.setTextColor(SECONDARY);
        hint.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 11.5f);
        hint.setBackgroundColor(withAlpha(BLUE, 0.07f));
        hint.setPadding(dp(12), dp(6), dp(12), dp(6));
        return hint;
    }

    private View buildPathBar() {
        HorizontalScrollView ps = new HorizontalScrollView(this);
        ps.setBackgroundColor(withAlpha(BLUE, 0.07f));
        path = new TextView(this);
        path.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 12);
        path.setTextColor(BLUE);
        path.setTypeface(Typeface.DEFAULT_BOLD);
        path.setPadding(dp(10), dp(9), dp(10), dp(9));
        path.setSingleLine(true);
        path.setOnClickListener(v -> enter(storageRoot()));
        ps.addView(path, new ViewGroup.LayoutParams(-2, -2));
        return ps;
    }

    // ---------- navigation & rendering ----------

    private void enter(File d) {
        if (d == null || !d.isDirectory()) return;
        dir = d;
        multi = false;
        selected.clear();
        render();
    }

    private void exitMulti() {
        multi = false;
        selected.clear();
        render();
    }

    private void selectAll() {
        multi = true;
        selected.clear();
        selected.addAll(visibleFiles);
        render();
    }

    private void render() {
        path.setText(dir.equals(storageRoot()) ? getString(R.string.fm_root_sdcard) : dir.getAbsolutePath());
        list.removeAllViews();
        visibleFiles.clear();
        File[] arr = dir.listFiles();
        List<File> files = arr == null ? new ArrayList<>() : new ArrayList<>(Arrays.asList(arr));
        // Hidden (dot) files are excluded unless the toolbar toggle is on.
        if (!showHidden) {
            List<File> kept = new ArrayList<>();
            for (File f : files) if (!f.getName().startsWith(".")) kept.add(f);
            files = kept;
        }
        final Comparator<File> cmp = (a, b) -> {
            if (a.isDirectory() != b.isDirectory()) return a.isDirectory() ? -1 : 1;
            return a.getName().toLowerCase(Locale.ROOT).compareTo(b.getName().toLowerCase(Locale.ROOT));
        };
        Collections.sort(files, cmp);
        if (!dir.equals(storageRoot()) && dir.getParentFile() != null) {
            list.addView(makeRow(null, getString(R.string.fm_up), ".."));
        }
        for (File f : files) {
            visibleFiles.add(f);
            list.addView(makeRow(f, f.getName(), describe(f)));
        }
        if (files.isEmpty() && !listHasRows()) {
            TextView empty = new TextView(this);
            empty.setText(R.string.fm_empty);
            empty.setTextColor(SECONDARY);
            empty.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 13);
            empty.setGravity(Gravity.CENTER);
            empty.setPadding(dp(12), dp(24), dp(12), dp(24));
            list.addView(empty);
        }
        // A tappable empty area for the directory menu when the list does not fill the screen.
        View pad = new View(this);
        pad.setMinimumHeight(dp(64));
        pad.setOnLongClickListener(v -> { showDirectoryMenu(); return true; });
        list.addView(pad, new LinearLayout.LayoutParams(-1, dp(72)));
    }

    private boolean listHasRows() {
        return !dir.equals(storageRoot()) && dir.getParentFile() != null;
    }

    private View makeRow(final File f, String name, String detail) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(9), dp(9), dp(9), dp(9));
        boolean isSel = f != null && selected.contains(f);
        row.setBackground(new android.graphics.drawable.ColorDrawable(
                isSel ? withAlpha(BLUE, 0.22f) : android.graphics.Color.TRANSPARENT));

        ImageView ic = new ImageView(this);
        ic.setImageResource(f == null || f.isDirectory() ? R.drawable.ic_folder : iconFor(f));
        ic.setAdjustViewBounds(true);
        ic.setMaxWidth(dp(26));
        ic.setMaxHeight(dp(26));
        ic.setPadding(0, 0, dp(8), 0);
        row.addView(ic, new LinearLayout.LayoutParams(-2, dp(28)));

        LinearLayout texts = new LinearLayout(this);
        texts.setOrientation(LinearLayout.VERTICAL);
        TextView n = new TextView(this);
        n.setText(name);
        n.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 13.5f);
        n.setTextColor(isSel ? BLUE : LABEL);
        n.setSingleLine(true);
        n.setEllipsize(TextUtils.TruncateAt.MIDDLE);
        TextView d = new TextView(this);
        d.setText(f == null || f.isDirectory() ? "" : detail);
        d.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 10.5f);
        d.setTextColor(SECONDARY);
        d.setSingleLine(true);
        texts.addView(n, new LinearLayout.LayoutParams(-2, -2));
        texts.addView(d, new LinearLayout.LayoutParams(-2, -2));
        row.addView(texts, new LinearLayout.LayoutParams(0, -2, 1f));

        final File item = f;
        row.setOnClickListener(v -> {
            if (item == null) { enter(dir.getParentFile()); return; }
            // 文件夹始终进入子目录，不受多选状态影响——这是进入子目录的主要方式。
            if (item.isDirectory()) { enter(item); return; }
            // 仅文件在多选状态下切换选中。
            if (multi && item.isFile()) {
                if (selected.contains(item)) selected.remove(item); else selected.add(item);
                render();
                return;
            }
            openItem(item);
        });
        row.setOnLongClickListener(v -> {
            if (item == null) { showDirectoryMenu(); return true; }
            if (!multi) { multi = true; selected.clear(); }
            if (!selected.contains(item)) selected.add(item);
            render();
            showItemMenu(item);
            return true;
        });
        row.setLayoutParams(new LinearLayout.LayoutParams(-1, dp(48)));
        return row;
    }

    /** Open a folder, hand a matching file back to the picker, or show its details. */
    private void openItem(File item) {
        if (item.isDirectory()) { enter(item); return; }
        if (mode == MODE_PICK_IPA) {
            if (item.getName().toLowerCase(Locale.ROOT).endsWith(".ipa")) returnFile(item);
            else toast(getString(R.string.fm_pick_hint_ipa));
        } else if (mode == MODE_PICK_FW) {
            String l = item.getName().toLowerCase(Locale.ROOT);
            if (l.endsWith(".ipsw") || l.endsWith(".zip") || l.endsWith(".dmg")
                    || l.endsWith(".tar") || l.endsWith(".tar.gz")) returnFile(item);
            else toast(getString(R.string.fm_pick_hint_fw));
        } else {
            // Browse mode: show details. For an IPA the dialog also offers
            // "Install to iOS" (background install via Installer.installQuietly).
            showFileInfo(item);
        }
    }

    private static boolean isIpa(File f) {
        return !f.isDirectory() && f.getName().toLowerCase(Locale.ROOT).endsWith(".ipa");
    }

    /** Queue an IPA into the guest's inbox for a background install (next iOS start). */
    private void installIpa(File f) {
        if (!isIpa(f)) return;
        try {
            Installer.installQuietly(this, Uri.fromFile(f));
            toast(R.string.fm_install_queued);
        } catch (Throwable t) {
            toast(R.string.fm_copy_failed);
        }
    }

    /** Number of selected IPA files (used to offer batch install). */
    private int selectedIpaCount() {
        int n = 0;
        for (File f : selected) if (isIpa(f)) n++;
        return n;
    }

    /** Queue every selected IPA into the guest's inbox for background install. */
    private void installSelectedIpas() {
        int n = 0;
        for (File f : selected) {
            if (!isIpa(f)) continue;
            try {
                Installer.installQuietly(this, Uri.fromFile(f));
                n++;
            } catch (Throwable ignored) {
                // keep going so one bad file doesn't block the rest
            }
        }
        if (n > 0) toast(getString(R.string.fm_install_queued_multi, n));
        else toast(R.string.fm_copy_failed);
    }

    // ---------- pop-up menus ----------

    private void showMenu(String title, final List<String> labels, final List<Runnable> actions) {
        new AlertDialog.Builder(this)
                .setTitle(title)
                .setItems(labels.toArray(new String[0]), (d, w) -> {
                    if (w >= 0 && w < actions.size()) actions.get(w).run();
                })
                .setNegativeButton(R.string.fm_cancel, null)
                .show();
    }

    /** Long-press on a file/folder: actions for the selection. */
    private void showItemMenu(File item) {
        final List<String> labels = new ArrayList<>();
        final List<Runnable> actions = new ArrayList<>();

        labels.add(getString(R.string.fm_open));
        actions.add(() -> openItem(item));

        if (selected.size() == 1 && isIpa(item)) {
            labels.add(getString(R.string.fm_install_ipa));
            actions.add(() -> installIpa(item));
        } else if (selectedIpaCount() > 1) {
            labels.add(getString(R.string.fm_install_selected, selectedIpaCount()));
            actions.add(this::installSelectedIpas);
        }

        labels.add(getString(R.string.fm_copy));
        actions.add(() -> startCopy(false));

        labels.add(getString(R.string.fm_move));
        actions.add(() -> startCopy(true));

        if (selected.size() == 1) {
            labels.add(getString(R.string.fm_rename));
            actions.add(() -> doRename(item));
        }

        labels.add(getString(R.string.fm_delete));
        actions.add(this::doDelete);

        if (!item.isDirectory()) {
            labels.add(getString(R.string.fm_details));
            actions.add(() -> showFileInfo(item));
        }

        labels.add(getString(R.string.fm_select_all));
        actions.add(this::selectAll);

        labels.add(getString(R.string.fm_exit_multi));
        actions.add(this::exitMulti);

        showMenu(item.getName(), labels, actions);
    }

    /** Long-press on empty space / toolbar "Actions": directory-level actions. */
    private void showDirectoryMenu() {
        final List<String> labels = new ArrayList<>();
        final List<Runnable> actions = new ArrayList<>();

        if (!clipboard.isEmpty()) {
            labels.add(getString(R.string.fm_paste));
            actions.add(this::pasteHere);
        }
        labels.add(getString(R.string.fm_new_folder));
        actions.add(this::doNewFolder);

        if (!dir.equals(storageRoot()) && dir.getParentFile() != null) {
            labels.add(getString(R.string.fm_up));
            actions.add(() -> enter(dir.getParentFile()));
        }
        labels.add(getString(R.string.fm_refresh));
        actions.add(this::render);

        labels.add(showHidden ? getString(R.string.fm_hide_hidden) : getString(R.string.fm_show_hidden));
        actions.add(() -> { showHidden = !showHidden; render(); });

        labels.add(getString(R.string.fm_select_all));
        actions.add(this::selectAll);

        if (multi) {
            int n = selectedIpaCount();
            if (n > 1) {
                labels.add(getString(R.string.fm_install_selected, n));
                actions.add(this::installSelectedIpas);
            }
            labels.add(getString(R.string.fm_exit_multi));
            actions.add(this::exitMulti);
        }

        showMenu(getString(R.string.fm_actions), labels, actions);
    }

    // ---------- file operations ----------

    private void startCopy(boolean cut) {
        if (selected.isEmpty()) { toast(getString(R.string.fm_select_first)); return; }
        clipboard.clear();
        clipboard.addAll(selected);
        clipboardCut = cut;
        exitMulti();
        toast(getString(cut ? R.string.fm_cut_clip : R.string.fm_copied_clip));
    }

    private void pasteHere() {
        if (clipboard.isEmpty()) { toast(getString(R.string.fm_no_clipboard)); return; }
        int done = 0;
        for (File src : clipboard) {
            if (!src.exists()) continue;
            File dst = new File(dir, src.getName());
            if (dst.getAbsolutePath().equals(src.getAbsolutePath())) continue;
            if (dst.exists()) dst = uniqueName(dst);
            boolean ok = clipboardCut ? src.renameTo(dst) : copyRecursive(src, dst);
            if (ok) done++;
        }
        boolean cut = clipboardCut;
        if (cut) { clipboard.clear(); clipboardCut = false; }
        render();
        toast(getString(done > 0 ? (cut ? R.string.fm_moved : R.string.fm_copied) : R.string.fm_copy_failed));
    }

    private File uniqueName(File original) {
        String name = original.getName();
        int dot = name.lastIndexOf('.');
        String base = dot > 0 ? name.substring(0, dot) : name;
        String ext = dot > 0 ? name.substring(dot) : "";
        for (int i = 2; i < 1000; i++) {
            File f = new File(dir, base + " (" + i + ")" + ext);
            if (!f.exists()) return f;
        }
        return new File(dir, base + " (" + System.currentTimeMillis() + ")" + ext);
    }

    private void doDelete() {
        if (selected.isEmpty()) { toast(getString(R.string.fm_select_first)); return; }
        final List<File> targets = new ArrayList<>(selected);
        new AlertDialog.Builder(this)
                .setTitle(R.string.fm_delete)
                .setMessage(R.string.fm_delete_confirm)
                .setPositiveButton(R.string.fm_confirm, (d, w) -> {
                    for (File f : targets) deleteRecursive(f);
                    exitMulti();
                    toast(getString(R.string.fm_deleted));
                })
                .setNegativeButton(R.string.fm_cancel, null)
                .show();
    }

    private void doRename(File target) {
        final File src = target;
        if (src == null) { toast(getString(R.string.fm_select_first)); return; }
        final EditText input = new EditText(this);
        input.setText(src.getName());
        input.setSingleLine(true);
        input.setTextColor(LABEL);
        new AlertDialog.Builder(this)
                .setTitle(R.string.fm_rename_title)
                .setView(input)
                .setPositiveButton(R.string.fm_confirm, (d, w) -> {
                    String name = input.getText().toString().trim();
                    if (TextUtils.isEmpty(name)) return;
                    File dst = new File(src.getParentFile(), name);
                    if (src.renameTo(dst)) {
                        exitMulti();
                        toast(getString(R.string.fm_renamed));
                    } else toast(getString(R.string.fm_rename_failed));
                })
                .setNegativeButton(R.string.fm_cancel, null)
                .show();
    }

    private void doNewFolder() {
        final File parent = dir;
        final EditText input = new EditText(this);
        input.setHint(R.string.fm_input_name);
        input.setSingleLine(true);
        input.setTextColor(LABEL);
        new AlertDialog.Builder(this)
                .setTitle(R.string.fm_new_folder_title)
                .setView(input)
                .setPositiveButton(R.string.fm_confirm, (d, w) -> {
                    String name = input.getText().toString().trim();
                    if (TextUtils.isEmpty(name)) return;
                    if (new File(parent, name).mkdirs()) {
                        render();
                        toast(getString(R.string.fm_created));
                    }
                })
                .setNegativeButton(R.string.fm_cancel, null)
                .show();
    }

    private boolean copyRecursive(File src, File dst) {
        if (src.isDirectory()) {
            if (!dst.mkdirs() && !dst.isDirectory()) return false;
            File[] kids = src.listFiles();
            if (kids != null) for (File k : kids) copyRecursive(k, new File(dst, k.getName()));
            return true;
        }
        java.io.InputStream in = null;
        java.io.OutputStream out = null;
        try {
            in = new java.io.FileInputStream(src);
            out = new java.io.FileOutputStream(dst);
            byte[] buf = new byte[64 * 1024];
            int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
            return true;
        } catch (Exception e) {
            return false;
        } finally {
            try { if (in != null) in.close(); } catch (Exception ignored) { }
            try { if (out != null) out.close(); } catch (Exception ignored) { }
        }
    }

    private void deleteRecursive(File f) {
        if (f.isDirectory()) {
            File[] kids = f.listFiles();
            if (kids != null) for (File k : kids) deleteRecursive(k);
        }
        //noinspection ResultOfMethodCallIgnored
        f.delete();
    }

    // ---------- helpers ----------

    private void returnFile(File f) {
        Intent r = new Intent();
        r.setData(Uri.fromFile(f));
        r.putExtra(EXTRA_RESULT_URI, Uri.fromFile(f).toString());
        setResult(RESULT_OK, r);
        finish();
    }

    private void showFileInfo(File f) {
        AlertDialog.Builder b = new AlertDialog.Builder(this)
                .setTitle(f.getName())
                .setMessage(getString(R.string.fm_size) + ": " + humanSize(f.length()) + "\n"
                        + getString(R.string.fm_modified) + ": "
                        + new SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault()).format(new Date(f.lastModified())));
        // An IPA can be installed to iOS right from its details dialog.
        // When several IPAs are selected, install them all in one batch.
        if (isIpa(f)) {
            int n = selectedIpaCount();
            if (multi && n > 1) {
                b.setNeutralButton(getString(R.string.fm_install_selected, n), (d, w) -> installSelectedIpas());
            } else {
                b.setNeutralButton(R.string.fm_install_ipa, (d, w) -> installIpa(f));
            }
        }
        b.setPositiveButton(R.string.fm_confirm, null)
                .show();
    }

    private int iconFor(File f) {
        String n = f.getName().toLowerCase(Locale.ROOT);
        if (n.endsWith(".ipa")) return R.drawable.ic_package;
        return R.drawable.ic_file;
    }

    private String describe(File f) {
        return humanSize(f.length()) + "  ·  "
                + new SimpleDateFormat("yyyy-MM-dd", Locale.getDefault()).format(new Date(f.lastModified()));
    }

    private static String humanSize(long b) {
        if (b < 1024) return b + " B";
        if (b < 1024 * 1024) return String.format(Locale.getDefault(), "%.1f KB", b / 1024f);
        if (b < 1024L * 1024 * 1024) return String.format(Locale.getDefault(), "%.1f MB", b / 1048576f);
        return String.format(Locale.getDefault(), "%.2f GB", b / 1073741824f);
    }

    private Drawable textPill(int color) {
        GradientDrawable g = new GradientDrawable();
        g.setShape(GradientDrawable.RECTANGLE);
        g.setColor(color);
        // 直角带小 R 角（8dp），不再做全圆角胶囊
        g.setCornerRadius(dp(8));
        return g;
    }

    private static int withAlpha(int color, float alpha) {
        return android.graphics.Color.argb(Math.round(android.graphics.Color.alpha(color) * alpha),
                android.graphics.Color.red(color), android.graphics.Color.green(color),
                android.graphics.Color.blue(color));
    }

    private int dp(float v) {
        return Math.round(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v,
                getResources().getDisplayMetrics()));
    }

    private void toast(String s) { Toast.makeText(this, s, Toast.LENGTH_SHORT).show(); }
    private void toast(int res) { Toast.makeText(this, res, Toast.LENGTH_SHORT).show(); }
}
