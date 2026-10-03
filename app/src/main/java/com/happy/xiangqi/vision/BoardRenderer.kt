package com.happy.xiangqi.vision

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import com.happy.xiangqi.engine.Board
import com.happy.xiangqi.engine.Move

/**
 * Draws a recognised board over a screenshot so a person can check the reading.
 *
 * Shared by the calibration screen and the share flow, which need the same picture: which
 * squares were read, what each one was read as, and where the recommended move goes.
 */
object BoardRenderer {

    private const val OK = 0xFF00E676.toInt()
    private const val WEAK = 0xFFFF5252.toInt()
    private const val FROM = 0xFF2196F3.toInt()
    private const val TO = 0xFFFF9800.toInt()
    private const val ARROW = 0xFFFFFFFF.toInt()

    /**
     * A piece whose winning template is less than this far ahead of the best rival piece type
     * is drawn as suspect. Matches `BoardRecogniser.marginThreshold`, so the rings shown here
     * are exactly the pieces `BoardValidator` complains about.
     */
    const val CONFIDENT = 0.12f

    /** Copy of [source] with the reading drawn on it. */
    fun annotate(
        source: Bitmap,
        reading: BoardReading,
        move: Int = -1
    ): Bitmap {
        val out = source.copy(Bitmap.Config.ARGB_8888, true)
        val canvas = Canvas(out)
        draw(canvas, reading, move, source.width, source.height)
        return out
    }

    fun draw(
        canvas: Canvas,
        reading: BoardReading,
        move: Int = -1,
        width: Int = 0,
        height: Int = 0
    ) {
        val g = reading.geometry
        val radius = (minOf(g.stepX, g.stepY) * 0.44).toFloat()

        val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE; strokeWidth = 4f; color = OK
        }
        val weak = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE; strokeWidth = 6f; color = WEAK
        }
        val fromPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL; color = FROM
        }
        val toPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL; color = TO
        }
        val arrow = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE; strokeWidth = radius * 0.22f
            strokeCap = Paint.Cap.ROUND; color = ARROW
        }
        val ink = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE; textSize = radius * 0.95f
            typeface = Typeface.DEFAULT_BOLD; textAlign = Paint.Align.CENTER
        }

        for (cell in reading.cells) {
            canvas.drawCircle(cell.centreX, cell.centreY, radius, ring)
            val code = cell.code ?: continue
            canvas.drawText(glyph(code), cell.centreX, cell.centreY + radius * 0.34f, ink)
            if (cell.margin < CONFIDENT) canvas.drawCircle(cell.centreX, cell.centreY, radius, weak)
        }

        if (move < 0) return
        val fx = g.centreX(Board.file(Move.from(move))).toFloat()
        val fy = g.centreY(reading.screenRank(Board.rank(Move.from(move)))).toFloat()
        val tx = g.centreX(Board.file(Move.to(move))).toFloat()
        val ty = g.centreY(reading.screenRank(Board.rank(Move.to(move)))).toFloat()

        canvas.drawCircle(fx, fy, radius, fromPaint)
        canvas.drawCircle(tx, ty, radius, toPaint)
        canvas.drawCircle(fx, fy, radius, ring)
        canvas.drawCircle(tx, ty, radius, ring)

        // Arrow trimmed so the head lands inside the target ring.
        val dx = tx - fx
        val dy = ty - fy
        val len = kotlin.math.hypot(dx.toDouble(), dy.toDouble()).toFloat().coerceAtLeast(1f)
        val ux = dx / len
        val uy = dy / len
        val startX = fx + ux * radius * 0.9f
        val startY = fy + uy * radius * 0.9f
        val endX = tx - ux * radius * 1.5f
        val endY = ty - uy * radius * 1.5f
        canvas.drawLine(startX, startY, endX, endY, arrow)
        canvas.drawCircle(endX, endY, radius * 0.16f, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = ARROW })
    }

    /** The game glyph for a piece code, so a reading can be checked by eye. */
    fun glyph(code: String): String = when (code) {
        "r_ju" -> "俥"; "r_ma" -> "傌"; "r_xiang" -> "相"; "r_shi" -> "仕"
        "r_jiang" -> "帅"; "r_pao" -> "炮"; "r_bing" -> "兵"
        "b_ju" -> "車"; "b_ma" -> "馬"; "b_xiang" -> "象"; "b_shi" -> "士"
        "b_jiang" -> "将"; "b_pao" -> "砲"; "b_zu" -> "卒"
        else -> "?"
    }
}
