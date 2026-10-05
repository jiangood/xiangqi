package verify;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import com.happy.xiangqi.vision.BoardGeometry;
import com.happy.xiangqi.vision.BoardReading;
import com.happy.xiangqi.vision.BoardRecogniser;
import com.happy.xiangqi.vision.CellReading;
import com.happy.xiangqi.vision.TemplateSource;

import org.opencv.core.Mat;
import org.opencv.core.MatOfByte;
import org.opencv.imgcodecs.Imgcodecs;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Shared plumbing for the tests that run the app's real recognition code on a desktop JVM.
 *
 * <p>Everything here used to be copy-pasted into each test class: the disk-backed
 * {@link TemplateSource}, the JPEG decoder, the orientation fallback, the legality invariants
 * and the ASCII grid renderer. They drifted — two copies of the confinement rule, two of the
 * piece-count limits — so the rules live here once and every test reads the same ones. The
 * shared assertions ({@link #assertStartPosition}, {@link #CONFIDENT_MARGIN}) live here too, so
 * a test that talks about "the start position" or "low confidence" cannot drift from the
 * constant the recogniser and overlay use.
 */
public final class Fixtures {

    private Fixtures() {
    }

    /** Repository root. The Gradle test task sets the working directory there. */
    public static File root() {
        return new File(System.getProperty("user.dir"));
    }

    /** The validation captures the recognition tests run against. */
    public static File valDir() {
        return new File(root(), "app/src/test/resources/val");
    }

    /** Optional bulk capture corpus. Not part of the repository. */
    public static File imagesDir() {
        return new File(root(), "images");
    }

    /** The only position here with exact ground truth: rnbakabnr/9/..., rank 0 black first. */
    public static final String START_BOARD = "rnbakabnr/9/1c5c1/p1p1p1p1p/9/9/P1P1P1P1P/1C5C1/9/RNBAKABNR";

    /**
     * The desktop OpenCV artifact ships its native library inside the jar; it has to be
     * unpacked and loaded before any Mat is touched. Call from a {@code @BeforeClass}.
     */
    public static void loadNativeLibrary() {
        nu.pattern.OpenCV.loadLocally();
    }

    /** Templates straight off disk, driven by the same manifest the app bundles. */
    public static class DiskTemplates implements TemplateSource {
        private final File dir = new File(root(), "app/src/main/assets/templates");
        private final String text = readText(new File(dir, "templates.json"));

        @Override
        public Map<String, List<String>> manifest() {
            Matcher bm = Pattern
                    .compile("\"codes\"\\s*:\\s*\\{(.*?)\n\\s*\\}", Pattern.DOTALL)
                    .matcher(text);
            if (!bm.find()) {
                throw new IllegalStateException("cannot find the \"codes\" object in " + dir.getName());
            }
            String block = bm.group(1);
            Map<String, List<String>> out = new LinkedHashMap<>();
            Matcher m = Pattern.compile("\"([a-z]_[a-z]+)\"\\s*:\\s*\\[([^]]*)]").matcher(block);
            while (m.find()) {
                List<String> names = new ArrayList<>();
                Matcher n = Pattern.compile("\"([^\"]+)\"").matcher(m.group(2));
                while (n.find()) {
                    names.add(n.group(1));
                }
                out.put(m.group(1), names);
            }
            return out;
        }

        @Override
        public byte[] read(String name) {
            return readBytes(new File(dir, name + ".png"));
        }
    }

    private static BoardRecogniser recogniserInstance;

    /**
     * One loaded recogniser per JVM.
     *
     * <p>Templates are decoded, mean-centred and normalised at load time, and
     * {@link BoardRecogniser} keeps a scratch window and pixel buffer for the duration of a
     * read, so building a fresh one per test class re-does that work for nothing. JUnit runs
     * test methods sequentially, so the mutable scratch state is never shared concurrently.
     */
    public static synchronized BoardRecogniser recogniser() {
        if (recogniserInstance == null) {
            BoardRecogniser recogniser = new BoardRecogniser(new DiskTemplates());
            recogniser.load();
            recogniserInstance = recogniser;
        }
        return recogniserInstance;
    }

    public static Mat decode(byte[] bytes) {
        MatOfByte buf = new MatOfByte(bytes);
        Mat img = Imgcodecs.imdecode(buf, Imgcodecs.IMREAD_COLOR);
        buf.release();
        if (img.empty()) {
            throw new IllegalStateException("image decode failed");
        }
        return img;
    }

    public static Mat decode(File file) {
        return decode(readBytes(file));
    }

    /** A capture read off disk: where it came from, how big it is, and what was found. */
    public static class Reference {
        public final File file;
        public final int width;
        public final int height;
        public final BoardReading reading;

        public Reference(File file, int width, int height, BoardReading reading) {
            this.file = file;
            this.width = width;
            this.height = height;
            this.reading = reading;
        }

        public String name() {
            return file.getName();
        }

        public String board() {
            return reading.toFen().split(" ")[0];
        }

        public int pieceCount() {
            return reading.getPieceCount();
        }

        public boolean isStartPosition() {
            return board().equals(START_BOARD);
        }

        /** Smallest winning-vs-runner-up gap among the pieces that were found. */
        public float narrowestMargin() {
            boolean found = false;
            float min = 1f;
            for (CellReading c : reading.cells) {
                if (c.code != null && (!found || c.margin < min)) {
                    min = c.margin;
                    found = true;
                }
            }
            return found ? min : 1f;
        }

        @Override
        public String toString() {
            return name() + "  " + pieceCount() + " pieces  " + width + "x" + height;
        }
    }

    /**
     * Decode, recognise, release.
     *
     * <p>{@code flipped} says the capture shows red's back rank at the top of the screen.
     */
    public static Reference readCapture(File file, BoardRecogniser rec, boolean flipped,
                                        BoardGeometry geometry) {
        Mat frame = decode(file);
        // Read the size before releasing: a released Mat reports 0x0.
        int w = frame.cols();
        int h = frame.rows();
        BoardReading raw;
        try {
            raw = rec.recognise(frame, true, geometry, flipped);
        } finally {
            frame.release();
        }
        return new Reference(file, w, h, flipped ? raw.withFlipped(true) : raw);
    }

    public static Reference readCapture(File file) {
        return readCapture(file, recogniser(), false, BoardGeometry.DEFAULT);
    }

    public static Reference readCapture(File file, BoardRecogniser rec) {
        return readCapture(file, rec, false, BoardGeometry.DEFAULT);
    }

    public static Reference readCapture(File file, BoardRecogniser rec, boolean flipped) {
        return readCapture(file, rec, flipped, BoardGeometry.DEFAULT);
    }

    /**
     * Read a capture, and if the generals are on the wrong side, read it the other way up.
     *
     * <p>Orientation is decided by the two generals alone ({@link #orientationByGenerals}), not
     * by the advisors and elephants: one advisor misread as a rook would otherwise flip the whole
     * board. See {@code BoardValidator.oriented}.
     */
    public static Reference readEitherOrientation(File file, BoardRecogniser rec) {
        Reference reference = readCapture(file, rec, false, BoardGeometry.DEFAULT);
        if (orientationByGenerals(reference.reading.toFen())) {
            return reference;
        }
        BoardReading flipped = reference.reading.withFlipped(true);
        if (!orientationByGenerals(flipped.toFen())) {
            return reference;   // generals cannot decide it; leave the reading as read
        }
        return new Reference(reference.file, reference.width, reference.height, flipped);
    }

    /**
     * Whether the generals are on the side the rank order claims: red's general in ranks 7-9,
     * black's in ranks 0-2. True when there is no positive evidence of an inverted board.
     */
    public static boolean orientationByGenerals(String fenOrBoard) {
        String[] ranks = fenOrBoard.split(" ")[0].split("/");
        if (ranks.length != 10) {
            return false;
        }
        for (int i = 0; i < ranks.length; i++) {
            for (int j = 0; j < ranks[i].length(); j++) {
                char c = ranks[i].charAt(j);
                if (c == 'K' && i < 7) {
                    return false;
                }
                if (c == 'k' && i > 2) {
                    return false;
                }
            }
        }
        return true;
    }

    public static Reference readEitherOrientation(File file) {
        return readEitherOrientation(file, recogniser());
    }

    private static List<Reference> referencesInstance;

    /**
     * The bulk-scan captures under {@link #valDir()}: every {@code .jpg}/{@code .png} that has
     * <b>no</b> same-named {@code .txt} sidecar.
     *
     * <p>A capture with a sidecar is exact ground truth and is validated square by square by
     * {@code ReferenceSidecarTest}; scanning it again here as a mere legality check would add
     * nothing and would make one known misread (a sandbox frame whose rook reads as an advisor)
     * fail the generic sweep as well. The split keeps each capture covered exactly once, by the
     * strongest check that applies to it.
     */
    public static synchronized List<Reference> references() {
        if (referencesInstance == null) {
            List<File> sorted = new ArrayList<>();
            File[] files = valDir().listFiles(File::isFile);
            if (files != null) {
                for (File f : files) {
                    String name = f.getName();
                    if (!name.endsWith(".jpg") && !name.endsWith(".png")) {
                        continue;
                    }
                    if (hasSidecar(f)) {
                        continue;
                    }
                    sorted.add(f);
                }
                sorted.sort(Comparator.comparing(File::getName));
            }
            List<Reference> list = new ArrayList<>();
            for (File f : sorted) {
                list.add(readEitherOrientation(f));
            }
            referencesInstance = list;
        }
        return referencesInstance;
    }

    /** True when a same-named {@code .txt} sidecar sits beside {@code image}. */
    private static boolean hasSidecar(File image) {
        String name = image.getName();
        int dot = name.lastIndexOf('.');
        if (dot < 0) {
            return false;
        }
        File sidecar = new File(image.getParentFile(), name.substring(0, dot) + ".txt");
        return sidecar.isFile();
    }

    /** The repository's reference opening capture; validated by {@code OpeningsAndEndgamesTest}. */
    public static Reference opening() {
        File opening = new File(valDir(), "开局.jpg");
        if (opening.isFile()) {
            return readEitherOrientation(opening);
        }
        List<Reference> refs = references();
        for (Reference r : refs) {
            if (r.isStartPosition()) {
                return r;
            }
        }
        return refs.get(0);
    }

    /** The captures that are not the start position — sparse, late-game positions. */
    public static List<Reference> endgames() {
        List<Reference> out = new ArrayList<>();
        for (Reference r : references()) {
            if (!r.isStartPosition()) {
                out.add(r);
            }
        }
        return out;
    }

    /** Legal maximum for each piece type, per side. */
    public static final Map<String, Integer> maxPerType;

    static {
        Map<String, Integer> m = new HashMap<>();
        m.put("ju", 2);
        m.put("ma", 2);
        m.put("xiang", 2);
        m.put("shi", 2);
        m.put("jiang", 1);
        m.put("pao", 2);
        m.put("bing", 5);
        m.put("zu", 5);
        maxPerType = Collections.unmodifiableMap(m);
    }

    /**
     * The margin below which a classification is reported as ambiguous. Mirrors
     * {@code BoardRecogniser.marginThreshold} (and {@code BoardRenderer.CONFIDENT}, which draws
     * the red ring); one number, named once, so a test that talks about "low confidence" cannot
     * drift from the code that decides it.
     */
    public static final float CONFIDENT_MARGIN = 0.12f;

    /**
     * The invariants any position reachable in a real game must satisfy. An empty list means
     * the reading passed; it is a report, not a throw.
     */
    public static List<String> problems(BoardReading r) {
        List<String> out = new ArrayList<>();
        List<String> codes = new ArrayList<>();
        for (CellReading c : r.cells) {
            if (c.code != null) {
                codes.add(c.code);
            }
        }
        if (r.getPieceCount() > 32) {
            out.add("more than 32 pieces (" + r.getPieceCount() + ")");
        }
        if (r.getPieceCount() < 2) {
            out.add("almost nothing found (" + r.getPieceCount() + ")");
        }
        int red = count(codes, "r_jiang");
        int black = count(codes, "b_jiang");
        if (red == 0) {
            out.add("no red general");
        }
        if (black == 0) {
            out.add("no black general");
        }
        if (red > 1) {
            out.add(red + " red generals");
        }
        if (black > 1) {
            out.add(black + " black generals");
        }
        for (Map.Entry<String, Integer> e : maxPerType.entrySet()) {
            for (String side : new String[]{"r", "b"}) {
                int n = count(codes, side + "_" + e.getKey());
                if (n > e.getValue()) {
                    out.add(n + " " + side + "_" + e.getKey() + " (max " + e.getValue() + ")");
                }
            }
        }
        // Two generals may not face each other along a file: every square strictly between
        // them must be occupied.
        CellReading rc = firstCode(r, "r_jiang");
        CellReading bc = firstCode(r, "b_jiang");
        if (rc != null && bc != null && rc.file == bc.file) {
            boolean clear = true;
            for (int rr = Math.min(rc.rank, bc.rank) + 1; rr < Math.max(rc.rank, bc.rank); rr++) {
                CellReading cell = cellAt(r, rc.file, rr);
                if (cell != null && cell.code != null) {
                    clear = false;
                }
            }
            if (clear) {
                out.add("generals face each other on file " + (rc.file + 1));
            }
        }
        return out;
    }

    /** The occupied cells of a reading, in the order the recogniser produced them. */
    public static List<CellReading> occupied(BoardReading r) {
        List<CellReading> out = new ArrayList<>();
        for (CellReading c : r.cells) {
            if (c.code != null) {
                out.add(c);
            }
        }
        return out;
    }

    /**
     * Assert a reading is the standard start position: 32 pieces, the published FEN, all 90
     * intersections visited, no ambiguous square, both generals present, and every piece its
     * confident classification of its own type. The one position with exact ground truth, so
     * the tests that want it share these checks instead of restating them.
     */
    public static void assertStartPosition(String label, BoardReading r) {
        assertEquals(label + ": piece count", 32, r.getPieceCount());
        assertEquals(label + ": FEN", START_BOARD, r.toFen().split(" ")[0]);
        assertEquals(label + ": every square visited", 90, r.cells.size());
        assertEquals(label + ": no low-confidence squares", 0, r.ambiguous.size());
        assertNotNull(label + ": red general", firstCode(r, "r_jiang"));
        assertNotNull(label + ": black general", firstCode(r, "b_jiang"));
        List<String> weak = new ArrayList<>();
        for (CellReading cell : occupied(r)) {
            if (cell.margin < CONFIDENT_MARGIN) {
                weak.add(cell.code + " at " + cell.file + "," + cell.rank);
            }
        }
        assertTrue(label + ": weak pieces " + weak, weak.isEmpty());
    }

    /**
     * The one real rule that catches a board read the wrong way up: a general and its advisors
     * never leave their palace, an elephant never crosses the river.
     */
    public static boolean homeRanksValid(String fenOrBoard) {
        String board = fenOrBoard.split(" ")[0];
        String[] ranks = board.split("/");
        if (ranks.length != 10) {
            return false;
        }
        for (int i = 0; i < ranks.length; i++) {
            String rank = ranks[i];
            int width = 0;
            for (int j = 0; j < rank.length(); j++) {
                char c = rank.charAt(j);
                width += Character.isDigit(c) ? c - '0' : 1;
            }
            if (width != 9) {
                return false;
            }
            for (int j = 0; j < rank.length(); j++) {
                char c = rank.charAt(j);
                if (!Character.isLetter(c)) {
                    continue;
                }
                switch (c) {
                    case 'K':
                    case 'A':
                        if (i < 7) {
                            return false;      // red palace is ranks 7-9
                        }
                        break;
                    case 'k':
                    case 'a':
                        if (i > 2) {
                            return false;      // black palace is ranks 0-2
                        }
                        break;
                    case 'B':
                        if (i < 5) {
                            return false;      // red elephants stay south of the river
                        }
                        break;
                    case 'b':
                        if (i > 4) {
                            return false;
                        }
                        break;
                    default:
                        break;
                }
            }
        }
        return true;
    }

    /**
     * Render a reading as an ASCII grid, rank 0 first. A piece whose classification was close
     * to the margin threshold is marked with {@code !}.
     */
    public static String grid(BoardReading r) {
        StringBuilder sb = new StringBuilder();
        for (int rank = 0; rank < 10; rank++) {
            StringBuilder row = new StringBuilder();
            for (int f = 0; f < 9; f++) {
                if (f > 0) {
                    row.append(' ');
                }
                CellReading c = cellAt(r, f, rank);
                if (c == null) {
                    row.append('?');
                    continue;
                }
                String g = c.code != null ? c.code : ".";
                if (c.code != null) {
                    if (c.code.startsWith("r_")) {
                        g = c.code.substring(2);
                    } else if (c.code.startsWith("b_")) {
                        g = c.code.substring(2);
                    }
                }
                if (c.code != null && c.margin < CONFIDENT_MARGIN) {
                    row.append(g).append('!');
                } else {
                    row.append(g);
                }
            }
            sb.append("      rank ").append(rank).append("  ").append(row).append('\n');
        }
        return sb.toString();
    }

    /** One line per capture: enough to scan a batch, enough to spot an outlier. */
    public static String summary(Reference ref) {
        return String.format("%s  %d pieces%s  mean confidence %.3f  narrowest margin %.3f  ambiguous %d",
                ref.name(),
                ref.pieceCount(),
                ref.reading.flipped ? "  red-at-top" : "",
                ref.reading.confidence,
                ref.narrowestMargin(),
                ref.reading.ambiguous.size());
    }

    // ------------------------------------------------------------------ helpers
    public static CellReading cellAt(BoardReading r, int file, int rank) {
        for (CellReading c : r.cells) {
            if (c.file == file && c.rank == rank) {
                return c;
            }
        }
        return null;
    }

    /** The first cell carrying {@code code}, or null. */
    public static CellReading firstCode(BoardReading r, String code) {
        for (CellReading c : r.cells) {
            if (code.equals(c.code)) {
                return c;
            }
        }
        return null;
    }

    private static int count(List<String> codes, String code) {
        int n = 0;
        for (String c : codes) {
            if (c.equals(code)) {
                n++;
            }
        }
        return n;
    }

    /** Recursively find the first file with the given name under {@code dir}. */
    public static File findByName(File dir, String name) {
        File[] children = dir.listFiles();
        if (children == null) {
            return null;
        }
        for (File child : children) {
            if (child.isFile() && child.getName().equals(name)) {
                return child;
            }
        }
        for (File child : children) {
            if (child.isDirectory()) {
                File found = findByName(child, name);
                if (found != null) {
                    return found;
                }
            }
        }
        return null;
    }

    /** All files under {@code dir} whose name ends with {@code suffix}, sorted by path. */
    public static List<File> filesEndingWith(File dir, String suffix) {
        List<File> out = new ArrayList<>();
        collectFiles(dir, suffix, out);
        out.sort(Comparator.comparing(File::getPath));
        return out;
    }

    /** All image files ({@code .jpg} or {@code .png}) under {@code dir}, sorted by path. */
    public static List<File> imageFiles(File dir) {
        List<File> out = new ArrayList<>();
        collectFiles(dir, ".jpg", out);
        List<File> pngs = new ArrayList<>();
        collectFiles(dir, ".png", pngs);
        out.addAll(pngs);
        out.sort(Comparator.comparing(File::getPath));
        return out;
    }

    private static void collectFiles(File dir, String suffix, List<File> out) {
        File[] children = dir.listFiles();
        if (children == null) {
            return;
        }
        for (File child : children) {
            if (child.isFile() && child.getName().endsWith(suffix)) {
                out.add(child);
            } else if (child.isDirectory()) {
                collectFiles(child, suffix, out);
            }
        }
    }

    public static String readText(File file) {
        try {
            return new String(Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new RuntimeException(e);
        }
    }

    public static byte[] readBytes(File file) {
        try {
            return Files.readAllBytes(file.toPath());
        } catch (IOException e) {
            throw new RuntimeException(e);
        }
    }

    /** Number of distinct strings in a list, used by tests that summarise batches. */
    public static Set<String> distinct(List<String> values) {
        return new HashSet<>(values);
    }
}
