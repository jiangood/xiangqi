package verify;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import com.happy.xiangqi.vision.BoardGeometry;
import com.happy.xiangqi.vision.TurnIndicator;

import org.junit.BeforeClass;
import org.junit.Test;
import org.opencv.core.Mat;
import org.opencv.imgproc.Imgproc;

import java.io.File;

/**
 * The bottom countdown circle marks the bottom player's turn. Live captures taken on that turn
 * must pass; the opponent's turn has a plain avatar there, and replay / puzzle screens have no
 * countdown circle at all, so both must never trigger recognition.
 */
public class TurnIndicatorTest {

    /** Live-game captures with the bottom player's yellow countdown circle showing. */
    private static final String[] BOTTOM_TURN = {
            "01.png", "02.png", "03.png", "04.png", "05.jpg", "06.png",
            "low_confidence_cannon.jpg", "missing_general.jpg", "missing_general_2.jpg",
            "new_board.png", "开局.jpg"
    };

    /** Plain-avatar puzzle screens and replay screenshots with 上一步 / 下一步. */
    private static final String[] NOT_BOTTOM_TURN = {
            "level6.png", "picked_up_general.png", "picked_up_pawn.png",
            "miss1.png", "sandbox_endgame_110.png", "sandbox_mid_083.png",
            "sandbox_miss_046.png", "sandbox_miss_047.png", "start_red_at_top.png"
    };

    @BeforeClass
    public static void loadNativeLibrary() {
        Fixtures.loadNativeLibrary();
    }

    private boolean detect(File file, boolean androidRgba) {
        Mat frame = Fixtures.decode(file);
        Mat converted = null;
        try {
            if (androidRgba) {
                converted = new Mat();
                // What Utils.bitmapToMat gives the app from an ARGB_8888 bitmap.
                Imgproc.cvtColor(frame, converted, Imgproc.COLOR_BGR2RGBA);
            }
            Mat used = androidRgba ? converted : frame;
            BoardGeometry geometry = BoardGeometry.fromFractions(
                    used.cols(), used.rows(), BoardGeometry.DEFAULT);
            return TurnIndicator.isBottomPlayersTurn(used, geometry);
        } finally {
            frame.release();
            if (converted != null) {
                converted.release();
            }
        }
    }

    @Test
    public void theActiveBottomCountdownIsOurTurn() {
        for (String name : BOTTOM_TURN) {
            File file = new File(Fixtures.valDir(), name);
            assertTrue(name + " (BGR) should count as the bottom player's turn",
                    detect(file, false));
            assertTrue(name + " (Android RGBA) should count as the bottom player's turn",
                    detect(file, true));
        }
    }

    @Test
    public void plainAvatarsAndReplaysAreIgnored() {
        for (String name : NOT_BOTTOM_TURN) {
            File file = new File(Fixtures.valDir(), name);
            assertFalse(name + " (BGR) must not count as an active turn",
                    detect(file, false));
            assertFalse(name + " (Android RGBA) must not count as an active turn",
                    detect(file, true));
        }
    }
}
