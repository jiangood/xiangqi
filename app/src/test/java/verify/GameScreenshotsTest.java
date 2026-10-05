package verify;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assume.assumeTrue;

import com.happy.xiangqi.vision.BoardGeometry;
import com.happy.xiangqi.vision.BoardReading;
import com.happy.xiangqi.vision.BoardRecogniser;
import com.happy.xiangqi.vision.CellReading;

import org.junit.BeforeClass;
import org.junit.Test;
import org.opencv.core.Mat;

import java.io.File;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

/**
 * Batch run over a bulk corpus of real captured games.
 *
 * <p>A bulk capture has no ground truth, so this cannot check the board; what it checks is the
 * legality floor {@link Fixtures#problems}. Any capture that trips it is reported, and the run
 * fails unless the capture is named in {@link #KNOWN_LEGALITY_MISSES}. The app refuses to advise
 * on a reading that trips the floor, so a problem is a bug even when the underlying board might
 * have been right.
 *
 * <p>The corpus is <b>not</b> in the repository. With no corpus these tests report themselves
 * as <i>skipped</i> rather than passing on nothing — a silent pass would look like a green
 * regression net while checking no images at all. Drop captures under {@code images/}
 * (red-at-top ones under {@code images/2}) and the skips turn back into real sweeps.
 */
public class GameScreenshotsTest {

    /**
     * Captures whose misread is already known and accepted, keyed by {@code parent/name}. The
     * historical 195-capture corpus read clean apart from exactly one file that lost a black
     * general (a 0.5 % single-point miss the validator catches); that corpus is gone, so the
     * list is empty. If it is ever restored, name that file here — with its symptom — rather
     * than loosening the sweep for everything.
     */
    private static final Map<String, String> KNOWN_LEGALITY_MISSES = Collections.emptyMap();

    /** The corpus, or skips the calling test when there is none. */
    private List<File> corpus(String sub) {
        File dir = sub == null || sub.isEmpty()
                ? Fixtures.imagesDir()
                : new File(Fixtures.imagesDir(), sub);
        assumeTrue("no capture corpus at " + dir.getPath(), dir.isDirectory());
        List<File> shots = Fixtures.imageFiles(dir);
        assumeTrue("no captures under " + dir.getPath(), !shots.isEmpty());
        return shots;
    }

    private List<File> corpus() {
        return corpus("");
    }

    @Test
    public void theCorpusReadsAsLegalPositionsApartFromKnownMisses() {
        List<File> files = corpus();
        System.out.println("scanning " + files.size() + " screenshots under "
                + Fixtures.imagesDir().getPath());

        BoardRecogniser rec = Fixtures.recogniser();
        List<String> unexpected = new ArrayList<>();
        List<String> known = new ArrayList<>();
        Map<Integer, Integer> counts = new HashMap<>();
        Set<String> dims = new HashSet<>();
        float worstConfidence = 1.0f;
        String worstFile = "";
        int startPositions = 0;
        int flippedCount = 0;

        for (File f : files) {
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

            String key = f.getParentFile().getName() + "/" + f.getName();
            List<String> problems = Fixtures.problems(r);
            if (problems.isEmpty()) {
                continue;
            }
            String line = key + ": " + r.getPieceCount() + " pieces"
                    + (r.flipped ? " (flipped) " : " ") + "- " + problems;
            if (KNOWN_LEGALITY_MISSES.containsKey(key)) {
                known.add(line + "  [known: " + KNOWN_LEGALITY_MISSES.get(key) + "]");
            } else {
                unexpected.add(line);
            }
        }

        System.out.println("image sizes: " + dims);
        System.out.println("piece-count histogram: " + new TreeMap<>(counts));
        System.out.println("positions equal to the start position: " + startPositions);
        System.out.println("captures read as red-at-top: " + flippedCount);
        System.out.println(String.format("lowest mean confidence: %.3f (%s)", worstConfidence, worstFile));
        System.out.println("known misses: " + known.size());
        for (String line : known) {
            System.out.println("  " + line);
        }
        System.out.println("unexpected problems: " + unexpected.size() + " / " + files.size());
        for (int i = 0; i < Math.min(25, unexpected.size()); i++) {
            System.out.println("  " + unexpected.get(i));
        }
        if (unexpected.size() > 25) {
            System.out.println("  ... and " + (unexpected.size() - 25) + " more");
        }

        assertTrue("captures with unexpected legality problems:\n  "
                + String.join("\n  ", unexpected), unexpected.isEmpty());
    }

    /**
     * A capture taken with the board the other way round, red at the top.
     */
    @Test
    public void flippedCapturesAreReportedWithTheCorrectRankOrder() {
        File file = corpus("2").get(0);
        Mat m = Fixtures.decode(file);
        try {
            BoardRecogniser rec = Fixtures.recogniser();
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

            // screenRank and screenFile must invert exactly what toFen did. A flipped capture is
            // the board rotated 180 degrees, so both axes reverse.
            for (int e = 0; e <= 9; e++) {
                assertEquals("screenRank(" + e + ") on a flipped board", 9 - e, flipped.screenRank(e));
                assertEquals("screenRank(" + e + ") on a normal board", e, plain.screenRank(e));
            }
            for (int f = 0; f <= 8; f++) {
                assertEquals("screenFile(" + f + ") on a flipped board", 8 - f, flipped.screenFile(f));
                assertEquals("screenFile(" + f + ") on a normal board", f, plain.screenFile(f));
            }
            System.out.println("flipped capture " + file.getName());
            System.out.println("  unflipped " + plain.toFen().split(" ")[0] + "   <- illegal");
            System.out.println("  flipped   " + flipped.toFen().split(" ")[0] + "   <- correct");
        } finally {
            m.release();
        }
    }

    private static List<String> codes(BoardReading r) {
        List<String> out = new ArrayList<>();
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
