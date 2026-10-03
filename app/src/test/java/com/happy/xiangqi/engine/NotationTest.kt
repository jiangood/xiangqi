package com.happy.xiangqi.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class NotationTest {

    private fun chinese(fen: String, uci: String): String {
        val pos = Position()
        assertTrue("bad fen: $fen", pos.setFen(fen))
        val m = Move.make(
            Board.sq("abcdefghi".indexOf(uci[0]), 9 - (uci[1] - '0')),
            Board.sq("abcdefghi".indexOf(uci[2]), 9 - (uci[3] - '0'))
        )
        return Notation.toChinese(pos, m)
    }

    @Test
    fun redCentralCannon() {
        // 炮二平五: the red cannon on screen file 7 (Red's 二) slides to the centre file
        // (Red's 五). UCI: file 7 rank 7 = "h2", file 4 rank 7 = "e2".
        assertEquals("炮二平五", chinese(Position.START_FEN, "h2e2"))
    }

    @Test
    fun redHorseDevelops() {
        // 傌二进三: red horse file 7 rank 9 ("h0") to file 6 rank 7 ("g2")
        assertEquals("傌二进三", chinese(Position.START_FEN, "h0g2"))
    }

    @Test
    fun blackNotationUsesArabicDigits() {
        // 馬8进7: Black numbers files from its own right, so screen file 7 is "8".
        // The classic 屏风马 reply. Black horse h9 (file 7, rank 0) jumps to g7.
        assertEquals("馬8进7", chinese(Position.START_FEN, "h9g7"))
    }

    @Test
    fun pawnForwardCountsTheStep() {
        // A pawn that stays on its file reports the number of ranks travelled.
        // Red pawn on file 0 is 九 and advances from rank 6 to rank 5.
        assertEquals("兵九进一", chinese(Position.START_FEN, "a3a4"))
    }

    @Test
    fun rookAlongItsFileCountsTheStep() {
        // Red rook on file 8 is 一; moving straight up keeps it there.
        assertEquals("俥一进一", chinese(Position.START_FEN, "i0i1"))
    }

    @Test
    fun rookAcrossFilesNamesTheDestination() {
        // Red rook i0 (file 8, Red's 一) sliding to g0 (file 6, Red's 三).
        assertEquals("俥一平三", chinese(Position.START_FEN, "i0g0"))
    }

    @Test
    fun frontBackPrefixDisambiguatesSameFile() {
        // Two red rooks on file 0: the one at rank 6 is the forward one.
        val fen = "4k4/9/9/9/9/9/R8/9/9/R3K4 w - - 0"
        assertEquals("前俥九进一", chinese(fen, "a3a4"))
        assertEquals("后俥九进一", chinese(fen, "a0a1"))
    }

    @Test
    fun elephantNamesTheDestinationFile() {
        // 相七进五: red elephant on file 2 (七) stepping to file 4 (五).
        assertEquals("相七进五", chinese("4k4/9/9/9/9/9/9/9/9/2B1K4 w - - 0", "c0e2"))
    }

    @Test
    fun advisorNamesTheDestinationFile() {
        // 仕六进五: red advisor on file 3 (六) stepping to file 4 (五).
        assertEquals("仕六进五", chinese("4k4/9/9/9/9/9/9/9/9/3AK4 w - - 0", "d0e1"))
    }

    @Test
    fun pawnSidewaysOnlyAfterCrossing() {
        val before = "3k5/9/9/9/9/9/9/9/4P4/4K4 w - - 0"   // rank 8, own half
        assertEquals(0, sidewaysCount(before))
        val after = "3k5/9/9/9/4P4/9/9/9/9/4K4 w - - 0"    // rank 4, crossed
        assertEquals(2, sidewaysCount(after))
    }

    private fun sidewaysCount(fen: String): Int {
        val pos = Position()
        assertTrue(pos.setFen(fen))
        val pawnSq = (0 until 90).first { pos.board[it] == Piece.R_PAWN }
        return pos.legalMoves().count {
            Move.from(it) == pawnSq && Board.rank(Move.to(it)) == Board.rank(pawnSq)
        }
    }

    @Test
    fun uciRoundTrip() {
        val pos = Position()
        pos.setFen(Position.START_FEN)
        for (m in pos.legalMoves()) {
            val u = pos.toUci(m)
            assertEquals(4, u.length)
            val pos2 = Position()
            pos2.setFen(Position.START_FEN)
            assertTrue("applyUci failed for $u", pos2.applyUci(u))
        }
    }

    @Test
    fun fenRoundTrip() {
        val pos = Position()
        pos.setFen(Position.START_FEN)
        val fen = pos.fen()
        val pos2 = Position()
        assertTrue(pos2.setFen(fen))
        assertEquals(Position.START_FEN, fen2Placement(pos2))
    }

    private fun fen2Placement(p: Position): String {
        val sb = StringBuilder()
        for (r in 0 until 10) {
            var run = 0
            for (f in 0 until 9) {
                val piece = p.board[Board.sq(f, r)]
                if (piece == Piece.EMPTY) { run++ } else {
                    if (run > 0) { sb.append(run); run = 0 }
                    sb.append(Position.pieceToFenChar(piece))
                }
            }
            if (run > 0) sb.append(run)
            if (r < 9) sb.append('/')
        }
        return sb.toString()
    }
}
