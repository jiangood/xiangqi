package com.happy.xiangqi.ui;

import android.Manifest;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.media.projection.MediaProjectionConfig;
import android.media.projection.MediaProjectionManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.provider.Settings;
import android.widget.Toast;

import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.content.ContextCompat;

import com.happy.xiangqi.capture.CaptureService;
import com.happy.xiangqi.core.Advisor;
import com.happy.xiangqi.databinding.ActivityMainBinding;

public class MainActivity extends AppCompatActivity {

    private ActivityMainBinding b;
    private ActivityResultLauncher<Intent> projectionLauncher;
    private ActivityResultLauncher<String> notificationLauncher;
    private ActivityResultLauncher<String> pickShotLauncher;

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
                        toast("已启动，点击悬浮按钮获取走法建议");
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
        b.buttonStart.setOnClickListener(v -> requestProjection());
        b.buttonAutoAdvice.setOnClickListener(v -> toggleAutoAdvice());
        b.buttonStop.setOnClickListener(v -> {
            CaptureService.stop(this);
            toast("已停止");
        });
        b.buttonOverlayPermission.setOnClickListener(v -> {
            if (!hasOverlayPermission()) {
                startActivity(new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                        Uri.parse("package:" + getPackageName())));
            } else {
                toast("悬浮窗权限已开启");
            }
        });

        b.textStatus.setText(statusText());
        updateAutoAdviceButton();
    }

    @Override
    protected void onResume() {
        super.onResume();
        b.textStatus.setText(statusText());
        updateAutoAdviceButton();
    }

    /**
     * Turn auto-advice on or off. The capture service owns the loop, so the toggle only makes
     * sense once the projection is live; before that, point the user at the start button rather
     * than silently toggling a setting that nothing is reading.
     */
    private void toggleAutoAdvice() {
        if (!CaptureService.isRunning()) {
            toast("请先点「启动捕获并开始支招」");
            return;
        }
        boolean next = !Advisor.getSettings().isAutoAnalyse();
        Advisor.getSettings().setAutoAnalyse(next);
        updateAutoAdviceButton();
        toast(next ? "已开启自动支招：局面变化时自动给出走法" : "已关闭自动支招");
    }

    private void updateAutoAdviceButton() {
        boolean on = Advisor.getSettings().isAutoAnalyse();
        b.buttonAutoAdvice.setText(on ? "自动支招：开" : "自动支招：关");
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
        s.append("悬浮窗权限：")
                .append(hasOverlayPermission() ? "已开启" : "未开启（需要悬浮窗才能显示建议）");
        return s.toString();
    }

    private void requestProjection() {
        if (!hasOverlayPermission()) {
            toast("请先开启悬浮窗权限");
            startActivity(new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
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
        return Build.VERSION.SDK_INT < Build.VERSION_CODES.M || Settings.canDrawOverlays(this);
    }

    private void toast(String msg) {
        Toast.makeText(this, msg, Toast.LENGTH_LONG).show();
    }
}
