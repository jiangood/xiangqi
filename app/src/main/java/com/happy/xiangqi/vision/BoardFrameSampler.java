package com.happy.xiangqi.vision;

import org.opencv.core.Mat;
import org.opencv.core.Rect;
import org.opencv.core.Size;
import org.opencv.imgproc.Imgproc;

/**
 * Produces a tiny grayscale snapshot of the board area for the auto mode's change gate.
 *
 * <p>The board lattice plus a half-step margin is cropped and averaged down to 36x40 bytes
 * (four cells per lattice step). The countdown circle sits well below this crop, so its digits
 * ticking do not count as a change; one moved piece changes roughly 20 cells. Pure OpenCV, no
 * Android types, so JVM tests can drive it on real captures.
 */
public final class BoardFrameSampler {

    /** Grid width in cells: four per file (nine files plus half-step margins). */
    public static final int WIDTH = 36;
    /** Grid height in cells: four per rank (ten ranks plus half-step margins). */
    public static final int HEIGHT = 40;

    /** Margin sampled around the outer lattice lines, in lattice steps. */
    private static final double MARGIN_STEPS = 0.55;

    private BoardFrameSampler() {
    }

    /**
     * Downsample the board region of {@code frame} to a {@link #WIDTH}x{@link #HEIGHT} grayscale
     * grid. Returns null when the frame or geometry cannot define a board region. Accepts both
     * BGR (desktop/gallery decode) and RGBA (Android bitmapToMat) frames.
     */
    public static byte[] sample(Mat frame, BoardGeometry geometry) {
        if (frame == null || frame.empty() || geometry == null) {
            return null;
        }
        int w = frame.cols();
        int h = frame.rows();
        int channels = frame.channels();
        if (channels != 3 && channels != 4) {
            return null;
        }
        double unit = Math.min(geometry.stepX, geometry.stepY);
        if (unit < 8.0) {
            return null;
        }
        int x0 = clamp((int) Math.floor(geometry.originX - MARGIN_STEPS * geometry.stepX), 0, w);
        int y0 = clamp((int) Math.floor(geometry.originY - MARGIN_STEPS * geometry.stepY), 0, h);
        int x1 = clamp((int) Math.ceil(geometry.originX + (8.0 + MARGIN_STEPS) * geometry.stepX), 0, w);
        int y1 = clamp((int) Math.ceil(geometry.originY + (9.0 + MARGIN_STEPS) * geometry.stepY), 0, h);
        if (x1 - x0 < 2 || y1 - y0 < 2) {
            return null;
        }

        Rect roi = new Rect(x0, y0, x1 - x0, y1 - y0);
        Mat region = new Mat(frame, roi);
        Mat small = new Mat();
        Mat gray = new Mat();
        try {
            Imgproc.resize(region, small, new Size(WIDTH, HEIGHT), 0, 0, Imgproc.INTER_AREA);
            Imgproc.cvtColor(small, gray,
                    channels == 4 ? Imgproc.COLOR_RGBA2GRAY : Imgproc.COLOR_BGR2GRAY);
            byte[] snapshot = new byte[WIDTH * HEIGHT];
            gray.get(0, 0, snapshot);
            return snapshot;
        } finally {
            gray.release();
            small.release();
            region.release();
        }
    }

    private static int clamp(int v, int lo, int hi) {
        return Math.max(lo, Math.min(hi, v));
    }
}
