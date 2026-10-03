package com.happy.xiangqi.ui

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.net.Uri
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.happy.xiangqi.capture.BmpMat
import com.happy.xiangqi.core.Advisor
import com.happy.xiangqi.vision.AndroidTemplateSource
import com.happy.xiangqi.vision.BoardGeometry
import com.happy.xiangqi.vision.BoardReading
import com.happy.xiangqi.vision.BoardRecogniser
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Calibration and diagnostics.
 *
 * Loads a screenshot of the start position, draws what the recogniser read, and lets the board
 * position be nudged if this device's layout differs from the built-in fractions. This is the
 * quickest way to confirm the vision pipeline is working before relying on it in game.
 */
class CalibrationActivity : AppCompatActivity() {

    private lateinit var image: ImageView
    private lateinit var status: TextView
    private lateinit var details: TextView
    private lateinit var offsetXBar: SeekBar
    private lateinit var offsetYBar: SeekBar
    private lateinit var scaleBar: SeekBar
    private lateinit var offsetXLabel: TextView
    private lateinit var offsetYLabel: TextView
    private lateinit var scaleLabel: TextView

    private var bitmap: Bitmap? = null
    private var preview: Bitmap? = null
    private var reading: BoardReading? = null

    /** Absolute calibration nudges, in pixels of the loaded screenshot. */
    private var offsetX = 0
    private var offsetY = 0
    private var scalePercent = 100

    /** Recognition is expensive, so reuse one instance instead of reloading templates. */
    private var recogniser: BoardRecogniser? = null
    private var running = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        buildUi()
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private fun buildUi() {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(0xFF141414.toInt())
        }

        val pick = button("1. 选择开局截图") { pickImage() }
        root.addView(pick)

        image = ImageView(this).apply {
            scaleType = ImageView.ScaleType.FIT_CENTER
            setBackgroundColor(0xFF202020.toInt())
        }
        root.addView(
            image,
            LinearLayout.LayoutParams(-1, 0, 1f).apply { setMargins(0, dp(8), 0, dp(8)) }
        )

        status = TextView(this).apply { setTextColor(Color.WHITE); textSize = 14f }
        root.addView(status)
        details = TextView(this).apply {
            setTextColor(0xFF9E9E9E.toInt()); textSize = 11f
            typeface = Typeface.MONOSPACE
        }
        root.addView(details)

        // Calibration controls, in a scroll view so they do not crowd the picture.
        val ctl = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        offsetXBar = addSlider(ctl, "水平偏移", -60..60) { v ->
            offsetX = v; offsetXLabel.text = "水平偏移 $v px"; rerun()
        }
        offsetXLabel = ctl.getChildAt(1) as TextView
        offsetYBar = addSlider(ctl, "垂直偏移", -60..60) { v ->
            offsetY = v; offsetYLabel.text = "垂直偏移 $v px"; rerun()
        }
        offsetYLabel = ctl.getChildAt(3) as TextView
        scaleBar = addSlider(ctl, "棋盘缩放", 88..118) { v ->
            scalePercent = v; scaleLabel.text = "棋盘缩放 $v %"; rerun()
        }
        scaleLabel = ctl.getChildAt(5) as TextView

        val actions = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        actions.addView(button("保存校准值", weight = 1f) { saveCalibration() })
        actions.addView(
            button("恢复默认", weight = 1f) {
                Advisor.settings.customGeometry = null
                offsetX = 0; offsetY = 0; scalePercent = 100
                offsetXBar.progress = 60; offsetYBar.progress = 60; scaleBar.progress = 12
                offsetXLabel.text = "水平偏移 0 px"
                offsetYLabel.text = "垂直偏移 0 px"
                scaleLabel.text = "棋盘缩放 100 %"
                rerun()
            }
        )
        ctl.addView(actions)
        ctl.addView(button("2. 用引擎试算这局", margin = true) { analyse() })

