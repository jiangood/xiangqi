package verify;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;
import static org.junit.Assume.assumeTrue;

import com.happy.xiangqi.vision.CellReading;

import org.junit.BeforeClass;
import org.junit.Test;

import java.util.ArrayList;
import java.util.List;

/**
 * The two ends of a game, and nothing in between: the start position and a bare-board endgame.
 */
public class OpeningsAndEndgamesTest {

    /**
     * The start position is the one position with exact ground truth, so it gets an exact
     * assertion rather than an invariant sweep.
     */
    @Test
    public void startPositionReadsExactly() {
        List<Fixtures.Reference> refs = Fixtures.references();
        int startCount = 0;
        for (Fixtures.Reference ref : refs) {
            if (ref.isStartPosition()) {
                startCount++;
            }
        }
        System.out.println("references: " + refs.size() + ", of which the start position: " + startCount);
        for (Fixtures.Reference ref : refs) {
            System.out.println("  " + Fixtures.summary(ref));
        }

        List<Fixtures.Reference> start = new ArrayList<>();
        for (Fixtures.Reference ref : refs) {
            if (ref.isStartPosition()) {
                start.add(ref);
            }
        }
        assertEquals("expected exactly one reference to read as the start position",
                1, start.size());

        Fixtures.Reference s = start.get(0);
        assertEquals(s.name() + ": piece count", 32, s.pieceCount());
        assertEquals(s.name() + ": FEN", Fixtures.START_BOARD, s.board());
        assertEquals(s.name() + ": every square visited", 90, s.reading.cells.size());
        assertEquals(s.name() + ": no low-confidence squares", 0, s.reading.ambiguous.size());

        List<String> weak = new ArrayList<>();
        for (CellReading cell : s.reading.cells) {
            if (cell.code != null && cell.margin < 0.12f) {
                weak.add(cell.file + "," + cell.rank);
            }
        }
        assertTrue(s.name() + ": ambiguous pieces " + weak, weak.isEmpty());
        assertTrue(s.name() + ": " + Fixtures.problems(s.reading),
                Fixtures.problems(s.reading).isEmpty());
    }

    /**
     * The endgame. Sparse, so the risk is an invented piece or a lone survivor read as the
     * wrong glyph rather than a dropped one.
     *
     * <p>{@code val/} currently holds no endgame JPEG, so this reports itself as skipped rather
     * than passing on nothing or failing on an absent corpus. Add a sparse capture (a {@code .jpg}
     * under {@code val/}) and it runs again.
     */
    @Test
    public void endgameReadsAsALegalPosition() {
        List<Fixtures.Reference> endgames = Fixtures.endgames();
        assumeTrue("no endgame reference in " + Fixtures.valDir(), !endgames.isEmpty());

        for (Fixtures.Reference e : endgames) {
            List<String> p = Fixtures.problems(e.reading);
            System.out.println(Fixtures.summary(e));
            if (!p.isEmpty()) {
                System.out.println("  PROBLEMS: " + p);
            }
            assertTrue(e.name() + ": " + p, p.isEmpty());

            assertTrue(e.name() + ": a confined piece is outside its own territory: " + e.board(),
                    Fixtures.homeRanksValid(e.board()));

            List<CellReading> occupied = new ArrayList<>();
            for (CellReading c : e.reading.cells) {
                if (c.code != null) {
                    occupied.add(c);
                }
            }
            occupied.sort((a, b) -> Float.compare(a.margin, b.margin));
            for (int i = 0; i < Math.min(3, occupied.size()); i++) {
                CellReading c = occupied.get(i);
                System.out.println(String.format(
                        "  closest call: %-8s file %d rank %d  score %.3f  margin %.3f",
                        c.code, c.file, c.rank, c.score, c.margin));
            }
        }
    }

    @BeforeClass
    public static void loadNativeLibrary() {
        Fixtures.loadNativeLibrary();
    }
}
