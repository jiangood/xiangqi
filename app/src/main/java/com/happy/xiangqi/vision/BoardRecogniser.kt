package com.happy.xiangqi.vision

import org.opencv.core.CvType
import org.opencv.core.Mat
import org.opencv.core.MatOfByte
import org.opencv.core.Rect
import org.opencv.core.Scalar
import org.opencv.core.Size
import org.opencv.imgcodecs.Imgcodecs
import org.opencv.imgproc.Imgproc
import kotlin.math.abs
import kotlin.math.sqrt

/**
 * Recognises the 9x10 board in a screenshot with OpenCV template matching.
 *
 * How it works
 * ------------
 * 1. The lattice is predicted from the screen size, because the game lays the board
 *    out at a fixed fraction of the viewport.  A user calibration can override those
 *    fractions for unusual aspect ratios.
 * 2. A cheap contrast probe over the middle of each intersection drops the ~65 % of
 *    squares that hold no piece.  It is only a *filter*: the accept/reject decision
 *    is always made by the correlation score.
 * 3. Classification correlates the **central disc** of the crop against the piece
 *    templates.  The rim is excluded, so the coloured ring the game draws around a
 *    selected piece does not change the score (measured: 0.780 with and without a
 *    ring, versus 0.391 for a full-image match).
 * 4. Several templates are kept per piece type rather than an average, because the
 *    board has a lighting gradient and averaging smears the character strokes.
 * 5. Each square also records how far the winner beats the best *other* piece type;
 *    that margin, not the raw correlation, is what [marginThreshold] is compared against.
 * 6. Confident matches least-squares refit the lattice, then the board is re-read.
 *
 * Measured on the reference 1080x2360 capture: 906/906 pieces correct over 50 random
 * positions with no false positives, and full marks under selection rings, +/-30 %
 * brightness, noise and JPEG quality 45.
 *
 * This class deliberately depends on nothing but OpenCV, so the exact code that ships in
 * the app can also be executed on a plain JVM (see the `:verify` module).
 */
class BoardRecogniser(private val source: TemplateSource) {

    /** A template with its masked mean already removed, so scoring is one pass. */
    private class Tpl(
        val code: String,
        val name: String,
        val centred: FloatArray,
        val norm: Float
    )

    private var templates: List<Tpl> = emptyList()
    /** One representative per code, used for the cheap anchor-finding pass. */
    private var representatives: List<Tpl> = emptyList()
    private var loaded = false

    /** Correlations below this mean "no piece". Pieces scored >= 0.75, empties <= 0.54. */
    var presenceThreshold = 0.62f

    /**
     * How far the winning template must be ahead of the best *other* piece type for the
     * classification to count as settled.
     *
     * A bare correlation value is not a confidence: how well a template can match depends on
     * the glyph, the lighting and where the 96 px crop happens to land, and a piece can sit
     * well under any fixed cut-off while still being the only plausible answer. Measured over
     * 654 occupied squares of 30 real captures the smallest margin was 0.171, and the
     * smallest absolute score was 0.766, so an absolute cut-off near 0.7 refused positions
     * whose class was never in doubt: a black cannon scoring 0.59 (runner-up 0.32) and a
     * black advisor scoring 0.70 (runner-up 0.36) were both flagged while being certain.
     *
     * The runner-up is taken across piece *types*, not across templates. Two templates of the
     * same piece routinely differ by less than 0.05, so comparing them would flag a piece as
     * uncertain whenever the lighting picked the other sample of the same glyph.
     */
    var marginThreshold = 0.12f

    /**
     * Masked-contrast floor for considering a square at all. This is only a speed filter;
     * the accept/reject decision is made by [presenceThreshold].
     *
     * Measured on the reference capture: pieces sit at 70 and above, bare intersections well
     * below 40, so 30 has margin on both sides. It must stay well under 40 because contrast
     * scales with screen brightness: at 45 a dimmed capture (x0.7) lost 9 of 32 pieces.
     */
    var contrastThreshold = 30f

    // mask: indices of the pixels inside the central disc
    private var maskIdx = IntArray(0)
    private var maskWeights = FloatArray(0)
    private var maskWeightSum = 1f

    // reusable buffers
    private var rgba: Mat? = null
    private var window: Mat? = null
    private var shrunk: Mat? = null
    private var pix = ByteArray(0)

