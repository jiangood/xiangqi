package verify;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import com.happy.xiangqi.vision.BoardGeometry;
import com.happy.xiangqi.vision.BoardReading;
import com.happy.xiangqi.vision.BoardValidator;
import com.happy.xiangqi.vision.Recognition;

import org.junit.BeforeClass;
import org.junit.Test;
import org.opencv.core.Mat;
import org.opencv.core.Size;
import org.opencv.imgproc.Imgproc;

import java.io.File;
import java.util.List;

/**
 * Red 炮 and black 砲 differ mainly in ink colour; in grayscale under a little resampling the
 * wrong side can win by a hair and the whole capture is rejected as 「1 个棋子置信度偏低」.
 * Re-checking only ambiguous cells against the colour templates must settle the side.
 */
public class ColorDisambiguationTest {

    private static final String EXPECTED =
            "r1ba1k2C/4a4/2n1cc3/p1p1p3p/5n3/2Pr5/P3P3P/5CNR1/4A4/1RBAK1B2";

    @BeforeClass
    public static void loadNativeLibrary() {
        Fixtures.loadNativeLibrary();
    }

    @Test
    public void anAmbiguousCannonSideIsResolvedInColour() {
        Mat original = Fixtures.decode(new File(Fixtures.valDir(), "low_confidence_cannon.jpg"));
        Mat scaled = new Mat();
        try {
            // At the reference 1080-wide scale the red cannon's grayscale margin drops to ~0.02
            // against the black 砲 template; the colour check must still pick the red piece.
            Imgproc.resize(original, scaled, new Size(1080, 2362));
            BoardReading reading = Recognition.readForPlayer(
                    Fixtures.recogniser(), scaled, BoardGeometry.DEFAULT);
            List<String> problems = BoardValidator.validate(reading);
            System.out.println("colour-disambiguated: " + reading.toFen()
                    + " problems=" + problems);
            assertTrue("unexpected problems: " + problems, problems.isEmpty());
            assertEquals(EXPECTED, reading.toFen().split("\\s+")[0]);
        } finally {
            original.release();
            scaled.release();
        }
    }
}
