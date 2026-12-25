// SPDX-License-Identifier: GPL-3.0-or-later

package dev.idroid.panel;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageInfo;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ColorFilter;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RadialGradient;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.StateListDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.ParcelFileDescriptor;
import android.provider.Settings;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.Window;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.channels.FileChannel;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.TimeUnit;

/**
 * iOS-style "鸿蒙空间" entry. The OpenHarmony 7.0 runtime engine (MMSpace 1.7.1
 * native .so + classes2.dex + guest apps) is built directly into AndmiOS — no
 * official APK is downloaded or installed. Only the ~520MB rootfs.tar.xz image is
 * fetched on demand at full speed, then the built-in engine extracts and boots it
 * with the default 1080p VM preset, straight into the HarmonyOS display with no
 * management UI or separate recents card.
 */
public final class HarmonyActivity extends Activity {
    private static final String TAG = "AndmiOSHarmony";
    private static final String FIRMWARE_URL =
            "https://github.com/hetianming/iDroid-Android/releases/download/harmony-fw-1.7.1/"
                    + "rootfs.tar.xz";
    private static final long FIRMWARE_SIZE = 544960436L;
    private static final String VM_ID = "1";
    private static final long ROOTFS_UNPACK_BYTES = 1845080056L; // manifest unpacked_bytes
    // MMSpace validates serial against ^MMS[0-9a-f]{32}$ and wifiIdentity against
    // ^[0-9a-f]{32}$; any other value makes the instance repository reject instance 1.
    private static final String DEFAULT_WIFI_ID = "a1b2c3d4e5f60718293a4b5c6d7e8f90";
    private static final String DEFAULT_INSTANCE_JSON =
            "{\"id\":\"1\",\"name\":\"HarmonyOS\",\"serial\":\"MMS" + DEFAULT_WIFI_ID + "\","
            + "\"wifiIdentity\":\"" + DEFAULT_WIFI_ID + "\",\"manufacturer\":\"HUAWEI\","
            + "\"brand\":\"HUAWEI\",\"model\":\"HarmonyOS\",\"product\":\"HarmonyOS\","
            + "\"device\":\"HarmonyOS\",\"preset\":1080,\"orientation\":0,"
            + "\"width\":1080,\"height\":1920,\"dpi\":480,\"fps\":90,"
            + "\"graphicsMode\":0,\"capabilities\":24,"
            + "\"manuallyDisabledCapabilities\":7,\"vibrationEnabled\":true,"
            + "\"capabilityPromptSuppressed\":true,\"hdcPort\":55555,"
            + "\"allowUpstreamSystemApps\":false,\"animationsOffByDefault\":false,"
            + "\"created\":1766600000000,\"used\":1766600000000,\"quickApps\":[]}";

    private static final String[] MIRRORS = {
            "https://gh-proxy.cc/",
            "https://gh-proxy.org/",
            "https://ghproxy.net/",
            "https://ghfast.top/",
            "https://hub.gitmirror.com/?url=",
            "https://gh-proxy.com/",
            ""
    };
    private static final String PROBE_UA = "Mozilla/5.0 GitAria2/1.0";
    private static final long PROBE_BYTES = 512 * 1024L;
    private static final long PROBE_MS = 3500L;
    private static final long STALL_WINDOW_MS = 6000L;
    private static final long STALL_MIN_BPS = 8 * 1024L;

    private static final int BLUE = 0xFF2997FF;
    private static final int LABEL = 0xFFFFFFFF;
    private static final int SECONDARY = 0xFF98989E;

    private static final int REQ_PICK_LOCAL = 4321;

    private TextView statusTitle, statusSub, percentText, speedText, routeText, pathText, detailText;
    private TextView actionBtn, pauseBtn, cancelBtn, localBtn;
    private LinearLayout progressShell;
    private View progressFill;
    private FrameLayout barBox;

    private volatile boolean busy = false, canceled = false, paused = false;
    private volatile Thread worker;
    private String chosenRoute = "";

    @Override protected void attachBaseContext(Context base) {
        super.attachBaseContext(AppLanguage.wrap(base));
    }

    @Override protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        installCrashDump();
        getWindow().setBackgroundDrawable(new ColorDrawable(0xFF0D0B24));
        if (Build.VERSION.SDK_INT >= 23) {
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
        if (installed(this)) {
            // Harmony firmware is already installed: never show any download/install
            // guidance — boot straight into the OpenHarmony system.
            launchHarmony();
        } else {
            refreshState();
        }
    }

    @Override protected void onDestroy() {
        canceled = true;
        Thread t = worker;
        if (t != null) t.interrupt();
        super.onDestroy();
    }

