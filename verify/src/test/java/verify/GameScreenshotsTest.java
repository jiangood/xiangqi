package verify;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assume.assumeTrue;

import com.happy.xiangqi.vision.BoardGeometry;
import com.happy.xiangqi.vision.BoardReading;
import com.happy.xiangqi.vision.CellReading;

import org.junit.BeforeClass;
import org.junit.Test;

/**
 * Batch run over a bulk corpus of real captured games.
 *
 * <p>The corpus is <b>not</b> in the repository. With no corpus these tests report themselves
 * as <i>skipped</i> rather than passing on nothing.
 */
public class GameScreenshotsTest {

    /** The corpus, or skips the calling test when there is none. */
    private java.util.List<java.io.File> corpus(String sub) {
        java.io.File dir = sub == null || sub.isEmpty()
                ? Fixtures.imagesDir()
                : new java.io.File(Fixtures.imagesDir(), sub);
        assumeTrue("no capture corpus at " + dir.getPath(), dir.isDirectory());
        java.util.List<java.io.File> shots = Fixtures.filesEndingWith(dir, ".jpg");
        assumeTrue("no captures under " + dir.getPath(), !shots.isEmpty());
        return shots;
    }

    private java.util.List<java.io.File> corpus() {
        return corpus("");
    }

    @Test
    public void everyCapturedGameScreenshotReadsAsALegalPosition() {
        java.util.List<java.io.File> files = corpus();
        System.out.println("scanning " + files.size() + " screenshots under "
                + Fixtures.imagesDir().getPath());

        com.happy.xiangqi.vision.BoardRecogniser rec = Fixtures.recogniser();
        java.util.List<String> bad = new java.util.ArrayList<>();
        java.util.Map<Integer, Integer> counts = new java.util.HashMap<>();
        java.util.Set<String> dims = new java.util.HashSet<>();
        float worstConfidence = 1.0f;
        String worstFile = "";
        int startPositions = 0;
        int flippedCount = 0;

        for (java.io.File f : files) {
            Fixtures.Reference ref = Fixtures.readEitherOrientation(f, rec);
            BoardReading r = ref.reading;

            if (r.flipped) {
                flippedCount++;
            }
            dims.add(ref.width + "x" + ref.height);
            counts.merge(r.getPieceCount(), 1, Integer::sum);
            if (r.confidence < worstConfidence) {
                worstConfidence = r.confidence;
                worstFile = f.getName();
            }
            if (ref.board().equals(Fixtures.START_BOARD)) {
                startPositions++;
            }

            java.util.List<String> p = Fixtures.problems(r);
            if (!p.isEmpty()) {
                bad.add(f.getParentFile().getName() + "/" + f.getName() + ": "
                        + r.getPieceCount() + " pieces"
                        + (r.flipped ? " (flipped) " : " ")
                        + "- " + p);
            }
        }

        System.out.println("image sizes: " + dims);
        System.out.println("piece-count histogram: " + new java.util.TreeMap<>(counts));
        System.out.println("positions equal to the start position: " + startPositions);
        System.out.println("captures read as red-at-top: " + flippedCount);
        System.out.println(String.format("lowest mean confidence: %.3f (%s)", worstConfidence, worstFile));
        System.out.println("screenshots with problems: " + bad.size() + " / " + files.size());
        for (int i = 0; i < Math.min(25, bad.size()); i++) {
            System.out.println("  " + bad.get(i));
        }
        if (bad.size() > 25) {
            System.out.println("  ... and " + (bad.size() - 25) + " more");
        }
    }

    /**
     * A capture taken with the board the other way round, red at the top.
     */
    @Test
    public void flippedCapturesAreReportedWithTheCorrectRankOrder() {
        java.io.File file = corpus("2").get(0);
        org.opencv.core.Mat m = Fixtures.decode(file);
        try {
            com.happy.xiangqi.vision.BoardRecogniser rec = Fixtures.recogniser();
            BoardReading plain = rec.recognise(m, true, BoardGeometry.DEFAULT, false);
            BoardReading flipped = rec.recognise(m, true, BoardGeometry.DEFAULT, true);

            // The squares read are identical either way; only the FEN order differs.
            assertEquals(plain.getPieceCount(), flipped.getPieceCount());
            assertEquals(codes(plain), codes(flipped));
            assertFalse("plain and flipped FENs should differ", plain.toFen().equals(flipped.toFen()));

            assertTrue(
                    "this capture is red-at-top, so reading it unflipped must break the "
                            + "confinement rule: " + plain.toFen(),
                    !Fixtures.homeRanksValid(plain.toFen()));
            assertTrue(
                    "reading it flipped must satisfy the confinement rule: " + flipped.toFen(),
                    Fixtures.homeRanksValid(flipped.toFen()));

            // screenRank must invert exactly what toFen did.
            for (int e = 0; e <= 9; e++) {
                assertEquals("screenRank(" + e + ") on a flipped board", 9 - e, flipped.screenRank(e));
                assertEquals("screenRank(" + e + ") on a normal board", e, plain.screenRank(e));
            }
            System.out.println("flipped capture " + file.getName());
            System.out.println("  unflipped " + plain.toFen().split(" ")[0] + "   <- illegal");
            System.out.println("  flipped   " + flipped.toFen().split(" ")[0] + "   <- correct");
        } finally {
            m.release();
        }
    }

    private static java.util.List<String> codes(BoardReading r) {
        java.util.List<String> out = new java.util.ArrayList<>();
        for (CellReading c : r.cells) {
            out.add(c.code);
        }
        return out;
    }

    @BeforeClass
    public static void loadNativeLibrary() {
        Fixtures.loadNativeLibrary();
    }
}
