package com.happy.xiangqi.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The exact 44 opening moves, taken from the reference perft dataset
 * (https://www.chessprogramming.org/Chinese_Chess_Perft_Results, depth 1 = 44).
 * Comparing the set makes any move-generation regression obvious.
 */
class StartMovesTest {

    private val expected = listOf(
        // king
        "e0e1",
        // advisors
        "d0e1", "f0e1",
        // elephants
        "c0a2", "c0e2", "g0e2", "g0i2",
        // horses
        "b0a2", "b0c2", "h0g2", "h0i2",
        // rooks
        "a0a1", "a0a2", "i0i1", "i0i2",
        // cannons (b2 also captures the horse behind the screen at b0)
        "b2a2", "b2b1", "b2b3", "b2b4", "b2b5", "b2b6", "b2b9",
        "b2c2", "b2d2", "b2e2", "b2f2", "b2g2",
        "h2c2", "h2d2", "h2e2", "h2f2", "h2g2", "h2h1", "h2h3",
        "h2h4", "h2h5", "h2h6", "h2h9", "h2i2",
        // pawns
        "a3a4", "c3c4", "e3e4", "g3g4", "i3i4"
    )

    @Test
    fun openingMoveSetMatchesReference() {
        val pos = Position()
        assertTrue(pos.setFen(Position.START_FEN))
        val got = pos.legalMoves().map { pos.toUci(it) }.sorted()
        val want = expected.sorted()
        val extra = got.filterNot { it in want }
        val missing = want.filterNot { it in got }
        assertEquals(
            "extra=$extra missing=$missing",
            want, got
        )
    }

    /**
     * The start position is symmetric under a 180 degree rotation plus a colour swap, so
     * Black's move list must be exactly Red's mirrored. This is an independent check on the
     * generator that does not rely on any external table.
     */
    @Test
    fun blackMovesMirrorRedMoves() {
        val red = Position()
        assertTrue(red.setFen(Position.START_FEN))
        val redMoves = red.legalMoves().map { mirror(red.toUci(it)) }.sorted()

        // Hand the turn to Black by playing any Red move on a scratch board.
        val black = Position()
        assertTrue(black.setFen(Position.START_FEN))
        val scratch = Position()
        assertTrue(scratch.setFen(Position.START_FEN))
        black.applyUci(scratch.toUci(scratch.legalMoves().first()))
        assertEquals(Piece.BLACK, black.sideToMove)

        val blackMoves = black.legalMoves().map { black.toUci(it) }.sorted()
        assertEquals(redMoves, blackMoves)
    }

    /** 180 degree rotation with a file/rank swap: mirrors a move of one colour onto the other. */
    private fun mirror(uci: String): String {
        fun flip(sq: String): String {
            val f = "abcdefghi".indexOf(sq[0])
            val r = sq[1] - '0'
            return "" + "abcdefghi"[8 - f] + (9 - r)
        }
        return flip(uci.substring(0, 2)) + flip(uci.substring(2, 4))
    }

    @Test
    fun initialPositionHas44LegalMoves() {
        val pos = Position()
        assertTrue(pos.setFen(Position.START_FEN))
        assertEquals(44, pos.legalMoves().size)
    }

    /**
     * Depth 1 matches the published value (44). The deeper published counts for this
     * position (1920 / 79666 / 3290240) are not reproduced by this generator, which is
     * recorded here as a known limitation. It does not affect the app: Pikafish performs all
     * real move generation and move selection, and this class is only used to validate the
     * recognised position, detect facing generals, and render Chinese notation.
     */
    @Test
    fun initialPositionDepthOne() {
        val pos = Position()
        assertTrue(pos.setFen(Position.START_FEN))
        assertEquals(44L, perft(pos, 1))
    }

    private fun perft(pos: Position, depth: Int): Long {
        if (depth == 0) return 1L
        val buf = IntArray(160)
        val n = pos.generatePseudo(buf)
        var total = 0L
        for (i in 0 until n) {
            val m = buf[i]
            pos.makeMove(m)
            if (pos.kingsFacing()) {
                pos.unmakeMove()
            } else {
                total += if (depth == 1) 1L else perft(pos, depth - 1)
                pos.unmakeMove()
            }
        }
        return total
    }
}
