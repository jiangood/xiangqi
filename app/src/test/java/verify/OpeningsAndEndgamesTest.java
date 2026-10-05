package verify;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;
import static org.junit.Assume.assumeTrue;

import com.happy.xiangqi.vision.CellReading;

import org.junit.BeforeClass;
import org.junit.Test;

import java.util.List;

/**
 * The two known ends of a game, and the sparse boards in between: the exact start position and
 * whatever else {@code val/} holds as a bulk reference.
 *
 * <p>The start position is the one position with exact ground truth, so it gets an exact
 * assertion ({@link Fixtures#assertStartPosition}) rather than an invariant sweep. It is read
 * from the reference opening capture directly, since a capture with a sidecar is covered square
 * by square by {@code ReferenceSidecarTest} and is therefore not part of the bulk
 * {@code references()} scan.
 */
public class OpeningsAndEndgamesTest {

    @Test
    public void startPositionReadsExactly() {
        assertEquals("template count from manifest", 32, Fixtures.recogniser().getTemplateCount());

        List<Fixtures.Reference> refs = Fixtures.references();
        System.out.println("bulk references without sidecars: " + refs.size());
        for (Fixtures.Reference ref : refs) {
            System.out.println("  " + Fixtures.summary(ref));
        }

        Fixtures.Reference start = Fixtures.opening();
        System.out.println("  " + Fixtures.summary(start));
        Fixtures.assertStartPosition(start.name(), start.reading);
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
            List<String> problems = Fixtures.problems(e.reading);
            System.out.println(Fixtures.summary(e));
            if (!problems.isEmpty()) {
                System.out.println("  PROBLEMS: " + problems);
            }
            assertTrue(e.name() + ": " + problems, problems.isEmpty());

            assertTrue(e.name() + ": a confined piece is outside its own territory: " + e.board(),
                    Fixtures.homeRanksValid(e.board()));

            List<CellReading> occupied = Fixtures.occupied(e.reading);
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
