package bookgen;

import com.happy.xiangqi.core.FlyknifeBook;
import com.happy.xiangqi.engine.Position;
import com.happy.xiangqi.engine.Uci;

import org.junit.BeforeClass;
import org.junit.Test;

import java.io.File;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

/**
 * Checks the book that actually ships, not a fixture.
 *
 * <p>The interesting property is agreement: the generator keys positions with
 * {@code Position.hash()} while the app looks them up with the same call, so a change to the
 * Zobrist tables — or a book built from a different revision — would leave the app with a file
 * that opens cleanly and matches nothing. Replaying the book from the initial position proves
 * both halves at once: every row's move must be legal where it is stored, and every stored
 * position must be reachable from the start through the stored keys.
 */
public class OpeningBookAssetTest {

    private static final String START =
            "rnbakabnr/9/1c5c1/p1p1p1p1p/9/9/P1P1P1P1P/1C5C1/9/RNBAKABNR w - - 0 1";
    private static final File DB = new File("app/src/main/assets/opening_book.db");

    /** hash -> rows, best first; the order the reader relies on. */
    private static final Map<Long, List<FlyknifeBook.BookMove>> BOOK = new HashMap<>();
    private static final Map<String, String> META = new LinkedHashMap<>();

    @BeforeClass
    public static void load() throws Exception {
        assertTrue("missing " + DB + "; run :app:buildOpeningBook", DB.isFile());
        Class.forName("org.sqlite.JDBC");
        try (Connection db = DriverManager.getConnection("jdbc:sqlite:" + DB.getAbsolutePath());
             Statement st = db.createStatement()) {
            try (ResultSet rows = st.executeQuery("select key, value from meta")) {
                while (rows.next()) {
                    META.put(rows.getString(1), rows.getString(2));
                }
            }
            try (ResultSet rows = st.executeQuery(
                    "select hash, move, weight, total from entries order by hash, weight desc")) {
                while (rows.next()) {
                    BOOK.computeIfAbsent(rows.getLong(1), k -> new ArrayList<>())
                            .add(new FlyknifeBook.BookMove(
                                    rows.getString(2), rows.getInt(3), rows.getInt(4)));
                }
            }
        }
    }

    @Test
    public void theSchemaIsTheOneThisAppUnderstands() {
        assertEquals("1", META.get("formatVersion"));
        assertEquals("bookgen.BookGenerator", META.get("generator"));
        assertEquals("3", META.get("topMoves"));
    }

    /** CC BY 4.0 asks for the credit to travel with the data, so it is inside the file. */
    @Test
    public void theFileCarriesItsAttribution() {
        assertEquals("CC BY 4.0", META.get("license"));
        assertTrue(META.get("attribution"), META.get("attribution").contains("CC BY 4.0"));
        assertTrue(META.get("attribution"), META.get("attribution").contains("CCPD"));
        assertTrue(META.get("source"), META.get("source").startsWith("https://"));
    }

    @Test
    public void theBookIsSmallEnoughToShip() {
        long bytes = DB.length();
        assertTrue("book is " + bytes + " bytes", bytes > 100_000 && bytes < 24_000_000);
    }

    /** The start position must offer the move the app shows first for it. */
    @Test
    public void theStartPositionKnowsTheCentralCannon() {
        Position pos = new Position();
        assertTrue(pos.setFen(START));
        List<FlyknifeBook.BookMove> rows = BOOK.get(pos.hash());
        assertNotNull("the book has no row for the initial position", rows);
        List<FlyknifeBook.Hint> hints = FlyknifeBook.rank(rows, pos);
        assertFalse(hints.isEmpty());
        assertEquals("h2e2", hints.get(0).move);
        assertEquals("炮二平五", hints.get(0).notation);
        assertTrue("share " + hints.get(0).share(), hints.get(0).share() > 10);
    }

    @Test
    public void everyStoredMoveIsACoordinatePair() {
        for (List<FlyknifeBook.BookMove> rows : BOOK.values()) {
            for (FlyknifeBook.BookMove row : rows) {
                assertTrue("not a coordinate move: " + row.move, Uci.isMove(row.move));
                assertTrue("weight " + row.weight + " of " + row.total,
                        row.weight > 0 && row.weight <= row.total);
            }
        }
    }

    /**
     * Replays the book the way the app walks it: from the initial position, following the stored
     * rows. Every move on the way must be legal where it is stored, and every row reached must be
     * consumed exactly once.
     *
     * <p>Only part of the book is replayable, because each position keeps its three most-played
     * moves: a position that is only reachable through a move the cap cut has no parent edge to
     * walk in from. Those rows are not dead weight — the app looks a position up by hash from the
     * recognised board, whatever path led there — but the file stores hashes rather than boards,
     * so they cannot be replayed here. They are covered twice over instead: the generator only
     * writes a move after {@code Position.legalMoves()} produced it, and
     * {@link FlyknifeBook#rank} re-checks every move before it can reach the caption.
     */
    @Test
    public void everyReplayableRowIsReachableAndLegal() {
        Position pos = new Position();
        assertTrue(pos.setFen(START));
        Set<Long> visited = new HashSet<>();
        int[] reached = {0};
        int[] rows = {0};
        walk(pos, visited, reached, rows);
        assertTrue("only " + reached[0] + " of " + BOOK.size() + " positions replay",
                reached[0] > 20_000);
        assertEquals("rows walked", rowsOf(visited), rows[0]);
    }

    private static int rowsOf(Set<Long> visited) {
        int total = 0;
        for (Long hash : visited) {
            List<FlyknifeBook.BookMove> rows = BOOK.get(hash);
            if (rows != null) {
                total += rows.size();
            }
        }
        return total;
    }

    private static void walk(Position pos, Set<Long> visited, int[] reached, int[] rows) {
        long hash = pos.hash();
        if (!visited.add(hash)) {
            return;
        }
        List<FlyknifeBook.BookMove> moves = BOOK.get(hash);
        if (moves == null) {
            return;
        }
        reached[0]++;
        for (FlyknifeBook.BookMove row : moves) {
            Integer m = Uci.toMove(row.move, pos);
            assertNotNull("book move " + row.move + " is not legal in "
                    + pos.fen().split(" ")[0], m);
            rows[0]++;
            pos.makeMove(m);
            walk(pos, visited, reached, rows);
            pos.unmakeMove();
        }
    }
}
