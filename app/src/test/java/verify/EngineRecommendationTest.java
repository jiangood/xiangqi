package verify;

import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import com.happy.xiangqi.engine.Position;
import com.happy.xiangqi.engine.Uci;
import com.happy.xiangqi.vision.BoardGeometry;
import com.happy.xiangqi.vision.BoardReading;
import com.happy.xiangqi.vision.Recognition;

import org.junit.Assume;
import org.junit.BeforeClass;
import org.junit.Test;
import org.opencv.core.Mat;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.File;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/**
 * Runs the real desktop Pikafish (when one is present) and requires every recommendation it makes
 * to survive {@link Uci#toMove} — that is, to be a move the position actually allows, not merely
 * one with a piece on the from-square and no generals facing.
 *
 * <p>{@code Uci.toMove} used to gate on {@code Position.isLegal}, which only rejects a move that
 * leaves the generals facing, so a rook moving diagonally or a zero-length move would have been
 * accepted. That lived in {@code PikafishEngine}, which needs an Android {@code Context}, so no JVM
 * test ran it. This closes the loop with the real binary on positions that are legal by
 * construction: the start position, a few plies of ordinary play, and the two start-position
 * captures read the way the app reads them (red-at-bottom and red-at-top).
 *
 * <p>The FEN sidecars are deliberately not used here: their side-to-move field is the test
 * harness's placeholder ({@code w}), so a capture of a position where black is in check would be an
 * illegal FEN and Pikafish exits on it. Sidecar positions are covered by
 * {@code ReferenceSidecarTest} (placement) and {@code BlackAtTheBottomTest} (orientation/side).
 *
 * <p>Skips (does not fail) where no desktop engine is installed, which is every CI run — CI ships
 * the arm64 engine inside the APK, not a host executable. Locally, point {@code PIKAFISH_BIN} at a
 * binary and {@code PIKAFISH_NNUE} at its network, or leave a {@code Pikafish*} folder in the
 * repository root (the usual locally-kept package).
 */
public class EngineRecommendationTest {

    private static final long MOVETIME_MS = 300L;

    @Test
    public void theEnginesRecommendationIsAlwaysALegalMove() throws Exception {
        File[] engine = findEngine();
        Assume.assumeTrue(
                "no desktop Pikafish found; set PIKAFISH_BIN/PIKAFISH_NNUE to run this",
                engine != null);

        List<String> fens = legalPositions();
        assertTrue("no positions to search", !fens.isEmpty());

        try (Engine e = new Engine(engine[0], engine[1])) {
            for (String fen : fens) {
                Position pos = new Position();
                assertTrue("FEN must parse: " + fen, pos.setFen(fen));

                String best = e.bestMove(pos.fen() + " 1");
                assertNotNull(fen + ": engine returned no bestmove", best);
                if ("(none)".equals(best)) {
                    assertTrue(fen + ": (none) only when there is no legal move",
                            pos.legalMoves().length == 0);
                    continue;
                }
                Integer move = Uci.toMove(best, pos);
                assertNotNull(fen + ": engine recommended an unplayable move " + best, move);
                assertTrue(fen + ": " + best + " must be a legal move", pos.isLegal(move));
            }
        }
    }

    /** The start position, a short legal line, and the two real start-position captures. */
    private static List<String> legalPositions() {
        List<String> fens = new ArrayList<>();
        Position pos = new Position();
        pos.setFen(Position.START_FEN);
        fens.add(pos.fen());
        for (int i = 0; i < 6; i++) {
            // Any generated legal move keeps the position legal for the other side.
            pos.makeMove(pos.legalMoves()[0]);
            fens.add(pos.fen());
        }
        for (String name : new String[]{"开局.jpg", "start_red_at_top.png", "05.jpg"}) {
            File image = new File(Fixtures.valDir(), name);
            if (image.isFile()) {
                fens.add(productionFen(image));
            }
        }
        return fens;
    }