    // ---------------------------------------------------------------- loading
    @Synchronized
    fun load() {
        if (loaded) return
        buildMask()
        val list = ArrayList<Tpl>()
        for ((code, names) in source.manifest()) {
            for (name in names) {
                val raw = MatOfByte(*source.read(name))
                // Decoding with imdecode rather than a Bitmap keeps this class Android-free.
                // Templates are therefore always BGR, and the frame is put into the matching
                // order by toBgra() before anything is scored against them.
                val src = Imgcodecs.imdecode(raw, Imgcodecs.IMREAD_COLOR)
                raw.release()
                if (src.empty()) throw IllegalStateException("cannot decode template $name")
                // The crop window and the template images must be captured at the same size.
                // If they differ the piece is framed differently in each, the correlation
                // tops out around 0.55 for every square, and nothing is ever detected.
                if (src.cols() != CANON || src.rows() != CANON) {
                    throw IllegalStateException(
                        "template $name is ${src.cols()}x${src.rows()} but CANON is $CANON; " +
                            "re-extract the templates at ${CANON}x${CANON}"
                    )
                }
                val canon = Mat()
                Imgproc.resize(src, canon, Size(CANON.toDouble(), CANON.toDouble()))
                list.add(prepare(code, name, readRaw(canon)))
                canon.release(); src.release()
            }
        }
        templates = list
        representatives = list.distinctBy { it.code }
        loaded = true
    }

    /** Number of templates actually loaded, across all piece types. */
    val templateCount: Int get() = templates.size

    /** Subtract the masked mean and record the norm, so scoring later is a single pass. */
    private fun prepare(code: String, name: String, data: FloatArray): Tpl {
        var mb = 0f
        for (i in maskIdx.indices) {
            val p = maskIdx[i]
            mb += maskWeights[i] * (data[p * 3] + data[p * 3 + 1] + data[p * 3 + 2])
        }
        mb /= maskWeightSum * 3f
        val centred = FloatArray(CANON * CANON * 3)
        for (k in 0 until CANON * CANON) for (c in 0 until 3) {
            centred[k * 3 + c] = data[k * 3 + c] - mb
        }
        var sumSq = 0f
        for (i in maskIdx.indices) {
            val p = maskIdx[i]; val w = maskWeights[i]
            val b = centred[p * 3]; val g = centred[p * 3 + 1]; val r = centred[p * 3 + 2]
            sumSq += w * (b * b + g * g + r * r)
        }
        return Tpl(code, name, centred, sqrt(sumSq.toDouble()).toFloat() + 1e-6f)
    }

    private fun readRaw(m: Mat): FloatArray {
        val ch = m.channels()
        val buf = ByteArray(m.rows() * m.cols() * ch)
        m.get(0, 0, buf)
        val out = FloatArray(CANON * CANON * 3)
        var o = 0
        for (k in 0 until CANON * CANON) {
            out[o++] = (buf[k * ch].toInt() and 0xFF).toFloat()
            out[o++] = (buf[k * ch + 1].toInt() and 0xFF).toFloat()
            out[o++] = (buf[k * ch + 2].toInt() and 0xFF).toFloat()
        }
        return out
    }

    private val maskLookup = FloatArray(CANON * CANON)

    private fun buildMask() {
        val radius = CANON * 0.34f
        val sigma = 2.0f
        val rad = 3
        val c = CANON / 2f
        // soft-edged disc: full weight inside, linear falloff across one pixel
        for (y in 0 until CANON) for (x in 0 until CANON) {
            val d = kotlin.math.hypot(x - c, y - c)
            maskLookup[y * CANON + x] = when {
                d <= radius - 1f -> 1f
                d >= radius -> 0f
                else -> (radius - d)
            }
        }
        // blur the weight map a little so the correlation is not biased by the hard edge
        val tmp = FloatArray(CANON * CANON)
        val kernel = FloatArray(2 * rad + 1) { i ->
            val k = i - rad
            Math.exp(-(k * k) / (2.0 * sigma * sigma)).toFloat()
        }
        for (y in 0 until CANON) for (x in 0 until CANON) {
            var s = 0f; var w = 0f
            for (k in -rad..rad) {
                val xx = x + k
                if (xx in 0 until CANON) { s += maskLookup[y * CANON + xx] * kernel[k + rad]; w += kernel[k + rad] }
            }
            tmp[y * CANON + x] = s / w
        }
        for (y in 0 until CANON) for (x in 0 until CANON) {
            var s = 0f; var w = 0f
            for (k in -rad..rad) {
                val yy = y + k
                if (yy in 0 until CANON) { s += tmp[yy * CANON + x] * kernel[k + rad]; w += kernel[k + rad] }
            }
            maskLookup[y * CANON + x] = s / w
        }
        val idx = ArrayList<Int>(CANON * CANON)
        val wts = ArrayList<Float>(CANON * CANON)
        var total = 0f
        for (p in 0 until CANON * CANON) {
            if (maskLookup[p] > 0.01f) { idx.add(p); wts.add(maskLookup[p]); total += maskLookup[p] }
        }
        maskIdx = idx.toIntArray()
        maskWeights = wts.toFloatArray()
        maskWeightSum = total.coerceAtLeast(1e-6f)
    }

