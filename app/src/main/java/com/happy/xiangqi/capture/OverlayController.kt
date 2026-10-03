package com.happy.xiangqi.capture

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.TextView
import com.happy.xiangqi.core.Advisor
import com.happy.xiangqi.engine.Analysis
import kotlin.math.abs

/**
 * Overlay windows: a small always-on-top button that triggers a capture, plus a card that
 * reports the recommended move.
 *
 * The advice is text only. It used to cover the screen with the capture and draw the move
 * onto the board, but the move is one line of Chinese notation — putting the game behind a
 * screenshot to show it was more obstruction than help, and the piece marks were the part
 * that needed checking, which the calibration screen already does properly.
 */
class OverlayController(
    private val context: Context,
    private val onCaptureTapped: () -> Unit
) {

    private val wm = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private val handler = Handler(Looper.getMainLooper())

    private var button: View? = null
    private var status: TextView? = null
    private var adviceLayer: FrameLayout? = null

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
     * Show the recommended move as text. Replaces whatever was shown before.
     */
    fun showAdvice(analysis: Analysis) {
        handler.post {
            val layer = ensureAdviceLayer() ?: return@post
            layer.removeAllViews()
            layer.addView(
                makeAdviceCard(analysis),
                FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.WRAP_CONTENT,
                    FrameLayout.LayoutParams.WRAP_CONTENT
                ).apply {
                    gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
                    bottomMargin = dp(72)
                }
            )
            // auto-dismiss so the advice never sits on top of the game
            layer.postDelayed({ hideAdvice() }, DISMISS_MS)
        }
    }

    private fun makeAdviceCard(a: Analysis): View {
        val best = a.best
        val box = LinearLayoutBox(context).apply {
            background = GradientDrawable().apply {
                cornerRadius = dp(14).toFloat()
                setColor(0xF0121212.toInt())
                setStroke(dp(1), 0x40FFFFFF)
            }
        }
        val pad = dp(18)
        box.setPadding(pad, dp(12), pad, dp(12))

        box.addView(text("推荐走法", 13f, 0xFFB0B0B0.toInt()))
        box.addView(text(best?.chinese ?: "—", 30f, Color.WHITE, bold = true))

        val meta = StringBuilder()
        meta.append("评分 ").append(best?.scoreText() ?: "—")
        meta.append("   深度 ").append(a.depth)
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

    private fun ensureAdviceLayer(): FrameLayout? {
        adviceLayer?.let { return it }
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
        adviceLayer = layer
        return if (runCatching { wm.addView(layer, p) }.isSuccess) layer else null
    }

    fun hideAdvice() {
        handler.post {
            adviceLayer?.let { runCatching { wm.removeView(it) } }
            adviceLayer = null
        }
    }

    fun destroy() {
        hideAdvice()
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
