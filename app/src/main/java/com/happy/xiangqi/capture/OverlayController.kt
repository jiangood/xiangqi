package com.happy.xiangqi.capture

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Typeface
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.TextView
import com.happy.xiangqi.core.Advisor
import com.happy.xiangqi.engine.Analysis
import com.happy.xiangqi.vision.BoardReading
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * Overlay windows: a small always-on-top button that triggers a capture, plus a full-screen
 * layer that draws the recommended move straight onto the captured board.
 */
class OverlayController(
    private val context: Context,
    private val onCaptureTapped: () -> Unit
) {

    private val wm = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private val handler = Handler(Looper.getMainLooper())

    private var button: View? = null
    private var status: TextView? = null
    private var boardLayer: FrameLayout? = null

    private val density = context.resources.displayMetrics.density

    /**
     * The always-on-top capture button. Draggable so the user can move it out of the way,
     * and tappable to run the pipeline.
     */
    @SuppressLint("ClickableViewAccessibility")
    fun ensureButton() {
        if (button != null) return
        val root = FrameLayout(context)

        val btn = TextView(context).apply {
            text = "支招"
            setTextColor(Color.WHITE)
            textSize = 15f
            gravity = Gravity.CENTER
            typeface = Typeface.DEFAULT_BOLD
            setBackgroundResource(android.R.drawable.btn_default)
            setPadding(dp(12), dp(10), dp(12), dp(10))
        }
        root.addView(btn, FrameLayout.LayoutParams(dp(64), dp(48)))

        val st = TextView(context).apply {
            text = "点击识别"
            setTextColor(Color.WHITE)
            textSize = 11f
            setPadding(dp(6), dp(4), dp(6), dp(4))
            setBackgroundColor(0xC0202020.toInt())
        }
        root.addView(
            st,
            FrameLayout.LayoutParams(FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT)
                .apply { topMargin = dp(50) }
        )

        var downX = 0f
        var downY = 0f
        var startX = 0
        var startY = 0
        var moved = false
        val lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            overlayType(),
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            android.graphics.PixelFormat.TRANSLUCENT
        )
        lp.gravity = Gravity.TOP or Gravity.START
        lp.x = dp(6)
        lp.y = dp(140)

        root.setOnTouchListener { _, ev ->
            when (ev.action) {
                android.view.MotionEvent.ACTION_DOWN -> {
                    downX = ev.rawX; downY = ev.rawY
                    startX = lp.x; startY = lp.y
                    moved = false
                    true
                }
                android.view.MotionEvent.ACTION_MOVE -> {
                    val dx = (ev.rawX - downX).toInt()
                    val dy = (ev.rawY - downY).toInt()
                    if (abs(dx) > dp(4) || abs(dy) > dp(4)) moved = true
                    lp.x = startX + dx
                    lp.y = startY + dy
                    runCatching { wm.updateViewLayout(root, lp) }
                    true
                }
                android.view.MotionEvent.ACTION_UP -> {
                    if (!moved) onCaptureTapped()
                    true
                }
                else -> false
            }
        }

        button = root
        status = st
        runCatching { wm.addView(root, lp) }
    }

    /** Update the small caption under the button. */
    fun showBubble(text: String) {
        handler.post {
            ensureButton()
            status?.text = text
        }
    }

    fun showMessage(text: String) {
        showBubble(text.take(12))
    }

    /**
     * Draw the recognised board with the recommended move marked.
     * [bitmap] may be null to keep the previous capture.
     */
    fun showBoard(bitmap: Bitmap?, reading: BoardReading, analysis: Analysis?) {
        handler.post {
            ensureBoardLayer()
            val layer = boardLayer ?: return@post
            layer.removeAllViews()

            val wmLp = (layer.layoutParams as WindowManager.LayoutParams)
            wmLp.width = WindowManager.LayoutParams.MATCH_PARENT
            wmLp.height = WindowManager.LayoutParams.MATCH_PARENT
            runCatching { wm.updateViewLayout(layer, wmLp) }

            if (bitmap != null) {
                layer.addView(ImageView(context).apply {
                    setImageBitmap(bitmap)
                    scaleType = ImageView.ScaleType.FIT_XY
                }, FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT,
                    FrameLayout.LayoutParams.MATCH_PARENT
                ))
            }

            layer.addView(BoardOverlayView(context).apply {
                this.reading = reading
                this.analysis = analysis
            }, FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            ))

            analysis?.let { a ->
                layer.addView(makeAdviceCard(a), FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.WRAP_CONTENT,
                    FrameLayout.LayoutParams.WRAP_CONTENT
                ).apply {
                    gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
                    bottomMargin = dp(56)
                })
            }

            // auto-dismiss so the overlay never blocks the game
            layer.postDelayed({ hideBoard() }, DISMISS_MS)
        }
    }

    private fun makeAdviceCard(a: Analysis): View {
        val best = a.best
        val box = LinearLayoutBox(context)
        val pad = dp(14)
        box.setPadding(pad, dp(10), pad, dp(10))

        val title = text("推荐走法", 13f, 0xFFB0B0B0.toInt())
        box.addView(title)

        val main = text(best?.chinese ?: "—", 26f, Color.WHITE, bold = true)
        box.addView(main)

        val meta = StringBuilder()
        meta.append("评分 ").append(best?.scoreText() ?: "—")
        meta.append("   深度 ").append(a.depth)
        meta.append("   ${a.nodes} 节点")
        meta.append("   ${a.elapsedMs}ms")
        box.addView(text(meta.toString(), 12f, 0xFF9E9E9E.toInt()))

        if (Advisor.settings.showAlternatives && a.alternatives.isNotEmpty()) {
            val alt = a.alternatives.take(3).joinToString("   ") {
                "${it.chinese}(${it.scoreText()})"
            }
            box.addView(text("备选  $alt", 12f, 0xFFBDBDBD.toInt()))
        }
        return box
    }

    private fun text(
        s: String,
        size: Float,
        color: Int,
        bold: Boolean = false
    ) = TextView(context).apply {
        this.text = s
        textSize = size
        setTextColor(color)
        if (bold) typeface = Typeface.DEFAULT_BOLD
    }

    private fun ensureBoardLayer() {
        if (boardLayer != null) return
        val layer = FrameLayout(context)
        val p = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            overlayType(),
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE,
            android.graphics.PixelFormat.TRANSLUCENT
        )
        p.gravity = Gravity.TOP or Gravity.START
        boardLayer = layer
        runCatching { wm.addView(layer, p) }
    }

    fun hideBoard() {
        handler.post {
            boardLayer?.let { runCatching { wm.removeView(it) } }
            boardLayer = null
        }
    }

    fun destroy() {
        hideBoard()
        button?.let { runCatching { wm.removeView(it) } }
        button = null
        status = null
    }

    private fun dp(v: Int) = (v * density).toInt()

    private fun overlayType(): Int =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            @Suppress("DEPRECATION")
            WindowManager.LayoutParams.TYPE_PHONE
        }

    companion object {
        private const val DISMISS_MS = 9000L
    }
}