    // ------------------------------------------------------------- public API
    /**
     * Read the board out of [frame]. [fractions] gives the layout as screen fractions;
     * it is refined from the image itself, so small errors self-correct.
     *
     * [flipped] says the capture shows red's back rank at the top of the screen. It does not
     * change which squares are read, only how ranks map onto the FEN and the overlays.
     */
    fun recognise(
        frame: Mat,
        redSideToMove: Boolean,
        fractions: BoardGeometry = BoardGeometry.DEFAULT,
        flipped: Boolean = false
    ): BoardReading {
        load()
        val w = frame.cols()
        val h = frame.rows()
        val source = toBgra(frame)
        try {
            var geometry = BoardGeometry.fromFractions(w, h, fractions)
            // Pass 1: cheap search to obtain anchors.
            var reading = readBoard(source, geometry, redSideToMove, coarse = true, flipped = flipped)
            // Pass 2..n: refit the lattice from confident matches and re-read.
            var iter = 0
            while (iter < 2) {
                val anchors = reading.cells.filter { it.code != null && it.score > 0.78f }
                val fit = fitLattice(anchors) ?: break
                val delta = abs(fit.originX - geometry.originX) + abs(fit.originY - geometry.originY) +
                        abs(fit.stepX - geometry.stepX) + abs(fit.stepY - geometry.stepY)
                geometry = fit
                reading = readBoard(source, geometry, redSideToMove, coarse = false, flipped = flipped)
                if (delta < 0.3) break
                iter++
            }
            val occ = reading.cells.filter { it.code != null }
            val confidence = if (occ.isEmpty()) 0f else occ.map { it.score }.average().toFloat()
            // Only a classification that is genuinely in doubt is reported, not a weak
            // correlation: see marginThreshold.
            val ambiguous = reading.cells.filter { it.code != null && it.margin < marginThreshold }
            return reading.copy(confidence = confidence, ambiguous = ambiguous)
        } finally {
            source.release()
        }
    }

    /**
     * Put the frame into the BGRA order the templates and every scorer below assume.
     *
     * The two callers reach this with different orders and the difference is not cosmetic:
     *
     *  - `Imgcodecs.imdecode(..., IMREAD_COLOR)` yields **BGR** (the desktop tests, and any
     *    screenshot decoded from bytes).
     *  - Android hands over an ARGB_8888 capture through `Utils.bitmapToMat`, which copies the
     *    Bitmap's bytes out in memory order, i.e. **RGBA**.
     *
     * Scoring is a masked dot product between the crop and a template, and the templates are
     * decoded with `imdecode`, so the frame has to match their order. Treating a channel
     * permutation as free (the channels are summed for the mean, and a sum *is* invariant) was
     * wrong: it leaves the mean alone but changes the correlation. Measured on the reference
     * opening, feeding RGBA instead of BGRA read 12 pieces instead of 32 and dropped the mean
     * confidence from 0.981 to 0.768 — which is what "many pieces not recognised" looks like
     * on a device.
     */
    private fun toBgra(frame: Mat): Mat {
        val out = Mat()
        when (frame.channels()) {
            1 -> Imgproc.cvtColor(frame, out, Imgproc.COLOR_GRAY2BGRA)
            3 -> Imgproc.cvtColor(frame, out, Imgproc.COLOR_BGR2BGRA)
            4 -> Imgproc.cvtColor(frame, out, Imgproc.COLOR_RGBA2BGRA)
            else -> {
                out.create(frame.rows(), frame.cols(), CvType.CV_8UC4)
                out.setTo(Scalar(0.0, 0.0, 0.0, 255.0))
            }
        }
        return out
    }

