package com.happy.xiangqi.ui

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import com.happy.xiangqi.capture.CaptureService
import com.happy.xiangqi.core.Advisor
import com.happy.xiangqi.databinding.ActivityMainBinding

class MainActivity : AppCompatActivity() {

    private lateinit var b: ActivityMainBinding

    private val projectionLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == RESULT_OK && result.data != null) {
            CaptureService.start(this, result.resultCode, result.data!!)
            toast("已启动，点击悬浮按钮获取走法建议")
        } else {
            toast("未获得屏幕捕获权限")
        }
    }

    private val notificationLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (!granted) toast("未授予通知权限，前台服务可能无法保活")
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        b = ActivityMainBinding.inflate(layoutInflater)
        setContentView(b.root)
        Advisor.init(this)

        b.buttonPickShot.setOnClickListener { pickShotLauncher.launch("image/*") }
        b.buttonStart.setOnClickListener { requestProjection() }
        b.buttonStop.setOnClickListener {
            CaptureService.stop(this)
            toast("已停止")
        }
        b.buttonOverlayPermission.setOnClickListener {
            if (!hasOverlayPermission()) {
                startActivity(
                    Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName"))
                )
            } else toast("悬浮窗权限已开启")
        }
        b.buttonCalibrate.setOnClickListener {
            startActivity(Intent(this, CalibrationActivity::class.java))
        }
        b.switchRed.setChecked(Advisor.settings.playAsRed)
        b.switchRed.setOnCheckedChangeListener { _, v -> Advisor.settings.playAsRed = v }
        b.switchRedBottom.setChecked(Advisor.settings.redAtBottom)
        b.switchRedBottom.setOnCheckedChangeListener { _, v ->
            Advisor.settings.redAtBottom = v
            b.textStatus.text = statusText()
        }
        b.switchAlt.setChecked(Advisor.settings.showAlternatives)
        b.switchAlt.setOnCheckedChangeListener { _, v -> Advisor.settings.showAlternatives = v }

        val think = Advisor.settings.thinkTimeMs
        b.seekThink.progress = ((think - 300) / 100).coerceIn(0, 97).toInt()
        b.textThink.text = "分析时长 ${think} 毫秒"
        b.seekThink.setOnSeekBarChangeListener(object : android.widget.SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: android.widget.SeekBar?, p: Int, u: Boolean) {
                val ms = 300 + p * 100
                Advisor.settings.thinkTimeMs = ms
                b.textThink.text = "分析时长 $ms 毫秒"
            }
            override fun onStartTrackingTouch(sb: android.widget.SeekBar?) {}
            override fun onStopTrackingTouch(sb: android.widget.SeekBar?) {}
        })

        b.textStatus.text = statusText()
    }

    override fun onResume() {
        super.onResume()
        b.textStatus.text = statusText()
    }

    private fun statusText(): String {
        val s = StringBuilder()
        s.append("识别色系：").append(if (Advisor.settings.playAsRed) "红方先走" else "黑方先走").append('\n')
        s.append("棋盘朝向：").append(if (Advisor.settings.redAtBottom) "红方在下" else "红方在上").append('\n')
        s.append("模板来源：内置（开局.jpg 提取，32 张）\n")
        Advisor.settings.customGeometry?.let {
            s.append("校准：已自定义棋盘位置\n")
        } ?: s.append("校准：使用默认布局比例\n")
        s.append("悬浮窗权限：").append(if (hasOverlayPermission()) "已开启" else "未开启（需要悬浮窗才能显示建议）")
        return s.toString()
    }

    private fun requestProjection() {
        if (!hasOverlayPermission()) {
            toast("请先开启悬浮窗权限")
            startActivity(
                Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName"))
            )
            return
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS)
            != PackageManager.PERMISSION_GRANTED
        ) {
            notificationLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
        val mpm = getSystemService(MEDIA_PROJECTION_SERVICE) as android.media.projection.MediaProjectionManager
        projectionLauncher.launch(mpm.createScreenCaptureIntent())
    }

    private fun hasOverlayPermission(): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.M || Settings.canDrawOverlays(this)

    /**
     * Hand the picked image to [ShotActivity] together with a read grant, so a
     * document-provider URI (Google Photos, Files) stays readable inside that activity.
     */
    private val pickShotLauncher = registerForActivityResult(
        ActivityResultContracts.GetContent()
    ) { uri -> uri?.let { startActivity(ShotActivity.intentFor(this, it)) } }

    private fun toast(msg: String) = Toast.makeText(this, msg, Toast.LENGTH_LONG).show()
}
