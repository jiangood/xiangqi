package com.happy.xiangqi.core;

import com.happy.xiangqi.engine.Position;

import org.junit.Test;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

/**
 * The book is optional data, so the failure modes that matter are the quiet ones: a hint that
 * disappears when it should show, a hint that names a move the position does not allow, and a
 * caption that grows past what the overlay can draw.
 *
 * <p>The lookup itself (SQLite, {@code Position.hash()}) is exercised by
 * {@code bookgen.OpeningBookAssetTest} against the shipped file; everything here is the pure
 * half, which is where the player-facing decision is made.
 */
public class FlyknifeBookTest {

    /** Start position, red to move. UCI ranks count from Red's back rank. */
    private static final String START =
            "rnbakabnr/9/1c5c1/p1p1p1p1p/9/9/P1P1P1P1P/1C5C1/9/RNBAKABNR w - - 0 1";

    private static Position start() {
        Position pos = new Position();
        assertTrue(pos.setFen(START));
        return pos;
    }

    /** A stored row: 10 of 20 games played this move, enough to show a share. */
    private static FlyknifeBook.BookMove row(String uci) {
        return new FlyknifeBook.BookMove(uci, 10, 20);
    }

    @Test
    public void aLegalMoveBecomesAHintInChineseNotation() {
        List<FlyknifeBook.Hint> hints = FlyknifeBook.rank(
                Collections.singletonList(row("h2e2")), start());
        assertEquals(1, hints.size());
        assertEquals("h2e2", hints.get(0).move);
        assertEquals("炮二平五", hints.get(0).notation);
        assertEquals("飞刀库：炮二平五 50%", hints.get(0).displayText());
    }

    /**
     * The share is what makes the hint useful rather than merely true: 45% of games chose this
     * move, so a player who follows it is playing the main line, not a curiosity.
     */
    @Test
    public void theShareRoundsToAWholePercent() {
        assertEquals(45, new FlyknifeBook.Hint("h2e2", "炮二平五", 9056, 20099).share());
        assertEquals(1, new FlyknifeBook.Hint("h2e2", "炮二平五", 1, 10000).share());
        // Too few games to say anything: the caption shows no percentage at all.
        FlyknifeBook.Hint thin = new FlyknifeBook.Hint("h2e2", "炮二平五", 2, 4);
        assertEquals(0, thin.share());
        assertEquals("飞刀库：炮二平五", thin.displayText());
    }

    /**
     * Gated by {@code Position.legalMoves()} through {@code Uci.toMove}. A rook moving diagonally
     * passes {@code Position.isLegal} (both squares exist and no generals are left facing), so
     * this is the case that would otherwise reach the caption.
     */
    @Test
    public void aMoveThePositionDoesNotAllowIsDropped() {
        assertEquals(0, FlyknifeBook.rank(Collections.singletonList(row("a0b1")), start()).size());
        // The red rook has its own pawn at a3 in the start position.
        assertEquals(0, FlyknifeBook.rank(Collections.singletonList(row("a0a3")), start()).size());
        // Nothing is on that square to begin with.
        assertEquals(0, FlyknifeBook.rank(Collections.singletonList(row("e4e5")), start()).size());
    }

    @Test
    public void aBadRowDoesNotHideTheGoodOnesAfterIt() {
        List<FlyknifeBook.Hint> hints = FlyknifeBook.rank(
                Arrays.asList(row("zz9z9"), row("a0b1"), row("h2e2")), start());
        assertEquals(1, hints.size());
        assertEquals("炮二平五", hints.get(0).notation);
    }

    @Test
    public void theCaptionShowsOnlyAFewHints() {
        // Five rook moves that are all legal in the start position.
        List<FlyknifeBook.Hint> hints = FlyknifeBook.rank(
                Arrays.asList(row("a0a1"), row("a0a2"), row("i0i1"), row("i0i2"), row("h2e2")),
                start());
        assertEquals(FlyknifeBook.MAX_HINTS, hints.size());
    }

    @Test
    public void nothingToShowIsEmptyNotAnException() {
        assertEquals(0, FlyknifeBook.rank(null, start()).size());
        assertEquals(0, FlyknifeBook.rank(Collections.emptyList(), start()).size());
        assertEquals(0, FlyknifeBook.rank(Collections.singletonList(row("h2e2")), null).size());
        assertEquals("", FlyknifeBook.formatHints(null));
        assertEquals("", FlyknifeBook.formatHints(Collections.emptyList()));
    }

    @Test
    public void formattingJoinsOneLinePerHint() {
        List<FlyknifeBook.Hint> hints = FlyknifeBook.rank(
                Arrays.asList(row("h2e2"), row("b2e2")), start());
        assertEquals("飞刀库：炮二平五 50%\n飞刀库：炮八平五 50%",
                FlyknifeBook.formatHints(hints));
    }
}
