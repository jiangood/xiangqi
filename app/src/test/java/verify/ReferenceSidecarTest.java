package verify;

import static org.junit.Assert.assertTrue;

import com.happy.xiangqi.vision.BoardGeometry;
import com.happy.xiangqi.vision.BoardReading;
import com.happy.xiangqi.vision.BoardRenderer;
import com.happy.xiangqi.vision.CellReading;
import com.happy.xiangqi.vision.Recognition;

import org.junit.BeforeClass;
import org.junit.Test;
import org.opencv.core.Mat;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * Validates the real-device captures under {@code app/src/test/resources/val} against their FEN
 * sidecars.
 *
 * <p>Convention: every real-device screenshot whose position is known gets a text file with the
 * same base name ({@code 开局.jpg} -> {@code 开局.txt}, {@code picked_up_pawn.png} ->
 * {@code picked_up_pawn.txt}) holding
 *
 * <ol>
 *   <li>line 1: the FEN,</li>
 *   <li>line 2: blank,</li>
 *   <li>lines 3-12: the position as text, black's back rank (rank 0) first, one line per rank:
 *       a right-aligned rank number, then nine space-separated glyphs. A piece is its Chinese
 *       character and an empty point is the full-width {@code ．} (U+FF0E), so every point is two
 *       display columns and the columns line up under a monospace CJK font.</li>
 * </ol>
 *
 * <p>This test finds every sidecar, checks the file is shaped that way and internally consistent,
 * then feeds the same-named image through the shipping pipeline ({@code Recognition.readForPlayer},
 * which recognises the frame and then orients it for the player) and requires the reading to match
 * line 1 — so a capture taken with red at the top is covered through the exact step the app runs,
 * not through a second orientation rule kept only for tests. Adding a screenshot plus sidecar is
 * therefore enough to cover it. On a mismatch the reading is written to {@code <name>.actual.txt}
 * (git-ignored) so the two can be diffed.
 */
public class ReferenceSidecarTest {

    /** Empty point: full-width so it is the same two display columns as a Chinese glyph. */
    private static final String EMPTY = "．";

    @BeforeClass
    public static void loadNativeLibrary() {
        Fixtures.loadNativeLibrary();
    }

    @Test
    public void everySidecarValidatesItsRealDeviceCapture() {
        List<File> sidecars = sidecars();
        assertTrue("no FEN sidecars in " + Fixtures.valDir(),
                !sidecars.isEmpty());

        List<String> problems = new ArrayList<>();
        for (File sidecar : sidecars) {
            File image = imageFor(sidecar);
            if (image == null) {
                problems.add(sidecar.getName() + ": no same-named .png/.jpg image");
                continue;
            }

            List<String> lines = readLines(sidecar);
            if (lines.size() != 12) {
                problems.add(sidecar.getName() + ": expected 12 lines (FEN, blank, 10 ranks), got "
                        + lines.size());
                continue;
            }
            String fen = lines.get(0).trim();
            if (lines.get(1).trim().length() != 0) {
                problems.add(sidecar.getName() + ": line 2 must be blank");
                continue;
            }

            String board = fen.split("\\s+")[0];
            String boardError = textBoardError(board, lines.subList(2, lines.size()));
            if (boardError != null) {
                problems.add(sidecar.getName() + ": " + boardError);
                continue;
            }

            BoardReading reading = readProduction(image);
            String read = reading.toFen().split("\\s+")[0];
            if (!board.equals(read)) {
                File actual = writeActual(sidecar, reading);
                problems.add(String.format("%s: sidecar says %s but %s reads %s (wrote %s)",
                        sidecar.getName(), board, image.getName(), read, actual.getName()));
            }
        }

        assertTrue(String.join("\n", problems), problems.isEmpty());
    }

    /** Every {@code val/*.txt} that is a golden sidecar, sorted. */
    private static List<File> sidecars() {
        File[] files = Fixtures.valDir().listFiles(
                f -> f.isFile() && f.getName().endsWith(".txt")
                        // .actual.txt is what this test writes on a mismatch; never an input.
                        && !f.getName().endsWith(".actual.txt"));
        List<File> out = new ArrayList<>();
        if (files != null) {
            out.addAll(Arrays.asList(files));
            out.sort((a, b) -> a.getName().compareTo(b.getName()));
        }
        return out;
    }

    /** The image a sidecar describes: same base name, a supported screenshot extension. */
    private static File imageFor(File sidecar) {
        String base = baseName(sidecar);
        for (String ext : new String[]{".png", ".jpg", ".jpeg", ".PNG", ".JPG"}) {
            File candidate = new File(sidecar.getParentFile(), base + ext);
            if (candidate.isFile()) {
                return candidate;
            }
        }
        return null;
    }

