package com.happy.xiangqi.vision;

import org.opencv.core.CvType;
import org.opencv.core.Mat;
import org.opencv.core.MatOfByte;
import org.opencv.core.Rect;
import org.opencv.core.Scalar;
import org.opencv.core.Size;
import org.opencv.imgcodecs.Imgcodecs;
import org.opencv.imgproc.Imgproc;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Recognises the 9x10 board in a screenshot with OpenCV template matching.
 *
 * <p>How it works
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
 *    that margin, not the raw correlation, is what {@link #marginThreshold} is compared
 *    against.
 * 6. Confident matches least-squares refit the lattice, then the board is re-read.
 *
 * <p>This class deliberately depends on nothing but OpenCV, so the exact code that ships in
 * the app can also be executed on a plain JVM (see the {@code :verify} module).
 */
public class BoardRecogniser {

    /** A template with its masked mean already removed, so scoring is one pass. */
    private static final class Tpl {
        final String code;
        final String name;
        final float[] centred;
        final float norm;

        Tpl(String code, String name, float[] centred, float norm) {
            this.code = code;
            this.name = name;
            this.centred = centred;
            this.norm = norm;
        }
    }

    private final TemplateSource source;

    private List<Tpl> templates = Collections.emptyList();
    /** One representative per code, used for the cheap anchor-finding pass. */
    private List<Tpl> representatives = Collections.emptyList();
    private boolean loaded = false;

    /** Correlations below this mean "no piece". Pieces scored >= 0.75, empties <= 0.54. */
    public float presenceThreshold = 0.62f;

    /**
     * How far the winning template must be ahead of the best *other* piece type for the
     * classification to count as settled.
     */
    public float marginThreshold = 0.12f;

    /**
     * Masked-contrast floor for considering a square at all. This is only a speed filter;
     * the accept/reject decision is made by {@link #presenceThreshold}.
     */
    public float contrastThreshold = 30f;

    // mask: indices of the pixels inside the central disc
    private int[] maskIdx = new int[0];
    private float[] maskWeights = new float[0];
    private float maskWeightSum = 1f;

    // reusable buffers
    private Mat window;
    private Mat shrunk;
    private byte[] pix = new byte[0];

    private final float[] maskLookup = new float[CANON * CANON];

    public BoardRecogniser(TemplateSource source) {
        this.source = source;
    }

    // ---------------------------------------------------------------- loading
    public synchronized void load() {
        if (loaded) {
            return;
        }
        buildMask();
        List<Tpl> list = new ArrayList<>();
        for (Map.Entry<String, List<String>> entry : source.manifest().entrySet()) {
            String code = entry.getKey();
            for (String name : entry.getValue()) {
                MatOfByte raw = new MatOfByte(source.read(name));
                // Decoding with imdecode rather than a Bitmap keeps this class Android-free.
                // Templates are therefore always BGR, and the frame is put into the matching
                // order by toBgra() before anything is scored against them.
                Mat src = Imgcodecs.imdecode(raw, Imgcodecs.IMREAD_COLOR);
                raw.release();
                if (src.empty()) {
                    throw new IllegalStateException("cannot decode template " + name);
                }
                // The crop window and the template images must be captured at the same size.
                // If they differ the piece is framed differently in each, the correlation
                // tops out around 0.55 for every square, and nothing is ever detected.
                if (src.cols() != CANON || src.rows() != CANON) {
                    throw new IllegalStateException(
                            "template " + name + " is " + src.cols() + "x" + src.rows()
                                    + " but CANON is " + CANON + "; re-extract the templates at "
                                    + CANON + "x" + CANON);
                }
                Mat canon = new Mat();
                Imgproc.resize(src, canon, new Size(CANON, CANON));
                list.add(prepare(code, name, readRaw(canon)));
                canon.release();
                src.release();
            }
        }
        templates = list;
        representatives = distinctByCode(list);
        loaded = true;
    }

    private static List<Tpl> distinctByCode(List<Tpl> list) {
        List<Tpl> out = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        for (Tpl t : list) {
            if (seen.add(t.code)) {
                out.add(t);
            }
        }
        return out;
    }

    /** Number of templates actually loaded, across all piece types. */
    public int getTemplateCount() {
        return templates.size();
    }

    /** Subtract the masked mean and record the norm, so scoring later is a single pass. */
    private Tpl prepare(String code, String name, float[] data) {
        float mb = 0f;
        for (int i = 0; i < maskIdx.length; i++) {
            int p = maskIdx[i];
            mb += maskWeights[i] * (data[p * 3] + data[p * 3 + 1] + data[p * 3 + 2]);
        }
        mb /= maskWeightSum * 3f;
        float[] centred = new float[CANON * CANON * 3];
        for (int k = 0; k < CANON * CANON; k++) {
            for (int c = 0; c < 3; c++) {
                centred[k * 3 + c] = data[k * 3 + c] - mb;
            }
        }
        float sumSq = 0f;
        for (int i = 0; i < maskIdx.length; i++) {
            int p = maskIdx[i];
            float w = maskWeights[i];
            float b = centred[p * 3];
            float g = centred[p * 3 + 1];
            float r = centred[p * 3 + 2];
            sumSq += w * (b * b + g * g + r * r);
        }
        return new Tpl(code, name, centred, (float) Math.sqrt(sumSq) + 1e-6f);
    }

    private float[] readRaw(Mat m) {
        int ch = m.channels();
        byte[] buf = new byte[m.rows() * m.cols() * ch];
        m.get(0, 0, buf);
        float[] out = new float[CANON * CANON * 3];
        int o = 0;
        for (int k = 0; k < CANON * CANON; k++) {
            out[o++] = (buf[k * ch] & 0xFF);
            out[o++] = (buf[k * ch + 1] & 0xFF);
            out[o++] = (buf[k * ch + 2] & 0xFF);
        }
        return out;
    }

    private void buildMask() {
        float radius = CANON * 0.34f;
        float sigma = 2.0f;
        int rad = 3;
        float c = CANON / 2f;
        // soft-edged disc: full weight inside, linear falloff across one pixel
        for (int y = 0; y < CANON; y++) {
            for (int x = 0; x < CANON; x++) {
                double d = Math.hypot(x - c, y - c);
                if (d <= radius - 1f) {
                    maskLookup[y * CANON + x] = 1f;
                } else if (d >= radius) {
                    maskLookup[y * CANON + x] = 0f;
                } else {
                    maskLookup[y * CANON + x] = (float) (radius - d);
                }
            }
        }
        // blur the weight map a little so the correlation is not biased by the hard edge
        float[] tmp = new float[CANON * CANON];
        float[] kernel = new float[2 * rad + 1];
        for (int i = 0; i < kernel.length; i++) {
            int k = i - rad;
            kernel[i] = (float) Math.exp(-(k * k) / (2.0 * sigma * sigma));
        }
        for (int y = 0; y < CANON; y++) {
            for (int x = 0; x < CANON; x++) {
                float s = 0f;
                float w = 0f;
                for (int k = -rad; k <= rad; k++) {
                    int xx = x + k;
                    if (xx >= 0 && xx < CANON) {
                        s += maskLookup[y * CANON + xx] * kernel[k + rad];
                        w += kernel[k + rad];
                    }
                }
                tmp[y * CANON + x] = s / w;
            }
        }
        for (int y = 0; y < CANON; y++) {
            for (int x = 0; x < CANON; x++) {
                float s = 0f;
                float w = 0f;
                for (int k = -rad; k <= rad; k++) {
                    int yy = y + k;
                    if (yy >= 0 && yy < CANON) {
                        s += tmp[yy * CANON + x] * kernel[k + rad];
                        w += kernel[k + rad];
                    }
                }
                maskLookup[y * CANON + x] = s / w;
            }
        }
        List<Integer> idx = new ArrayList<>(CANON * CANON);
        List<Float> wts = new ArrayList<>(CANON * CANON);
        float total = 0f;
        for (int p = 0; p < CANON * CANON; p++) {
            if (maskLookup[p] > 0.01f) {
                idx.add(p);
                wts.add(maskLookup[p]);
                total += maskLookup[p];
            }
        }
        maskIdx = new int[idx.size()];
        maskWeights = new float[wts.size()];
        for (int i = 0; i < idx.size(); i++) {
            maskIdx[i] = idx.get(i);
            maskWeights[i] = wts.get(i);
        }
        maskWeightSum = Math.max(total, 1e-6f);
    }

    // ------------------------------------------------------------- public API
    public BoardReading recognise(Mat frame, boolean redSideToMove) {
        return recognise(frame, redSideToMove, BoardGeometry.DEFAULT, false);
    }

    public BoardReading recognise(Mat frame, boolean redSideToMove, BoardGeometry fractions) {
        return recognise(frame, redSideToMove, fractions, false);
    }

    /**
     * Read the board out of {@code frame}. {@code fractions} gives the layout as screen
     * fractions; it is refined from the image itself, so small errors self-correct.
     *
     * <p>{@code flipped} says the capture shows red's back rank at the top of the screen. It
     * does not change which squares are read, only how ranks map onto the FEN and the overlays.
     */
    public BoardReading recognise(Mat frame, boolean redSideToMove, BoardGeometry fractions,
                                  boolean flipped) {
        load();
        int w = frame.cols();
        int h = frame.rows();
        Mat source = toBgra(frame);
        try {
            BoardGeometry geometry = BoardGeometry.fromFractions(w, h, fractions);
            // Pass 1: cheap search to obtain anchors.
            BoardReading reading = readBoard(source, geometry, redSideToMove, true, flipped);
            // Pass 2..n: refit the lattice from confident matches and re-read.
            int iter = 0;
            while (iter < 2) {
                List<CellReading> anchors = new ArrayList<>();
                for (CellReading cell : reading.cells) {
                    if (cell.code != null && cell.score > 0.78f) {
                        anchors.add(cell);
                    }
                }
                BoardGeometry fit = fitLattice(anchors);
                if (fit == null) {
                    break;
                }
                double delta = Math.abs(fit.originX - geometry.originX)
                        + Math.abs(fit.originY - geometry.originY)
                        + Math.abs(fit.stepX - geometry.stepX)
                        + Math.abs(fit.stepY - geometry.stepY);
                geometry = fit;
                reading = readBoard(source, geometry, redSideToMove, false, flipped);
                if (delta < 0.3) {
                    break;
                }
                iter++;
            }
            // A piece held under the player's finger is drawn scaled and lifted; give those
            // squares a second, wider look before deciding they are empty.
            recoverPickedUp(source, reading);
            List<CellReading> occ = new ArrayList<>();
            float sum = 0f;
            for (CellReading cell : reading.cells) {
                if (cell.code != null) {
                    occ.add(cell);
                    sum += cell.score;
                }
            }
            float confidence = occ.isEmpty() ? 0f : sum / occ.size();
            // Only a classification that is genuinely in doubt is reported, not a weak
            // correlation: see marginThreshold.
            List<CellReading> ambiguous = new ArrayList<>();
            for (CellReading cell : reading.cells) {
                if (cell.code != null && cell.margin < marginThreshold) {
                    ambiguous.add(cell);
                }
            }
            return reading.withResult(confidence, ambiguous);
        } finally {
            source.release();
        }
    }

    /**
     * Put the frame into the BGRA order the templates and every scorer below assume.
     *
     * <p>{@code Imgcodecs.imdecode(..., IMREAD_COLOR)} yields BGR, while Android hands over an
     * ARGB_8888 capture through {@code Utils.bitmapToMat}, which copies the Bitmap's bytes out
     * in memory order, i.e. RGBA.
     */
    private Mat toBgra(Mat frame) {
        Mat out = new Mat();
        int channels = frame.channels();
        if (channels == 1) {
            Imgproc.cvtColor(frame, out, Imgproc.COLOR_GRAY2BGRA);
        } else if (channels == 3) {
            Imgproc.cvtColor(frame, out, Imgproc.COLOR_BGR2BGRA);
        } else if (channels == 4) {
            Imgproc.cvtColor(frame, out, Imgproc.COLOR_RGBA2BGRA);
        } else {
            out.create(frame.rows(), frame.cols(), CvType.CV_8UC4);
            out.setTo(new Scalar(0.0, 0.0, 0.0, 255.0));
        }
        return out;
    }

    private BoardGeometry fitLattice(List<CellReading> anchors) {
        if (anchors.size() < 10) {
            return null;
        }
        double sumR = 0.0;
        double sumR2 = 0.0;
        double sumF = 0.0;
        double sumF2 = 0.0;
        double sumY = 0.0;
        double sumRY = 0.0;
        double sumX = 0.0;
        double sumFX = 0.0;
        for (CellReading a : anchors) {
            double r = a.rank;
            double f = a.file;
            double y = a.centreY;
            double x = a.centreX;
            sumR += r;
            sumR2 += r * r;
            sumF += f;
            sumF2 += f * f;
            sumY += y;
            sumRY += r * y;
            sumX += x;
            sumFX += f * x;
        }
        double n = anchors.size();
        double dr = n * sumR2 - sumR * sumR;
        double df = n * sumF2 - sumF * sumF;
        if (Math.abs(dr) < 1e-6 || Math.abs(df) < 1e-6) {
            return null;
        }
        double stepY = (n * sumRY - sumR * sumY) / dr;
        double stepX = (n * sumFX - sumF * sumX) / df;
        double originY = (sumY - stepY * sumR) / n;
        double originX = (sumX - stepX * sumF) / n;
        if (stepY <= 1.0 || stepX <= 1.0) {
            return null;
        }
        return new BoardGeometry(originX, originY, stepX, stepY);
    }

    /** Read all 90 intersections. {@code coarse} widens the local search and uses one template per code. */
    private BoardReading readBoard(Mat src, BoardGeometry g, boolean redSideToMove,
                                   boolean coarse, boolean flipped) {
        List<Tpl> set = coarse ? representatives : templates;
        double[] offsets = coarse ? COARSE_OFFSETS : FINE_OFFSETS;
        List<CellReading> cells = new ArrayList<>(90);
        ensureBuffers();
        Mat win = window;
        Mat small = shrunk;

        // Follow the board's scale: the templates are 96 px cuts from the reference
        // capture, so a screen that draws the pieces larger needs a proportionally larger
        // window before it is resized back down to CANON for scoring.
        int winW = clampWindow((int) Math.round(CANON * (g.stepX / REFERENCE.stepX)));
        int winH = clampWindow((int) Math.round(CANON * (g.stepY / REFERENCE.stepY)));
        double offsetScaleX = winW / (double) CANON;
        double offsetScaleY = winH / (double) CANON;

        for (int rank = 0; rank < 10; rank++) {
            for (int file = 0; file < 9; file++) {
                double cx = g.centreX(file);
                double cy = g.centreY(rank);
                int x0 = (int) Math.round(cx - winW / 2.0);
                int y0 = (int) Math.round(cy - winH / 2.0);

                if (contrast(src, x0, y0, winW, winH) < contrastThreshold) {
                    cells.add(new CellReading(file, rank, null, -1f, 0f,
                            (float) cx, (float) cy, 0f, 0f));
                    continue;
                }

                float bestScore = -2f;
                float bestMargin = 0f;
                String bestCode = null;
                double bestDx = 0.0;
                double bestDy = 0.0;
                for (double dy : offsets) {
                    for (double dx : offsets) {
                        int sx = (int) (x0 + dx * offsetScaleX);
                        int sy = (int) (y0 + dy * offsetScaleY);
                        if (!copyWindow(src, sx, sy, winW, winH, win)) {
                            continue;
                        }
                        Imgproc.resize(win, small, new Size(CANON, CANON));
                        readPixels(small);
                        // Best template, plus the best template of a *different* piece type: the
                        // gap between the two is what says whether the class is settled.
                        Match m = classify(set);
                        if (m.score > bestScore) {
                            bestScore = m.score;
                            bestCode = m.code;
                            bestDx = dx * offsetScaleX;
                            bestDy = dy * offsetScaleY;
                            bestMargin = m.margin;
                        }
                    }
                }

                // A score just below the bar is still a piece when the classification is
                // settled: see SCORE_SLACK. Bare board tops out around 0.54, so the slack never
                // reaches background; it only keeps a real piece the search sampled off its peak.
                boolean occupied = bestCode != null
                        && (bestScore >= presenceThreshold
                            || (bestScore >= presenceThreshold - SCORE_SLACK
                                && bestMargin >= marginThreshold));
                cells.add(new CellReading(
                        file,
                        rank,
                        occupied ? bestCode : null,
                        occupied ? bestScore : -bestScore,
                        occupied ? bestMargin : 0f,
                        occupied ? (float) (cx + bestDx) : (float) cx,
                        occupied ? (float) (cy + bestDy) : (float) cy,
                        occupied ? (float) bestDx : 0f,
                        occupied ? (float) bestDy : 0f
                ));
            }
        }
        return new BoardReading(cells, g, redSideToMove, 0f, new ArrayList<CellReading>(), flipped);
    }

    /**
     * Second chance for the piece the player is holding. The game renders a selected piece
     * scaled up and lifted above its square, so the board-scale window and the small
     * {@link #COARSE_OFFSETS} miss it and the square reads as empty — if the piece was the
     * general, {@link BoardValidator} then reports "未找到红帅". Retry only the squares that
     * passed the contrast probe but stayed empty, over a small pyramid of scales and a wider
     * upward offset. On a board with nothing held this does no work.
     *
     * <p>The recovered cell keeps the square's own centre rather than the lifted position, so
     * the lattice refit (already done) and the overlays are unaffected.
     */
    private void recoverPickedUp(Mat src, BoardReading reading) {
        BoardGeometry g = reading.geometry;
        ensureBuffers();
        int baseW = clampWindow((int) Math.round(CANON * (g.stepX / REFERENCE.stepX)));
        int baseH = clampWindow((int) Math.round(CANON * (g.stepY / REFERENCE.stepY)));
        List<CellReading> cells = reading.cells;
        for (int i = 0; i < cells.size(); i++) {
            CellReading cell = cells.get(i);
            if (cell.code != null) {
                continue;
            }
            double cx = g.centreX(cell.file);
            double cy = g.centreY(cell.rank);
            if (contrast(src, (int) Math.round(cx - baseW / 2.0),
                    (int) Math.round(cy - baseH / 2.0), baseW, baseH) < contrastThreshold) {
                continue;
            }
            CellReading lifted = probePickedUp(src, g, cell);
            if (lifted != null) {
                cells.set(i, lifted);
            }
        }
    }

    private CellReading probePickedUp(Mat src, BoardGeometry g, CellReading empty) {
        // Enlarging the crop window by `scale` before resizing back to CANON is what matches a
        // piece drawn that many times larger: the templates are fixed-size 96 px cuts.
        int baseW = clampWindow((int) Math.round(CANON * (g.stepX / REFERENCE.stepX)));
        int baseH = clampWindow((int) Math.round(CANON * (g.stepY / REFERENCE.stepY)));
        String bestCode = null;
        float bestScore = -2f;
        float bestMargin = 0f;
        for (float scale : PICKED_UP_SCALES) {
            int w = clampWindow(Math.round(baseW * scale));
            int h = clampWindow(Math.round(baseH * scale));
            for (double fy : PICKED_UP_DY) {
                for (double fx : PICKED_UP_DX) {
                    int sx = (int) Math.round(g.centreX(empty.file) + fx * g.stepX - w / 2.0);
                    int sy = (int) Math.round(g.centreY(empty.rank) + fy * g.stepY - h / 2.0);
                    if (!copyWindow(src, sx, sy, w, h, window)) {
                        continue;
                    }
                    Imgproc.resize(window, shrunk, new Size(CANON, CANON));
                    readPixels(shrunk);
                    Match m = classify(templates);
                    if (m.score > bestScore) {
                        bestScore = m.score;
                        bestCode = m.code;
                        bestMargin = m.margin;
                    }
                }
            }
        }
        if (bestCode == null || bestScore < presenceThreshold - SCORE_SLACK
                || bestMargin < marginThreshold) {
            return null;
        }
        return new CellReading(empty.file, empty.rank, bestCode, bestScore, bestMargin,
                (float) g.centreX(empty.file), (float) g.centreY(empty.rank), 0f, 0f);
    }

    /** The winner of one scoring pass: best template, its score, and its lead over the best
     *  template of a different piece type. */
    private static final class Match {
        String code;
        float score = -2f;
        float margin = 0f;
    }

    /** Score the current {@link #pix} crop against every template in {@code set}. */
    private Match classify(List<Tpl> set) {
        Match m = new Match();
        float runnerUp = -2f;
        for (Tpl t : set) {
            float s = score(t);
            if (s > m.score) {
                if (!t.code.equals(m.code) && m.score > runnerUp) {
                    runnerUp = m.score;
                }
                m.score = s;
                m.code = t.code;
            } else if (!t.code.equals(m.code) && s > runnerUp) {
                runnerUp = s;
            }
        }
        m.margin = runnerUp < -1f ? m.score : m.score - runnerUp;
        return m;
    }

    private void ensureBuffers() {
        if (window == null) {
            window = new Mat();
            shrunk = new Mat();
            pix = new byte[CANON * CANON * 3];
        }
    }

    /** Copy a winW x winH window, clamped to the frame; false if the crop is empty. */
    private boolean copyWindow(Mat src, int x, int y, int w, int h, Mat dst) {
        int sw = src.cols();
        int sh = src.rows();
        if (sw < w || sh < h) {
            return false;
        }
        int sx = Math.min(Math.max(x, 0), sw - w);
        int sy = Math.min(Math.max(y, 0), sh - h);
        src.submat(new Rect(sx, sy, w, h)).copyTo(dst);
        return true;
    }

    private static int clampWindow(int v) {
        return Math.max(MIN_WINDOW, Math.min(MAX_WINDOW, v));
    }

    private void readPixels(Mat m) {
        int ch = m.channels();
        byte[] buf = new byte[CANON * CANON * ch];
        m.get(0, 0, buf);
        int o = 0;
        for (int k = 0; k < CANON * CANON; k++) {
            pix[o++] = buf[k * ch];
            pix[o++] = buf[k * ch + 1];
            pix[o++] = buf[k * ch + 2];
        }
    }

    /** Mean absolute contrast inside the central disc; high for a piece, low for bare board. */
    private float contrast(Mat src, int x0, int y0, int winW, int winH) {
        int sw = src.cols();
        int sh = src.rows();
        int sx = Math.min(Math.max(x0, 0), Math.max(sw - winW, 0));
        int sy = Math.min(Math.max(y0, 0), Math.max(sh - winH, 0));
        int w = Math.min(winW, sw - sx);
        int h = Math.min(winH, sh - sy);
        if (w <= 0 || h <= 0) {
            return 0f;
        }
        Mat sub = src.submat(new Rect(sx, sy, w, h));
        Mat tmp = new Mat();
        Imgproc.resize(sub, tmp, new Size(CANON, CANON));
        int ch = tmp.channels();
        byte[] buf = new byte[CANON * CANON * ch];
        tmp.get(0, 0, buf);
        float acc = 0f;
        for (int c = 0; c < 3; c++) {
            float mean = 0f;
            for (int i = 0; i < maskIdx.length; i++) {
                mean += maskWeights[i] * (buf[maskIdx[i] * ch + c] & 0xFF);
            }
            mean /= maskWeightSum;
            float sq = 0f;
            for (int i = 0; i < maskIdx.length; i++) {
                float d = (buf[maskIdx[i] * ch + c] & 0xFF) - mean;
                sq += maskWeights[i] * d * d;
            }
            acc += (float) Math.sqrt(sq / maskWeightSum);
        }
        tmp.release();
        sub.release();
        return acc / 3f;
    }

    /** Masked NCC of the current crop against one template. */
    private float score(Tpl t) {
        float mb = 0f;
        for (int i = 0; i < maskIdx.length; i++) {
            int p = maskIdx[i];
            float w = maskWeights[i];
            mb += w * ((pix[p * 3] & 0xFF) + (pix[p * 3 + 1] & 0xFF) + (pix[p * 3 + 2] & 0xFF));
        }
        mb /= maskWeightSum * 3f;
        float num = 0f;
        float da = 0f;
        for (int i = 0; i < maskIdx.length; i++) {
            int p = maskIdx[i];
            float w = maskWeights[i];
            float ab = (pix[p * 3] & 0xFF) - mb;
            float ag = (pix[p * 3 + 1] & 0xFF) - mb;
            float ar = (pix[p * 3 + 2] & 0xFF) - mb;
            float cb = t.centred[p * 3];
            float cg = t.centred[p * 3 + 1];
            float cr = t.centred[p * 3 + 2];
            num += w * (ab * cb + ag * cg + ar * cr);
            da += w * (ab * ab + ag * ag + ar * ar);
        }
        float den = (float) Math.sqrt((double) da * (double) (t.norm * t.norm)) + 1e-6f;
        return num / den;
    }

    /**
     * Size of the square window cropped from the screenshot, and the size the piece
     * templates are stored at. They are the same number on purpose: see the size check
     * in {@link #load()}.
     *
     * <p>This is the window against the 1080-wide reference capture the templates came
     * from; a screen that draws the board larger or smaller crops a proportionally
     * larger or smaller window. See {@link #REF_STEP_X}.
     */
    public static final int CANON = 96;

    /**
     * Lattice step, in pixels, of the 1080x2362 capture the bundled templates were cut
     * from, taken from {@link BoardGeometry#DEFAULT} so the layout has one source.
     *
     * <p>Keeping this here is what makes the recogniser scale-aware. The templates are
     * fixed 96 px images, so the window cropped around each intersection has to grow with
     * the board: on a 1440-wide screen the pieces are ~1.33x larger, and a fixed 96 px
     * window would frame only the middle of a piece. That framing mismatch used to read as
     * zero pieces (and therefore "未找到红帅") on every screen that is not the reference
     * width, which is exactly what the floating capture hit on a higher-resolution phone
     * while a 1080-wide game screenshot still worked.
     */
    private static final int REFERENCE_WIDTH = 1080;
    private static final int REFERENCE_HEIGHT = 2362;
    private static final BoardGeometry REFERENCE =
            BoardGeometry.fromFractions(REFERENCE_WIDTH, REFERENCE_HEIGHT, BoardGeometry.DEFAULT);

    /** Bounds on the scale-derived window, so a bad fit cannot request an absurd crop. */
    private static final int MIN_WINDOW = 24;
    private static final int MAX_WINDOW = CANON * 6;

    /** Offsets (px) probed when the lattice is still approximate. */
    public static final double[] COARSE_OFFSETS = {-6.0, -3.0, 0.0, 3.0, 6.0};

    /** Offsets (px) probed once the lattice has been refitted. */
    public static final double[] FINE_OFFSETS = {-2.0, 0.0, 2.0};

    /**
     * Search lattice for the piece the player is holding, which the game draws larger and
     * lifted above its square. The board-scale window plus the small offsets above then miss
     * it, and the square reads as empty. Scales and offsets are relative to the board so they
     * hold at every resolution; the offsets stay well under half a step, so a lifted
     * neighbouring piece cannot be pulled into an empty square. See {@link #recoverPickedUp}.
     */
    private static final float[] PICKED_UP_SCALES = {1.08f, 1.12f, 1.16f, 1.20f, 1.24f};
    /** Horizontal probe offsets for a held piece, as a fraction of a file. */
    private static final double[] PICKED_UP_DX = {-0.12, -0.06, 0.0, 0.06, 0.12};
    /** Vertical probe offsets for a held piece; negative is towards the top of the screen. */
    private static final double[] PICKED_UP_DY = {-0.30, -0.26, -0.22, -0.18, -0.14, -0.10};
    /**
     * How far a match may fall short of {@link #presenceThreshold} and still count, provided the
     * winner leads the best other piece type by at least {@link #marginThreshold}. Empty board
     * tops out near 0.54 and a real piece near 0.75, so a score in between that is also a clean
     * classification is a piece, not background. Two things land there: a held piece, whose
     * sprite the game draws differently (scaled, no cast shadow — measured 0.619 for a held 帥),
     * and a resting piece the coarse offset grid sampled just off a sharp correlation peak
     * before the lattice could be refit.
     */
    private static final float SCORE_SLACK = 0.05f;
}
