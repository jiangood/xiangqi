package com.happy.xiangqi.ui;

import android.Manifest;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.media.projection.MediaProjectionConfig;
import android.media.projection.MediaProjectionManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.text.format.Formatter;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.SeekBar;
import android.widget.TextView;
import android.widget.Toast;

import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.content.ContextCompat;

import com.happy.xiangqi.BuildConfig;
import com.happy.xiangqi.R;
import com.happy.xiangqi.capture.CaptureService;
import com.happy.xiangqi.core.Advisor;
import com.happy.xiangqi.core.AppVersion;
import com.happy.xiangqi.core.Settings;
import com.happy.xiangqi.core.UpdateChecker;
import com.happy.xiangqi.databinding.ActivityMainBinding;
import com.happy.xiangqi.engine.PikafishEngine;

import java.io.File;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class MainActivity extends AppCompatActivity {

    /** Startup check runs at most this often; the button always checks. */
    private static final long UPDATE_CHECK_INTERVAL_MS = 24L * 60 * 60 * 1000;
    /** Known package names of JJ Xiangqi (official, Xiaomi store, Application Treasure). */
    private static final String[] JJ_PACKAGES = {
            "cn.jj.chess",
            "cn.jj.chess.mi",
            "com.tencent.tmgp.cn.jj.chess2"
    };

    private ActivityMainBinding b;
    private ActivityResultLauncher<Intent> projectionLauncher;
    private ActivityResultLauncher<String> notificationLauncher;
    private ActivityResultLauncher<String> pickShotLauncher;
    /** Guards auto-start so returning from the consent dialog does not prompt again. */
    private boolean autoStartRequested;
    private boolean autoStartPermissionSent;
    /** One background check at a time; the button is disabled while it runs. */
    private boolean updateCheckRunning;
    private boolean autoUpdateChecked;
    private boolean updateDownloading;
    private UpdateChecker.Download activeUpdateDownload;
    private AlertDialog updateDownloadDialog;
    /** Downloaded APK waiting for the user to enable "install unknown apps". */
    private File pendingInstallApk;
    private final ExecutorService updateExecutor = Executors.newSingleThreadExecutor();

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        b = ActivityMainBinding.inflate(getLayoutInflater());
        setContentView(b.getRoot());

        projectionLauncher = registerForActivityResult(
                new ActivityResultContracts.StartActivityForResult(),
                result -> {
                    if (result.getResultCode() == RESULT_OK && result.getData() != null) {
                        CaptureService.start(this, result.getResultCode(), result.getData());
                        toast("已启动，点悬浮提示框获取走法建议");
                        // The service is created asynchronously; refresh the toggle shortly after.
                        b.buttonStartStop.postDelayed(this::updateStartStop, 600);
                    } else {
                        toast("未获得屏幕捕获权限");
                    }
                });

        notificationLauncher = registerForActivityResult(
                new ActivityResultContracts.RequestPermission(),
                granted -> {
                    if (!granted) {
                        toast("未授予通知权限，前台服务可能无法保活");
                    }
                });

        pickShotLauncher = registerForActivityResult(
                new ActivityResultContracts.GetContent(),
                uri -> {
                    if (uri != null) {
                        startActivity(ShotActivity.intentFor(this, uri));
                    }
                });

        b.buttonPickShot.setOnClickListener(v -> pickShotLauncher.launch("image/*"));
        b.buttonExit.setOnClickListener(v -> exitApp());
        setupSettings();
        setupUpdate();
        b.buttonToggleSettings.setOnClickListener(v -> toggleSettings());
        b.buttonHelp.setOnClickListener(v -> showHelp());
        b.buttonLaunchJj.setOnClickListener(v -> launchJjXiangqi());
        b.buttonStartStop.setOnClickListener(v -> {
            if (CaptureService.isRunning()) {
                CaptureService.stop(this);
                toast("已停止");
                b.buttonStartStop.postDelayed(this::updateStartStop, 300);
            } else {
                requestProjection();
            }
        });
        b.textStatus.setText(statusText());
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        // MainActivity is singleTask, so tapping the launcher again lands here rather than in
        // onCreate. Treat it as a fresh open: let auto-start ask once more.
        autoStartRequested = false;
        autoStartPermissionSent = false;
    }

    @Override
    protected void onResume() {
        super.onResume();
        updateStartStop();
        maybeInstallPendingUpdate();
        maybeAutoStart();
        maybeAutoCheckUpdate();
    }

    @Override
    protected void onDestroy() {
        if (activeUpdateDownload != null) {
            activeUpdateDownload.cancel();
            activeUpdateDownload = null;
        }
        if (updateDownloadDialog != null) {
            updateDownloadDialog.dismiss();
            updateDownloadDialog = null;
        }
        pendingInstallApk = null;
        updateExecutor.shutdownNow();
        super.onDestroy();
    }

    /**
     * Auto-start opens the capture flow as soon as the main screen appears. Android does not
     * allow silent screen capture, so the system consent dialog still appears — this only saves
     * the extra tap on 启动. It is skipped when the service is already running (returning from
     * the game) and when the user has turned the setting off.
     */
    private void maybeAutoStart() {
        if (!Advisor.getSettings().isAutoStart()
                || autoStartRequested
                || CaptureService.isRunning()) {
            return;
        }
        if (!hasOverlayPermission()) {
            if (!autoStartPermissionSent) {
                autoStartPermissionSent = true;
                requestProjection();  // toast + overlay-permission page
            }
            return;
        }
        autoStartRequested = true;
        requestProjection();
    }

    /** Close the floating service and this task, then end the process so the app is really gone. */
    private void exitApp() {
        if (CaptureService.isRunning()) {
            CaptureService.stop(this);
        }
        finishAndRemoveTask();
        System.exit(0);
    }

    /** Open JJ Xiangqi with one tap; if it is not installed, say so instead of failing silently. */
    private void launchJjXiangqi() {
        Intent launch = resolveJjLaunchIntent();
        if (launch == null) {
            toast("未安装 JJ 象棋");
            return;
        }
        try {
            startActivity(launch);
        } catch (ActivityNotFoundException | SecurityException e) {
            toast("无法启动 JJ 象棋");
        }
    }

    private Intent resolveJjLaunchIntent() {
        PackageManager pm = getPackageManager();
        for (String pkg : JJ_PACKAGES) {
            Intent intent = pm.getLaunchIntentForPackage(pkg);
            if (intent != null) {
                return intent;
            }
        }
        // Store builds sometimes change the package suffix; fall back to the visible label.
        Intent launcher = new Intent(Intent.ACTION_MAIN)
                .addCategory(Intent.CATEGORY_LAUNCHER);
        List<ResolveInfo> activities = pm.queryIntentActivities(launcher, 0);
        for (ResolveInfo info : activities) {
            CharSequence label = info.loadLabel(pm);
            if (label == null) {
                continue;
            }
            String text = label.toString().replace(" ", "").toUpperCase();
            if (text.contains("JJ") && text.contains("象棋")) {
                Intent intent = new Intent(Intent.ACTION_MAIN)
                        .addCategory(Intent.CATEGORY_LAUNCHER)
                        .setClassName(info.activityInfo.packageName, info.activityInfo.name);
                intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                return intent;
            }
        }
        return null;
    }

    /** Advanced settings stay collapsed until asked for; defaults are enough to just start. */
    private void toggleSettings() {
        boolean show = b.settingsPanel.getVisibility() != View.VISIBLE;
        b.settingsPanel.setVisibility(show ? View.VISIBLE : View.GONE);
        b.buttonToggleSettings.setText(show ? "设置 ⌄" : "设置 ›");
    }

    private void showHelp() {
        new AlertDialog.Builder(this)
                .setTitle("使用说明")
                .setMessage("1. 点「启动」，按提示授予录屏和悬浮窗权限\n"
                        + "2. 点「打开 JJ 象棋」，或切回任意象棋游戏\n"
                        + "3. 点悬浮提示框，识别棋盘并显示推荐走法\n"
                        + "   长按悬浮提示框打开本应用主界面，点「退出应用」可完全退出\n"
                        + "   设置里可勾选「摇动手机触发识别」或「自动识别（棋盘变化时）」，默认关闭\n"
                        + "   检测到对方回合、回放（有上一步/下一步）或无倒计时圆圈时不识别\n"
                        + "   设置里打开「点击时显示识别结果」后，每次识别会在棋盘上标注棋子（默认关闭）\n\n"
                        + "也可以点「选图分析」，从相册选一张棋盘截图复盘。")
                .setPositiveButton("知道了", null)
                .show();
    }

    /** One button toggles the capture service: 启动 when stopped, 停止 while running. */
    private void updateStartStop() {
        b.buttonStartStop.setText(CaptureService.isRunning() ? "停止" : "启动");
        b.textStatus.setText(statusText());
    }

    /**
     * Bind the two engine settings. Depth is applied per search, so it saves immediately; the
     * thread count only takes effect when a child process starts, so a running capture service is
     * asked to rebuild its engine.
     */
    private void setupSettings() {
        final Settings settings = Advisor.getSettings();

        int depth = settings.getSearchDepth();
        b.seekDepth.setMax(Settings.MAX_SEARCH_DEPTH - Settings.MIN_SEARCH_DEPTH);
        b.seekDepth.setProgress(depth - Settings.MIN_SEARCH_DEPTH);
        showDepth(depth);
        b.seekDepth.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar bar, int progress, boolean fromUser) {
                int d = Settings.MIN_SEARCH_DEPTH + progress;
                showDepth(d);
                if (fromUser) {
                    settings.setSearchDepth(d);
                }
            }

            @Override
            public void onStartTrackingTouch(SeekBar bar) {
            }

            @Override
            public void onStopTrackingTouch(SeekBar bar) {
            }
        });

        final int cores = Runtime.getRuntime().availableProcessors();
        final int auto = PikafishEngine.defaultThreads();
        int threads = Math.max(0, Math.min(settings.getEngineThreads(), cores));
        b.seekThreads.setMax(cores);
        b.seekThreads.setProgress(threads);
        showThreads(threads, auto, cores);
        b.seekThreads.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar bar, int progress, boolean fromUser) {
                showThreads(progress, auto, cores);
            }

            @Override
            public void onStartTrackingTouch(SeekBar bar) {
            }

            @Override
            public void onStopTrackingTouch(SeekBar bar) {
                int value = bar.getProgress();
                settings.setEngineThreads(value);
                showThreads(value, auto, cores);
                if (CaptureService.isRunning()) {
                    CaptureService.restartEngine(MainActivity.this);
                    toast("线程数已保存，引擎正在按新线程数重启");
                }
            }
        });

        b.checkShowFen.setChecked(settings.isShowFen());
        b.checkShowFen.setOnCheckedChangeListener(
                (button, checked) -> settings.setShowFen(checked));

        b.checkLiveRecognition.setChecked(settings.isShowRecognition());
        b.checkLiveRecognition.setOnCheckedChangeListener((button, checked) -> {
            settings.setShowRecognition(checked);
            if (!checked && CaptureService.isRunning()) {
                CaptureService.clearMarks(this);
            }
        });

        b.checkAutoStart.setChecked(settings.isAutoStart());
        b.checkAutoStart.setOnCheckedChangeListener(
                (button, checked) -> settings.setAutoStart(checked));

        b.checkShakeTrigger.setChecked(settings.isShakeTrigger());
        b.checkShakeTrigger.setOnCheckedChangeListener((button, checked) -> {
            settings.setShakeTrigger(checked);
            CaptureService.refreshModes(this);
        });

        b.checkAutoCapture.setChecked(settings.isAutoCapture());
        b.checkAutoCapture.setOnCheckedChangeListener((button, checked) -> {
            settings.setAutoCapture(checked);
            CaptureService.refreshModes(this);
        });
    }

    /** Current version plus the manual check button. */
    private void setupUpdate() {
        b.textVersion.setText("v" + BuildConfig.VERSION_NAME);
        b.buttonCheckUpdate.setOnClickListener(v -> checkForUpdates(true));
    }

    /**
     * Silent startup check, at most once a day. It only speaks up when there is a newer release;
     * being offline is the normal case for this app and must not produce a prompt.
     */
    private void maybeAutoCheckUpdate() {
        if (autoUpdateChecked) {
            return;
        }
        autoUpdateChecked = true;
        long last = Advisor.getSettings().getLastUpdateCheck();
        if (last > 0 && System.currentTimeMillis() - last < UPDATE_CHECK_INTERVAL_MS) {
            return;
        }
        checkForUpdates(false);
    }

    /**
     * Ask GitHub for the latest release off the main thread. A manual check reports failures and
     * the up-to-date case; the automatic one stays quiet unless a newer version exists.
     */
    private void checkForUpdates(boolean manual) {
        if (updateCheckRunning) {
            return;
        }
        updateCheckRunning = true;
        b.buttonCheckUpdate.setEnabled(false);
        if (manual) {
            b.buttonCheckUpdate.setText("检查中…");
        }
        updateExecutor.execute(() -> {
            UpdateChecker.Latest latest = null;
            String error = null;
            try {
                latest = UpdateChecker.fetchLatest();
            } catch (Exception e) {
                error = e.getMessage();
            }
            final UpdateChecker.Latest found = latest;
            final String failure = error;
            runOnUiThread(() -> {
                updateCheckRunning = false;
                if (isFinishing() || isDestroyed()) {
                    return;
                }
                b.buttonCheckUpdate.setEnabled(true);
                b.buttonCheckUpdate.setText("检查更新");
                if (found == null) {
                    if (manual) {
                        toast("检查失败：" + (failure == null ? "网络不可用" : failure));
                    }
                    return;
                }
                // Only a successful check counts as "checked"; an offline launch retries next time.
                Advisor.getSettings().setLastUpdateCheck(System.currentTimeMillis());
                if (!AppVersion.isNewer(found.version, BuildConfig.VERSION_NAME)) {
                    if (manual) {
                        toast("已是最新版本（" + BuildConfig.VERSION_NAME + "）");
                    }
                    return;
                }
                showUpdateDialog(found);
            });
        });
    }

    private void showUpdateDialog(UpdateChecker.Latest latest) {
        StringBuilder message = new StringBuilder();
        message.append("当前版本 ").append(BuildConfig.VERSION_NAME)
                .append("，最新版本 ").append(latest.version).append("。");
        boolean hasApk = !latest.downloadUrl.isEmpty();
        if (hasApk) {
            message.append("\n\n点「立即更新」会直接下载并安装新版 APK。");
        }
        if (!latest.notes.isEmpty()) {
            message.append("\n\n").append(latest.notes);
        }
        new AlertDialog.Builder(this)
                .setTitle("发现新版本 v" + latest.version)
                .setMessage(message.toString())
                .setPositiveButton(hasApk ? "立即更新" : "去下载", (dialog, which) -> {
                    if (hasApk) {
                        startUpdateDownload(latest);
                    } else {
                        openReleasePage(latest.pageUrl);
                    }
                })
                .setNegativeButton("以后再说", null)
                .show();
    }

    /** Download the release APK with a progress dialog, then hand it to the package installer. */
    private void startUpdateDownload(UpdateChecker.Latest latest) {
        if (updateDownloading) {
            toast("正在下载更新…");
            return;
        }
        float density = getResources().getDisplayMetrics().density;
        int pad = (int) (20 * density);
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(pad, pad / 2, pad, 0);
        TextView progressText = new TextView(this);
        progressText.setText("准备下载…");
        ProgressBar progressBar = new ProgressBar(
                this, null, android.R.attr.progressBarStyleHorizontal);
        progressBar.setMax(100);
        progressBar.setProgress(0);
        box.addView(progressText, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        box.addView(progressBar, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));

        UpdateChecker.Download download = new UpdateChecker.Download();
        activeUpdateDownload = download;
        updateDownloading = true;
        AlertDialog dialog = new AlertDialog.Builder(this)
                .setTitle("正在下载 v" + latest.version)
                .setView(box)
                .setNegativeButton("取消", (d, w) -> download.cancel())
                .setCancelable(false)
                .create();
        updateDownloadDialog = dialog;
        dialog.show();

        updateExecutor.execute(() -> {
            try {
                File apk = UpdateChecker.downloadApk(this, latest, download,
                        (downloaded, total) -> runOnUiThread(() -> {
                            if (isFinishing() || isDestroyed()
                                    || updateDownloadDialog != dialog) {
                                return;
                            }
                            if (total > 0) {
                                int percent = (int) Math.min(100, downloaded * 100 / total);
                                progressBar.setProgress(percent);
                                progressText.setText(String.format(Locale.US,
                                        "已下载 %d%%（%s / %s）", percent,
                                        Formatter.formatShortFileSize(this, downloaded),
                                        Formatter.formatShortFileSize(this, total)));
                            } else {
                                progressText.setText("已下载 "
                                        + Formatter.formatShortFileSize(this, downloaded));
                            }
                        }));
                runOnUiThread(() -> {
                    finishUpdateDownloadDialog(dialog);
                    if (isFinishing() || isDestroyed()) {
                        return;
                    }
                    if (download.isCancelled()) {
                        toast("已取消下载");
                        return;
                    }
                    beginUpdateInstall(apk);
                });
            } catch (Exception e) {
                boolean cancelled = download.isCancelled();
                runOnUiThread(() -> {
                    finishUpdateDownloadDialog(dialog);
                    if (isFinishing() || isDestroyed()) {
                        return;
                    }
                    toast(cancelled ? "已取消下载"
                            : "下载失败：" + (e.getMessage() == null
                                    ? e.getClass().getSimpleName() : e.getMessage()));
                });
            }
        });
    }

    private void finishUpdateDownloadDialog(AlertDialog dialog) {
        updateDownloading = false;
        activeUpdateDownload = null;
        if (updateDownloadDialog == dialog) {
            updateDownloadDialog = null;
            if (dialog.isShowing()) {
                dialog.dismiss();
            }
        }
    }

    /**
     * On Android 8+ installing an APK needs the user to allow "install unknown apps" for this
     * app. Send them to that screen and retry automatically when they come back.
     */
    private void beginUpdateInstall(File apk) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
                && !getPackageManager().canRequestPackageInstalls()) {
            pendingInstallApk = apk;
            toast("请允许「象棋支招」安装未知应用，返回后自动安装");
            try {
                startActivity(new Intent(
                        android.provider.Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                        Uri.parse("package:" + getPackageName())));
            } catch (Exception e) {
                pendingInstallApk = null;
                toast("无法打开安装权限设置：" + e.getMessage());
            }
            return;
        }
        installUpdateApk(apk);
    }

    private void maybeInstallPendingUpdate() {
        if (pendingInstallApk == null) {
            return;
        }
        File apk = pendingInstallApk;
        pendingInstallApk = null;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
                && !getPackageManager().canRequestPackageInstalls()) {
            toast("未允许安装未知应用，更新已取消");
            return;
        }
        installUpdateApk(apk);
    }

    private void installUpdateApk(File apk) {
        try {
            UpdateChecker.install(this, apk);
        } catch (Exception e) {
            toast("无法启动安装：" + (e.getMessage() == null
                    ? e.getClass().getSimpleName() : e.getMessage()));
        }
    }

    private void openReleasePage(String url) {
        try {
            startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(url)));
        } catch (ActivityNotFoundException e) {
            // No browser on the device: at least leave the address where the user can copy it.
            toast("没有可用的浏览器，请访问：" + url);
        }
    }

    private void showDepth(int depth) {
        b.textDepth.setText("搜索深度：" + depth + "（"
                + Settings.MIN_SEARCH_DEPTH + "–" + Settings.MAX_SEARCH_DEPTH
                + "，越高越强、越慢）");
    }

    private void showThreads(int threads, int auto, int cores) {
        if (threads <= 0) {
            b.textThreads.setText("引擎线程：自动（" + auto + "，共 " + cores + " 核）");
        } else {
            b.textThreads.setText("引擎线程：" + threads + "（共 " + cores + " 核）");
        }
    }

    private String statusText() {
        if (CaptureService.isRunning()) {
            return "运行中 · 点悬浮提示框获取走法";
        }
        if (!hasOverlayPermission()) {
            return "未启动 · 点「启动」并开启悬浮窗权限";
        }
        return "未启动 · 点「启动」并授权录屏";
    }

    private void requestProjection() {
        if (!hasOverlayPermission()) {
            toast("请先开启悬浮窗权限");
            startActivity(new Intent(android.provider.Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                    Uri.parse("package:" + getPackageName())));
            return;
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS)
                        != PackageManager.PERMISSION_GRANTED) {
            notificationLauncher.launch(Manifest.permission.POST_NOTIFICATIONS);
        }
        MediaProjectionManager mpm = (MediaProjectionManager)
                getSystemService(MEDIA_PROJECTION_SERVICE);
        // Android 14+ (API 34) lets the user scope a projection to a single app. If that app is
        // ours, the virtual display mirrors only our own floating overlay and the board behind it
        // is black, so recognition always sees "no pieces". Pin the consent to the whole default
        // display so the game underneath is actually captured.
        Intent capture;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            capture = mpm.createScreenCaptureIntent(
                    MediaProjectionConfig.createConfigForDefaultDisplay());
        } else {
            capture = mpm.createScreenCaptureIntent();
        }
        projectionLauncher.launch(capture);
    }

    private boolean hasOverlayPermission() {
        return Build.VERSION.SDK_INT < Build.VERSION_CODES.M
                || android.provider.Settings.canDrawOverlays(this);
    }

    private void toast(String msg) {
        Toast.makeText(this, msg, Toast.LENGTH_LONG).show();
    }
}
