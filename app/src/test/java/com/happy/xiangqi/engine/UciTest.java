package com.happy.xiangqi.engine;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

/**
 * The legality gate between Pikafish's UCI output and the move the app shows the player.
 *
 * <p>{@link Uci#toMove} is what turns a {@code bestmove}/{@code pv} token into an engine move, and
 * it is the only thing standing between a malformed or impossible recommendation and the overlay.
 * If it let a bad string through, the player would be told a move the position does not allow —
 * which is exactly the failure "the recommended move must at least be playable" describes. The
 * logic used to live in {@code PikafishEngine}, which needs an Android {@code Context} and so was
 * never exercised by the JVM suite.
 */
public class UciTest {

    private static Position start() {
        Position pos = new Position();
        assertTrue(pos.setFen(Position.START_FEN));
        return pos;
    }

    /** Every legal move the app might hand to the engine must parse back to that same legal move. */
    @Test
    public void everyLegalMoveRoundTripsThroughUci() {
        Position pos = start();
        int[] moves = pos.legalMoves();
        assertTrue("the start position has legal moves", moves.length > 0);
        for (int move : moves) {
            String uci = pos.toUci(move);
            assertTrue("shaped like UCI: " + uci, Uci.isMove(uci));
            Integer back = Uci.toMove(uci, pos);
            assertNotNull("must parse back: " + uci, back);
            assertEquals("must be the same move: " + uci, move, back.intValue());
            assertTrue("must be legal: " + uci, pos.isLegal(back));
        }
    }

    /** The same, for the side that is not red — a black player's recommendation must be playable. */
    @Test
    public void blackMovesRoundTripToo() {
        Position pos = start();
        assertTrue(pos.applyUci("h2e2")); // red opens, black to move
        assertTrue("black to move: " + pos.fen(), pos.fen().contains(" b "));
        int[] moves = pos.legalMoves();
        assertTrue("black has legal moves", moves.length > 0);
        for (int move : moves) {
            Integer back = Uci.toMove(pos.toUci(move), pos);
            assertNotNull("must parse back: " + pos.toUci(move), back);
            assertEquals("must be the same move", move, back.intValue());
        }
    }

    @Test
    public void malformedAndOffBoardTokensAreRejected() {
        Position pos = start();
        assertNull(Uci.toMove(null, pos));
        assertNull(Uci.toMove("", pos));
        assertNull(Uci.toMove("h2", pos));      // truncated
        assertNull(Uci.toMove("h2e2e2", pos));   // too long
        assertNull(Uci.toMove("z0a0", pos));     // file 'z' off the board
        assertNull(Uci.toMove("a0z0", pos));
        assertNull(Uci.toMove("a:a0", pos));
    }

    @Test
    public void aMoveFromAnEmptySquareIsRejected() {
        Position pos = start();
        // rank 8 (UCI digit 1) is empty on the start position; nothing can move from there.
        assertNull(Uci.toMove("a1a2", pos));
        assertNull(Uci.toMove("e1e2", pos));
    }

    @Test
    public void anIllegalMoveIsRejected() {
        Position pos = start();
        // Red rook on a0 is blocked by its own pawn on a3: the rook cannot reach it.
        assertNull(Uci.toMove("a0a3", pos));
        // A rook does not move diagonally.
        assertNull(Uci.toMove("a0b1", pos));
        // Zero-length move.
        assertNull(Uci.toMove("a0a0", pos));
    }

    /** A token is only "a move" when it is exactly two file letters and two rank digits. */
    @Test
    public void isMoveMatchesTheUciShape() {
        assertTrue(Uci.isMove("a0a1"));
        assertTrue(Uci.isMove("i9i0"));
        assertTrue(Uci.isMove("i0i1"));    // 'i' is the last valid file
        assertFalse(Uci.isMove("a0a1a2"));
        assertFalse(Uci.isMove("a0a"));
        assertFalse(Uci.isMove("j0j1"));   // 'j' is past the ninth file
        assertFalse(Uci.isMove("a0a9x"));
        assertFalse(Uci.isMove(null));
    }
}
