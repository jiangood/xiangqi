package verify;

import static org.junit.Assert.assertEquals;

import com.happy.xiangqi.vision.BoardGeometry;
import com.happy.xiangqi.vision.BoardReading;

import org.junit.BeforeClass;
import org.junit.Test;
import org.opencv.core.Mat;
import org.opencv.imgproc.Imgproc;

import java.io.File;

/**
 * Android hands the recogniser a 4-channel Mat whose bytes are RGBA; the templates are decoded
 * with {@code Imgcodecs.imdecode}, which yields BGR. The desktop tests only ever pass BGR, so
 * they cannot see a channel-order bug.
 */
public class ChannelOrderTest {

    /** The same frame Android would pass: ARGB_8888 -&gt; 4-channel RGBA. */
    private Mat androidFrame(Mat bgr) {
        Mat rgba = new Mat();
        Imgproc.cvtColor(bgr, rgba, Imgproc.COLOR_BGR2RGBA);
        return rgba;
    }

    private int count(Mat m) {
        return Fixtures.recogniser()
                .recognise(m, true, BoardGeometry.DEFAULT)
                .getPieceCount();
    }

    @Test
    public void anRgbaFrameReadsLikeABgrOne() {
        for (File f : Fixtures.imageFiles(Fixtures.valDir())) {
            Fixtures.Reference ref = Fixtures.readCapture(f);
            Mat bgr = Fixtures.decode(ref.file);
            Mat rgba;
            try {
                rgba = androidFrame(bgr);
            } finally {
                bgr.release();
            }
            try {
                int android = count(rgba);
                System.out.println(ref.name() + ": desktop=" + ref.pieceCount()
                        + "  android-style-rgba=" + android);
                assertEquals(
                        ref.name() + ": the Android channel order must read the same as the desktop one",
                        ref.pieceCount(), android);
            } finally {
                rgba.release();
            }
        }
    }

    /**
     * The board is matched in grayscale, whose luminance conversion depends only slightly on
     * whether the 4-channel input is RGBA or BGRA (the red and blue weights swap), so a
     * mismatched order is no longer a correctness cliff. It must still read the same position;
     * this pins that the grayscale path is not order-sensitive the way the colour one was.
     */
    @Test
    public void aFrameInTheWrongChannelOrderStillReadsTheSame() {
        Fixtures.Reference ref = Fixtures.opening();
        Mat bgr = Fixtures.decode(ref.file);
        Mat right = new Mat();
        Mat wrong = new Mat();
        Imgproc.cvtColor(bgr, right, Imgproc.COLOR_BGR2RGBA);
        Imgproc.cvtColor(bgr, wrong, Imgproc.COLOR_BGR2BGRA);
        bgr.release();
        try {
            BoardReading good = Fixtures.recogniser().recognise(right, true, BoardGeometry.DEFAULT);
            BoardReading bad = Fixtures.recogniser().recognise(wrong, true, BoardGeometry.DEFAULT);
            System.out.println(String.format(
                    "%s: correct order %.3f (%d pieces), swapped %.3f (%d pieces)",
                    ref.name(), good.confidence, good.getPieceCount(),
                    bad.confidence, bad.getPieceCount()));
            assertEquals(
                    "a mismatched channel order must still read the same position",
                    good.toFen(), bad.toFen());
            assertEquals("piece count must be identical", good.getPieceCount(), bad.getPieceCount());
        } finally {
            right.release();
            wrong.release();
        }
    }

    @BeforeClass
    public static void loadNativeLibrary() {
        Fixtures.loadNativeLibrary();
    }
}
