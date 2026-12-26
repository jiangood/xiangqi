package verify;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import com.happy.xiangqi.capture.FrameChangeDetector;
import com.happy.xiangqi.vision.BoardFrameSampler;
import com.happy.xiangqi.vision.BoardGeometry;

import org.junit.BeforeClass;
import org.junit.Test;
import org.opencv.core.Mat;
import org.opencv.imgproc.Imgproc;

import java.io.File;

/**
 * The auto-mode pixel gate samples the board region down to a small grid and must see a real
 * move while treating a repeated frame as unchanged, in both decoder and Android channel order.
 */
public class BoardFrameSamplerTest {

    @BeforeClass
    public static void loadNativeLibrary() {
        Fixtures.loadNativeLibrary();
    }

    private static byte[] sample(Mat frame) {
        BoardGeometry geometry = BoardGeometry.fromFractions(
                frame.cols(), frame.rows(), BoardGeometry.DEFAULT);
        return BoardFrameSampler.sample(frame, geometry);
    }

    @Test
    public void sameFrameIsUnchangedAndDifferentBoardsChange() {
        Mat a = Fixtures.decode(Fixtures.readBytes(new File(Fixtures.valDir(), "开局.jpg")));
        Mat b = Fixtures.decode(Fixtures.readBytes(new File(Fixtures.valDir(), "02.png")));
        Mat rgbaA = new Mat();
        Mat rgbaB = new Mat();
        try {
            byte[] sa1 = sample(a);
            byte[] sa2 = sample(a);
            byte[] sb = sample(b);
            assertNotNull(sa1);
            assertEquals(BoardFrameSampler.WIDTH * BoardFrameSampler.HEIGHT, sa1.length);

            FrameChangeDetector detector = new FrameChangeDetector();
            assertTrue(detector.observe(sa1));
            assertFalse(detector.observe(sa2));
            assertTrue(detector.observe(sb));

            Imgproc.cvtColor(a, rgbaA, Imgproc.COLOR_BGR2RGBA);
            Imgproc.cvtColor(b, rgbaB, Imgproc.COLOR_BGR2RGBA);
            byte[] ra1 = sample(rgbaA);
            byte[] ra2 = sample(rgbaA);
            byte[] rb = sample(rgbaB);
            assertNotNull(ra1);
            FrameChangeDetector rgbaDetector = new FrameChangeDetector();
            assertTrue(rgbaDetector.observe(ra1));
            assertFalse(rgbaDetector.observe(ra2));
            assertTrue(rgbaDetector.observe(rb));
        } finally {
            rgbaB.release();
            rgbaA.release();
            b.release();
            a.release();
        }
    }

    @Test
    public void invalidInputReturnsNull() {
        BoardGeometry geometry = BoardGeometry.fromFractions(1080, 2362, BoardGeometry.DEFAULT);
        assertEquals(null, BoardFrameSampler.sample(null, geometry));
        assertEquals(null, BoardFrameSampler.sample(new Mat(), geometry));
        Mat frame = Fixtures.decode(Fixtures.readBytes(new File(Fixtures.valDir(), "开局.jpg")));
        try {
            assertEquals(null, BoardFrameSampler.sample(frame, null));
        } finally {
            frame.release();
        }
    }
}
