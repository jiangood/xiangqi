package com.happy.xiangqi.core;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class FlyknifeBookTest {
    @Test
    public void positionKeyIgnoresMoveCounters() {
        assertEquals(
                "rnbakabnr/9/1c5c1/p1p1p1p1p/9/9/P1P1P1P1P/1C5C1/9/RNBAKABNR w",
                FlyknifeBook.positionKey(
                        "rnbakabnr/9/1c5c1/p1p1p1p1p/9/9/P1P1P1P1P/1C5C1/9/RNBAKABNR w - - 0 1"));
        assertEquals(
                FlyknifeBook.positionKey("9/9/9/9/9/9/9/9/9/9 b - - 0 1"),
                FlyknifeBook.positionKey("9/9/9/9/9/9/9/9/9/9 b - - 37 82"));
    }

    @Test
    public void sideToMoveIsPartOfPositionKey() {
        assertFalse(FlyknifeBook.positionKey("board w - - 0 1")
                .equals(FlyknifeBook.positionKey("board b - - 0 1")));
    }

    @Test
    public void malformedFenDoesNotCreateAKey() {
        assertEquals("", FlyknifeBook.positionKey(null));
        assertEquals("", FlyknifeBook.positionKey("   "));
        assertEquals("", FlyknifeBook.positionKey("board"));
    }

    @Test
    public void onlyCoordinateMovesAreAccepted() {
        assertTrue(FlyknifeBook.isCoordinateMove("a0a1"));
        assertTrue(FlyknifeBook.isCoordinateMove("i9h7"));
        assertFalse(FlyknifeBook.isCoordinateMove("j0a1"));
        assertFalse(FlyknifeBook.isCoordinateMove("a10a1"));
        assertFalse(FlyknifeBook.isCoordinateMove("炮二平五"));
        assertFalse(FlyknifeBook.isCoordinateMove(null));
    }
}
