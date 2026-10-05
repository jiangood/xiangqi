package verify;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import com.happy.xiangqi.vision.BoardGeometry;
import com.happy.xiangqi.vision.CellReading;

import org.junit.BeforeClass;
import org.junit.Test;

import java.io.File;

/**
 * Real device captures taken with the player holding a piece: the game draws the selected piece
 * scaled up and lifted above its square, so the board-scale pass alone missed it and the
 * position came back one piece short. Both captures show the same position — black 車 on 4/0,
 * black 将 on 3/1, red 兵 on 5/1, red 帥 on 5/9 — differing only in which piece is held.
 */
public class HeldPieceTest {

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
        Fixtures.Reference ref = Fixtures.readCapture(capture, Fixtures.recogniser(), false,
                BoardGeometry.DEFAULT);
        CellReading held = Fixtures.cellAt(ref.reading, file, rank);
        assertNotNull(name + ": held piece on file " + file + " rank " + rank, held);
        assertEquals(name + ": held piece", code, held.code);
        assertEquals(name + ": piece count", 4, ref.pieceCount());
        assertEquals(name + ": FEN", "4r4/3k1P3/9/9/9/9/9/9/9/5K3", ref.board());
        assertTrue(name + ": " + Fixtures.problems(ref.reading),
                Fixtures.problems(ref.reading).isEmpty());
    }

    @BeforeClass
    public static void loadNativeLibrary() {
        Fixtures.loadNativeLibrary();
    }
}