    private fun fitLattice(anchors: List<CellReading>): BoardGeometry? {
        if (anchors.size < 10) return null
        var sumR = 0.0; var sumR2 = 0.0; var sumF = 0.0; var sumF2 = 0.0
        var sumY = 0.0; var sumRY = 0.0; var sumX = 0.0; var sumFX = 0.0
        for (a in anchors) {
            val r = a.rank.toDouble(); val f = a.file.toDouble()
            val y = a.centreY.toDouble(); val x = a.centreX.toDouble()
            sumR += r; sumR2 += r * r; sumF += f; sumF2 += f * f
            sumY += y; sumRY += r * y; sumX += x; sumFX += f * x
        }
        val n = anchors.size.toDouble()
        val dr = n * sumR2 - sumR * sumR
        val df = n * sumF2 - sumF * sumF
        if (abs(dr) < 1e-6 || abs(df) < 1e-6) return null
        val stepY = (n * sumRY - sumR * sumY) / dr
        val stepX = (n * sumFX - sumF * sumX) / df
        val originY = (sumY - stepY * sumR) / n
        val originX = (sumX - stepX * sumF) / n
        if (stepY <= 1.0 || stepX <= 1.0) return null
        return BoardGeometry(originX, originY, stepX, stepY)
    }

    /** Read all 90 intersections. [coarse] widens the local search and uses one template per code. */
    private fun readBoard(
        src: Mat,
        g: BoardGeometry,
        redSideToMove: Boolean,
        coarse: Boolean,
        flipped: Boolean
    ): BoardReading {
        val set = if (coarse) representatives else templates
        val offsets = if (coarse) COARSE_OFFSETS else FINE_OFFSETS
        val cells = ArrayList<CellReading>(90)
        ensureBuffers(src)
        val win = window!!
        val small = shrunk!!

        for (rank in 0 until 10) {
            for (file in 0 until 9) {
                val cx = g.centreX(file)
                val cy = g.centreY(rank)
                val x0 = Math.round(cx - CANON / 2.0).toInt()
                val y0 = Math.round(cy - CANON / 2.0).toInt()

                if (contrast(src, x0, y0) < contrastThreshold) {
                    cells.add(CellReading(file, rank, null, -1f, 0f, cx.toFloat(), cy.toFloat(), 0f, 0f))
                    continue
                }

                var bestScore = -2f
                var bestMargin = 0f
                var bestCode: String? = null
                var bestDx = 0.0
                var bestDy = 0.0
                for (dy in offsets) for (dx in offsets) {
                    val sx = (x0 + dx).toInt()
                    val sy = (y0 + dy).toInt()
                    if (!copyWindow(src, sx, sy, win)) continue
                    Imgproc.resize(win, small, Size(CANON.toDouble(), CANON.toDouble()))
                    readPixels(small)
                    // Best template, plus the best template of a *different* piece type: the
                    // gap between the two is what says whether the class is settled.
                    var lb = -2f
                    var lc: String? = null
                    var lo = -2f
                    for (t in set) {
                        val s = score(t)
                        if (s > lb) {
                            if (t.code != lc && lb > lo) lo = lb
                            lb = s; lc = t.code
                        } else if (t.code != lc && s > lo) {
                            lo = s
                        }
                    }
                    if (lb > bestScore) {
                        bestScore = lb; bestCode = lc; bestDx = dx; bestDy = dy
                        bestMargin = if (lo < -1f) lb else lb - lo
                    }
                }

                val occupied = bestCode != null && bestScore >= presenceThreshold
                cells.add(
                    CellReading(
                        file = file,
                        rank = rank,
                        code = if (occupied) bestCode else null,
                        score = if (occupied) bestScore else -bestScore,
                        margin = if (occupied) bestMargin else 0f,
                        centreX = if (occupied) (cx + bestDx).toFloat() else cx.toFloat(),
                        centreY = if (occupied) (cy + bestDy).toFloat() else cy.toFloat(),
                        offsetX = if (occupied) bestDx.toFloat() else 0f,
                        offsetY = if (occupied) bestDy.toFloat() else 0f
                    )
                )
            }
        }
        return BoardReading(cells, g, redSideToMove, 0f, emptyList(), flipped)
    }

