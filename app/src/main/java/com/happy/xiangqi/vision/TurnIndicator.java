package com.happy.xiangqi.vision;

import org.opencv.core.Core;
import org.opencv.core.Mat;
import org.opencv.core.Rect;
import org.opencv.core.Scalar;
import org.opencv.imgproc.Imgproc;

/**
 * Decides whether the bottom player (the user) is the one to move, from the countdown circle
 * under the board.
 *
 * <p>In live play JJ Xiangqi shows a bright yellow ring and large yellow digits around the
 * bottom avatar only while the bottom player's clock is running. On the opponent's turn the
 * bottom avatar is plain, and replay screens (上一步 / 下一步) or puzzle screens have no
 * countdown circle there at all — both must not trigger recognition.
 *
 * <p>Pure OpenCV, no Android types, so the real captures can be checked by the JVM tests.
 */
public final class TurnIndicator {

    /** How far below the board's bottom rank centre the countdown circle sits, in steps. */
    private static final double COUNTDOWN_OFFSET_STEPS = 2.54;
    /** The bright yellow mask range (OpenCV HSV: H 0-180, S/V 0-255). */
    private static final Scalar YELLOW_LOW = new Scalar(12, 90, 150);
    private static final Scalar YELLOW_HIGH = new Scalar(38, 255, 255);
    /** Minimum share of the inner disc that must be yellow (the digits and inner ring). */
    private static final double MIN_INNER_YELLOW = 0.02;
    /** Minimum share of angles around the circle that must hit yellow (the ring/arc). */
    private static final double MIN_RING_COVERAGE = 0.15;

    private TurnIndicator() {
    }

    /**
     * True when a live game is showing the bottom player's active countdown circle. Returns
     * false for the opponent's turn, plain-avatar puzzle screens and replay screenshots.
     */
    public static boolean isBottomPlayersTurn(Mat frame, BoardGeometry geometry) {
        if (frame == null || frame.empty() || geometry == null) {
            return false;
        }
        int w = frame.cols();
        int h = frame.rows();
        int channels = frame.channels();
        if (channels != 3 && channels != 4) {
            return false;
        }
        double unit = Math.min(geometry.stepX, geometry.stepY);
        if (unit < 8.0) {
            return false;
        }
        double cx = geometry.centreX(4);
        double cy = geometry.centreY(9) + COUNTDOWN_OFFSET_STEPS * geometry.stepY;
        int half = (int) Math.ceil(unit * 1.20);
        int x0 = Math.max(0, (int) Math.round(cx) - half);
        int y0 = Math.max(0, (int) Math.round(cy) - half);
        int x1 = Math.min(w, (int) Math.round(cx) + half + 1);
        int y1 = Math.min(h, (int) Math.round(cy) + half + 1);
        if (x1 - x0 < unit || y1 - y0 < unit) {
            return false;
        }

        Rect roi = new Rect(x0, y0, x1 - x0, y1 - y0);
        Mat region = new Mat(frame, roi);
        Mat bgr = null;
        Mat hsv = new Mat();
        Mat mask = new Mat();
        try {
            Mat colorSource = region;
            if (channels == 4) {
                // Android's Utils.bitmapToMat hands back RGBA bytes; gallery decodes are BGR.
                bgr = new Mat();
                Imgproc.cvtColor(region, bgr, Imgproc.COLOR_RGBA2BGR);
                colorSource = bgr;
            }
            Imgproc.cvtColor(colorSource, hsv, Imgproc.COLOR_BGR2HSV);
            Core.inRange(hsv, YELLOW_LOW, YELLOW_HIGH, mask);
            byte[] pixels = new byte[mask.cols() * mask.rows()];
            mask.get(0, 0, pixels);

            int cols = mask.cols();
            int rows = mask.rows();
            double lcx = cx - x0;
            double lcy = cy - y0;

            int innerR = Math.max(1, (int) Math.round(unit * 0.55));
            int innerYellow = 0;
            int innerTotal = 0;
            int icx = (int) Math.round(lcx);
            int icy = (int) Math.round(lcy);
            for (int dy = -innerR; dy <= innerR; dy++) {
                int py = icy + dy;
                if (py < 0 || py >= rows) {
                    continue;
                }
                for (int dx = -innerR; dx <= innerR; dx++) {
                    if (dx * dx + dy * dy > innerR * innerR) {
                        continue;
                    }
                    int px = icx + dx;
                    if (px < 0 || px >= cols) {
                        continue;
                    }
                    innerTotal++;
                    if (pixels[py * cols + px] != 0) {
                        innerYellow++;
                    }
                }
            }
            double innerFraction = innerTotal > 0 ? innerYellow / (double) innerTotal : 0.0;
            if (innerFraction < MIN_INNER_YELLOW) {
                return false;
            }

            int minR = Math.max(1, (int) Math.round(unit * 0.50));
            int maxR = Math.min((int) Math.round(unit * 1.12), half);
            int tolerance = Math.max(1, (int) Math.round(unit * 0.025));
            int step = Math.max(1, (int) Math.round(unit * 0.015));
            int samples = 120;
            double bestCoverage = 0.0;
            for (int r = minR; r <= maxR; r += step) {
                int hits = 0;
                for (int i = 0; i < samples; i++) {
                    double angle = 2.0 * Math.PI * i / samples;
                    double cos = Math.cos(angle);
                    double sin = Math.sin(angle);
                    boolean hit = false;
                    for (int d = -tolerance; d <= tolerance; d += tolerance) {
                        int px = (int) Math.round(lcx + (r + d) * cos);
                        int py = (int) Math.round(lcy + (r + d) * sin);
                        if (px >= 0 && px < cols && py >= 0 && py < rows
                                && pixels[py * cols + px] != 0) {
                            hit = true;
                            break;
                        }
                    }
                    if (hit) {
                        hits++;
                    }
                }
                bestCoverage = Math.max(bestCoverage, hits / (double) samples);
            }
            return bestCoverage >= MIN_RING_COVERAGE;
        } finally {
            hsv.release();
            mask.release();
            if (bgr != null) {
                bgr.release();
            }
            region.release();
        }
    }
}
