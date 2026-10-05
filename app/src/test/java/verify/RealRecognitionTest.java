package verify;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import com.happy.xiangqi.vision.BoardGeometry;
import com.happy.xiangqi.vision.BoardReading;
import com.happy.xiangqi.vision.BoardRecogniser;
import com.happy.xiangqi.vision.CellReading;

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

import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;

/**
 * Runs the recognition code that ships in the app, on a desktop JVM, against the real template
 * assets and the opening-position capture in the repository root.
 */
public class RealRecognitionTest {

    private BoardRecogniser rec() {
        return Fixtures.recogniser();
    }

    private Fixtures.Reference opening() {
        return Fixtures.opening();
    }

    private Mat loadFrame() {
        return Fixtures.decode(opening().file);
    }

    /** The board only: the FEN without side-to-move and clock fields. */
    private String board(BoardReading r) {
        return r.toFen().split(" ")[0];
    }

    private void assertIsStartPosition(BoardReading r, String label) {
        assertEquals(label + ": piece count", 32, r.getPieceCount());
        assertEquals(label + ": FEN", Fixtures.START_BOARD, board(r));
        assertEquals(label + ": every square visited", 90, r.cells.size());
        assertEquals(label + ": no low-confidence squares", 0, r.ambiguous.size());
        assertNotNull(label + ": red general", Fixtures.cellAt(r, 4, 9));
        assertTrue(label + ": red general",
                firstCode(r, "r_jiang") != null);
        assertNotNull(label + ": black general", Fixtures.cellAt(r, 4, 0));
        assertTrue(label + ": black general",
                firstCode(r, "b_jiang") != null);
        List<String> weak = new ArrayList<>();
        for (CellReading cell : r.cells) {
            if (cell.code != null && cell.margin < 0.12f) {
                weak.add(cell.file + "," + cell.rank);
            }
        }
        assertTrue(label + ": weak pieces " + weak, weak.isEmpty());
    }

    private static CellReading firstCode(BoardReading r, String code) {
        for (CellReading c : r.cells) {
            if (code.equals(c.code)) {
                return c;
            }
        }
        return null;
    }

    // -------------------------------------------------------------------- tests

    @Test
    public void referenceScreenshotReadsAsTheStartPosition() {
        assertEquals("template count from manifest", 32, rec().getTemplateCount());

        Mat frame = loadFrame();
        System.out.println("screenshot " + opening().name() + "  " + frame.cols() + "x" + frame.rows());
        try {
            BoardReading r = rec().recognise(frame, true, BoardGeometry.DEFAULT);
            System.out.println(String.format(
                    "geometry  originX=%.2f originY=%.2f stepX=%.2f stepY=%.2f",
                    r.geometry.originX, r.geometry.originY, r.geometry.stepX, r.geometry.stepY));
            System.out.println(String.format(
                    "read %d pieces, mean confidence %.3f", r.getPieceCount(), r.confidence));
            System.out.println("FEN " + r.toFen());
            assertIsStartPosition(r, "start position");
        } finally {
            frame.release();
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
            assertIsStartPosition(r, "refit");
            System.out.println(String.format(
                    "refit -> %d pieces, geometry originX=%.2f originY=%.2f",
                    r.getPieceCount(), r.geometry.originX, r.geometry.originY));
        } finally {
            frame.release();
        }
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
                assertIsStartPosition(r, "brightness x" + gain);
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
                assertIsStartPosition(r, "jpeg q" + q);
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
            assertIsStartPosition(r, "selection ring");
        } finally {
            original.release();
        }
    }

    /**
     * Real device captures taken with the player holding a piece: the game draws the selected
     * piece scaled up and lifted above its square. The board-scale pass alone missed it, so the
     * position came back one piece short. Both captures show the same position — black 車 on
     * 4/0, black 将 on 3/1, red 兵 on 5/1, red 帥 on 5/9 — differing only in which piece is held.
     */
    @Test
    public void heldPawnOnARealDeviceCaptureIsStillRead() {
        assertHeldCapture("picked_up_pawn.png", 5, 1, "r_bing");
    }

    /** The capture that reproduced "未找到红帅": the player is holding the red general. */
    @Test
    public void heldGeneralOnARealDeviceCaptureIsStillRead() {
        assertHeldCapture("picked_up_general.png", 5, 9, "r_jiang");
    }

    private void assertHeldCapture(String name, int file, int rank, String code) {
        File capture = new File(Fixtures.valDir(), name);
        assertTrue("missing device capture " + capture, capture.isFile());
        Fixtures.Reference ref = Fixtures.readCapture(capture, rec(), false, BoardGeometry.DEFAULT);
        CellReading held = Fixtures.cellAt(ref.reading, file, rank);
        assertNotNull(name + ": held piece on file " + file + " rank " + rank, held);
        assertEquals(name + ": held piece", code, held.code);
        assertEquals(name + ": piece count", 4, ref.pieceCount());
        assertEquals(name + ": FEN", "4r4/3k1P3/9/9/9/9/9/9/9/5K3", ref.board());
        assertTrue(name + ": " + Fixtures.problems(ref.reading),
                Fixtures.problems(ref.reading).isEmpty());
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
            assertIsStartPosition(r, "noisy");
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
            assertIsStartPosition(r, "blurred");
        } finally {
            original.release();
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
                assertIsStartPosition(r, size[0] + "x" + size[1]);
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
     * {@code referenceScreenshotReadsAsTheStartPosition}).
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
                assertIsStartPosition(r, "rotated " + deg + " deg");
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