/** Vertical box helper so the advice card stacks its lines. */
private class LinearLayoutBox(context: Context) : android.widget.LinearLayout(context) {
    init {
        orientation = VERTICAL
    }
}

/**
 * Draws the board: the piece just captured, the recommended origin and destination, and
 * an arrow between them. Coordinates come from the recogniser's refined lattice, so the
 * marks line up with the real pieces even though the game is not perfectly uniform.
 */
@SuppressLint("ViewConstructor")
class BoardOverlayView(context: Context) : View(context) {

    var reading: BoardReading? = null
    var analysis: Analysis? = null

    private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 9f
        color = 0xFFFFD54F.toInt()
    }
    private val fromPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = 0x5500E5FF
    }
    private val toPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = 0x88FF5252.toInt()
    }
    private val arrowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 11f
        strokeCap = Paint.Cap.ROUND
        color = 0xFFFFD54F.toInt()
    }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        textSize = 52f
        typeface = Typeface.DEFAULT_BOLD
    }
    private val tagPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xCC000000.toInt()
    }
    private val debugPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 4f
        color = 0x8000FF00.toInt()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val r = reading ?: return
        val g = r.geometry
        val radius = (min(g.stepX, g.stepY) * 0.44).toFloat()

        canvas.drawColor(0x55000000)

        if (BuildConfigDebug.enabled) {
            for (c in r.cells) {
                canvas.drawCircle(c.centreX, c.centreY, radius, debugPaint)
            }
        }

        val a = analysis ?: return
        val best = a.best ?: return
        val from = com.happy.xiangqi.engine.Move.from(best.move)
        val to = com.happy.xiangqi.engine.Move.to(best.move)
        // Move ranks are in engine numbering; map them onto rows of this capture.
        val fx = g.centreX(com.happy.xiangqi.engine.Board.file(from)).toFloat()
        val fy = g.centreY(r.screenRank(com.happy.xiangqi.engine.Board.rank(from))).toFloat()
        val tx = g.centreX(com.happy.xiangqi.engine.Board.file(to)).toFloat()
        val ty = g.centreY(r.screenRank(com.happy.xiangqi.engine.Board.rank(to))).toFloat()

        canvas.drawCircle(fx, fy, radius, fromPaint)
        canvas.drawCircle(tx, ty, radius, toPaint)
        canvas.drawCircle(fx, fy, radius, ringPaint)
        canvas.drawCircle(tx, ty, radius, ringPaint)

        // arrow from source to target, trimmed so the heads sit inside the rings
        val dx = tx - fx; val dy = ty - fy
        val len = kotlin.math.hypot(dx.toDouble(), dy.toDouble()).toFloat().coerceAtLeast(1f)
        val ux = dx / len; val uy = dy / len
        val startX = fx + ux * radius * 0.8f
        val startY = fy + uy * radius * 0.8f
        val endX = tx - ux * radius * 0.95f
        val endY = ty - uy * radius * 0.95f
        canvas.drawLine(startX, startY, endX, endY, arrowPaint)

        // arrow head
        val hw = 34f; val hl = 52f
        val px = -uy; val py = ux
        canvas.drawLine(endX, endY, endX - ux * hl + px * hw, endY - uy * hl + py * hw, arrowPaint)
        canvas.drawLine(endX, endY, endX - ux * hl - px * hw, endY - uy * hl - py * hw, arrowPaint)

        // label near the destination
        val label = best.chinese
        canvas.drawRoundRect(
            RectF(endX - 92f, endY - radius - 78f, endX + 92f, endY - radius - 16f),
            12f, 12f, tagPaint
        )
        val tw = textPaint.measureText(label)
        canvas.drawText(
            label,
            endX - tw / 2f,
            endY - radius - 32f,
            textPaint
        )
    }
}

/** Debug switch, replaced by BuildConfig.DEBUG in a real build variant. */
object BuildConfigDebug {
    var enabled = false
}
