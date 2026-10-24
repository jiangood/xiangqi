package com.happy.xiangqi.core;

import org.junit.Test;

import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertTrue;

/**
 * The book is optional data, so the failure modes that matter are the quiet ones: a record that
 * silently disappears, a book that is read with the wrong schema, and — the one that would reach
 * the player — a hint that names a move the position does not allow.
 */
public class FlyknifeBookTest {

    /** Start position, red to move. */
    private static final String START =
            "rnbakabnr/9/1c5c1/p1p1p1p1p/9/9/P1P1P1P1P/1C5C1/9/RNBAKABNR w - - 0 1";

    private static String book(String entries) {
        return "{\"formatVersion\":1,\"entries\":[" + entries + "]}";
    }

    private static String entry(String fen, String move) {
        return "{\"fen\":\"" + fen + "\",\"move\":\"" + move + "\","
                + "\"source\":\"https://example.org/record\",\"license\":\"CC BY 4.0\"}";
    }

    @Test
    public void positionKeyIgnoresMoveCounters() {
        assertEquals(
                "rnbakabnr/9/1c5c1/p1p1p1p1p/9/9/P1P1P1P1P/1C5C1/9/RNBAKABNR w",
                FlyknifeBook.positionKey(START));
        assertEquals(
                FlyknifeBook.positionKey("9/9/9/9/9/9/9/9/9/9 b - - 0 1"),
                FlyknifeBook.positionKey("9/9/9/9/9/9/9/9/9/9 b - - 37 82"));
    }

    @Test
    public void sideToMoveIsPartOfPositionKey() {
        assertNotEquals(
                FlyknifeBook.positionKey(START),
                FlyknifeBook.positionKey(START.replace(" w ", " b ")));
    }

    @Test
    public void malformedFenDoesNotCreateAKey() {
        assertEquals("", FlyknifeBook.positionKey(null));
        assertEquals("", FlyknifeBook.positionKey("   "));
        assertEquals("", FlyknifeBook.positionKey("board"));
    }

    @Test
    public void aCompleteRecordSurvivesParsing() {
        List<FlyknifeBook.Hint> hints = FlyknifeBook.parse(book(
                "{\"fen\":\"" + START + "\",\"move\":\"b2e2\",\"notation\":\"炮二平五\","
                        + "\"name\":\"中炮\",\"source\":\"https://example.org/record\","
                        + "\"license\":\"CC BY 4.0\"}"));
        assertEquals(1, hints.size());
        assertEquals("b2e2", hints.get(0).move);
        assertEquals("飞刀库：炮二平五（中炮）", hints.get(0).displayText());
        assertEquals("https://example.org/record", hints.get(0).source);
    }

    @Test
    public void aRecordWithoutProvenanceIsDropped() {
        assertEquals(0, FlyknifeBook.parse(book(
                "{\"fen\":\"" + START + "\",\"move\":\"b2e2\",\"license\":\"CC BY 4.0\"}")).size());
        assertEquals(0, FlyknifeBook.parse(book(
                "{\"fen\":\"" + START + "\",\"move\":\"b2e2\",\"source\":\"https://example.org\"}"))
                .size());
    }

    @Test
    public void aMalformedRecordIsDroppedOthersKept() {
        List<FlyknifeBook.Hint> hints = FlyknifeBook.parse(book(
                "{\"fen\":\"\",\"move\":\"b2e2\",\"source\":\"s\",\"license\":\"l\"},"
                        + "{\"fen\":\"" + START + "\",\"move\":\"炮二平五\",\"source\":\"s\",\"license\":\"l\"},"
                        + "{\"fen\":\"" + START + "\",\"move\":\"a10a1\",\"source\":\"s\",\"license\":\"l\"},"
                        + "\"not an object\","
                        + entry(START, "b2e2")));
        assertEquals(1, hints.size());
        assertEquals("b2e2", hints.get(0).move);
    }

    @Test
    public void anUnknownFormatVersionDiscardsTheWholeBook() {
        String newer = "{\"formatVersion\":2,\"entries\":[" + entry(START, "b2e2") + "]}";
        assertEquals(0, FlyknifeBook.parse(newer).size());
        assertEquals(0, FlyknifeBook.parse("{\"entries\":[" + entry(START, "b2e2") + "]}").size());
    }

    @Test
    public void aBrokenBookIsEmptyNotAnException() {
        assertEquals(0, FlyknifeBook.parse(null).size());
        assertEquals(0, FlyknifeBook.parse("").size());
        assertEquals(0, FlyknifeBook.parse("{not json").size());
        assertEquals(0, FlyknifeBook.parse("{\"formatVersion\":1,\"entries\":\"nope\"}").size());
    }

    @Test
    public void aLegalHintIsSelected() {
        List<FlyknifeBook.Hint> hints = FlyknifeBook.parse(book(entry(START, "b2e2")));
        List<FlyknifeBook.Hint> found = FlyknifeBook.select(hints, START);
        assertEquals(1, found.size());
        assertEquals("b2e2", found.get(0).move);
    }

    /**
     * The move is gated by {@code Position.legalMoves()} through {@code Uci.toMove}. A rook
     * moving diagonally passes {@code Position.isLegal} (both squares exist, no generals are
     * left facing), so this is the case that would otherwise reach the caption.
     */
    @Test
    public void anIllegalHintIsNotSelected() {
        List<FlyknifeBook.Hint> diagonal = FlyknifeBook.parse(book(entry(START, "a0b1")));
        assertEquals(0, FlyknifeBook.select(diagonal, START).size());

        // The red rook runs into its own pawn at UCI a3.
        List<FlyknifeBook.Hint> blocked = FlyknifeBook.parse(book(entry(START, "a0a3")));
        assertEquals(0, FlyknifeBook.select(blocked, START).size());
    }

    @Test
    public void aHintForAnotherPositionOrSideIsNotSelected() {
        List<FlyknifeBook.Hint> hints = FlyknifeBook.parse(book(entry(START, "b2e2")));
        assertEquals(0, FlyknifeBook.select(hints, START.replace(" w ", " b ")).size());
        assertEquals(0, FlyknifeBook.select(hints, "").size());
        assertEquals(0, FlyknifeBook.select(hints, "9/9/9/9/9/9/9/9/9/9 w - - 0 1").size());
        assertEquals(0, FlyknifeBook.select(null, START).size());
    }

    @Test
    public void theCaptionShowsOnlyAFewHints() {
        List<FlyknifeBook.Hint> hints = FlyknifeBook.parse(book(
                entry(START, "a0a1") + "," + entry(START, "a0a2") + ","
                        + entry(START, "i0i1") + "," + entry(START, "i0i2") + ","
                        + entry(START, "b0c2")));
        assertEquals(5, hints.size());
        assertEquals(FlyknifeBook.MAX_HINTS, FlyknifeBook.select(hints, START).size());
    }

    @Test
    public void formattingJoinsOneLinePerHint() {
        List<FlyknifeBook.Hint> hints = FlyknifeBook.parse(book(
                entry(START, "b2e2") + "," + entry(START, "h2e2")));
        assertEquals("飞刀库：b2e2\n飞刀库：h2e2", FlyknifeBook.formatHints(hints));
        assertEquals("", FlyknifeBook.formatHints(null));
        assertTrue(FlyknifeBook.formatHints(FlyknifeBook.parse(book(""))).isEmpty());
    }
}
