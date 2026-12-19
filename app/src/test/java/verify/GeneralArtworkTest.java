package verify;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import com.happy.xiangqi.vision.BoardGeometry;
import com.happy.xiangqi.vision.BoardReading;
import com.happy.xiangqi.vision.CellReading;

import org.junit.BeforeClass;
import org.junit.Test;
import org.opencv.core.Mat;

import java.io.File;

/**
 * The newer JJ game build draws 将 in a slightly different hand than the opening capture the
 * original template was cut from. With only that old sample the match landed around 0.55-0.68
 * — under the acceptance bar on a sharp native frame, which showed up as 「未找到黑将」. The
 * second template keeps the new artwork well inside the confident range.
 */
public class GeneralArtworkTest {

    @BeforeClass
    public static void loadNativeLibrary() {
        Fixtures.loadNativeLibrary();
    }

    @Test
    public void theNewBlackGeneralArtworkIsReadConfidently() {
        Mat frame = Fixtures.decode(
                new File(Fixtures.valDir(), "missing_general_2.jpg"));
        try {
            BoardReading reading = Fixtures.recogniser()
                    .recognise(frame, true, BoardGeometry.DEFAULT, false);
            CellReading general = reading.pieceAt(5, 1);
            assertNotNull("black general cell must be occupied", general);
            assertEquals("b_jiang", general.code);
            System.out.println("black general score=" + general.score
                    + " margin=" + general.margin);
            assertTrue("black general score too low: " + general.score,
                    general.score >= 0.85f);
            assertTrue("black general margin too low: " + general.margin,
                    general.margin >= 0.12f);
        } finally {
            frame.release();
        }
    }
}