    private static String baseName(File sidecar) {
        String name = sidecar.getName();
        return name.substring(0, name.length() - ".txt".length());
    }

    /** Read the image the way the app does: recognise, then orient for the player. */
    private static BoardReading readProduction(File image) {
        Mat frame = Fixtures.decode(image);
        try {
            return Recognition.readForPlayer(Fixtures.recogniser(), frame, BoardGeometry.DEFAULT);
        } finally {
            frame.release();
        }
    }

    /** Write the recognised position in the sidecar format, for diffing against the golden file. */
    private static File writeActual(File sidecar, BoardReading reading) {
        File actual = new File(sidecar.getParentFile(), baseName(sidecar) + ".actual.txt");
        try {
            Files.write(actual.toPath(), render(reading).getBytes(StandardCharsets.UTF_8));
        } catch (IOException e) {
            throw new RuntimeException(e);
        }
        return actual;
    }

    private static String render(BoardReading reading) {
        StringBuilder sb = new StringBuilder();
        sb.append(reading.toFen()).append("\n\n");
        // Rank 0 is black's back rank and file 0 the engine's a-file: the sidecar's coordinate
        // system, not the capture's. A flipped capture stores its cells the other way round, so
        // each engine point is looked up through the orientation mapping.
        for (int r = 0; r < 10; r++) {
            sb.append(String.format("%2d ", r));
            for (int f = 0; f < 9; f++) {
                if (f > 0) {
                    sb.append(' ');
                }
                CellReading cell = Fixtures.cellAt(reading, reading.screenFile(f), reading.screenRank(r));
                sb.append(cell != null && cell.code != null ? BoardRenderer.glyph(cell.code) : EMPTY);
            }
            sb.append('\n');
        }
        return sb.toString();
    }

    private static List<String> readLines(File file) {
        try {
            List<String> lines = new ArrayList<>(
                    Files.readAllLines(file.toPath(), StandardCharsets.UTF_8));
            while (!lines.isEmpty() && lines.get(lines.size() - 1).trim().isEmpty()) {
                lines.remove(lines.size() - 1);
            }
            return lines;
        } catch (IOException e) {
            throw new RuntimeException(e);
        }
    }

    /**
     * The text board (rows 3-12) must spell out exactly the position in {@code board}, using the
     * same glyph table the overlay draws with. Returns a complaint, or {@code null} when correct.
     */
    private static String textBoardError(String board, List<String> rows) {
        String[] ranks = board.split("/");
        if (ranks.length != 10) {
            return "FEN has " + ranks.length + " ranks, expected 10";
        }
        for (int r = 0; r < 10; r++) {
            String[] tokens = rows.get(r).trim().split("\\s+");
            if (tokens.length != 10) {
                return "rank " + r + " row has " + (tokens.length - 1)
                        + " glyphs, expected 9";
            }
            if (!tokens[0].equals(String.valueOf(r))) {
                return "row " + r + " is labelled " + tokens[0];
            }
            List<String> expected = expand(ranks[r]);
            if (expected.size() != 9) {
                return "rank " + r + " FEN describes " + expected.size() + " points, expected 9";
            }
            for (int f = 0; f < 9; f++) {
                if (!tokens[f + 1].equals(expected.get(f))) {
                    return "rank " + r + " file " + f + " is '" + tokens[f + 1]
                            + "', FEN says '" + expected.get(f) + "'";
                }
            }
        }
        return null;
    }

    /** A FEN rank as 9 glyphs, {@code ．} for an empty point. */
    private static List<String> expand(String rank) {
        List<String> out = new ArrayList<>();
        for (int i = 0; i < rank.length(); i++) {
            char c = rank.charAt(i);
            if (Character.isDigit(c)) {
                int n = c - '0';
                for (int k = 0; k < n; k++) {
                    out.add(EMPTY);
                }
            } else {
                out.add(glyphFor(c));
            }
        }
        return out;
    }

    /** FEN letter -> the same glyph {@code BoardRenderer} draws on the screenshot. */
    private static String glyphFor(char c) {
        char lower = Character.toLowerCase(c);
        String type;
        switch (lower) {
            case 'k': type = "jiang"; break;
            case 'a': type = "shi"; break;
            case 'b': type = "xiang"; break;
            case 'n': type = "ma"; break;
            case 'r': type = "ju"; break;
            case 'c': type = "pao"; break;
            case 'p': type = Character.isUpperCase(c) ? "bing" : "zu"; break;
            default: return "?";
        }
        return BoardRenderer.glyph((Character.isUpperCase(c) ? "r_" : "b_") + type);
    }
}
