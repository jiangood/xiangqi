package verify;

import com.happy.xiangqi.vision.BoardGeometry;
import com.happy.xiangqi.vision.BoardReading;
import com.happy.xiangqi.vision.BoardRecogniser;

import org.junit.BeforeClass;
import org.junit.Test;
import org.opencv.core.Core;
import org.opencv.core.CvType;
import org.opencv.core.Mat;
import org.opencv.core.MatOfByte;
import org.opencv.core.MatOfInt;
import org.opencv.core.Point;
import org.opencv.core.Scalar;
import org.opencv.core.Size;
import org.opencv.imgcodecs.Imgcodecs;
import org.opencv.imgproc.Imgproc;

import java.util.Random;

/**
 * How the recogniser behaves under the things a real capture actually goes through: exposure
 * changes, JPEG re-encoding, sensor noise, mild blur, a selection ring over a piece, a small
 * geometry error, a slight rotation, and the several screen sizes the game runs at.
 *
 * <p>Every case starts from the reference opening capture and must still read the exact start
 * position ({@link Fixtures#assertStartPosition}); the point is that the perturbations cost
 * nothing, not that some weaker reading appears. The exact-start-position assertions themselves
 * live with the other known positions, in {@code OpeningsAndEndgamesTest}.
 */
public class RecognitionRobustnessTest {

    private BoardRecogniser rec() {
        return Fixtures.recogniser();
    }

    private Mat loadFrame() {
        return Fixtures.decode(Fixtures.opening().file);
    }

    @Test
    public void survivesBrightnessChangesAndJpegReEncoding() {
        Mat original = loadFrame();
        try {
            for (double gain : new double[]{0.70, 0.85, 1.15, 1.30}) {
                Mat f = original.clone();
                Core.multiply(f, new Scalar(gain, gain, gain, 1.0), f);
                BoardReading r = rec().recognise(f, true, BoardGeometry.DEFAULT);
                f.release();
                Fixtures.assertStartPosition("brightness x" + gain, r);
                System.out.println(String.format(
                        "brightness x%s  -> %d pieces, confidence %.3f",
                        gain, r.getPieceCount(), r.confidence));
            }

            for (int q : new int[]{50, 75, 90}) {
                MatOfByte buf = new MatOfByte();
                Imgcodecs.imencode(".jpg", original, buf,
                        new MatOfInt(Imgcodecs.IMWRITE_JPEG_QUALITY, q));
                byte[] bytes = new byte[(int) buf.total()];
                buf.get(0, 0, bytes);
                buf.release();
                Mat f = Fixtures.decode(bytes);
                BoardReading r = rec().recognise(f, true, BoardGeometry.DEFAULT);
                f.release();
                Fixtures.assertStartPosition("jpeg q" + q, r);
                System.out.println(String.format(
                        "jpeg quality %d  -> %d pieces, confidence %.3f",
                        q, r.getPieceCount(), r.confidence));
            }
        } finally {
            original.release();
        }
    }

    @Test
    public void selectionRingOnAPieceDoesNotChangeTheReading() {
        Mat original = loadFrame();
        try {
            BoardGeometry g = BoardGeometry.fromFractions(
                    original.cols(), original.rows(), BoardGeometry.DEFAULT);
            Mat marked = original.clone();
            int cx = (int) g.centreX(4);
            int cy = (int) g.centreY(7);          // red cannon
            int radius = (int) (Math.min(g.stepX, g.stepY) * 0.46);
            int thickness = (int) Math.max(4.0, Math.min(g.stepX, g.stepY) * 0.06);
            Imgproc.circle(marked, new Point(cx, cy), radius,
                    new Scalar(255.0, 200.0, 0.0), thickness);
            BoardReading r = rec().recognise(marked, true, BoardGeometry.DEFAULT);
            marked.release();
            Fixtures.assertStartPosition("selection ring", r);
        } finally {
            original.release();
        }
    }

    /** Sensor noise must not turn bare intersections into phantom pieces. */
    @Test
    public void noiseDoesNotInventPiecesOnEmptySquares() {
        Mat original = loadFrame();
        try {
            Random rnd = new Random(20260927);
            Mat mono = new Mat(original.rows(), original.cols(), CvType.CV_8UC1);
            byte[] noise = new byte[original.rows() * original.cols()];
            for (int i = 0; i < noise.length; i++) {
                noise[i] = (byte) rnd.nextInt(256);
            }
            mono.put(0, 0, noise);
            Mat rgb = new Mat();
            Imgproc.cvtColor(mono, rgb, Imgproc.COLOR_GRAY2BGR);
            mono.release();

            Mat grainy = new Mat();
            Core.addWeighted(original, 1.0, rgb, 0.10, 0.0, grainy);
            rgb.release();

            BoardReading r = rec().recognise(grainy, true, BoardGeometry.DEFAULT);
            grainy.release();
            Fixtures.assertStartPosition("noisy", r);
            System.out.println(String.format(
                    "10%% uniform noise -> %d pieces, confidence %.3f",
                    r.getPieceCount(), r.confidence));
        } finally {
            original.release();
        }
    }