        root.addView(
            ScrollView(this).apply { addView(ctl) },
            LinearLayout.LayoutParams(-1, dp(210))
        )
        setContentView(root)
    }

    /**
     * Adds a labelled slider. The callback fires only when the user lets go, so dragging
     * does not trigger a full re-recognition per pixel.
     */
    private fun addSlider(
        parent: LinearLayout,
        label: String,
        range: IntRange,
        onCommit: (Int) -> Unit
    ): SeekBar {
        val row = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val text = TextView(this).apply {
            setTextColor(Color.WHITE)
            textSize = 12f
            text = "$label 0"
        }
        val bar = SeekBar(this).apply {
            max = range.last - range.first
            progress = -range.first
        }
        bar.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar?, p: Int, u: Boolean) {
                val v = p + range.first
                text.text = "$label $v"
            }
            override fun onStartTrackingTouch(sb: SeekBar?) {}
            override fun onStopTrackingTouch(sb: SeekBar?) {
                onCommit(bar.progress + range.first)
            }
        })
        row.addView(text)
        row.addView(bar)
        parent.addView(row)
        return bar
    }

    private fun button(
        text: String,
        weight: Float = 0f,
        margin: Boolean = false,
        onClick: () -> Unit
    ) = Button(this).apply {
        this.text = text
        setTextColor(Color.WHITE)
        setOnClickListener { onClick() }
        if (weight > 0f) {
            layoutParams = LinearLayout.LayoutParams(0, -2, weight)
        } else if (margin) {
            layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) }
        }
    }

    private val pickLauncher = registerForActivityResult(
        ActivityResultContracts.GetContent()
    ) { uri: Uri? -> uri?.let { load(it) } }

    private fun pickImage() = pickLauncher.launch("image/*")

    private fun load(uri: Uri) {
        val bmp = runCatching {
            contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it) }
        }.getOrNull()
        if (bmp == null) { toast("无法读取图片"); return }
        bitmap = bmp
        preview = null
        offsetX = 0; offsetY = 0; scalePercent = 100
        offsetXBar.progress = 60; offsetYBar.progress = 60; scaleBar.progress = 12
        rerun()
    }

    /** Predicted geometry for the current calibration nudges. */
    private fun tunedGeometry(bmp: Bitmap): BoardGeometry {
        val base = Advisor.settings.geometry()
        val s = scalePercent / 100.0
        val cx = bmp.width / 2.0
        val cy = bmp.height / 2.0
        val ox = base.originX * bmp.width * s + offsetX
        val oy = base.originY * bmp.height * s + offsetY
        return BoardGeometry(
            ox + cx * (1 - s),
            oy + cy * (1 - s),
            base.stepX * bmp.width * s,
            base.stepY * bmp.height * s
        )
    }

    private fun rerun() {
        val bmp = bitmap ?: return
        if (running) return
        running = true
        status.text = "识别中…"
        val rec = recogniser ?: BoardRecogniser(AndroidTemplateSource(this)).also { recogniser = it }
        val geometry = tunedGeometry(bmp)
        lifecycleScope.launch {
            val t0 = System.currentTimeMillis()
            try {
                val result = com.happy.xiangqi.vision.BoardValidator.oriented(
                    withContext(Dispatchers.Default) {
                        val mat = BmpMat.toMat(bmp)
                        try {
                            rec.recognise(
                                mat, Advisor.settings.playAsRed, geometry,
                                flipped = !Advisor.settings.redAtBottom
                            )
                        } finally {
                            mat.release()
                        }
                    }
                )
                val ms = System.currentTimeMillis() - t0
                reading = result
                val annotated = annotate(bmp, result)
                preview?.recycle()
                preview = annotated
                image.setImageBitmap(annotated)
                report(result, ms)
            } catch (c: CancellationException) {
                throw c
            } catch (t: Throwable) {
                status.setTextColor(0xFFE57373.toInt())
                status.text = "识别失败：${t.message ?: t::class.java.simpleName}"
            } finally {
                running = false
            }
        }
    }

    private fun report(r: BoardReading, ms: Long) {
        val problems = com.happy.xiangqi.vision.BoardValidator.validate(r).toMutableList()
        val lowest = r.cells.map { it.score }.filter { it > 0 }.minOrNull() ?: 0f
        val ok = problems.isEmpty()
        status.setTextColor(if (ok) 0xFF81C784.toInt() else 0xFFE57373.toInt())
        status.text = buildString {
            append(if (ok) "✓ 识别正确" else "✗ 有问题")
            append("   棋子 ").append(r.pieceCount).append("/32")
            append("   最低置信 ").append(String.format("%.2f", lowest))
            append("   ").append(ms).append(" ms")
            if (problems.isNotEmpty()) append('\n').append(problems.joinToString("；"))
        }
        details.text = "FEN " + r.toFen()
    }

    private fun annotate(bmp: Bitmap, r: BoardReading): Bitmap =
        com.happy.xiangqi.vision.BoardRenderer.annotate(bmp, r)

    private fun saveCalibration() {
        val g = reading?.geometry
        val bmp = bitmap
        if (g == null || bmp == null) { toast("先选择截图并确认识别正确"); return }
        Advisor.settings.customGeometry = BoardGeometry(
            g.originX / bmp.width,
            g.originY / bmp.height,
            g.stepX / bmp.width,
            g.stepY / bmp.height
        )
        toast("已保存校准值，实战中将使用该布局")
    }

    private fun analyse() {
        val r = reading ?: run { toast("先选择一张截图"); return }
        if (r.cells.none { it.code == "r_jiang" } || r.cells.none { it.code == "b_jiang" }) {
            toast("未识别到双方将帅，请先调整校准")
            return
        }
        val fen = r.toFen()
        details.text = "引擎分析中…"
        lifecycleScope.launch {
            val out = withContext(Dispatchers.IO) {
                var text: String
                var eng: com.happy.xiangqi.engine.PikafishEngine? = null
                try {
                    eng = com.happy.xiangqi.engine.PikafishEngine(this@CalibrationActivity)
                    eng.start()
                    val a = eng.analyse(fen, Advisor.settings.thinkTimeMs.toLong())
                    val best = a.best
                    text = buildString {
                        append("引擎 ").append(a.engineName).append('\n')
                        append("FEN  ").append(fen).append('\n')
                        append("推荐 ").append(best?.chinese ?: "—")
                        append("   评分 ").append(best?.scoreText() ?: "—")
                        append("   深度 ").append(a.depth)
                        append("   ").append(a.nodes).append(" 节点")
                        append("   ").append(a.elapsedMs).append("ms\n")
                        if (a.alternatives.isNotEmpty()) {
                            append("备选 ")
                            append(
                                a.alternatives.take(3).joinToString("   ") {
                                    "${it.chinese}(${it.scoreText()})"
                                }
                            )
                        }
                    }
                } catch (t: Throwable) {
                    text = "引擎不可用：${t.message ?: t::class.java.simpleName}\n\n" +
                        "若为“引擎文件缺失/不可执行”，说明该机型没有对应的 libpikafish.so。"
                } finally {
                    runCatching { eng?.close() }
                }
                text
            }
            details.text = out
        }
    }

    private fun toast(m: String) = Toast.makeText(this, m, Toast.LENGTH_LONG).show()
}
