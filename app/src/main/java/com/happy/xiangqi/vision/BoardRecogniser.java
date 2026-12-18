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
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;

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
 * 3. Classification correlates the **central disc** of the grayscale crop against the
 *    piece templates.  Grayscale is not a loss here: red and black use different
 *    characters (帥/將, 俥/車, 兵/卒, ...), so the glyph shape already identifies the
 *    side, and scoring one channel instead of three is ~3x less work in the hot loop.
 *    The rim is excluded, so the coloured ring the game draws around a selected piece
 *    does not change the score (measured: 0.780 with and without a ring, versus 0.391
 *    for a full-image match).
 * 4. Several templates are kept per piece type rather than an average, because the
 *    board has a lighting gradient and averaging smears the character strokes.
 * 5. Each square also records how far the winner beats the best *other* piece type;
 *    that margin, not the raw correlation, is what {@link #marginThreshold} is compared
 *    against.
 * 6. Confident matches least-squares refit the lattice — a full affine model, so a slightly
 *    rotated capture is absorbed too — and then the board is re-read.
 * 7. A cell the narrow post-refit search accepts only through the score slack is re-probed on
 *    the wide grid: a character that is not centred in its sprite (or a residual rotation the
 *    lattice could not absorb) can put the true peak several pixels off, far enough for a
 *    same-colour rival glyph to win at the narrow grid's sampling.
 *
 * <p>This class deliberately depends on nothing but OpenCV, so the exact code that ships in
 * the app can also be executed on a plain JVM (see {@code app/src/test/java/verify}).
 */
public class BoardRecogniser {

    /** A template with its masked mean removed and folded into packed, weighted form. */
    private static final class Tpl {
        final String code;
        final String name;
        /**
         * The template's masked, mean-centred grayscale pixels, packed one after another and
         * premultiplied by sqrt(mask weight) (one float per masked pixel). Scoring is then a
         * plain dot product against {@link Scratch#centred}, with no mask indirection in the hot
         * loop.
         */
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

    /** Grayscale templates: the board read scores against these. */
    private List<Tpl> templates = Collections.emptyList();
    /** One representative per code, used for the cheap anchor-finding pass. */
    private List<Tpl> representatives = Collections.emptyList();
    /**
     * The same templates kept in colour. Only the picked-up-piece recovery uses them: a sprite
     * the game draws enlarged and glowing is matched noticeably better in colour (measured,
     * a held red general scores 0.61 in colour against 0.47 in grayscale, below the acceptance
     * bar), while the ordinary 90-square read does not need the colour and pays 3x for it.
     */
    private List<Tpl> colorTemplates = Collections.emptyList();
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
    private float[] maskSqrtWeights = new float[0];
    private float maskWeightSum = 1f;
    /** Number of masked pixels that survive the mask's 0.01 cutoff. */
    private int maskPixels = 0;

    /**
     * Per-thread scratch. Reading a board scores all 90 intersections independently, so the
     * squares are spread over a small pool and every worker needs its own crop window, pixel
     * buffer and centred-crop buffer.
     */
    private static final class Scratch {
        final Mat window = new Mat();
        final Mat shrunk = new Mat();
        final Mat contrastMat = new Mat();
        final Rect rect = new Rect();
        /** The current 96x96 grayscale crop. */
        final byte[] pix = new byte[CANON * CANON];
        /** Reused staging buffer for {@link Mat#get}: one 96x96 grayscale read per offset. */
        final byte[] raw = new byte[CANON * CANON];
        final byte[] contrastBytes = new byte[CANON * CANON];

        /**
         * The padded source window, resized once per square. All the offsets a pass probes are
         * read out of {@link #patchRaw} in Java, so the expensive crop/resize/read cycle happens
         * once per square instead of once per offset.
         */
        final Mat patchSmall = new Mat();
        byte[] patchRaw = new byte[(CANON + 2 * 18) * (CANON + 2 * 18)];
        int patchW;
        int patchH;
        int patchSrcX;
        int patchSrcY;
        double canonPerSourceX;
        double canonPerSourceY;
        boolean patchUsable;
        /**
         * The current crop with the masked mean subtracted, packed the same way as
         * {@link Tpl#centred} and filled by {@link #prepareCrop} once per offset. Recomputing it
         * for every template was the hottest redundant work. Only the first {@code maskPixels}
         * entries are used; the array is sized for the full square so a worker never has to
         * reallocate.
         */
        final float[] centred = new float[CANON * CANON];
        float da;

        // Colour buffers, used only by the picked-up-piece recovery (see colorTemplates).
        final byte[] colorPix = new byte[CANON * CANON * 3];
        final byte[] colorRaw = new byte[CANON * CANON * 4];
        final float[] colorCentred = new float[CANON * CANON * 3];
        float colorDa;
    }

    private static final ThreadLocal<Scratch> SCRATCH = ThreadLocal.withInitial(Scratch::new);

    /**
     * Squares are independent, so the heavy per-square search runs on this shared pool. Null on
     * a single-core device, where threading would only add overhead. Shared across recogniser
     * instances: building a recogniser is cheap, a pool is not, and every worker gets its own
     * {@link Scratch} through {@link #SCRATCH}.
     */
    private static final int WORKERS =
            Math.max(1, Math.min(10, Runtime.getRuntime().availableProcessors()));
    private static final ExecutorService POOL = createPool();

    private static ExecutorService createPool() {
        if (WORKERS <= 1) {
            return null;
        }
        return Executors.newFixedThreadPool(WORKERS, r -> {
            Thread t = new Thread(r, "xiangqi-recognise");
            t.setDaemon(true);
            return t;
        });
    }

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
        List<Tpl> colorList = new ArrayList<>();
        for (Map.Entry<String, List<String>> entry : source.manifest().entrySet()) {
            String code = entry.getKey();
            for (String name : entry.getValue()) {
                MatOfByte raw = new MatOfByte(source.read(name));
                // Decoding with imdecode rather than a Bitmap keeps this class Android-free.
                // Each template is prepared twice: in grayscale for the board read (the frame
                // is reduced by toGray() before anything is scored) and in colour for the
                // picked-up recovery only.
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
                Mat gray = new Mat();
                Imgproc.cvtColor(src, gray, Imgproc.COLOR_BGR2GRAY);
                Mat canon = new Mat();
                Imgproc.resize(gray, canon, CANON_SIZE);
                list.add(prepare(code, name, readRaw(canon), 1));
                canon.release();
                gray.release();
                Mat canonColor = new Mat();
                Imgproc.resize(src, canonColor, CANON_SIZE);
                colorList.add(prepare(code, name, readRaw(canonColor), 3));
                canonColor.release();
                src.release();
            }
        }
        templates = list;
        representatives = distinctByCode(list);
        colorTemplates = colorList;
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

    /**
     * Subtract the masked mean and record the norm, so scoring later is a single pass.
     * {@code channels} is 1 for the grayscale templates and 3 for the colour set.
     */
    private Tpl prepare(String code, String name, float[] data, int channels) {
        float mb = 0f;
        for (int i = 0; i < maskIdx.length; i++) {
            int p = maskIdx[i] * channels;
            float sum = 0f;
            for (int c = 0; c < channels; c++) {
                sum += data[p + c];
            }
            mb += maskWeights[i] * sum;
        }
        mb /= maskWeightSum * channels;
        float[] packed = new float[maskPixels * channels];
        float sumSq = 0f;
        int o = 0;
        for (int i = 0; i < maskIdx.length; i++) {
            int p = maskIdx[i] * channels;
            float sw = maskSqrtWeights[i];
            for (int c = 0; c < channels; c++) {
                float b = (data[p + c] - mb) * sw;
                packed[o++] = b;
                sumSq += b * b;
            }
        }
        // sumSq already carries the weight, because both factors were scaled by sqrt(weight).
        return new Tpl(code, name, packed, (float) Math.sqrt(sumSq) + 1e-6f);
    }

    /** Read a Mat into the packed float layout {@link #prepare} expects. */
    private float[] readRaw(Mat m) {
        int channels = m.channels();
        byte[] buf = new byte[m.rows() * m.cols() * channels];
        m.get(0, 0, buf);
        float[] out = new float[buf.length];
        for (int k = 0; k < buf.length; k++) {
            out[k] = (buf[k] & 0xFF);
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
        maskSqrtWeights = new float[wts.size()];
        for (int i = 0; i < idx.size(); i++) {
            maskIdx[i] = idx.get(i);
            maskWeights[i] = wts.get(i);
            maskSqrtWeights[i] = (float) Math.sqrt(wts.get(i));
        }
        maskPixels = idx.size();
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
        Mat source = toGray(frame);
        // A frame that is already grayscale is used as-is, so never release the caller's Mat.
        boolean ownsSource = source != frame;
        try {
            BoardGeometry geometry = BoardGeometry.fromFractions(w, h, fractions);
            Lattice lat = Lattice.of(geometry);
            // Pass 1: cheap search to obtain anchors.
            BoardReading reading = readBoard(source, lat, redSideToMove, true, flipped);
            // A capture that is rotated by more than a degree or so displaces the far ranks
            // beyond the coarse offset grid, so the first pass can find fewer than the ten
            // anchors the refit needs. Bootstrap once with a wider grid before giving up; an
            // ordinary capture never reaches this because the first pass already has anchors.
            if (countAnchors(reading) < 10) {
                BoardReading wide = readBoard(source, lat, redSideToMove, true, flipped,
                        BOOTSTRAP_OFFSETS);
                if (countAnchors(wide) > countAnchors(reading)) {
                    reading = wide;
                }
            }
            // Pass 2..n: refit the lattice from confident matches and re-read.
            int iter = 0;
            while (iter < 2) {
                Lattice fit = fitLattice(anchorsAt(reading, 0.78f));
                if (fit == null) {
                    // A rotated capture scores its pieces lower at the unre fitted lattice, so a
                    // strict bar can leave fewer than the ten anchors the refit needs. Fall back
                    // to every classified piece; the fit is robust to a few bad anchors.
                    fit = fitLattice(anchorsAt(reading, 0f));
                }
                if (fit == null) {
                    break;
                }
                double delta = Math.abs(fit.a0 - lat.a0)
                        + Math.abs(fit.b0 - lat.b0)
                        + Math.abs(fit.a1 - lat.a1)
                        + Math.abs(fit.b2 - lat.b2)
                        + Math.abs(fit.a2 - lat.a2)
                        + Math.abs(fit.b1 - lat.b1);
                lat = fit;
                reading = readBoard(source, lat, redSideToMove, false, flipped);
                if (delta < 0.3) {
                    break;
                }
                iter++;
            }
            // A cell whose winning glyph is not clearly ahead of a rival is often a red/black
            // piece pair whose characters look alike in grayscale (炮/砲, 俥/車, ...). The
            // piece colours are a strong extra signal, so re-check just those cells against the
            // colour templates before reporting them as ambiguous.
            resolveAmbiguousInColor(frame, reading);
            // A piece held under the player's finger is drawn scaled and lifted; give those
            // squares a second, wider look before deciding they are empty.
            recoverPickedUp(frame, source, reading);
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
            if (ownsSource) {
                source.release();
            }
        }
    }

    /**
     * Reduce the frame to the single grayscale channel the templates and every scorer below
     * assume. A frame that is already grayscale is returned as-is (and must not be released by
     * the caller of this method).
     *
     * <p>{@code Imgcodecs.imdecode(..., IMREAD_COLOR)} yields BGR, while Android hands over an
     * ARGB_8888 capture through {@code Utils.bitmapToMat}, which copies the Bitmap's bytes out
     * in memory order, i.e. RGBA.
     */
    private Mat toGray(Mat frame) {
        int channels = frame.channels();
        if (channels == 1) {
            return frame;
        }
        Mat out = new Mat();
        if (channels == 3) {
            Imgproc.cvtColor(frame, out, Imgproc.COLOR_BGR2GRAY);
        } else if (channels == 4) {
            Imgproc.cvtColor(frame, out, Imgproc.COLOR_RGBA2GRAY);
        } else {
            out.create(frame.rows(), frame.cols(), CvType.CV_8UC1);
            out.setTo(new Scalar(0.0));
        }
        return out;
    }

    /**
     * Put the frame into the BGRA order the colour templates assume, for the picked-up-piece
     * recovery. {@code Imgcodecs.imdecode(..., IMREAD_COLOR)} yields BGR while Android's
     * ARGB_8888 capture is RGBA, so both are normalised here.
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

    /** How many cells the refit would treat as confident anchors. */
    private static int countAnchors(BoardReading reading) {
        return anchorsAt(reading, 0.78f).size();
    }

    /** The classified cells whose score clears {@code minScore}, for the lattice refit. */
    private static List<CellReading> anchorsAt(BoardReading reading, float minScore) {
        List<CellReading> anchors = new ArrayList<>();
        for (CellReading cell : reading.cells) {
            if (cell.code != null && cell.score > minScore) {
                anchors.add(cell);
            }
        }
        return anchors;
    }

    /**
     * Least-squares fit of the full affine lattice to the confident matches: screen x and y are
     * each a linear function of (file, rank). The design matrix is shared, so its 3x3 normal
     * equations are built once and inverted once; the two right-hand sides (x and y) then reuse
     * the inverse. Returns {@code null} when there are too few anchors or the system is singular.
     *
     * <p>Only 10 of the 90 squares need to be confident for this to run; a sparse endgame with
     * fewer pieces keeps the guessed lattice, which is exactly what the coarse offsets are for.
     */
    private Lattice fitLattice(List<CellReading> anchors) {
        if (anchors.size() < 10) {
            return null;
        }
        // Normal equations for [1, file, rank] . [a0, a1, a2] = x (and the same shape for y).
        double s1 = 0, sf = 0, sr = 0, sff = 0, srr = 0, sfr = 0;
        double sx = 0, sxf = 0, sxr = 0;
        double sy = 0, syf = 0, syr = 0;
        for (CellReading a : anchors) {
            double f = a.file;
            double r = a.rank;
            s1 += 1;
            sf += f;
            sr += r;
            sff += f * f;
            srr += r * r;
            sfr += f * r;
            sx += a.centreX;
            sxf += f * a.centreX;
            sxr += r * a.centreX;
            sy += a.centreY;
            syf += f * a.centreY;
            syr += r * a.centreY;
        }
        double[][] m = {
                {s1, sf, sr},
                {sf, sff, sfr},
                {sr, sfr, srr},
        };
        double det = det3(m);
        if (Math.abs(det) < 1e-9) {
            return null;
        }
        double[] xc = solve3(m, det, sx, sxf, sxr);
        double[] yc = solve3(m, det, sy, syf, syr);
        if (xc == null || yc == null) {
            return null;
        }
        // Guard against a degenerate fit: the axis steps must stay positive and sane.
        double stepX = Math.hypot(xc[1], yc[1]);
        double stepY = Math.hypot(xc[2], yc[2]);
        if (stepX <= 1.0 || stepY <= 1.0) {
            return null;
        }
        Lattice affine = new Lattice(xc[0], xc[1], xc[2], yc[0], yc[1], yc[2]);
        // The two extra cross terms soak up per-cell jitter (each anchor is a correlation peak,
        // not the true centre) and can pull the lattice away from where the axis-aligned model
        // would put it, even when the capture is not rotated. Only accept the affine model when
        // it explains the anchors meaningfully better than the axis-aligned one; otherwise keep
        // the old behaviour exactly, so an ordinary capture reads the same as before.
        Lattice axis = axisAlignedFit(anchors);
        if (axis == null) {
            return affine;
        }
        double affineRms = residual(affine, anchors);
        if (affineRms > residual(axis, anchors) * AFFINE_GAIN) {
            return axis;
        }
        return affine;
    }

    /** The previous four-parameter fit: origin and per-axis step, no cross terms. */
    private Lattice axisAlignedFit(List<CellReading> anchors) {
        double sumF = 0, sumF2 = 0, sumR = 0, sumR2 = 0;
        double sumX = 0, sumFX = 0, sumY = 0, sumRY = 0;
        for (CellReading a : anchors) {
            double f = a.file;
            double r = a.rank;
            sumF += f;
            sumF2 += f * f;
            sumR += r;
            sumR2 += r * r;
            sumX += a.centreX;
            sumFX += f * a.centreX;
            sumY += a.centreY;
            sumRY += r * a.centreY;
        }
        double n = anchors.size();
        double df = n * sumF2 - sumF * sumF;
        double dr = n * sumR2 - sumR * sumR;
        if (Math.abs(df) < 1e-6 || Math.abs(dr) < 1e-6) {
            return null;
        }
        double stepX = (n * sumFX - sumF * sumX) / df;
        double stepY = (n * sumRY - sumR * sumY) / dr;
        if (stepX <= 1.0 || stepY <= 1.0) {
            return null;
        }
        double originX = (sumX - stepX * sumF) / n;
        double originY = (sumY - stepY * sumR) / n;
        return Lattice.of(new BoardGeometry(originX, originY, stepX, stepY));
    }

    /** Root-mean-square distance between where the lattice predicts each anchor and where it is. */
    private static double residual(Lattice lat, List<CellReading> anchors) {
        double sum = 0;
        for (CellReading a : anchors) {
            double dx = lat.x(a.file, a.rank) - a.centreX;
            double dy = lat.y(a.file, a.rank) - a.centreY;
            sum += dx * dx + dy * dy;
        }
        return Math.sqrt(sum / anchors.size());
    }

    private static double det3(double[][] m) {
        return m[0][0] * (m[1][1] * m[2][2] - m[1][2] * m[2][1])
                - m[0][1] * (m[1][0] * m[2][2] - m[1][2] * m[2][0])
                + m[0][2] * (m[1][0] * m[2][1] - m[1][1] * m[2][0]);
    }

    /** Solve a 3x3 system whose matrix has the given determinant; null if it is near-singular. */
    private static double[] solve3(double[][] m, double det, double b0, double b1, double b2) {
        // Cramer's rule: the col-th unknown is det(m with column col replaced by b) / det.
        double a0 = det3(replace(m, 0, b0, b1, b2)) / det;
        double a1 = det3(replace(m, 1, b0, b1, b2)) / det;
        double a2 = det3(replace(m, 2, b0, b1, b2)) / det;
        if (!Double.isFinite(a0) || !Double.isFinite(a1) || !Double.isFinite(a2)) {
            return null;
        }
        return new double[]{a0, a1, a2};
    }

    private static double[][] replace(double[][] m, int col, double b0, double b1, double b2) {
        double[][] out = new double[3][3];
        for (int row = 0; row < 3; row++) {
            out[row][0] = m[row][0];
            out[row][1] = m[row][1];
            out[row][2] = m[row][2];
        }
        out[0][col] = b0;
        out[1][col] = b1;
        out[2][col] = b2;
        return out;
    }

    /**
     * An affine model of the lattice: screen position as a linear function of (file, rank).
     *
     * <p>Fitting only origin and step (four numbers, both axes independent) cannot represent a
     * capture that is slightly rotated, as a floating-window grab of a hand-held frame can be.
     * The full affine adds the two cross terms, so a fraction of a degree of rotation or shear
     * no longer accumulates into a whole-step error at the board's corners. The {@link #fitLattice}
     * pass already least-squares refits from confident matches; this just gives it the two extra
     * degrees of freedom, and falls back to the axis-aligned model when the cross terms are tiny.
     */
    private static final class Lattice {
        final double a0;  // x at (file, rank) = (0, 0)
        final double a1;  // dx per file
        final double a2;  // dx per rank
        final double b0;  // y at (0, 0)
        final double b1;  // dy per file
        final double b2;  // dy per rank

        Lattice(double a0, double a1, double a2, double b0, double b1, double b2) {
            this.a0 = a0;
            this.a1 = a1;
            this.a2 = a2;
            this.b0 = b0;
            this.b1 = b1;
            this.b2 = b2;
        }

        /** The axis-aligned model, as a special case with zero cross terms. */
        static Lattice of(BoardGeometry g) {
            return new Lattice(g.originX, g.stepX, 0.0, g.originY, 0.0, g.stepY);
        }

        double x(int file, int rank) {
            return a0 + a1 * file + a2 * rank;
        }

        double y(int file, int rank) {
            return b0 + b1 * file + b2 * rank;
        }

        /**
         * The equivalent {@link BoardGeometry} for anything downstream (overlays, calibration,
         * persistence): origin and per-axis step taken along the axes, ignoring the cross terms.
         * Rotation is at most a fraction of a degree, so the overlays that use this stay within a
         * pixel of the piece.
         */
        BoardGeometry geometry() {
            return new BoardGeometry(a0, b0, a1, b2);
        }
    }

    /** Read all 90 intersections. {@code coarse} widens the local search and uses one template per code. */
    private BoardReading readBoard(Mat src, Lattice lat, boolean redSideToMove,
                                   boolean coarse, boolean flipped) {
        return readBoard(src, lat, redSideToMove, coarse, flipped, null);
    }

    /**
     * Read all 90 intersections, optionally with an explicit offset grid (used by the bootstrap
     * pass for a rotated capture; see {@link #BOOTSTRAP_OFFSETS}).
     */
    private BoardReading readBoard(Mat src, Lattice lat, boolean redSideToMove,
                                   boolean coarse, boolean flipped, double[] offsetsOverride) {
        List<Tpl> set = coarse ? representatives : templates;
        double[] offsets = offsetsOverride != null ? offsetsOverride
                : (coarse ? COARSE_OFFSETS : FINE_OFFSETS);
        CellReading[] cells = new CellReading[90];

        // Follow the board's scale: the templates are 96 px cuts from the reference
        // capture, so a screen that draws the pieces larger needs a proportionally larger
        // window before it is resized back down to CANON for scoring.
        int winW = clampWindow((int) Math.round(CANON * (stepX(lat) / REFERENCE.stepX)));
        int winH = clampWindow((int) Math.round(CANON * (stepY(lat) / REFERENCE.stepY)));
        double offsetScaleX = winW / (double) CANON;
        double offsetScaleY = winH / (double) CANON;

        // Only the post-refit pass is narrow enough to need the wide fallback; the coarse,
        // bootstrap and picked-up searches already probe a wide grid.
        boolean widenUncertain = !coarse && offsetsOverride == null;
        if (POOL == null) {
            Scratch sc = SCRATCH.get();
            for (int rank = 0; rank < 10; rank++) {
                for (int file = 0; file < 9; file++) {
                    readCell(src, lat, set, offsets, winW, winH, offsetScaleX, offsetScaleY,
                            rank, file, cells, sc, widenUncertain);
                }
            }
        } else {
            // Squares are independent, so hand them out one at a time. Partitioning by rank put
            // an opening's whole back rank (nine pieces) in one task while half the ranks held
            // nothing, which left most of the pool idle; a shared counter keeps every worker
            // busy until the board is done.
            final AtomicInteger next = new AtomicInteger();
            List<Callable<Void>> tasks = new ArrayList<>(WORKERS);
            for (int k = 0; k < WORKERS; k++) {
                tasks.add(() -> {
                    Scratch sc = SCRATCH.get();
                    int i;
                    while ((i = next.getAndIncrement()) < 90) {
                        readCell(src, lat, set, offsets, winW, winH, offsetScaleX, offsetScaleY,
                                i / 9, i % 9, cells, sc, widenUncertain);
                    }
                    return null;
                });
            }
            await(tasks, "recognition");
        }
        return new BoardReading(Arrays.asList(cells), lat.geometry(), redSideToMove, 0f,
                new ArrayList<CellReading>(), flipped);
    }

    /** Horizontal step at mid-board, used to scale the crop window (rotation-agnostic). */
    private static double stepX(Lattice lat) {
        return Math.hypot(lat.a1, lat.b1);
    }

    /** Vertical step at mid-board, used to scale the crop window (rotation-agnostic). */
    private static double stepY(Lattice lat) {
        return Math.hypot(lat.a2, lat.b2);
    }

    /** Read one intersection into {@code cells[rank * 9 + file]}. */
    private void readCell(Mat src, Lattice lat, List<Tpl> set, double[] offsets,
                          int winW, int winH, double offsetScaleX, double offsetScaleY,
                          int rank, int file, CellReading[] cells, Scratch sc,
                          boolean widenUncertain) {
        // An advisor is physically impossible in the middle four ranks, whichever way up the
        // board is; see classify(). Excluding the advisor templates there stops a rook from being
        // read as one. The rank is fixed for the whole call, so the flag is too.
        boolean allowShi = rank < 3 || rank > 6;
        double cx = lat.x(file, rank);
        double cy = lat.y(file, rank);
        int x0 = (int) Math.round(cx - winW / 2.0);
        int y0 = (int) Math.round(cy - winH / 2.0);

        if (contrast(src, x0, y0, winW, winH, sc) < contrastThreshold) {
            cells[rank * 9 + file] = new CellReading(file, rank, null, -1f, 0f,
                    (float) cx, (float) cy, 0f, 0f);
            return;
        }
        double maxOffset = widenUncertain
                ? Math.max(maxAbs(offsets), maxAbs(COARSE_OFFSETS))
                : maxAbs(offsets);
        sc.patchUsable = preparePatch(src, x0, y0, winW, winH, offsetScaleX, offsetScaleY,
                maxOffset, sc);
        OffsetHit hit = searchOffsets(src, x0, y0, winW, winH, offsetScaleX, offsetScaleY,
                offsets, set, allowShi, file, rank, sc);
        // The narrow post-refit grid can step over the true peak of a same-colour rival
        // glyph. A character that is not centred in its sprite, or a residual rotation the
        // lattice could not absorb, puts the winner a few pixels from the refitted point;
        // probing only +/-2 px then samples a rival's slope and settles on the wrong piece
        // even though the right one dominates a pixel or two away. When the narrow search
        // lands in the slack band -- or still has a decisive margin despite a low raw score,
        // which is what an off-grid glyph looks like -- re-probe the wide grid and keep the
        // better alignment. A bare square has neither the score nor a settled glyph, so it
        // is not promoted to a piece.
        if (widenUncertain
                && hit.code != null
                && (hit.score >= presenceThreshold - SCORE_SLACK
                    || hit.margin >= marginThreshold)
                && hit.score < WIDE_REPROBE_SCORE) {
            OffsetHit wide = searchOffsets(src, x0, y0, winW, winH, offsetScaleX,
                    offsetScaleY, COARSE_OFFSETS, set, allowShi, file, rank, sc);
            if (wide.score > hit.score) {
                hit = wide;
            }
        }

        // A score just below the bar is still a piece when the classification is
        // settled: see SCORE_SLACK. Bare board tops out around 0.54, so the slack never
        // reaches background; it only keeps a real piece the search sampled off its peak.
        boolean occupied = hit.code != null
                && (hit.score >= presenceThreshold
                    || (hit.score >= presenceThreshold - SCORE_SLACK
                        && hit.margin >= marginThreshold));
        cells[rank * 9 + file] = new CellReading(
                file,
                rank,
                occupied ? hit.code : null,
                occupied ? hit.score : -hit.score,
                occupied ? hit.margin : 0f,
                occupied ? (float) (cx + hit.dx) : (float) cx,
                occupied ? (float) (cy + hit.dy) : (float) cy,
                occupied ? (float) hit.dx : 0f,
                occupied ? (float) hit.dy : 0f
        );
    }

    /**
     * Probe every {@code (dx, dy)} in {@code offsets}, re-cropping and re-scoring on each, and
     * return the single best alignment. The winner is the highest-scoring (offset, template)
     * pair, not a per-template maximum: the reported centre and the classification both come
     * from one real alignment, so they cannot disagree.
     */
    private OffsetHit searchOffsets(Mat src, int x0, int y0, int winW, int winH,
                                    double offsetScaleX, double offsetScaleY, double[] offsets,
                                    List<Tpl> set, boolean allowShi, int file, int rank,
                                    Scratch sc) {
        Mat win = sc.window;
        Mat small = sc.shrunk;
        OffsetHit best = new OffsetHit();
        for (double dy : offsets) {
            for (double dx : offsets) {
                int sx = (int) (x0 + dx * offsetScaleX);
                int sy = (int) (y0 + dy * offsetScaleY);
                boolean cropped;
                if (sc.patchUsable) {
                    int ox = (int) Math.round((sx - sc.patchSrcX) * sc.canonPerSourceX);
                    int oy = (int) Math.round((sy - sc.patchSrcY) * sc.canonPerSourceY);
                    cropped = ox >= 0 && oy >= 0
                            && ox + CANON <= sc.patchW && oy + CANON <= sc.patchH;
                    if (cropped) {
                        copyPatchCrop(sc, ox, oy);
                    }
                } else {
                    cropped = copyWindow(src, sx, sy, winW, winH, win);
                    if (cropped) {
                        Imgproc.resize(win, small, CANON_SIZE);
                        readPixels(small, sc);
                    }
                }
                if (!cropped) {
                    continue;
                }
                // Best template, plus the best template of a *different* piece type: the
                // gap between the two is what says whether the class is settled.
                Match m = classify(set, sc, allowShi);
                if (m.score > best.score) {
                    best.score = m.score;
                    best.code = m.code;
                    best.dx = dx * offsetScaleX;
                    best.dy = dy * offsetScaleY;
                    best.margin = m.margin;
                }
            }
        }
        return best;
    }

    /**
     * Crop the padded cell window once and resize it once, so every offset of the search can be
     * read out of {@link Scratch#patchRaw} without another OpenCV call. The patch covers the
     * lattice point plus {@code maxOffset} reference pixels in each direction, which is exactly
     * the range the offset grid probes. Returns false when the padded window does not fit the
     * frame; the caller then falls back to cropping per offset.
     */
    private boolean preparePatch(Mat src, int x0, int y0, int winW, int winH,
                                 double offsetScaleX, double offsetScaleY,
                                 double maxOffset, Scratch sc) {
        if (maxOffset < 1.0) {
            return false;
        }
        int padX = (int) Math.ceil(maxOffset * offsetScaleX);
        int padY = (int) Math.ceil(maxOffset * offsetScaleY);
        int pw = winW + 2 * padX;
        int ph = winH + 2 * padY;
        int sw = src.cols();
        int sh = src.rows();
        if (sw < pw || sh < ph) {
            return false;
        }
        int pad = (int) Math.round(maxOffset);
        int cw = CANON + 2 * pad;
        int chh = CANON + 2 * pad;
        int rawLen = cw * chh;
        if (sc.patchRaw.length != rawLen) {
            sc.patchRaw = new byte[rawLen];
        }
        int sx = Math.min(Math.max(x0 - padX, 0), sw - pw);
        int sy = Math.min(Math.max(y0 - padY, 0), sh - ph);
        sc.rect.x = sx;
        sc.rect.y = sy;
        sc.rect.width = pw;
        sc.rect.height = ph;
        Mat sub = src.submat(sc.rect);
        Imgproc.resize(sub, sc.patchSmall, new Size(cw, chh));
        sub.release();
        sc.patchSmall.get(0, 0, sc.patchRaw);
        sc.patchW = cw;
        sc.patchH = chh;
        sc.patchSrcX = sx;
        sc.patchSrcY = sy;
        sc.canonPerSourceX = cw / (double) pw;
        sc.canonPerSourceY = chh / (double) ph;
        return true;
    }

    /** Copy the 96x96 canonical crop at (ox, oy) out of the prepared grayscale patch. */
    private static void copyPatchCrop(Scratch sc, int ox, int oy) {
        byte[] raw = sc.patchRaw;
        int stride = sc.patchW;
        byte[] p = sc.pix;
        int o = 0;
        for (int y = 0; y < CANON; y++) {
            int r = (oy + y) * stride + ox;
            for (int x = 0; x < CANON; x++) {
                p[o++] = raw[r++];
            }
        }
    }

    private static double maxAbs(double[] values) {
        double max = 0.0;
        for (double v : values) {
            max = Math.max(max, Math.abs(v));
        }
        return max;
    }

    /** The best alignment found by {@link #searchOffsets}. */
    private static final class OffsetHit {
        String code;
        float score = -2f;
        float margin = 0f;
        double dx = 0.0;
        double dy = 0.0;
    }

    /** Run the tasks on the pool, blocking until every one is done and rethrowing a failure. */
    private void await(List<Callable<Void>> tasks, String what) {
        try {
            for (Future<Void> f : POOL.invokeAll(tasks)) {
                f.get();
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new RuntimeException(what + " interrupted", e);
        } catch (ExecutionException e) {
            Throwable cause = e.getCause();
            if (cause instanceof RuntimeException) {
                throw (RuntimeException) cause;
            }
            throw new RuntimeException(cause);
        }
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
    /**
     * Re-classify occupied cells whose grayscale margin is below {@code marginThreshold} using
     * the colour templates, keeping the change only when the colour match itself is confident.
     *
     * <p>Grayscale is what makes the ordinary read cheap, and the two sides use different
     * characters, so side usually falls out of the glyph shape. A few pairs — most visibly red
     * 炮 and black 砲 — differ mainly in the coloured ink, and under a little blur the wrong
     * side can lead the right one by a hair. The ambiguity check then rejects the whole frame
     * ("1 个棋子置信度偏低"). Colour separates those pairs decisively, and running it only for
     * cells that actually landed in doubt costs almost nothing on a normal board.
     */
    private void resolveAmbiguousInColor(Mat frame, BoardReading reading) {
        List<CellReading> cells = reading.cells;
        List<Integer> ambiguous = new ArrayList<>();
        for (int i = 0; i < cells.size(); i++) {
            CellReading cell = cells.get(i);
            if (cell.code != null && cell.margin < marginThreshold) {
                ambiguous.add(i);
            }
        }
        if (ambiguous.isEmpty()) {
            return;
        }
        BoardGeometry g = reading.geometry;
        int baseW = clampWindow((int) Math.round(CANON * (g.stepX / REFERENCE.stepX)));
        int baseH = clampWindow((int) Math.round(CANON * (g.stepY / REFERENCE.stepY)));
        double unitX = baseW / (double) CANON;
        double unitY = baseH / (double) CANON;

        Mat color = toBgra(frame);
        try {
            Scratch sc = SCRATCH.get();
            for (int index : ambiguous) {
                CellReading cell = cells.get(index);
                boolean allowShi = cell.rank < 3 || cell.rank > 6;
                Match best = null;
                double bestDx = 0;
                double bestDy = 0;
                for (double dy : COARSE_OFFSETS) {
                    for (double dx : COARSE_OFFSETS) {
                        int sx = (int) Math.round(
                                cell.centreX + dx * unitX - baseW / 2.0);
                        int sy = (int) Math.round(
                                cell.centreY + dy * unitY - baseH / 2.0);
                        Match m = scoreWindowColor(color, sx, sy, baseW, baseH, sc, allowShi);
                        if (m != null && m.code != null
                                && (best == null || m.score > best.score)) {
                            best = m;
                            bestDx = dx * unitX;
                            bestDy = dy * unitY;
                        }
                    }
                }
                if (best != null
                        && best.score >= presenceThreshold - SCORE_SLACK
                        && best.margin >= marginThreshold) {
                    cells.set(index, new CellReading(
                            cell.file,
                            cell.rank,
                            best.code,
                            best.score,
                            best.margin,
                            (float) (cell.centreX + bestDx),
                            (float) (cell.centreY + bestDy),
                            (float) (cell.offsetX + bestDx),
                            (float) (cell.offsetY + bestDy)
                    ));
                }
            }
        } finally {
            color.release();
        }
    }

    private void recoverPickedUp(Mat frame, Mat gray, BoardReading reading) {
        BoardGeometry g = reading.geometry;
        int baseW = clampWindow((int) Math.round(CANON * (g.stepX / REFERENCE.stepX)));
        int baseH = clampWindow((int) Math.round(CANON * (g.stepY / REFERENCE.stepY)));
        List<CellReading> cells = reading.cells;

        // The expensive probe is only worth running on squares that could hold a piece. A busy
        // board theme (gold grid on dark wood, "楚河汉界" lettering) pushes *every* empty square
        // past the contrast probe -- measured, 59 of 90 on new_board.png -- and probing all of
        // them with the full scale/lift pyramid cost 1.1 s of a 1.6 s read.
        //
        // Rank the candidates by masked contrast, not by the correlation the read found. A piece
        // that the game has drawn differently (held: enlarged and glowing; selected: lifted a
        // few pixels) leaves ink inside its square even when the coarse search misses its
        // alignment: measured 89 (05.jpg, file 3 rank 6) and 68 (picked_up_general.png) against
        // 30-48 for the empty squares of the same themes. The correlation, by contrast, can sit
        // *below* six empty squares once the sprite is off-scale, which is how the cap used to
        // drop a real piece. Contrast is still only a ranking: acceptance is the correlation of
        // the probe itself, so a decorative square that ranks high is probed and rejected.
        List<int[]> candidates = new ArrayList<>();
        Scratch mainScratch = SCRATCH.get();
        for (int i = 0; i < cells.size(); i++) {
            CellReading cell = cells.get(i);
            if (cell.code != null) {
                continue;
            }
            double cx = g.centreX(cell.file);
            double cy = g.centreY(cell.rank);
            float c = contrast(gray, (int) Math.round(cx - baseW / 2.0),
                    (int) Math.round(cy - baseH / 2.0), baseW, baseH, mainScratch);
            if (c < contrastThreshold) {
                continue;
            }
            candidates.add(new int[]{i, Float.floatToIntBits(c)});
        }
        if (candidates.isEmpty()) {
            return;
        }
        // Highest contrast first; the read's correlation breaks ties, because it at least knows
        // where something piece-shaped won its search.
        candidates.sort((a, b) -> {
            int byContrast = Float.compare(
                    Float.intBitsToFloat(b[1]), Float.intBitsToFloat(a[1]));
            return byContrast != 0 ? byContrast
                    : Float.compare(cells.get(b[0]).score, cells.get(a[0]).score);
        });
        List<Integer> todo = new ArrayList<>();
        int limit = Math.min(candidates.size(), MAX_PICKED_UP_CANDIDATES);
        for (int k = 0; k < limit; k++) {
            todo.add(candidates.get(k)[0]);
        }
        // The probe matches a sprite the game draws with its own colours (a held red general is
        // a deep red glyph on a light disc, which a grayscale match loses), so it runs in colour.
        // The conversion is paid only when there is something to probe, i.e. never on a board
        // with no held or selected piece.
        Mat color = toBgra(frame);
        try {
            CellReading[] lifted = new CellReading[todo.size()];
            if (POOL == null || todo.size() == 1) {
                Scratch sc = SCRATCH.get();
                for (int k = 0; k < todo.size(); k++) {
                    lifted[k] = probePickedUp(color, g, cells.get(todo.get(k)), sc);
                }
            } else {
                List<Callable<Void>> tasks = new ArrayList<>(todo.size());
                for (int k = 0; k < todo.size(); k++) {
                    final int idx = k;
                    tasks.add(() -> {
                        lifted[idx] = probePickedUp(color, g, cells.get(todo.get(idx)),
                                SCRATCH.get());
                        return null;
                    });
                }
                await(tasks, "recovery");
            }
            for (int k = 0; k < todo.size(); k++) {
                if (lifted[k] != null) {
                    cells.set(todo.get(k), lifted[k]);
                }
            }
        } finally {
            color.release();
        }
    }

    private CellReading probePickedUp(Mat src, BoardGeometry g, CellReading empty, Scratch sc) {
        int baseW = clampWindow((int) Math.round(CANON * (g.stepX / REFERENCE.stepX)));
        int baseH = clampWindow((int) Math.round(CANON * (g.stepY / REFERENCE.stepY)));
        double unitX = baseW / (double) CANON;
        double unitY = baseH / (double) CANON;
        String bestCode = null;
        float bestScore = -2f;
        float bestMargin = 0f;

        // A selected (or last-moved) piece keeps its size but is drawn lifted a little. The fine
        // pass only probes +/-2 px, and the held-piece pyramid below starts at 1.08x and a
        // 0.10-step lift, so a selected piece falls between the two: measured, the selected 車
        // in miss1.png scores 0.47 at the lattice and 0.84 (margin 0.52) at (-6, -6) px.
        for (double dy : SELECTED_OFFSETS) {
            for (double dx : SELECTED_OFFSETS) {
                int sx = (int) Math.round(g.centreX(empty.file) + dx * unitX - baseW / 2.0);
                int sy = (int) Math.round(g.centreY(empty.rank) + dy * unitY - baseH / 2.0);
                Match m = scoreWindowColor(src, sx, sy, baseW, baseH, sc);
                if (m != null && m.score > bestScore) {
                    bestScore = m.score;
                    bestCode = m.code;
                    bestMargin = m.margin;
                }
            }
        }

        // The piece held under the finger is drawn enlarged and lifted: enlarging the crop window
        // by `scale` before resizing back to CANON is what matches a piece drawn that many times
        // larger, because the templates are fixed-size 96 px cuts.
        for (float scale : PICKED_UP_SCALES) {
            int w = clampWindow(Math.round(baseW * scale));
            int h = clampWindow(Math.round(baseH * scale));
            for (double fy : PICKED_UP_DY) {
                for (double fx : PICKED_UP_DX) {
                    int sx = (int) Math.round(g.centreX(empty.file) + fx * g.stepX - w / 2.0);
                    int sy = (int) Math.round(g.centreY(empty.rank) + fy * g.stepY - h / 2.0);
                    Match m = scoreWindowColor(src, sx, sy, w, h, sc);
                    if (m != null && m.score > bestScore) {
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

    /** Crop one window and score it in colour, or null when the crop falls outside the frame. */
    private Match scoreWindowColor(Mat src, int sx, int sy, int w, int h, Scratch sc) {
        return scoreWindowColor(src, sx, sy, w, h, sc, true);
    }

    private Match scoreWindowColor(Mat src, int sx, int sy, int w, int h, Scratch sc,
                                   boolean allowShi) {
        if (!copyWindow(src, sx, sy, w, h, sc.window)) {
            return null;
        }
        Imgproc.resize(sc.window, sc.shrunk, CANON_SIZE);
        readPixelsColor(sc.shrunk, sc);
        prepareCropColor(sc);
        return classifyPrepared(colorTemplates, sc, allowShi, true);
    }

    /** The winner of one scoring pass: best template, its score, and its lead over the best
     *  template of a different piece type. */
    private static final class Match {
        String code;
        float score = -2f;
        float margin = 0f;
    }

    /** Score the current {@link Scratch#pix} crop against every template in {@code set}. */
    private Match classify(List<Tpl> set, Scratch sc) {
        return classify(set, sc, true);
    }

    /**
     * Score the current crop against every template, optionally excluding the advisors.
     *
     * <p>An advisor (red 仕 / black 士) can only ever stand in one of the two palaces: ranks 0-2
     * or ranks 7-9. In the middle four ranks (3-6) an advisor is impossible <em>whichever way up
     * the capture is</em>, so a match that puts one there is a same-colour glyph confusion — in
     * practice a rook misread as an advisor, which is exactly the failure the sandbox captures in
     * {@code val/} exposed. When {@code allowShi} is false those templates are skipped and the
     * crop is classified against the remaining piece types, so the rook wins outright instead of
     * scraping past the margin bar and then tripping the palace rule downstream.
     */
    private Match classify(List<Tpl> set, Scratch sc, boolean allowShi) {
        // The crop's masked mean and norm do not depend on the template, so they are computed
        // once here instead of once per template inside score().
        prepareCrop(sc);
        return classifyPrepared(set, sc, allowShi, false);
    }

    /** The colour counterpart of {@link #classify(List, Scratch, boolean)}; recovery only. */
    private Match classifyColor(Scratch sc) {
        prepareCropColor(sc);
        return classifyPrepared(colorTemplates, sc, true, true);
    }

    private Match classifyPrepared(List<Tpl> set, Scratch sc, boolean allowShi, boolean color) {
        Match m = new Match();
        float runnerUp = -2f;
        for (Tpl t : set) {
            if (!allowShi && t.code.endsWith("_shi")) {
                continue;
            }
            float value = color ? scoreColor(t, sc) : score(t, sc);
            if (value > m.score) {
                if (!t.code.equals(m.code) && m.score > runnerUp) {
                    runnerUp = m.score;
                }
                m.score = value;
                m.code = t.code;
            } else if (!t.code.equals(m.code) && value > runnerUp) {
                runnerUp = value;
            }
        }
        m.margin = runnerUp < -1f ? m.score : m.score - runnerUp;
        return m;
    }

    /**
     * Remove the masked mean from the current crop (stored in {@link Scratch#centred}) and
     * record its weighted energy. Both are properties of the crop alone, so this runs once per
     * offset rather than once per template.
     */
    private void prepareCrop(Scratch sc) {
        byte[] p = sc.pix;
        float mb = 0f;
        for (int i = 0; i < maskPixels; i++) {
            mb += maskWeights[i] * (p[maskIdx[i]] & 0xFF);
        }
        mb /= maskWeightSum;
        float da = 0f;
        float[] c = sc.centred;
        int o = 0;
        for (int i = 0; i < maskPixels; i++) {
            float sw = maskSqrtWeights[i];
            float ab = ((p[maskIdx[i]] & 0xFF) - mb) * sw;
            c[o++] = ab;
            da += ab * ab;
        }
        sc.da = da;
    }

    /**
     * The colour counterpart of {@link #prepareCrop(Scratch)}: three values per masked pixel.
     * Only the picked-up recovery runs it.
     */
    private void prepareCropColor(Scratch sc) {
        byte[] p = sc.colorPix;
        float mb = 0f;
        for (int i = 0; i < maskPixels; i++) {
            int k = maskIdx[i] * 3;
            mb += maskWeights[i]
                    * ((p[k] & 0xFF) + (p[k + 1] & 0xFF) + (p[k + 2] & 0xFF));
        }
        mb /= maskWeightSum * 3f;
        float da = 0f;
        float[] c = sc.colorCentred;
        int o = 0;
        for (int i = 0; i < maskPixels; i++) {
            int k = maskIdx[i] * 3;
            float sw = maskSqrtWeights[i];
            float b = ((p[k] & 0xFF) - mb) * sw;
            float g = ((p[k + 1] & 0xFF) - mb) * sw;
            float r = ((p[k + 2] & 0xFF) - mb) * sw;
            c[o++] = b;
            c[o++] = g;
            c[o++] = r;
            da += b * b + g * g + r * r;
        }
        sc.colorDa = da;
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

    private void readPixels(Mat m, Scratch sc) {
        byte[] buf = sc.raw;
        int n = m.rows() * m.cols();
        if (buf.length != n) {
            buf = new byte[n];
        }
        m.get(0, 0, buf);
        System.arraycopy(buf, 0, sc.pix, 0, Math.min(buf.length, sc.pix.length));
    }

    /** Read the first three bytes of each pixel (BGR order) into {@link Scratch#colorPix}. */
    private void readPixelsColor(Mat m, Scratch sc) {
        int ch = m.channels();
        byte[] buf = sc.colorRaw;
        int n = CANON * CANON * ch;
        if (buf.length != n) {
            buf = new byte[n];
        }
        m.get(0, 0, buf);
        byte[] p = sc.colorPix;
        int o = 0;
        for (int k = 0; k < CANON * CANON; k++) {
            p[o++] = buf[k * ch];
            p[o++] = buf[k * ch + 1];
            p[o++] = buf[k * ch + 2];
        }
    }

    /** Mean absolute contrast inside the central disc; high for a piece, low for bare board. */
    private float contrast(Mat src, int x0, int y0, int winW, int winH, Scratch sc) {
        int sw = src.cols();
        int sh = src.rows();
        int sx = Math.min(Math.max(x0, 0), Math.max(sw - winW, 0));
        int sy = Math.min(Math.max(y0, 0), Math.max(sh - winH, 0));
        int w = Math.min(winW, sw - sx);
        int h = Math.min(winH, sh - sy);
        if (w <= 0 || h <= 0) {
            return 0f;
        }
        sc.rect.x = sx;
        sc.rect.y = sy;
        sc.rect.width = w;
        sc.rect.height = h;
        Mat sub = src.submat(sc.rect);
        Mat tmp = sc.contrastMat;
        Imgproc.resize(sub, tmp, CANON_SIZE);
        byte[] buf = sc.contrastBytes;
        tmp.get(0, 0, buf);
        float mean = 0f;
        for (int i = 0; i < maskPixels; i++) {
            mean += maskWeights[i] * (buf[maskIdx[i]] & 0xFF);
        }
        mean /= maskWeightSum;
        float sq = 0f;
        for (int i = 0; i < maskPixels; i++) {
            float d = (buf[maskIdx[i]] & 0xFF) - mean;
            sq += maskWeights[i] * d * d;
        }
        sub.release();
        return (float) Math.sqrt(sq / maskWeightSum);
    }

    /** Masked NCC of the prepared grayscale crop against one template. */
    private float score(Tpl t, Scratch sc) {
        return dot(t, sc.centred, sc.da);
    }

    /** Masked NCC of the prepared colour crop against one template; recovery only. */
    private float scoreColor(Tpl t, Scratch sc) {
        return dot(t, sc.colorCentred, sc.colorDa);
    }

    private static float dot(Tpl t, float[] c, float da) {
        float[] d = t.centred;
        // Contiguous, weight-folded dot product. Four partial sums break the serial dependency
        // chain on a single accumulator: one FMA has ~4-cycle latency, so a plain
        // `sum += a[i]*b[i]` loop runs at a quarter of the core's throughput. The mask's sparse
        // indices are gone from the inner path, so the compiler can keep the loads pipelined.
        int n = d.length;
        int i = 0;
        float s0 = 0f;
        float s1 = 0f;
        float s2 = 0f;
        float s3 = 0f;
        for (; i + 3 < n; i += 4) {
            s0 += c[i] * d[i];
            s1 += c[i + 1] * d[i + 1];
            s2 += c[i + 2] * d[i + 2];
            s3 += c[i + 3] * d[i + 3];
        }
        for (; i < n; i++) {
            s0 += c[i] * d[i];
        }
        float num = (s0 + s1) + (s2 + s3);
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

    /** The canonical crop size, cached because {@link Imgproc#resize} takes it per call. */
    private static final Size CANON_SIZE = new Size(CANON, CANON);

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

    /**
     * Offsets (px) probed when the lattice is still approximate. The grid is two pixels apart,
     * not three: two same-colour glyphs can have their correlation peaks only a couple of pixels
     * apart (measured, on the sandbox captures, a rook peaks at +2 px and its rival advisor at
     * -2 px), and a three-pixel grid can step over the true, and clearly higher, peak. Two pixels
     * is the finest that still keeps the coarse pass cheap.
     */
    public static final double[] COARSE_OFFSETS = {-6.0, -4.0, -2.0, 0.0, 2.0, 4.0, 6.0};

    /**
     * Offsets (px) for the bootstrap pass, run only when the first coarse pass found fewer than
     * the ten anchors the refit needs. A capture rotated by a degree or so displaces the far
     * ranks by roughly 0.15 of a step (about 18 px at the reference scale), well beyond
     * {@link #COARSE_OFFSETS}; widening the grid once lets the refit start from a real rotation
     * instead of failing outright. The step is three times the coarse one, so the two grids
     * together are uniformly fine while the bootstrap stays cheap.
     */
    public static final double[] BOOTSTRAP_OFFSETS =
            {-18.0, -12.0, -6.0, 0.0, 6.0, 12.0, 18.0};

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
     * Pixel offsets, at the reference 96 px scale, probed for a piece the game has drawn
     * *selected* (or last moved): unlike the held piece above it keeps its size, but it is
     * lifted a little and the correlation peak is narrow, so the +/-2 px fine search steps over
     * it. Three-pixel steps reach the peak at every scale of screen without making the fallback
     * much wider than the held-piece pyramid it runs beside.
     */
    private static final double[] SELECTED_OFFSETS = {-9.0, -6.0, -3.0, 0.0, 3.0, 6.0, 9.0};
    /**
     * How many empty squares the held-piece fallback may probe. Its full pyramid is ~200 window
     * classifications per square, and a busy board theme can make every empty square look
     * textured, so an uncapped sweep dominated the read (measured 1.1 s on {@code new_board.png}).
     * The candidates are ranked by masked contrast (see {@link #recoverPickedUp}): a piece the
     * game has drawn enlarged or lifted still puts ink inside its square and scores 68-89, while
     * empty squares of the same themes stay at 30-48. Six leaves room for a few decorations that
     * rank high and are then rejected, while keeping the fallback cheap.
     */
    private static final int MAX_PICKED_UP_CANDIDATES = 6;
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

    /**
     * Score below which the narrow post-refit search re-probes the wide grid. It starts at the
     * slack band ({@link #presenceThreshold} - {@link #SCORE_SLACK}) and reaches up into the
     * "present but not crisp" range: a piece the fine +/-2 px grid sampled a few pixels off its
     * peak tops out around 0.6-0.7, so a same-colour rival at the exact grid point can still win
     * the raw score. Widening recovers the true alignment whenever the wide grid reaches a
     * meaningfully better hit, so a mis-centred sprite reads as its real piece. An empty square
     * tops out near 0.54, well below this, so it is never promoted.
     */
    private static final float WIDE_REPROBE_SCORE = 0.80f;

    /**
     * How much better (smaller RMS residual) the full affine lattice must fit the anchors than
     * the axis-aligned four-parameter model before it is preferred. A value of 1.0 would always
     * take the affine model, since it has two more degrees of freedom and can never fit worse;
     * requiring a clear improvement keeps ordinary captures on the old, well-tested path and
     * reserves the affine fit for a capture that is actually rotated or perspectively skewed.
     */
    private static final double AFFINE_GAIN = 0.80;
}
