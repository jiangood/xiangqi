package com.happy.xiangqi.engine;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class NotationTest {

    private String chinese(String fen, String uci) {
        Position pos = new Position();
        assertTrue("bad fen: " + fen, pos.setFen(fen));
        int m = Move.make(
                Board.sq("abcdefghi".indexOf(uci.charAt(0)), 9 - (uci.charAt(1) - '0')),
                Board.sq("abcdefghi".indexOf(uci.charAt(2)), 9 - (uci.charAt(3) - '0'))
        );
        return Notation.toChinese(pos, m);
    }

    @Test
    public void redCentralCannon() {
        // 炮二平五: the red cannon on screen file 7 (Red's 二) slides to the centre file
        // (Red's 五). UCI: file 7 rank 7 = "h2", file 4 rank 7 = "e2".
        assertEquals("炮二平五", chinese(Position.START_FEN, "h2e2"));
    }

    @Test
    public void redHorseDevelops() {
        // 傌二进三: red horse file 7 rank 9 ("h0") to file 6 rank 7 ("g2")
        assertEquals("傌二进三", chinese(Position.START_FEN, "h0g2"));
    }

    @Test
    public void blackNotationUsesArabicDigits() {
        // 馬8进7: Black numbers files from its own right, so screen file 7 is "8".
        // The classic 屏风马 reply. Black horse h9 (file 7, rank 0) jumps to g7.
        assertEquals("馬8进7", chinese(Position.START_FEN, "h9g7"));
    }

    @Test
    public void pawnForwardCountsTheStep() {
        // A pawn that stays on its file reports the number of ranks travelled.
        // Red pawn on file 0 is 九 and advances from rank 6 to rank 5.
        assertEquals("兵九进一", chinese(Position.START_FEN, "a3a4"));
    }

    @Test
    public void rookAlongItsFileCountsTheStep() {
        // Red rook on file 8 is 一; moving straight up keeps it there.
        assertEquals("俥一进一", chinese(Position.START_FEN, "i0i1"));
    }

    @Test
    public void rookAcrossFilesNamesTheDestination() {
        // Red rook i0 (file 8, Red's 一) sliding to g0 (file 6, Red's 三).
        assertEquals("俥一平三", chinese(Position.START_FEN, "i0g0"));
    }

    @Test
    public void frontBackPrefixDisambiguatesSameFile() {
        // Two red rooks on file 0: the one at rank 6 is the forward one.
        String fen = "4k4/9/9/9/9/9/R8/9/9/R3K4 w - - 0";
        assertEquals("前俥九进一", chinese(fen, "a3a4"));
        assertEquals("后俥九进一", chinese(fen, "a0a1"));
    }

    @Test
    public void elephantNamesTheDestinationFile() {
        // 相七进五: red elephant on file 2 (七) stepping to file 4 (五).
        assertEquals("相七进五",
                chinese("4k4/9/9/9/9/9/9/9/9/2B1K4 w - - 0", "c0e2"));
    }

    @Test
    public void advisorNamesTheDestinationFile() {
        // 仕六进五: red advisor on file 3 (六) stepping to file 4 (五).
        assertEquals("仕六进五",
                chinese("4k4/9/9/9/9/9/9/9/9/3AK4 w - - 0", "d0e1"));
    }

    @Test
    public void pawnSidewaysOnlyAfterCrossing() {
        String before = "3k5/9/9/9/9/9/9/9/4P4/4K4 w - - 0";   // rank 8, own half
        assertEquals(0, sidewaysCount(before));
        String after = "3k5/9/9/9/4P4/9/9/9/9/4K4 w - - 0";    // rank 4, crossed
        assertEquals(2, sidewaysCount(after));
    }

    private int sidewaysCount(String fen) {
        Position pos = new Position();
        assertTrue(pos.setFen(fen));
        int pawnSq = -1;
        for (int i = 0; i < 90; i++) {
            if (pos.board[i] == Piece.R_PAWN) {
                pawnSq = i;
                break;
            }
        }
        int count = 0;
        for (int m : pos.legalMoves()) {
            if (Move.from(m) == pawnSq && Board.rank(Move.to(m)) == Board.rank(pawnSq)) {
                count++;
            }
        }
        return count;
    }

    @Test
    public void uciRoundTrip() {
        Position pos = new Position();
        pos.setFen(Position.START_FEN);
        for (int m : pos.legalMoves()) {
            String u = pos.toUci(m);
            assertEquals(4, u.length());
            Position pos2 = new Position();
            pos2.setFen(Position.START_FEN);
            assertTrue("applyUci failed for " + u, pos2.applyUci(u));
        }
    }

    @Test
    public void fenRoundTrip() {
        Position pos = new Position();
        pos.setFen(Position.START_FEN);
        String fen = pos.fen();
        Position pos2 = new Position();
        assertTrue(pos2.setFen(fen));
        assertEquals(Position.START_FEN, fen2Placement(pos2));
    }

    private String fen2Placement(Position p) {
        StringBuilder sb = new StringBuilder();
        for (int r = 0; r < 10; r++) {
            int run = 0;
            for (int f = 0; f < 9; f++) {
                int piece = p.board[Board.sq(f, r)];
                if (piece == Piece.EMPTY) {
                    run++;
                } else {
                    if (run > 0) {
                        sb.append(run);
                        run = 0;
                    }
                    sb.append(Position.pieceToFenChar(piece));
                }
            }
            if (run > 0) {
                sb.append(run);
            }
            if (r < 9) {
                sb.append('/');
            }
        }
        return sb.toString();
    }
}