    /** Read an image the way the app does and return the FEN it would search. */
    private static String productionFen(File image) {
        Mat frame = Fixtures.decode(image);
        try {
            BoardReading reading =
                    Recognition.readForPlayer(Fixtures.recogniser(), frame, BoardGeometry.DEFAULT);
            return reading.toFen();
        } finally {
            frame.release();
        }
    }

    // --------------------------------------------------------------- locating

    /** {binary, network}, or null when no desktop engine can be found. */
    private static File[] findEngine() {
        String bin = System.getenv("PIKAFISH_BIN");
        String net = System.getenv("PIKAFISH_NNUE");
        if (bin != null && !bin.isEmpty()) {
            File b = new File(bin);
            File n = net != null && !net.isEmpty() ? new File(net)
                    : findNamed(b.getParentFile(), "pikafish.nnue");
            return b.isFile() && n != null && n.isFile() ? new File[]{b, n} : null;
        }
        File[] children = Fixtures.root().listFiles();
        if (children == null) {
            return null;
        }
        for (File dir : children) {
            if (!dir.isDirectory() || !dir.getName().startsWith("Pikafish")) {
                continue;
            }
            File nnue = findNamed(dir, "pikafish.nnue");
            File exe = findExecutable(dir, System.getProperty("os.name", "")
                    .toLowerCase().contains("win"));
            if (nnue != null && exe != null) {
                return new File[]{exe, nnue};
            }
        }
        return null;
    }

    private static File findNamed(File dir, String name) {
        File[] kids = dir.listFiles();
        if (kids == null) {
            return null;
        }
        for (File k : kids) {
            if (k.isFile() && k.getName().equalsIgnoreCase(name)) {
                return k;
            }
            if (k.isDirectory()) {
                File found = findNamed(k, name);
                if (found != null) {
                    return found;
                }
            }
        }
        return null;
    }

    private static File findExecutable(File dir, boolean windows) {
        File[] kids = dir.listFiles();
        if (kids == null) {
            return null;
        }
        for (File k : kids) {
            String n = k.getName().toLowerCase();
            if (k.isFile() && (windows
                    ? n.endsWith(".exe") && n.contains("pikafish")
                    : n.contains("linux") && !n.contains("."))) {
                return k;
            }
        }
        for (File k : kids) {
            if (k.isDirectory()) {
                File found = findExecutable(k, windows);
                if (found != null) {
                    return found;
                }
            }
        }
        return null;
    }

    /** A minimal UCI session: handshake once, then one {@code go} per position. */
    private static final class Engine implements AutoCloseable {
        private final Process process;
        private final BufferedWriter writer;
        private final BufferedReader reader;

        Engine(File binary, File nnue) throws IOException {
            process = new ProcessBuilder(binary.getAbsolutePath())
                    .directory(nnue.getParentFile())
                    .redirectErrorStream(true)
                    .start();
            writer = new BufferedWriter(new OutputStreamWriter(
                    process.getOutputStream(), StandardCharsets.US_ASCII));
            reader = new BufferedReader(new InputStreamReader(
                    process.getInputStream(), StandardCharsets.US_ASCII));
            command("uci");
            readUntil("uciok");
            command("setoption name Threads value 1");
            command("isready");
            readUntil("readyok");
        }

        String bestMove(String fen) throws IOException {
            command("position fen " + fen);
            command("go movetime " + MOVETIME_MS);
            String line = readUntil("bestmove");
            if (line == null) {
                return null;
            }
            String[] parts = line.trim().split("\\s+");
            return parts.length > 1 ? parts[1] : null;
        }

        private void command(String cmd) throws IOException {
            writer.write(cmd);
            writer.write('\n');
            writer.flush();
        }

        /** Read until a line starts with {@code prefix}; null when the stream ends first. */
        private String readUntil(String prefix) throws IOException {
            String line;
            while ((line = reader.readLine()) != null) {
                if (line.startsWith(prefix)) {
                    return line;
                }
            }
            return null;
        }

        @Override
        public void close() {
            try {
                command("quit");
            } catch (IOException ignored) {
            }
            process.destroy();
        }
    }

    @BeforeClass
    public static void loadNativeLibrary() {
        Fixtures.loadNativeLibrary();
    }
}
