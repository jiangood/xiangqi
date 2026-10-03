package verify

import com.happy.xiangqi.vision.BoardReading
import java.awt.BasicStroke
import java.awt.Color
import java.awt.Font
import java.awt.Graphics2D
import java.awt.RenderingHints
import java.awt.image.BufferedImage
import java.io.File
import javax.imageio.ImageIO

/**
 * Draws a reading back onto its screenshot, the way the app's `BoardRenderer` does, so the
 * result can be checked by eye instead of by reading a FEN.
 *
 * Java2D rather than OpenCV: `Imgproc.putText` only knows Hershey fonts, which have no CJK
 * glyphs, and the whole point of the picture is to show 車/馬/砲 over the squares that were
 * read. Java2D also mirrors the Canvas API the Android renderer uses, so the two look alike.
 *
 * The colours and the glyph table are copied from `BoardRenderer` on purpose — a green ring
 * here means the same thing as a green ring in the calibration screen.
 */
object Overlay {

    // Same palette as BoardRenderer.
    private val OK = Color(0x00, 0xE6, 0x76)
    private val WEAK = Color(0xFF, 0x52, 0x52)
    private val BAR = Color(0, 0, 0, 170)
    private val INK = Color.WHITE

    /** Matches BoardRecogniser.marginThreshold and BoardRenderer.CONFIDENT. */
    private const val CONFIDENT = 0.12f

    /** Same glyph table as BoardRenderer.glyph, traditional forms and all. */
    fun glyph(code: String): String = when (code) {
        "r_ju" -> "俥"; "r_ma" -> "傌"; "r_xiang" -> "相"; "r_shi" -> "仕"
        "r_jiang" -> "帅"; "r_pao" -> "炮"; "r_bing" -> "兵"
        "b_ju" -> "車"; "b_ma" -> "馬"; "b_xiang" -> "象"; "b_shi" -> "士"
        "b_jiang" -> "将"; "b_pao" -> "砲"; "b_zu" -> "卒"
        else -> "?"
    }

    /**
     * A font that can actually draw the glyphs above.
     *
     * The logical `SansSerif` font is a composite that maps to installed system fonts, so it
     * picks up CJK coverage on Windows and Wine alike; the concrete families are tried first
     * because they render the piece characters more cleanly.
     */
    private fun cjkFont(size: Int, bold: Boolean): Font {
        val style = if (bold) Font.BOLD else Font.PLAIN
        val preferred = listOf("Microsoft YaHei", "Microsoft JhengHei", "SimHei", "SimSun", "Noto Sans CJK SC")
        val installed = java.awt.GraphicsEnvironment.getLocalGraphicsEnvironment()
            .availableFontFamilyNames.toHashSet()
        val family = preferred.firstOrNull { it in installed } ?: Font.SANS_SERIF
        return Font(family, style, size)
    }

    /**
     * [source] with the reading drawn on it.
     *
     * Every square that was visited gets a ring; a piece inside it gets its glyph. A piece
     * whose winning template was less than [CONFIDENT] ahead of the best rival type gets a
     * second, thicker red ring — that is the set `BoardValidator` complains about, so if none
     * of those are on the picture the reading is one the app would act on.
     */
    fun draw(source: BufferedImage, reading: BoardReading): BufferedImage {
        val out = BufferedImage(source.width, source.height, BufferedImage.TYPE_INT_RGB)
        val g: Graphics2D = out.createGraphics()
        try {
            g.drawImage(source, 0, 0, null)
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
            g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON)

            val geom = reading.geometry
            val radius = (minOf(geom.stepX, geom.stepY) * 0.44)
            val ring = BasicStroke(4f)
            val weakStroke = BasicStroke(6f)
            val ink = cjkFont((radius * 0.95).toInt().coerceAtLeast(8), bold = true)

            for (cell in reading.cells) {
                g.color = OK
                g.stroke = ring
                g.drawOval(
                    (cell.centreX - radius).toInt(), (cell.centreY - radius).toInt(),
                    (radius * 2).toInt(), (radius * 2).toInt()
                )
                val code = cell.code ?: continue
                g.font = ink
                g.color = INK
                val glyph = glyph(code)
                val fm = g.fontMetrics
                g.drawString(
                    glyph,
                    (cell.centreX - fm.stringWidth(glyph) / 2.0).toInt(),
                    (cell.centreY + (fm.ascent - fm.descent) / 2.0).toInt()
                )
                if (cell.margin < CONFIDENT) {
                    g.color = WEAK
                    g.stroke = weakStroke
                    g.drawOval(
                        (cell.centreX - radius).toInt(), (cell.centreY - radius).toInt(),
                        (radius * 2).toInt(), (radius * 2).toInt()
                    )
                }
            }

            banner(g, reading, source.width)
        } finally {
            g.dispose()
        }
        return out
    }

    /** Name, piece count, confidence and the FEN across the top, plus a colour legend. */
    private fun banner(g: Graphics2D, reading: BoardReading, width: Int) {
        val title = cjkFont(30, bold = true)
        val body = Font(Font.MONOSPACED, Font.PLAIN, 24)
        val height = 118
        g.color = BAR
        g.fillRect(0, 0, width, height)

        val pieces = reading.pieceCount
        val ambiguous = reading.ambiguous.size
        g.font = title
        g.color = INK
        val head = "识别结果   棋子 $pieces   平均置信度 %.3f   模糊格 %d".format(reading.confidence, ambiguous)
        g.drawString(head, 24, 40)

        g.font = body
        g.color = Color(0xCC, 0xCC, 0xCC)
        g.drawString(reading.toFen(), 24, 74)

        g.font = cjkFont(22, bold = false)
        g.color = OK
        g.drawString("● 已识别", 24, 104)
        g.color = WEAK
        g.drawString("● margin < 0.12 需人工确认", 150, 104)
    }

    /** Write the annotated copy of [source] to [target], creating the directory. */
    fun write(source: File, reading: BoardReading, target: File) {
        val image = ImageIO.read(source)
            ?: error("ImageIO cannot decode $source")
        target.parentFile?.mkdirs()
        ImageIO.write(draw(image, reading), "png", target)
    }
}