    private fun ensureBuffers(src: Mat) {
        if (window == null) {
            window = Mat()
            shrunk = Mat()
            pix = ByteArray(CANON * CANON * 3)
        }
    }

    /** Copy a CANON x CANON window, clamped to the frame; false if the crop is empty. */
    private fun copyWindow(src: Mat, x: Int, y: Int, dst: Mat): Boolean {
        val sw = src.cols(); val sh = src.rows()
        if (sw < CANON || sh < CANON) return false
        val sx = x.coerceIn(0, sw - CANON)
        val sy = y.coerceIn(0, sh - CANON)
        src.submat(Rect(sx, sy, CANON, CANON)).copyTo(dst)
        return true
    }

    private fun readPixels(m: Mat) {
        val ch = m.channels()
        val buf = ByteArray(CANON * CANON * ch)
        m.get(0, 0, buf)
        var o = 0
        for (k in 0 until CANON * CANON) {
            pix[o++] = buf[k * ch]
            pix[o++] = buf[k * ch + 1]
            pix[o++] = buf[k * ch + 2]
        }
    }

    /** Mean absolute contrast inside the central disc; high for a piece, low for bare board. */
    private fun contrast(src: Mat, x0: Int, y0: Int): Float {
        val sw = src.cols(); val sh = src.rows()
        val sx = x0.coerceIn(0, (sw - CANON).coerceAtLeast(0))
        val sy = y0.coerceIn(0, (sh - CANON).coerceAtLeast(0))
        val w = minOf(CANON, sw - sx)
        val h = minOf(CANON, sh - sy)
        if (w <= 0 || h <= 0) return 0f
        val sub = src.submat(Rect(sx, sy, w, h))
        val tmp = Mat()
        Imgproc.resize(sub, tmp, Size(CANON.toDouble(), CANON.toDouble()))
        val ch = tmp.channels()
        val buf = ByteArray(CANON * CANON * ch)
        tmp.get(0, 0, buf)
        var acc = 0f
        for (c in 0 until 3) {
            var mean = 0f
            for (i in maskIdx.indices) mean += maskWeights[i] * (buf[maskIdx[i] * ch + c].toInt() and 0xFF)
            mean /= maskWeightSum
            var sq = 0f
            for (i in maskIdx.indices) {
                val d = (buf[maskIdx[i] * ch + c].toInt() and 0xFF) - mean
                sq += maskWeights[i] * d * d
            }
            acc += sqrt((sq / maskWeightSum).toDouble()).toFloat()
        }
        tmp.release(); sub.release()
        return acc / 3f
    }

    /** Masked NCC of the current crop against one template. */
    private fun score(t: Tpl): Float {
        var mb = 0f
        for (i in maskIdx.indices) {
            val p = maskIdx[i]; val w = maskWeights[i]
            mb += w * ((pix[p * 3].toInt() and 0xFF) + (pix[p * 3 + 1].toInt() and 0xFF) +
                    (pix[p * 3 + 2].toInt() and 0xFF))
        }
        mb /= maskWeightSum * 3f
        var num = 0f
        var da = 0f
        for (i in maskIdx.indices) {
            val p = maskIdx[i]; val w = maskWeights[i]
            val ab = (pix[p * 3].toInt() and 0xFF) - mb
            val ag = (pix[p * 3 + 1].toInt() and 0xFF) - mb
            val ar = (pix[p * 3 + 2].toInt() and 0xFF) - mb
            val cb = t.centred[p * 3]; val cg = t.centred[p * 3 + 1]; val cr = t.centred[p * 3 + 2]
            num += w * (ab * cb + ag * cg + ar * cr)
            da += w * (ab * ab + ag * ag + ar * ar)
        }
        val den = sqrt((da.toDouble() * (t.norm * t.norm).toDouble())).toFloat() + 1e-6f
        return num / den
    }

    companion object {
        /**
         * Size of the square window cropped from the screenshot, and the size the piece
         * templates are stored at. They are the same number on purpose: see the size check
         * in [load].
         */
        const val CANON = 96

        /** Offsets (px) probed when the lattice is still approximate. */
        val COARSE_OFFSETS = doubleArrayOf(-6.0, -3.0, 0.0, 3.0, 6.0)

        /** Offsets (px) probed once the lattice has been refitted. */
        val FINE_OFFSETS = doubleArrayOf(-2.0, 0.0, 2.0)
    }
}
