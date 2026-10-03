package com.happy.xiangqi.ui

import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.net.Uri
import android.os.Bundle
import android.view.View
import android.widget.Button
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.exifinterface.media.ExifInterface
import androidx.lifecycle.lifecycleScope
import com.happy.xiangqi.capture.BmpMat
import com.happy.xiangqi.core.Advisor
import com.happy.xiangqi.engine.Analysis
import com.happy.xiangqi.engine.PikafishEngine
import com.happy.xiangqi.vision.AndroidTemplateSource
import com.happy.xiangqi.vision.BoardGeometry
import com.happy.xiangqi.vision.BoardReading
import com.happy.xiangqi.vision.BoardRenderer
import com.happy.xiangqi.vision.BoardRecogniser
import com.happy.xiangqi.vision.BoardValidator
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Analyses a screenshot that is handed to the app, either shared from the game through the
 * system share sheet or picked from the gallery.
 *
 * This is the path to use when the floating button is not wanted: share a screenshot of the
 * position and get the recommendation on a full screen, with the board drawn back at you so
 * the reading can be checked.
 */
class ShotActivity : AppCompatActivity() {

    private lateinit var image: ImageView
    private lateinit var status: TextView
    private lateinit var advice: TextView
    private lateinit var flipButton: Button
    private lateinit var progress: TextView

    private var source: Bitmap? = null
    private var reading: BoardReading? = null
    private var analysis: Analysis? = null
    private var recogniser: BoardRecogniser? = null
    private var engine: PikafishEngine? = null
    private var job: Job? = null
    private var busy = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        buildUi()