    @Override protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode != REQ_PICK_LOCAL || resultCode != RESULT_OK || data == null) return;
        Uri uri = data.getData();
        if (uri == null) return;
        importLocalFirmware(uri);
    }

    private void pickLocalFirmware() {
        if (busy) return;
        try {
            Intent pick = new Intent(Intent.ACTION_OPEN_DOCUMENT);
            pick.addCategory(Intent.CATEGORY_OPENABLE);
            pick.setType("*/*");
            pick.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION
                    | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION);
            startActivityForResult(pick, REQ_PICK_LOCAL);
        } catch (Throwable e) {
            toast("无法打开本地文件选择：" + (e.getMessage() == null ? e.toString() : e.getMessage()));
        }
    }

    /** Copy a user-picked local rootfs.tar.xz into the public AndmiOS folder, then boot the built-in engine. */
    private void importLocalFirmware(Uri uri) {
        if (busy) return;
        busy = true; canceled = false; paused = false;
        actionBtn.setEnabled(false);
        progressShell.setVisibility(View.VISIBLE);
        statusTitle.setText("正在导入本地系统镜像…");
        statusSub.setText("从文件管理选择的 rootfs.tar.xz 将复制到公共目录，随后由内置引擎解压并启动 OpenHarmony 7.0");
        percentText.setText("0%");
        detailText.setText("正在读取本地固件…");
        speedText.setText("");
        routeText.setText("本地导入");
        pathText.setText("鸿蒙固件保存位置：/sdcard/AndmiOS/" + PublicApkFile.HARMONY_NAME);

        Thread t = new Thread(() -> {
            PublicApkFile.Output storage = null;
            try {
                long size = -1;
                ParcelFileDescriptor pfd = getContentResolver().openFileDescriptor(uri, "r");
                if (pfd != null) { size = pfd.getStatSize(); try { pfd.close(); } catch (Throwable ignored) {} }
                if (size <= 0) throw new IllegalStateException("无法读取所选文件大小");

                storage = PublicApkFile.open(this, PublicApkFile.HARMONY_NAME, "local", true);
                final String publicPath = storage.path;
                final long total = size;
                try (InputStream in = getContentResolver().openInputStream(uri);
                     java.nio.channels.FileChannel out = storage.openChannel()) {
                    if (in == null) throw new IllegalStateException("无法读取所选文件");
                    out.truncate(0);
                    byte[] buf = new byte[1 << 17];
                    long copied = 0, lastTick = System.currentTimeMillis(), lastBytes = 0;
                    double smooth = 0;
                    int n;
                    while (!canceled && (n = in.read(buf)) > 0) {
                        out.write(java.nio.ByteBuffer.wrap(buf, 0, n));
                        copied += n;
                        long now = System.currentTimeMillis();
                        long dt = now - lastTick;
                        if (dt >= 300) {
                            double inst = (copied - lastBytes) * 1000.0 / dt;
                            smooth = smooth <= 0 ? inst : smooth * 0.6 + inst * 0.4;
                            final long c = copied, tt = total, bb = (long) smooth;
                            ui(() -> updateProgress(c, tt, bb, "本地导入"));
                            lastTick = now; lastBytes = copied;
                        }
                    }
                    if (canceled) { ui(this::cancelDone); return; }
                    if (copied < 500 * 1024 * 1024L)
                        throw new IllegalStateException("所选文件过小，不是有效的鸿蒙系统镜像 rootfs.tar.xz");
                }
                PublicApkFile.markPublished(this, PublicApkFile.HARMONY_NAME);
                final String path = publicPath;
                ui(() -> {
                    percentText.setText("100%");
                    progressFill.setLayoutParams(new FrameLayout.LayoutParams(-1, -1));
                    detailText.setText("导入完成 · " + humanSize(total));
                    pathText.setText("鸿蒙系统镜像保存位置：" + path);
                    speedText.setText("");
                    routeText.setText("本地导入");
                });
                ui(() -> { busy = false; launchHarmony(); });
            } catch (Throwable e) {
                ui(() -> {
                    busy = false;
                    actionBtn.setEnabled(true);
                    statusTitle.setText("本地导入失败");
                    statusSub.setText((e.getMessage() == null ? e.toString() : e.getMessage())
                            + "\n请重新选择一个 rootfs.tar.xz 鸿蒙系统镜像。");
                    progressShell.setVisibility(View.GONE);
                    toast("本地镜像导入失败");
                });
            } finally {
                if (storage != null) storage.close();
            }
        }, "andmios-harmony-local");
        worker = t;
        t.start();
    }

    private int dp(float v) { return (int) (v * getResources().getDisplayMetrics().density + 0.5f); }
    private void ui(Runnable r) { runOnUiThread(() -> { if (!isFinishing() && !isDestroyed()) r.run(); }); }
    private void toast(String s) { Toast.makeText(this, s, Toast.LENGTH_SHORT).show(); }

    /** Capture uncaught exceptions (including the Async Service/DisplayActivity that
     *  trigger the system "三方应用异常" dialog) to a readable file in the public folder. */
    private void installCrashDump() {
        final Thread.UncaughtExceptionHandler prev = Thread.getDefaultUncaughtExceptionHandler();
        Thread.setDefaultUncaughtExceptionHandler((t, e) -> {
            try {
                StringBuilder sb = new StringBuilder();
                sb.append("AndmiOS ").append(Build.VERSION.SDK_INT)
                  .append(" thread=").append(t.getName()).append('\n');
                writeThrowable(sb, e);
                String text = sb.toString();
                writeCrashFile("/sdcard/AndmiOS/harmony-crash.txt", text);
                writeCrashFile("/sdcard/Download/AndmiOS/harmony-crash.txt", text);
                android.util.Log.e(TAG, "CRASH\n" + text);
            } catch (Throwable ignored) { }
            if (prev != null) prev.uncaughtException(t, e);
            else System.exit(2);
        });
    }

    private static void writeThrowable(StringBuilder sb, Throwable e) {
        while (e != null) {
            sb.append(e.getClass().getName()).append(": ").append(e.getMessage()).append('\n');
            for (StackTraceElement s : e.getStackTrace()) sb.append("\tat ").append(s).append('\n');
            e = e.getCause();
            if (e != null) sb.append("Caused by:\n");
        }
    }

    private static void writeCrashFile(String path, String text) {
        try {
            java.io.File f = new java.io.File(path);
            java.io.File p = f.getParentFile();
            if (p != null) p.mkdirs();
            try (java.io.FileOutputStream out = new java.io.FileOutputStream(f, false)) {
                out.write(text.getBytes(java.nio.charset.StandardCharsets.UTF_8));
            }
        } catch (Throwable ignored) { }
    }

    /** The OpenHarmony engine is built into AndmiOS; only the ~520MB rootfs image is
     *  downloaded on demand. Ready == image present at the path RootfsAsset reads. */
    private static File rootfsFile(Context c) {
        File f = new File("/sdcard/AndmiOS/" + PublicApkFile.HARMONY_NAME);
        if (f.exists() && f.length() > 500 * 1024 * 1024L) return f;
        File alt = new File("/sdcard/Download/AndmiOS/" + PublicApkFile.HARMONY_NAME);
        if (alt.exists() && alt.length() > 500 * 1024 * 1024L) return alt;
        return null;
    }

    private static boolean installed(Context c) { return rootfsFile(c) != null; }

    private void refreshState() {
        if (installed(this)) {
            statusTitle.setText("鸿蒙空间已就绪");
            statusSub.setText("OpenHarmony 7.0 引擎已内置于 AndmiOS，系统镜像已下载，默认配置：高清 1080p · 竖屏 · 智能渲染 · 90 帧。\n点下方按钮直接启动鸿蒙系统。详见右上角 ?。");
            actionBtn.setText("进入鸿蒙系统");
            actionBtn.setOnClickListener(v -> launchHarmony());
            progressShell.setVisibility(View.GONE);
        } else {
            statusTitle.setText("下载鸿蒙系统镜像");
            statusSub.setText("在安卓上运行完整 OpenHarmony 7.0 系统，免 Root、免刷机。\n引擎已内置于 AndmiOS，只需下载约 520MB 系统镜像（rootfs.tar.xz），可高速下载或从本地选择。");
            actionBtn.setText("高速下载系统镜像");
            actionBtn.setOnClickListener(v -> { if (!busy) startDownload(); });
        }
        if (localBtn != null) localBtn.setVisibility(View.GONE);
    }

    /** Boot the OpenHarmony runtime that is built into this APK. No official app,
     *  no management UI, no root required: HarmonyEngine.prepare() writes the default
     *  1080p VM instance and invokes the built-in rootfs extractor (first boot only),
     *  then we start the in-APK MmspaceService and DisplayActivity directly. */
    /** Dedicated install-stage UI: switched to right after the image download completes.
     *  Shows a live progress bar, extraction speed/ETA, stage message and both the
     *  source image path and the target install location. */
    private void showInstallStage(String title, String sub, String detail) {
        statusTitle.setText(title);
        statusSub.setText(sub);
        percentText.setText("0%");
        progressFill.setLayoutParams(new FrameLayout.LayoutParams(dp(2), -1));
        detailText.setText(detail);
        speedText.setText("正在准备…");
        routeText.setText("内置引擎 · 安装中");
        pathText.setVisibility(View.VISIBLE);
    }

    private void updateInstallProgress(long bytes, long total, long bps) {
        int pct = total > 0 ? (int) Math.min(99, bytes * 100L / total) : 0;
        percentText.setText(pct + "%");
        int barW = barBox.getWidth() > 0 ? barBox.getWidth()
                : getResources().getDisplayMetrics().widthPixels - dp(84);
        progressFill.setLayoutParams(new FrameLayout.LayoutParams(
                Math.max(dp(2), (int) (barW * pct / 100f)), -1));
        String detail = "已解压 " + humanSize(bytes) + " / " + humanSize(total);
        if (bps > 0 && bytes < total) detail += " · 剩余 " + eta(bytes, total, bps);
        detailText.setText(detail);
        speedText.setText(bps > 0 ? "解压速度 " + humanSize(bps) + "/s" : "正在读取镜像…");
        if (pct < 35) {
            statusSub.setText("第 2/3 步 · 正在解压 OpenHarmony 7.0 系统文件（约 1.8GB），请勿关闭页面。\n默认 1080p · 竖屏 · 智能渲染 · 90 帧");
        } else if (pct < 80) {
            statusSub.setText("第 2/3 步 · 正在写入系统分区与组件，请保持屏幕常亮，预计还需 1-2 分钟。\n默认 1080p · 竖屏 · 智能渲染 · 90 帧");
        } else {
            statusSub.setText("第 2/3 步 · 即将完成，正在校验系统完整性并准备启动内核…\n默认 1080p · 竖屏 · 智能渲染 · 90 帧");
        }
    }

    private void launchHarmony() {
        if (busy) return;
        File image = rootfsFile(this);
        if (image == null) { refreshState(); return; }
        busy = true; canceled = false;
        actionBtn.setEnabled(false);
        actionBtn.setText("正在安装鸿蒙系统…");
        if (localBtn != null) localBtn.setVisibility(View.GONE);
        progressShell.setVisibility(View.VISIBLE);
        pauseBtn.setVisibility(View.GONE);
        cancelBtn.setVisibility(View.VISIBLE);

        final String installLoc = new File(getFilesDir(), "rootfs").getAbsolutePath();
        final String locationHint = "系统镜像：" + image.getAbsolutePath()
                + "\n安装位置：" + installLoc;
        showInstallStage("正在安装鸿蒙系统",
                "第 1/3 步 · 正在校验系统镜像并初始化内置引擎…\n默认 1080p · 竖屏 · 智能渲染 · 90 帧",
                "正在校验 rootfs.tar.xz（约 " + humanSize(image.length()) + "）…");
        pathText.setText(locationHint);

        Thread t = new Thread(() -> {
            try {
                // Always (re)write the validated default instance config. On an
                // already-installed system prepare() is skipped, so a stale config
                // from an earlier build would otherwise be rejected by MMSpace.
                writeDefaultInstance();
                Class<?> engine = Class.forName("dev.idroid.harmony.HarmonyEngine");
                // Always initialize the engine global Context, even when rootfs is
                // already installed and prepare() is skipped. Otherwise engine
                // Handler callbacks calling Context.getString() crash with NPE.
                java.lang.reflect.Method initCtx = engine.getMethod("initContext", Context.class);
                initCtx.invoke(null, this);
                java.lang.reflect.Method isReady = engine.getMethod("isReady", Context.class);
                java.lang.reflect.Method prepare = engine.getMethod("prepare", Context.class, String.class);

                if (!Boolean.TRUE.equals(isReady.invoke(null, this))) {
                    // The extractor runs inside prepare(); watch the unpacked bytes to drive
                    // a real, live progress bar with speed and ETA.
                    Thread watcher = new Thread(() -> {
                        long lastTick = System.currentTimeMillis(), lastBytes = 0;
                        double smooth = 0;
                        while (!canceled && !Thread.currentThread().isInterrupted()) {
                            try {
                                long bytes = dirSize(new File(getFilesDir(), "rootfs"));
                                long now = System.currentTimeMillis();
                                long dt = now - lastTick;
                                if (dt >= 500) {
                                    double inst = (bytes - lastBytes) * 1000.0 / dt;
                                    smooth = smooth <= 0 ? inst : smooth * 0.55 + inst * 0.45;
                                    final long b = bytes, bb = Math.max(0, (long) smooth);
                                    ui(() -> updateInstallProgress(b, ROOTFS_UNPACK_BYTES, bb));
                                    lastTick = now;
                                    lastBytes = bytes;
                                }
                                Thread.sleep(250);
                            } catch (Throwable ignored) { break; }
                        }
                    }, "andmios-harmony-unpack-watch");
                    watcher.start();
                    prepare.invoke(null, this, DEFAULT_INSTANCE_JSON);
                    watcher.interrupt();
                    if (canceled) { ui(this::cancelRootBoot); return; }
                } else {
                    ui(() -> {
                        percentText.setText("100%");
                        progressFill.setLayoutParams(new FrameLayout.LayoutParams(-1, -1));
                        detailText.setText("系统镜像已就绪");
                        speedText.setText("无需重复解压");
                    });
                }
                ui(() -> {
                    percentText.setText("100%");
                    progressFill.setLayoutParams(new FrameLayout.LayoutParams(-1, -1));
                    detailText.setText("安装完成 · 正在启动 OpenHarmony 7.0");
                    speedText.setText("");
                    routeText.setText("内置引擎 · 启动中");
                    statusTitle.setText("正在进入鸿蒙系统");
                    statusSub.setText("第 3/3 步 · 内置引擎已就绪，正在拉起鸿蒙桌面…\n" + locationHint);
                    actionBtn.setText("正在进入鸿蒙…");
                });

                Intent svc = new Intent();
                svc.setComponent(new ComponentName(getPackageName(), "com.mmspace.app.runtime.MmspaceService"));
                svc.setAction("com.mmspace.app.START");
                svc.putExtra("instance", VM_ID);
                // Use startService(), NOT startForegroundService(): the engine calls
                // Service.startForeground() only after its own initialization, which can
                // exceed Android's 5s FGS timeout and trigger
                // ForegroundServiceDidNotStartInTimeException. A normal start from this
                // foreground Activity lets the service promote itself when ready.
                startService(svc);
                Thread.sleep(1500);

                Intent disp = new Intent();
                disp.setComponent(new ComponentName(getPackageName(), "com.mmspace.app.DisplayActivity"));
                disp.putExtra("instance", VM_ID);
                disp.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
                startActivity(disp);
                ui(() -> {
                    busy = false;
                    progressShell.setVisibility(View.GONE);
                    finish();
                });
            } catch (Throwable e) {
                StringBuilder sb = new StringBuilder();
                writeThrowable(sb, e);
                String detail = sb.toString();
                writeCrashFile("/sdcard/AndmiOS/harmony-crash.txt", detail);
                writeCrashFile("/sdcard/Download/AndmiOS/harmony-crash.txt", detail);
                android.util.Log.e(TAG, "LAUNCH FAIL\n" + detail);
                ui(() -> {
                    busy = false;
                    canceled = true;
                    progressShell.setVisibility(View.GONE);
                    statusTitle.setText("安装鸿蒙空间遇到问题");
                    statusSub.setText("错误详情已保存到 /sdcard/AndmiOS/harmony-crash.txt\n"
                            + (detail.length() > 420 ? detail.substring(0, 420) + "…" : detail));
                    actionBtn.setEnabled(true);
                    actionBtn.setText("重试进入鸿蒙");
                    actionBtn.setOnClickListener(v -> launchHarmony());
                });
            }
        }, "andmios-harmony-boot");
        worker = t;
        t.start();
    }

    private void writeDefaultInstance() throws Exception {
        File instDir = new File(getFilesDir(), "vms/1");
        if (!instDir.exists() && !instDir.mkdirs()) {
            throw new IllegalStateException("Cannot create " + instDir);
        }
        File jf = new File(instDir, "instance.json");
        FileOutputStream out = new FileOutputStream(jf);
        try {
            out.write(DEFAULT_INSTANCE_JSON.getBytes(java.nio.charset.StandardCharsets.UTF_8));
        } finally {
            out.close();
        }
        getSharedPreferences("mmspace.instances", Context.MODE_PRIVATE)
                .edit().putString("selected", VM_ID).commit();
    }

    private static long dirSize(File f) {
        if (f == null || !f.exists()) return 0;
        File[] list = f.listFiles();
        if (list == null) return 0;
        long total = 0;
        for (File child : list) {
            if (child.isDirectory()) total += dirSize(child);
            else total += child.length();
        }
        return total;
    }

    private void cancelRootBoot() {
        busy = false;
        canceled = true;
        progressShell.setVisibility(View.GONE);
        statusTitle.setText("已取消启动");
        actionBtn.setEnabled(true);
        refreshState();
    }

    // ---------- iOS-style UI ----------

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
            } else top = insets.getSystemWindowInsetTop();
            root.setPadding(dp(20), top + dp(12), dp(20), dp(24));
            return insets;
        });
        frame.addView(root, new FrameLayout.LayoutParams(-1, -1));

        // iOS navigation bar: back circle + large title + help circle
        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setLayoutParams(new LinearLayout.LayoutParams(-1, -2));
        TextView back = circleButton("‹");
        back.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 28);
        back.setOnClickListener(v -> finish());
        bar.addView(back);
        TextView title = new TextView(this);
        title.setText("鸿蒙空间");
        title.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 18);
        title.setTypeface(Typeface.create(Typeface.DEFAULT, Typeface.BOLD));
        title.setTextColor(Color.WHITE);
        title.setPadding(dp(14), 0, 0, 0);
        bar.addView(title, new LinearLayout.LayoutParams(0, -2, 1f));
        TextView help = circleButton("?");
        help.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 17);
        help.setOnClickListener(v -> showFirstTimeHelp());
        bar.addView(help);
        root.addView(bar);

        // Hero: Harmony logo + high-brightness blue headline
        LinearLayout hero = new LinearLayout(this);
        hero.setOrientation(LinearLayout.VERTICAL);
        hero.setGravity(Gravity.CENTER);
        hero.setLayoutParams(new LinearLayout.LayoutParams(-1, 0, 1f));

        ImageView logo = new ImageView(this);
        logo.setImageResource(R.drawable.ic_harmony_logo);
        logo.setColorFilter(BLUE);
        logo.setPadding(0, 0, 0, 0);
        int logoSize = dp(96);
        logo.setLayoutParams(new LinearLayout.LayoutParams(logoSize, logoSize));
        hero.addView(logo);

        TextView big = new TextView(this);
        big.setText("OpenHarmony");
        big.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 34);
        big.setTypeface(Typeface.create(Typeface.DEFAULT, Typeface.BOLD));
        big.setTextColor(BLUE);
        big.setShadowLayer(dp(14), 0, 0, 0x442997FF);
        big.setPadding(0, dp(10), 0, 0);
        hero.addView(big);

        TextView sub = new TextView(this);
        sub.setText("鸿蒙空间 7.0 · 在安卓上运行完整开源鸿蒙");
        sub.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 13);
        sub.setTextColor(0xCCFFFFFF);
        sub.setPadding(0, dp(6), 0, 0);
        hero.addView(sub);
        root.addView(hero);

        // iOS grouped glass card
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        GradientDrawable surface = new GradientDrawable();
        surface.setShape(GradientDrawable.RECTANGLE);
        surface.setColor(0xD92C2C2E);
        surface.setCornerRadius(dp(24));
        surface.setStroke(dp(1), 0x38FFFFFF);
        card.setBackground(surface);
        card.setPadding(dp(22), dp(22), dp(22), dp(22));
        root.addView(card);

        statusTitle = new TextView(this);
        statusTitle.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 22);
        statusTitle.setTypeface(Typeface.create(Typeface.DEFAULT, Typeface.BOLD));
        statusTitle.setTextColor(Color.WHITE);
        card.addView(statusTitle);

        statusSub = new TextView(this);
        statusSub.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 13.5f);
        statusSub.setTextColor(0xC8FFFFFF);
        statusSub.setPadding(0, dp(6), 0, 0);
        card.addView(statusSub);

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
        detailText.setPadding(0, dp(8), 0, 0);
        progressShell.addView(detailText);

        pathText = new TextView(this);
        pathText.setText("鸿蒙固件保存位置：/sdcard/AndmiOS/（系统限制时使用 Download/AndmiOS）");
        pathText.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 11);
        pathText.setTextColor(0xA8FFFFFF);
        pathText.setTextIsSelectable(true);
        progressShell.addView(pathText);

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
        pauseBtn.setOnClickListener(v -> {
            paused = !paused;
            pauseBtn.setText(paused ? "继续" : "暂停");
        });
        cancelBtn.setOnClickListener(v -> { canceled = true; });

        actionBtn = pillButton("高速下载系统镜像", true);
        actionBtn.setPadding(dp(12), dp(14), dp(12), dp(14));
        LinearLayout.LayoutParams abp = new LinearLayout.LayoutParams(-1, -2);
        abp.topMargin = dp(18);
        card.addView(actionBtn, abp);

        localBtn = pillButton("从本地选择镜像", false);
        localBtn.setPadding(dp(12), dp(12), dp(12), dp(12));
        LinearLayout.LayoutParams lbp = new LinearLayout.LayoutParams(-1, -2);
        lbp.topMargin = dp(10);
        card.addView(localBtn, lbp);
        localBtn.setOnClickListener(v -> pickLocalFirmware());

        setContentView(frame);
    }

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
        bg.addState(new int[]{android.R.attr.state_pressed}, rounded(primary ? 0xFFD1D1D6 : 0x66FFFFFF, dp(22)));
        bg.addState(new int[]{}, rounded(primary ? 0xFF2997FF : 0x3DFFFFFF, dp(22)));
        t.setBackground(bg);
        t.setTextColor(primary ? Color.WHITE : Color.WHITE);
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
        GradientDrawable d = new GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT, new int[]{c1, c2});
        d.setShape(GradientDrawable.RECTANGLE);
        d.setCornerRadius(dp(6));
        return d;
    }

    private static final class Backdrop extends View {
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        Backdrop(Context c) { super(c); }
        @Override protected void onDraw(Canvas c) {
            int w = getWidth(), h = getHeight();
            if (w <= 0 || h <= 0) return;
            c.drawColor(0xFF0D0B24);
            try {
                p.setShader(new LinearGradient(0, 0, w * 0.4f, h,
                        new int[]{0xFF0D0B24, 0xFF1A1240, 0xFF2B1446, 0xFF120C2A},
                        new float[]{0f, 0.42f, 0.75f, 1f}, Shader.TileMode.CLAMP));
                c.drawRect(0, 0, w, h, p);
            } catch (Throwable ignored) { }
            try {
                p.setShader(new RadialGradient(w * 0.5f, h * 0.26f, w * 0.62f,
                        new int[]{0x663A9BFF, 0x222997FF, 0x00000000},
                        new float[]{0f, 0.5f, 1f}, Shader.TileMode.CLAMP));
                c.drawRect(0, 0, w, h, p);
            } catch (Throwable ignored) { }
            try { p.setShader(null); } catch (Throwable ignored) { }
        }
    }

    private void showFirstTimeHelp() {
        new AlertDialog.Builder(this)
                .setTitle("首次启动鸿蒙须知")
                .setMessage("1. OpenHarmony 7.0 运行引擎（native .so 与核心 dex）已内置于 AndmiOS，免 Root、免刷机。只需下载约 520MB 的 rootfs.tar.xz 系统镜像，首次启动时由内置引擎解压出约 1.8GB 系统。可点「高速下载系统镜像」，也可点「从本地选择镜像」选已下载的 rootfs.tar.xz。\n\n"
                        + "2. Android 12 及以上：先开启「开发者选项」，并打开「停止限制子进程」，否则鸿蒙后台服务可能受限。\n\n"
                        + "3. 默认虚拟机配置已按你的选择预设：高清 1080p · 竖屏 · 智能渲染 · 90 帧，麦克风/相机/定位关闭，剪切板与传感器开启；启动即直达鸿蒙桌面，无独立管理界面与任务卡片。\n\n"
                        + "4. 首次启动需解压约 1.8GB 系统镜像，请预留至少 10GB 空闲存储并耐心等待。\n\n"
                        + "这是开源鸿蒙 OpenHarmony 7.0，不是华为商用 HarmonyOS，无华为账号 / HMS / 应用市场。")
                .setPositiveButton("去开发者选项", (d, w) -> {
                    try {
                        startActivity(new Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS));
                    } catch (Throwable ignored) { toast("请自行在设置中开启开发者选项"); }
                })
                .setNegativeButton("知道了", null)
                .show();
    }

    // ---------- full-speed download engine (same proven logic as UpdateActivity) ----------

    private static final class ProbeResult {
        final String[] urls;
        ProbeResult(String[] urls) { this.urls = urls; }
    }

    private static final class RoutePool {
        static final int FAILS_TO_DEGRADE = 3;
        final String[] urls;
        int idx = 0, fails = 0;
        RoutePool(String[] urls) { this.urls = urls.length > 0 ? urls : new String[]{ "" }; }
        synchronized String pick() { return urls[idx]; }
        synchronized boolean bad(String url) {
            if (!url.equals(urls[idx])) return false;
            if (++fails < FAILS_TO_DEGRADE) return false;
            if (idx + 1 >= urls.length) return false;
            idx++; fails = 0;
            return true;
        }
        synchronized boolean degrade(String url) {
            if (!url.equals(urls[idx])) return false;
            if (idx + 1 >= urls.length) return false;
            idx++; fails = 0;
            return true;
        }
        synchronized void good() { fails = 0; }
        synchronized String activeName() {
            String p = urls[idx];
            if (TextUtils.isEmpty(p)) return "GitHub 直连";
            if (p.contains("gh-proxy.cc")) return "gh-proxy.cc";
            if (p.contains("gh-proxy.org")) return "gh-proxy.org";
            if (p.contains("ghproxy.net")) return "ghproxy.net";
            if (p.contains("ghfast.top")) return "ghfast.top";
            if (p.contains("gitmirror")) return "gitmirror";
            if (p.contains("gh-proxy.com")) return "gh-proxy.com";
            return "加速线路";
        }
    }

    private void startDownload() {
        if (busy) return;
        busy = true; canceled = false; paused = false;
        actionBtn.setEnabled(false);
        actionBtn.setText("正在高速下载系统镜像…");
        if (localBtn != null) localBtn.setVisibility(View.GONE);
        progressShell.setVisibility(View.VISIBLE);
        percentText.setText("0%");
        detailText.setText("正在探测最快线路…");
        speedText.setText("");
        routeText.setText("测速选线中");
        pathText.setText("鸿蒙固件保存位置：/sdcard/AndmiOS/（系统限制时使用 Download/AndmiOS）");
        pauseBtn.setText("暂停");
        Thread t = new Thread(this::downloadFirmware, "andmios-harmony-dl");
        worker = t;
        t.start();
    }

    private void downloadFirmware() {
        PublicApkFile.Output storage = null;
        try {
            ProbeResult probed = probeRoutes();
            if (probed.urls.length == 0) {
                ui(() -> failDownload("全部线路探测失败，请检查网络"));
                return;
            }
            final RoutePool pool = new RoutePool(
                    !TextUtils.isEmpty(chosenRoute) ? new String[]{ chosenRoute } : probed.urls);
            ui(() -> routeText.setText(pool.activeName() + " · 16 线程满速"));

            long total = FIRMWARE_SIZE > 0 ? FIRMWARE_SIZE : probeSize(probed.urls);
            if (total <= 0) { ui(() -> failDownload("无法获取固件大小，请重试")); return; }

            storage = PublicApkFile.openForDownload(this, PublicApkFile.HARMONY_NAME,
                    "harmony-fw-1.7.1", total);
            final String publicPath = storage.path;
            ui(() -> pathText.setText("鸿蒙固件保存位置：" + publicPath));
            long existing = storage.size();
            if (existing == total) {
                finishDownload(storage, total, pool.activeName());
                return;
            }
            try (FileChannel initial = storage.openChannel()) {
                initial.truncate(0);
                initial.position(total - 1);
                initial.write(java.nio.ByteBuffer.allocate(1));
            }

            final long totalSize = total;
            final int nWorkers = 16;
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

            final java.util.concurrent.atomic.AtomicBoolean reportStop =
                    new java.util.concurrent.atomic.AtomicBoolean(false);
            Thread reporter = new Thread(() -> {
                long lastTick = System.currentTimeMillis(), lastDone = 0;
                double smooth = 0;
                while (!canceled && !reportStop.get()) {
                    try { Thread.sleep(300); } catch (InterruptedException ignored) { }
                    if (paused) { lastTick = System.currentTimeMillis();
                        lastDone = completedBytes(segDone, nSegs, segSize, totalSize); continue; }
                    long now = System.currentTimeMillis();
                    long d = completedBytes(segDone, nSegs, segSize, totalSize);
                    long dt = now - lastTick;
                    if (dt >= 300) {
                        double inst = (d - lastDone) * 1000.0 / dt;
                        smooth = smooth <= 0 ? inst : smooth * 0.6 + inst * 0.4;
                        final long dd = d, tt = totalSize, bb = (long) smooth;
                        final String lbl = pool.activeName() + " · " + nWorkers + " 线程";
                        ui(() -> updateProgress(dd, tt, bb, lbl));
                        lastTick = now; lastDone = d;
                    }
                }
            }, "andmios-harmony-progress");
            reporter.start();

            final long deadline = System.currentTimeMillis() + 30 * 60 * 1000L;
            final long startAt = System.currentTimeMillis();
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
                                boolean segOk = false, requeued = false;
                                for (int attempt = 0; attempt < 24 && !canceled && !rangeBroken.get(); attempt++) {
                                    String node = pool.pick();
                                    try {
                                        long pos = start + segDone.get(idx);
                                        if (pos > end) { segOk = true; break; }
                                        boolean rescue = System.currentTimeMillis() - startAt > 15000L;
                                        downloadRange(node, pos, end, raf, idx, start, segDone, rescue);
                                        pool.good();
                                        if (start + segDone.get(idx) > end) { segOk = true; break; }
                                    } catch (RangeUnsupportedException e) {
                                        if (!pool.degrade(node)) { rangeBroken.set(true); pending.offer(idx); requeued = true; break; }
                                        try { Thread.sleep(150); } catch (InterruptedException ignored) { }
                                    } catch (StalledSegmentException e) {
                                        pool.degrade(node);
                                        try { Thread.sleep(150); } catch (InterruptedException ignored) { }
                                    } catch (Throwable e) {
                                        pool.bad(node);
                                        try { Thread.sleep(250); } catch (InterruptedException ignored) { }
                                    }
                                }
                                if (!segOk && !requeued && !canceled && !rangeBroken.get()) {
                                    if (segFails.incrementAndGet(idx) < 8) pending.offer(idx);
                                }
                            } finally { inFlight.decrementAndGet(); }
                        }
                    } catch (Throwable ignored) { }
                }, "andmios-harmony-worker-" + t);
                workers[t].start();
            }
            for (Thread t : workers) t.join();
            if (rangeBroken.get() && !canceled)
                rangeFallback(pool.pick(), totalSize, storage, segDone, nSegs, segSize);
            reportStop.set(true);
            reporter.interrupt();

            if (canceled) { ui(this::cancelDone); return; }
            long got = completedBytes(segDone, nSegs, segSize, totalSize);
            if (got >= totalSize) finishDownload(storage, totalSize, pool.activeName());
            else ui(() -> failDownload("下载不完整（" + humanSize(got) + " / " + humanSize(totalSize) + "），请重试"));
        } catch (Throwable e) {
            ui(() -> failDownload("下载异常：" + (e.getMessage() == null ? e.toString() : e.getMessage())));
        } finally {
            if (storage != null) storage.close();
        }
    }

    private ProbeResult probeRoutes() {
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
                    conn = openRangeConnection(MIRRORS[idx] + FIRMWARE_URL, 0, PROBE_BYTES - 1);
                    int code = conn.getResponseCode();
                    if (code != 200 && code != 206) { bps[idx] = 0; return; }
                    long got = 0;
                    try (InputStream in = conn.getInputStream()) {
                        byte[] b = new byte[16384]; int n;
                        while (got < PROBE_BYTES && System.currentTimeMillis() - t0 < PROBE_MS
                                && (n = in.read(b)) > 0) got += n;
                    }
                    if (got < 16384) { bps[idx] = 0; return; }
                    long rate = got * 1000L / Math.max(1, System.currentTimeMillis() - t0);
                    bps[idx] = rate;
                    sp.edit().putLong("bps_" + idx, rate).apply();
                } catch (Throwable ignored) { bps[idx] = 0; }
                finally { if (conn != null) conn.disconnect(); }
            }, "harmony-probe-" + idx);
            ts[i].start();
        }
        for (Thread t : ts) { try { t.join(PROBE_MS + 800); } catch (InterruptedException ignored) { } }
        List<Integer> ok = new ArrayList<>();
        for (int i = 0; i < MIRRORS.length; i++) if (bps[i] > 0) ok.add(i);
        ok.sort((a, b) -> {
            boolean da = TextUtils.isEmpty(MIRRORS[a]), db = TextUtils.isEmpty(MIRRORS[b]);
            if (da != db) return da ? 1 : -1;
            return Long.compare(bps[b], bps[a]);
        });
        String[] urls = new String[ok.size()];
        for (int i = 0; i < ok.size(); i++) urls[i] = MIRRORS[ok.get(i)];
        return new ProbeResult(urls);
    }

    private long probeSize(String[] routes) {
        for (String r : routes) {
            HttpURLConnection conn = null;
            try {
                conn = openRangeConnection(r + FIRMWARE_URL, 0, 0);
                if (conn.getResponseCode() == 206) {
                    String cr = conn.getHeaderField("Content-Range");
                    if (cr != null && cr.indexOf('/') >= 0)
                        return Long.parseLong(cr.substring(cr.lastIndexOf('/') + 1).trim());
                }
                long cl = conn.getContentLengthLong();
                if (cl > 0) return cl;
            } catch (Throwable ignored) { }
            finally { if (conn != null) conn.disconnect(); }
        }
        return -1;
    }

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

    private void downloadRange(String prefix, long from, long to, FileChannel raf, int segIdx,
                               long segStart, java.util.concurrent.atomic.AtomicLongArray segDone,
                               boolean rescue) throws Exception {
        HttpURLConnection conn = openRangeConnection(prefix + FIRMWARE_URL, from, to);
        try {
            int code = conn.getResponseCode();
            if (code == 200) throw new RangeUnsupportedException();
            if (code != 206) throw new IllegalStateException("HTTP " + code);
            long pos = from, winStart = System.currentTimeMillis(), winBytes = 0;
            try (InputStream in = conn.getInputStream()) {
                byte[] buf = new byte[1 << 16]; int n;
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
                        long now = System.currentTimeMillis(), dt = now - winStart;
                        if (dt >= STALL_WINDOW_MS) {
                            if (pos <= to && winBytes * 1000L / dt < STALL_MIN_BPS)
                                throw new StalledSegmentException();
                            winStart = now; winBytes = 0;
                        }
                    }
                }
            }
        } finally { conn.disconnect(); }
    }

    private void rangeFallback(String prefix, long totalSize, PublicApkFile.Output storage,
                               java.util.concurrent.atomic.AtomicLongArray segDone,
                               int nSegs, long segSize) throws Exception {
        HttpURLConnection conn = openRangeConnection(prefix + FIRMWARE_URL, 0, totalSize - 1);
        try (FileChannel raf = storage.openChannel(); InputStream in = conn.getInputStream()) {
            byte[] buf = new byte[1 << 16];
            long pos = 0; int n;
            while (!canceled && pos < totalSize && (n = in.read(buf)) > 0) {
                long prev = pos;
                raf.position(pos);
                raf.write(java.nio.ByteBuffer.wrap(buf, 0, n));
                pos += n;
                int first = (int) (prev / segSize);
                int last = (int) Math.min(nSegs - 1, (pos - 1) / segSize);
                for (int i = first; i <= last; i++)
                    segDone.set(i, Math.min(segSize, pos - i * segSize));
            }
        } finally { conn.disconnect(); }
    }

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

    private static final class RangeUnsupportedException extends Exception {
        RangeUnsupportedException() { super("proxy ignored Range"); }
    }
    private static final class StalledSegmentException extends Exception {
        StalledSegmentException() { super("tail segment stalled"); }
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
        routeText.setText(route.startsWith("本地") ? route : "线路：" + route);
    }

    private void finishDownload(PublicApkFile.Output out, long size, String route) {
        PublicApkFile.markPublished(this, PublicApkFile.HARMONY_NAME);
        final String publicPath = out.path;
        ui(() -> {
            percentText.setText("100%");
            progressFill.setLayoutParams(new FrameLayout.LayoutParams(-1, -1));
            detailText.setText("下载完成 · " + humanSize(size));
            pathText.setText("鸿蒙固件保存位置：" + publicPath);
            speedText.setText("");
            routeText.setText("线路：" + route);
            statusTitle.setText("系统镜像下载完成");
            statusSub.setText("正在切换到安装流程…");
            actionBtn.setText("正在安装鸿蒙系统…");
            busy = false;
            launchHarmony();
        });
    }

    private void failDownload(String msg) {
        busy = false;
        actionBtn.setEnabled(true);
        actionBtn.setText("重试下载");
        actionBtn.setOnClickListener(v -> { if (!busy) startDownload(); });
        if (localBtn != null) localBtn.setVisibility(View.VISIBLE);
        statusTitle.setText("下载遇到问题");
        statusSub.setText(msg + "\n也可点「从本地选择镜像」直接选择已下载的 rootfs.tar.xz。");
        toast(msg);
    }

    private void cancelDone() {
        busy = false;
        progressShell.setVisibility(View.GONE);
        statusTitle.setText("已取消下载");
        actionBtn.setEnabled(true);
        refreshState();
    }

    private static String humanSize(long bytes) {
        if (bytes < 1024) return bytes + " B";
        double v = bytes; String[] u = {"KB", "MB", "GB"}; int i = -1;
        while (v >= 1024 && i < u.length - 1) { v /= 1024; i++; }
        return String.format(Locale.ROOT, "%.1f %s", v, u[i]);
    }

    private static String eta(long done, long total, long bps) {
        if (bps <= 0 || total <= done) return "--";
        long s = (total - done) / bps;
        if (s < 60) return s + " 秒";
        return (s / 60) + " 分 " + (s % 60) + " 秒";
    }
}