    /** Blur from a downscaled screenshot must not break classification either. */
    @Test
    public void mildBlurDoesNotChangeTheReading() {
        Mat original = loadFrame();
        try {
            Mat blurred = new Mat();
            Imgproc.GaussianBlur(original, blurred, new Size(0.0, 0.0), 1.1, 1.1,
                    Core.BORDER_DEFAULT);
            BoardReading r = rec().recognise(blurred, true, BoardGeometry.DEFAULT);
            blurred.release();
            Fixtures.assertStartPosition("blurred", r);
        } finally {
            original.release();
        }
    }

    @Test
    public void latticeRefitAbsorbsASmallGeometryError() {
        Mat frame = loadFrame();
        try {
            BoardGeometry d = BoardGeometry.DEFAULT;
            BoardGeometry nudged = new BoardGeometry(
                    d.originX + 4 / 1080.0, d.originY + 2 / 2362.0,
                    d.stepX * 1.002, d.stepY * 1.002);
            BoardReading r = rec().recognise(frame, true, nudged);
            Fixtures.assertStartPosition("refit", r);
            System.out.println(String.format(
                    "refit -> %d pieces, geometry originX=%.2f originY=%.2f",
                    r.getPieceCount(), r.geometry.originX, r.geometry.originY));
        } finally {
            frame.release();
        }
    }

    /**
     * The floating capture grabs the live screen at the device's resolution, which is not
     * always 1080 wide. The templates are fixed 96 px cuts from the 1080 reference, so the
     * crop window has to scale with the board; when it did not, a 1440-wide phone read zero
     * pieces and the overlay said "未找到红帅" even though a 1080-wide game screenshot worked.
     */
    @Test
    public void readsTheSamePositionAtTheScalesScreensUse() {
        Mat original = loadFrame();
        try {
            for (int[] size : new int[][]{
                    {720, 1574}, {1080, 2280}, {1080, 2340}, {1080, 2400},
                    {1220, 2712}, {1440, 3200}}) {
                Mat scaled = new Mat();
                Imgproc.resize(original, scaled, new Size(size[0], size[1]));
                BoardReading r;
                try {
                    r = rec().recognise(scaled, true, BoardGeometry.DEFAULT);
                } finally {
                    scaled.release();
                }
                Fixtures.assertStartPosition(size[0] + "x" + size[1], r);
                System.out.println(String.format(
                        "%dx%d -> %d pieces, confidence %.3f",
                        size[0], size[1], r.getPieceCount(), r.confidence));
            }
        } finally {
            original.release();
        }
    }

    /**
     * A capture that is rotated by a small angle, as a floating-window grab of a hand-held frame
     * can be. The refit used to model only origin and per-axis step (four numbers), so a degree
     * of rotation displaced the far ranks beyond the coarse search and the board came back short;
     * the full affine refit plus the wide bootstrap pass now absorb it. Untouched captures keep
     * the axis-aligned path, so this does not change the ordinary reading (see
     * {@code OpeningsAndEndgamesTest.startPositionReadsExactly}).
     */
    @Test
    public void aSlightlyRotatedCaptureStillReads() {
        Mat original = loadFrame();
        try {
            for (double deg : new double[]{0.5, 1.0, 1.5, 2.0}) {
                Mat rotated = new Mat();
                Mat m = Imgproc.getRotationMatrix2D(
                        new Point(original.cols() / 2.0, original.rows() / 2.0), deg, 1.0);
                Imgproc.warpAffine(original, rotated, m,
                        new Size(original.cols(), original.rows()),
                        Imgproc.INTER_LINEAR, Core.BORDER_REPLICATE);
                m.release();
                BoardReading r;
                try {
                    r = rec().recognise(rotated, true, BoardGeometry.DEFAULT);
                } finally {
                    rotated.release();
                }
                Fixtures.assertStartPosition("rotated " + deg + " deg", r);
                System.out.println(String.format(
                        "rotated %.1f deg -> %d pieces, confidence %.3f",
                        deg, r.getPieceCount(), r.confidence));
            }
        } finally {
            original.release();
        }
    }

    @BeforeClass
    public static void loadNativeLibrary() {
        Fixtures.loadNativeLibrary();
    }
}
