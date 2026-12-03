package com.happy.xiangqi.ui;

import android.Manifest;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.media.projection.MediaProjectionConfig;
import android.media.projection.MediaProjectionManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.View;
import android.widget.EditText;
import android.widget.SeekBar;
import android.widget.Toast;

import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.content.ContextCompat;

import com.happy.xiangqi.BuildConfig;
import com.happy.xiangqi.capture.CaptureService;
import com.happy.xiangqi.core.Advisor;
import com.happy.xiangqi.core.AppVersion;
import com.happy.xiangqi.core.Settings;
import com.happy.xiangqi.core.UpdateChecker;
import com.happy.xiangqi.databinding.ActivityMainBinding;
import com.happy.xiangqi.engine.PikafishEngine;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class MainActivity extends AppCompatActivity {

    /** Startup check runs at most this often; the button always checks. */
    private static final long UPDATE_CHECK_INTERVAL_MS = 24L * 60 * 60 * 1000;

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
        setupSettings();
        setupUpdate();
        b.buttonRecords.setOnClickListener(v ->
                startActivity(new Intent(this, RecordsActivity.class)));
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
        maybeAutoStart();
        maybeAutoCheckUpdate();
    }

    @Override
    protected void onDestroy() {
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

        b.checkAutoStart.setChecked(settings.isAutoStart());
        b.checkAutoStart.setOnCheckedChangeListener(
                (button, checked) -> settings.setAutoStart(checked));

        int serverThreads = settings.getServerThreads();
        b.seekServerThreads.setMax(Settings.MAX_SERVER_THREADS);
        b.seekServerThreads.setProgress(serverThreads);
        showServerThreads(serverThreads);
        b.seekServerThreads.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar bar, int progress, boolean fromUser) {
                showServerThreads(progress);
            }

            @Override
            public void onStartTrackingTouch(SeekBar bar) {
            }

            @Override
            public void onStopTrackingTouch(SeekBar bar) {
                settings.setServerThreads(bar.getProgress());
                showServerThreads(bar.getProgress());
            }
        });

        b.checkServer.setChecked(settings.isServerEnabled());
        b.editServerUrl.setText(settings.getServerUrl());
        showServerFields(settings.isServerEnabled());
        bindServerField(b.editServerUrl, settings);
        b.checkServer.setOnCheckedChangeListener((button, checked) -> {
            settings.setServerEnabled(checked);
            showServerFields(checked);
            if (checked && settings.getServerUrl().isEmpty()) {
                toast("请填写服务端地址，否则会一直使用本机引擎");
            }
        });
    }

    /** Current version plus the manual check button. */
    private void setupUpdate() {
        b.textVersion.setText("当前版本 " + BuildConfig.VERSION_NAME);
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
        if (!latest.notes.isEmpty()) {
            message.append("\n\n").append(latest.notes);
        }
        new AlertDialog.Builder(this)
                .setTitle("发现新版本 v" + latest.version)
                .setMessage(message.toString())
                .setPositiveButton("去下载", (dialog, which) -> openReleasePage(latest.pageUrl))
                .setNegativeButton("以后再说", null)
                .show();
    }

    private void openReleasePage(String url) {
        try {
            startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(url)));
        } catch (ActivityNotFoundException e) {
            // No browser on the device: at least leave the address where the user can copy it.
            toast("没有可用的浏览器，请访问：" + url);
        }
    }

    /** The URL and thread controls only matter when the server switch is on. */
    private void showServerFields(boolean show) {
        int visibility = show ? View.VISIBLE : View.GONE;
        b.editServerUrl.setVisibility(visibility);
        b.textServerHint.setVisibility(visibility);
        b.textServerThreads.setVisibility(visibility);
        b.seekServerThreads.setVisibility(visibility);
    }

    /** Persist on every keystroke: the capture service reads the URL on its next search. */
    private void bindServerField(EditText field, Settings settings) {
        field.addTextChangedListener(new TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {
            }

            @Override
            public void onTextChanged(CharSequence s, int start, int before, int count) {
            }

            @Override
            public void afterTextChanged(Editable s) {
                settings.setServerUrl(s.toString());
            }
        });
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

    /** Server threads are independent of the phone: the server may have more cores than we do. */
    private void showServerThreads(int threads) {
        if (threads <= 0) {
            b.textServerThreads.setText("服务端线程：自动（由服务器决定）");
        } else {
            b.textServerThreads.setText("服务端线程：" + threads + "（0 = 自动）");
        }
    }

    private String statusText() {
        StringBuilder s = new StringBuilder();
        s.append("棋盘朝向：自动判断\n");
        s.append("模板来源：内置（开局.jpg 提取，32 张）\n");
        if (Advisor.getSettings().getCustomGeometry() != null) {
            s.append("校准：已自定义棋盘位置\n");
        } else {
            s.append("校准：使用默认布局比例\n");
        }
        s.append("捕获：").append(CaptureService.isRunning() ? "运行中" : "未启动").append('\n');
        s.append("悬浮窗权限：")
                .append(hasOverlayPermission() ? "已开启" : "未开启（点「启动」会引导开启）");
        return s.toString();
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
