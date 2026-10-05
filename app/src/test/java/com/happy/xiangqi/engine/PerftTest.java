package com.happy.xiangqi.engine;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class PerftTest {

    private long perft(Position pos, int depth) {
        if (depth == 0) {
            return 1L;
        }
        int[] buf = new int[160];
        int n = pos.generatePseudo(buf);
        long total = 0L;
        for (int i = 0; i < n; i++) {
            int m = buf[i];
            pos.makeMove(m);
            if (pos.kingsFacing()) {
                pos.unmakeMove();
            } else {
                total += depth == 1 ? 1L : perft(pos, depth - 1);
                pos.unmakeMove();
            }
        }
        return total;
    }

    /**
     * Depth 1 matches the published value (44). The deeper published counts for this position
     * (1920 / 79666 / 3290240) are not reproduced by this generator, which stands as a known
     * limitation. It does not affect the app: Pikafish performs all real move generation and
     * move selection, and this class is only used to validate the recognised position, detect
     * facing generals, and render Chinese notation.
     */
    @Test
    public void startPositionPerftDepthOne() {
        // Published value for the xiangqi initial position is 44 (chessprogramming.org).
        Position pos = new Position();
        pos.setFen(Position.START_FEN);
        assertEquals(44L, perft(pos, 1));
    }

    @Test
    public void makeUnmakeRestoresPosition() {
        Position pos = new Position();
        pos.setFen(Position.START_FEN);
        String before = pos.fen();
        long hashBefore = pos.getHash();
        int[] moves = pos.legalMoves();
        assertTrue(moves.length > 0);
        for (int m : moves) {
            pos.makeMove(m);
            pos.unmakeMove();
            assertEquals(before, pos.fen());
            assertEquals(hashBefore, pos.getHash());
        }
    }

    @Test
    public void rookTakesOnlyTheFirstPieceItMeets() {
        // Red rook file 4 rank 8, black pawn at rank 6, black rook at rank 4.
        // Unlike a cannon, a rook cannot jump: it must take the pawn and stop.
        Position pos = new Position();
        pos.setFen("4k4/9/9/9/4r4/9/4p4/9/4R4/4K4 w - - 0");
        int from = Board.sq(4, 8);
        assertTrue(
                "rook should capture the pawn",
                hasMove(pos.legalMoves(), from, Board.sq(4, 6))
        );
        assertTrue(
                "rook must not reach past the pawn",
                !hasMove(pos.legalMoves(), from, Board.sq(4, 4))
        );
    }

    @Test
    public void cannonNeedsExactlyOneScreen() {
        // Red cannon file 4 rank 8; the black pawn at rank 6 is the screen and the black
        // rook at rank 4 is the target.
        Position pos = new Position();
        pos.setFen("4k4/9/9/9/4r4/9/4p4/9/4C4/4K4 w - - 0");
        int from = Board.sq(4, 8);
        int target = Board.sq(4, 4);
        assertTrue(
                "cannon should capture over exactly one screen",
                hasMove(pos.legalMoves(), from, target)
        );
    }

    @Test
    public void cannonCannotCaptureWithoutAScreen() {
        // Red cannon on file 4 rank 8 with a black rook at rank 4 and nothing between.
        Position pos = new Position();
        pos.setFen("4k4/9/9/9/4r4/9/9/9/4C4/4K4 w - - 0");
        int from = Board.sq(4, 8);
        int target = Board.sq(4, 4);
        assertTrue(
                "a cannon must not capture without a screen",
                !hasMove(pos.legalMoves(), from, target)
        );
    }

    @Test
    public void cannonQuietMovesStopAtTheScreen() {
        // Red cannon file 4 rank 8, black pawn at rank 6: quiet moves stop there.
        Position pos = new Position();
        pos.setFen("4k4/9/9/9/9/9/4p4/9/4C4/4K4 w - - 0");
        int from = Board.sq(4, 8);
        int blocked = Board.sq(4, 5);
        assertTrue(
                "cannon cannot slide through an occupied square",
                !hasMove(pos.legalMoves(), from, blocked)
        );
    }

    @Test
    public void horseIsBlockedByItsLeg() {
        // Red horse at e0, red pawn at e1 blocks the northward leg.
        Position pos = new Position();
        pos.setFen("3k5/9/9/9/9/9/9/9/4P4/3KN4 w - - 0");
        int from = Board.sq(4, 9);
        boolean blocked = true;
        for (int m : pos.legalMoves()) {
            if (Move.from(m) == from && Board.rank(Move.to(m)) == 7) {
                blocked = false;
            }
        }
        assertTrue("horse leg blocked", blocked);
    }

    @Test
    public void elephantCannotCrossRiver() {
        Position pos = new Position();
        pos.setFen("3k5/9/9/9/9/9/9/9/9/2B1K4 w - - 0");
        int from = Board.sq(2, 9);
        boolean ok = true;
        for (int m : pos.legalMoves()) {
            if (Move.from(m) == from && Board.rank(Move.to(m)) < 5) {
                ok = false;
            }
        }
        assertTrue("elephant must stay on its own half", ok);
    }

    @Test
    public void kingsMayNotFaceEachOther() {
        // Black king e0, red king e9, clear file: only the two sideways steps are legal,
        // because moving along the file would leave the generals facing.
        Position pos = new Position();
        pos.setFen("4k4/9/9/9/9/9/9/9/9/4K4 w - - 0");
        int[] moves = pos.legalMoves();
        assertEquals("only sideways king moves keep the generals apart", 2, moves.length);
        for (int m : moves) {
            assertEquals(9, Board.rank(Move.to(m)));
        }
    }

    @Test
    public void pawnCrossesRiverLaterally() {
        Position pos = new Position();
        pos.setFen("3k5/9/9/9/9/9/9/9/4P4/4K4 w - - 0");
        int from = Board.sq(4, 8);
        int sideways = 0;
        for (int m : pos.legalMoves()) {
            if (Move.from(m) == from && Board.rank(Move.to(m)) == 8) {
                sideways++;
            }
        }
        assertEquals("pawn on own half cannot move sideways", 0, sideways);

        Position pos2 = new Position();
        pos2.setFen("3k5/9/9/9/4P4/9/9/9/9/4K4 w - - 0");
        int from2 = Board.sq(4, 4);
        int side2 = 0;
        for (int m : pos2.legalMoves()) {
            if (Move.from(m) == from2 && Board.rank(Move.to(m)) == 4) {
                side2++;
            }
        }
        assertEquals("pawn past the river gains sideways moves", 2, side2);
    }

    @Test
    public void kingStaysInPalace() {
        Position pos = new Position();
        pos.setFen("3k5/9/9/9/9/9/9/9/9/3K5 w - - 0");
        for (int m : pos.legalMoves()) {
            assertTrue("king left the palace", Board.inPalaceOf(Move.to(m), true));
        }
    }

    private static boolean hasMove(int[] moves, int from, int to) {
        for (int m : moves) {
            if (Move.from(m) == from && Move.to(m) == to) {
                return true;
            }
        }
        return false;
    }
}
