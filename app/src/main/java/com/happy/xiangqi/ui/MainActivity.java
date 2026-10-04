package com.happy.xiangqi.ui;

import android.Manifest;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.media.projection.MediaProjectionManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.provider.Settings;
import android.widget.SeekBar;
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
        b.switchRedBottom.setChecked(Advisor.getSettings().isRedAtBottom());
        b.switchRedBottom.setOnCheckedChangeListener((v, checked) -> {
            Advisor.getSettings().setRedAtBottom(checked);
            b.textStatus.setText(statusText());
        });
        b.switchAlt.setChecked(Advisor.getSettings().isShowAlternatives());
        b.switchAlt.setOnCheckedChangeListener((v, checked) ->
                Advisor.getSettings().setShowAlternatives(checked));

        int think = Advisor.getSettings().getThinkTimeMs();
        b.seekThink.setProgress(Math.max(0, Math.min(97, (think - 300) / 100)));
        b.textThink.setText("分析时长 " + think + " 毫秒");
        b.seekThink.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar sb, int p, boolean fromUser) {
                int ms = 300 + p * 100;
                Advisor.getSettings().setThinkTimeMs(ms);
                b.textThink.setText("分析时长 " + ms + " 毫秒");
            }

            @Override
            public void onStartTrackingTouch(SeekBar sb) {
            }

            @Override
            public void onStopTrackingTouch(SeekBar sb) {
            }
        });

        b.textStatus.setText(statusText());
    }

    @Override
    protected void onResume() {
        super.onResume();
        b.textStatus.setText(statusText());
    }

    private String statusText() {
        StringBuilder s = new StringBuilder();
        s.append("棋盘朝向：自动判断（读不出来时按")
                .append(Advisor.getSettings().isRedAtBottom() ? "红方在下" : "红方在上")
                .append("）\n");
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
        projectionLauncher.launch(mpm.createScreenCaptureIntent());
    }

    private boolean hasOverlayPermission() {
        return Build.VERSION.SDK_INT < Build.VERSION_CODES.M || Settings.canDrawOverlays(this);
    }

    private void toast(String msg) {
        Toast.makeText(this, msg, Toast.LENGTH_LONG).show();
    }
}
