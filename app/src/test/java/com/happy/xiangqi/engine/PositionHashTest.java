package com.happy.xiangqi.engine;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotEquals;

/**
 * The opening book is keyed by this value, so it has to be the position and nothing else: the
 * same board with the other side to move is a different key, and a move that is taken back must
 * restore the original key or a search would look up the wrong record.
 */
public class PositionHashTest {

    private static final String START =
            "rnbakabnr/9/1c5c1/p1p1p1p1p/9/9/P1P1P1P1P/1C5C1/9/RNBAKABNR w - - 0 1";

    @Test
    public void sideToMoveIsPartOfTheKey() {
        Position red = new Position();
        Position black = new Position();
        red.setFen(START);
        black.setFen(START.replace(" w ", " b "));
        assertNotEquals(red.hash(), black.hash());
    }

    @Test
    public void moveCountersAreNotPartOfTheKey() {
        Position first = new Position();
        Position later = new Position();
        first.setFen(START);
        later.setFen(START.replace(" 0 1", " 37 82"));
        assertEquals(first.hash(), later.hash());
    }

    @Test
    public void theKeyFollowsTheBoardBackAndForth() {
        Position pos = new Position();
        pos.setFen(START);
        long before = pos.hash();
        Integer move = Uci.toMove("b2e2", pos);
        pos.makeMove(move);
        assertNotEquals(before, pos.hash());
        pos.unmakeMove();
        assertEquals(before, pos.hash());
    }
}