        val uri = incomingUri(intent)
        if (uri == null) {
            status.text = "没有收到图片"
            return
        }
        val bmp = runCatching { load(uri) }.getOrNull()
        if (bmp == null) {
            status.text = "无法读取图片"
            return
        }
        source = bmp
        image.setImageBitmap(bmp)
        run()
    }

    /** Handles both a single shared image and a multi-select share. */
    private fun incomingUri(intent: Intent): Uri? {
        if (intent.action == Intent.ACTION_SEND) {
            if (intent.type?.startsWith("image/") == true) {
                @Suppress("DEPRECATION")
                val legacy = intent.getParcelableExtra<Uri>(Intent.EXTRA_STREAM)
                if (legacy != null) return legacy
            }
            return intent.getParcelableExtra(Intent.EXTRA_STREAM)
        }
        if (intent.action == Intent.ACTION_SEND_MULTIPLE) {
            return intent.getParcelableArrayListExtra<Uri>(Intent.EXTRA_STREAM)?.firstOrNull()
        }
        return null
    }

    private fun load(uri: Uri): Bitmap {
        val bytes = contentResolver.openInputStream(uri)?.use { it.readBytes() }
            ?: error("empty stream")
        var bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size) ?: error("not an image")
        // Gallery images can carry a rotation tag; screenshots normally do not, but a
        // sideways board would look like a recognition failure.
        val degrees = runCatching {
            contentResolver.openInputStream(uri)?.use { stream ->
                when (ExifInterface(stream).getAttributeInt(
                    ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL
                )) {
                    ExifInterface.ORIENTATION_ROTATE_90 -> 90f
                    ExifInterface.ORIENTATION_ROTATE_180 -> 180f
                    ExifInterface.ORIENTATION_ROTATE_270 -> 270f
                    else -> 0f
                }
            } ?: 0f
        }.getOrDefault(0f)
        if (degrees != 0f) {
            val rotated = Bitmap.createBitmap(
                bmp, 0, 0, bmp.width, bmp.height,
                Matrix().apply { postRotate(degrees) }, true
            )
            if (rotated != bmp) bmp.recycle()
            bmp = rotated
        }
        return bmp
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private fun buildUi() {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(0xFF141414.toInt())
            setPadding(dp(12), dp(12), dp(12), dp(12))
        }

        status = TextView(this).apply { setTextColor(0xFF9E9E9E.toInt()); textSize = 13f }
        root.addView(status)

        image = ImageView(this).apply { adjustViewBounds = true }
        root.addView(
            image,
            LinearLayout.LayoutParams(-1, 0, 1f)
        )

        progress = TextView(this).apply {
            setTextColor(0xFF9E9E9E.toInt()); textSize = 12f
            visibility = View.GONE
        }
        root.addView(progress)

        val adviceScroll = ScrollView(this).apply {
            addView(
                TextView(this@ShotActivity).apply {
                    setTextColor(0xFFFFFFFF.toInt()); textSize = 16f
                }.also { advice = it }
            )
        }
        root.addView(adviceScroll, LinearLayout.LayoutParams(-1, dp(120)))

        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        flipButton = Button(this).apply { text = "翻转棋盘重读" }
        row.addView(flipButton, LinearLayout.LayoutParams(0, -2, 1f))
        val pickButton = Button(this).apply { text = "换一张" }
        row.addView(pickButton, LinearLayout.LayoutParams(0, -2, 1f))
        root.addView(row)

        setContentView(root)

        flipButton.setOnClickListener {
            Advisor.settings.redAtBottom = !Advisor.settings.redAtBottom
            run()
        }
        pickButton.setOnClickListener { pickLauncher.launch("image/*") }
    }

    private val pickLauncher = registerForActivityResult(
        ActivityResultContracts.GetContent()
    ) { uri: Uri? ->
        uri ?: return@registerForActivityResult
        val bmp = runCatching { load(uri) }.getOrNull()
        if (bmp == null) {
            toast("无法读取图片")
            return@registerForActivityResult
        }
        source?.recycle()
        source = bmp
        image.setImageBitmap(bmp)
        run()
    }

    /** Recognise, validate, then search. Re-entrant: cancels any run still in flight. */
    private fun run() {
        val bmp = source ?: return
        if (busy) return
        busy = true
        flipButton.isEnabled = false
        job?.cancel()
        job = lifecycleScope.launch {
            val t0 = System.currentTimeMillis()
            try {
                val rec = recogniser ?: BoardRecogniser(AndroidTemplateSource(this@ShotActivity))
                    .also { recogniser = it }
                val geometry = Advisor.settings.geometry()

                status.text = "识别中…"
                progress.visibility = View.VISIBLE
                val read = BoardValidator.oriented(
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
                val problems = BoardValidator.validate(read)
                if (problems.isNotEmpty()) {
                    show(read, null, problems.joinToString("；"), System.currentTimeMillis() - t0)
                    return@launch
                }

                val analysis = withContext(Dispatchers.IO) {
                    val eng = engine ?: PikafishEngine(this@ShotActivity).also { engine = it }
                    eng.start()
                    eng.analyse(read.toFen(), Advisor.settings.thinkTimeMs.toLong())
                }
                this@ShotActivity.analysis = analysis
                Advisor.publishReading(read)
                Advisor.publishAnalysis(analysis)
                show(read, analysis, null, System.currentTimeMillis() - t0)
            } catch (c: CancellationException) {
                throw c
            } catch (t: Throwable) {
                // Recognition and the engine both run off the UI thread, and a failure there
                // used to take the whole process down with it, which reads as the app simply
                // quitting on a screenshot. Report it on the page instead.
                status.text = "分析失败"
                progress.visibility = View.GONE
                advice.text = "分析失败：${t.message ?: t::class.java.simpleName}"
            } finally {
                busy = false
                flipButton.isEnabled = true
            }
        }
    }

    private fun show(
        read: BoardReading,
        analysis: Analysis?,
        problems: String?,
        ms: Long
    ) {
        reading = read
        val best = analysis?.best
        val move = best?.move ?: -1
        val annotated = runCatching { BoardRenderer.annotate(requireNotNull(source), read, move) }
            .getOrNull()
        image.setImageBitmap(annotated ?: source)

        status.text = buildString {
            append("棋子 ").append(read.pieceCount)
            append("   置信 ").append(String.format("%.2f", read.confidence))
            append("   ").append(ms).append(" ms")
            if (!Advisor.settings.redAtBottom) append("   （红方在上）")
        }
        progress.visibility = View.GONE

        advice.text = when {
            problems != null -> "识别可能有问题，已停止分析：\n$problems"
            analysis == null || best == null -> "引擎没有给出走法"
            else -> buildString {
                append("推荐  ").append(best.chinese).append('\n')
                append("评分  ").append(best.scoreText())
                append("    深度 ").append(analysis.depth)
                append("    ").append(analysis.elapsedMs).append("ms\n")
                append("引擎  ").append(analysis.engineName).append('\n')
                if (analysis.alternatives.isNotEmpty()) {
                    append("备选  ").append(
                        analysis.alternatives.take(3).joinToString("   ") {
                            "${it.chinese} (${it.scoreText()})"
                        }
                    )
                }
            }
        }
    }

    private fun toast(m: String) = Toast.makeText(this, m, Toast.LENGTH_LONG).show()

    override fun onDestroy() {
        job?.cancel()
        engine?.let { runCatching { it.close() } }
        engine = null
        source?.recycle()
        source = null
        super.onDestroy()
    }

    companion object {
        fun intentFor(context: android.content.Context, uri: Uri): Intent =
            Intent(context, ShotActivity::class.java).apply {
                action = Intent.ACTION_SEND
                type = context.contentResolver.getType(uri) ?: "image/*"
                putExtra(Intent.EXTRA_STREAM, uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
    }
}
