package com.happy.xiangqi.ui;

import android.Manifest;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.media.projection.MediaProjectionConfig;
import android.media.projection.MediaProjectionManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.widget.SeekBar;
import android.widget.Toast;

import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.content.ContextCompat;

import com.happy.xiangqi.capture.CaptureService;
import com.happy.xiangqi.core.Advisor;
import com.happy.xiangqi.core.Settings;
import com.happy.xiangqi.databinding.ActivityMainBinding;
import com.happy.xiangqi.engine.PikafishEngine;

public class MainActivity extends AppCompatActivity {

    private ActivityMainBinding b;
    private ActivityResultLauncher<Intent> projectionLauncher;
    private ActivityResultLauncher<String> notificationLauncher;
    private ActivityResultLauncher<String> pickShotLauncher;
    /** Guards auto-start so returning from the consent dialog does not prompt again. */
    private boolean autoStartRequested;
    private boolean autoStartPermissionSent;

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
