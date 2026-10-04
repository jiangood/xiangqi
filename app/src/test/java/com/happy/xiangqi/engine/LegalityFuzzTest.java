package com.happy.xiangqi.engine;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Random;
import java.util.Set;

/**
 * Randomised differential test.
 *
 * <p>{@code leavesFacingKings} skips the expensive scan when the move cannot possibly change
 * whether the two generals face each other. This checks that shortcut against an
 * unconditional scan, and also verifies the incremental king square / piece list bookkeeping
 * after make+unmake.
 */
public class LegalityFuzzTest {

    /** Reference legality: always make the move and scan for facing generals. */
    private List<Integer> slowLegal(Position pos) {
        int[] buf = new int[160];
        int n = pos.generatePseudo(buf);
        List<Integer> out = new ArrayList<>();
        for (int i = 0; i < n; i++) {
            int m = buf[i];
            pos.makeMove(m);
            boolean bad = pos.kingsFacing();
            pos.unmakeMove();
            if (!bad) {
                out.add(m);
            }
        }
        return out;
    }

    private void assertConsistent(Position pos, String where) {
        // king squares must match a fresh scan of the board
        for (int p : new int[]{Piece.R_KING, Piece.B_KING}) {
            int expected = -1;
            for (int s = 0; s < 90; s++) {
                if (pos.board[s] == p) {
                    expected = s;
                    break;
                }
            }
            assertEquals(where + ": kingSq for piece " + p, expected, pos.kingSq[Piece.color(p)]);
        }
        // piece lists must match the board exactly
        for (int sq = 0; sq < 90; sq++) {
            int piece = pos.board[sq];
            if (piece == Piece.EMPTY) {
                continue;
            }
            int[] list = pos.squaresOf(piece);
            int n = pos.countOf(piece);
            assertTrue(where + ": piece count for " + piece, n > 0);
            boolean found = false;
            for (int i = 0; i < n; i++) {
                if (list[i] == sq) {
                    found = true;
                }
            }
            assertTrue(where + ": piece " + piece + " missing from list at sq " + sq, found);
        }
    }

    @Test
    public void shortcutMatchesFullScanOverRandomGames() {
        Random rnd = new Random(20260926);
        int positions = 0;
        for (int game = 0; game < 40; game++) {
            Position pos = new Position();
            assertTrue(pos.setFen(Position.START_FEN));
            for (int ply = 0; ply < 60; ply++) {
                Set<Integer> fast = toSet(pos.legalMoves());
                Set<Integer> slow = new HashSet<>(slowLegal(pos));
                assertEquals(
                        "fast/slow mismatch after " + pos.fen()
                                + "\n  extra=" + difference(fast, slow)
                                + "\n  missing=" + difference(slow, fast),
                        slow, fast);
                assertConsistent(pos, "at " + pos.fen());
                positions++;
                if (fast.isEmpty()) {
                    continue;
                }
                int[] fastArr = new int[fast.size()];
                int idx = 0;
                for (int m : fast) {
                    fastArr[idx++] = m;
                }
                pos.makeMove(fastArr[rnd.nextInt(fastArr.length)]);
            }
        }
        assertTrue("expected many positions, got " + positions, positions > 1500);
    }

    @Test
    public void makeUnmakeIsInvertible() {
        Random rnd = new Random(4242);
        for (int game = 0; game < 20; game++) {
            Position pos = new Position();
            pos.setFen(Position.START_FEN);
            for (int ply = 0; ply < 40; ply++) {
                String fenBefore = pos.fen();
                long hashBefore = pos.getHash();
                int kingRed = pos.kingSq[Piece.RED];
                int kingBlack = pos.kingSq[Piece.BLACK];
                int[] moves = pos.legalMoves();
                if (moves.length == 0) {
                    continue;
                }
                for (int m : moves) {
                    pos.makeMove(m);
                    pos.unmakeMove();
                    assertEquals("fen after unmake", fenBefore, pos.fen());
                    assertEquals("hash after unmake", hashBefore, pos.getHash());
                    assertEquals("red king square", kingRed, pos.kingSq[Piece.RED]);
                    assertEquals("black king square", kingBlack, pos.kingSq[Piece.BLACK]);
                }
                pos.makeMove(moves[rnd.nextInt(moves.length)]);
            }
        }
    }

    @Test
    public void fenRoundTripsThroughRandomPlay() {
        Random rnd = new Random(99);
        for (int game = 0; game < 20; game++) {
            Position pos = new Position();
            pos.setFen(Position.START_FEN);
            for (int ply = 0; ply < 50; ply++) {
                String fen = pos.fen();
                Position copy = new Position();
                assertTrue("failed to parse " + fen, copy.setFen(fen));
                assertEquals("fen round trip: " + fen, fen, copy.fen());
                assertEquals("hash after fen round trip: " + fen, pos.getHash(), copy.getHash());
                assertTrue(copy.legalMoves().length > 0);
                int[] moves = pos.legalMoves();
                pos.applyUci(pos.toUci(moves[rnd.nextInt(moves.length)]));
            }
        }
    }

    private static Set<Integer> toSet(int[] moves) {
        Set<Integer> set = new HashSet<>();
        for (int m : moves) {
            set.add(m);
        }
        return set;
    }

    private static List<Integer> difference(Set<Integer> a, Set<Integer> b) {
        List<Integer> out = new ArrayList<>();
        for (int m : a) {
            if (!b.contains(m)) {
                out.add(m);
            }
        }
        return out;
    }
}
