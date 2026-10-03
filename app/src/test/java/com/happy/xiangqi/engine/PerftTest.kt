package com.happy.xiangqi.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PerftTest {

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

    @Test
    fun startPositionPerftDepthOne() {
        // Published value for the xiangqi initial position is 44 (chessprogramming.org).
        val pos = Position()
        pos.setFen(Position.START_FEN)
        assertEquals(44L, perft(pos, 1))
    }

    @Test
    fun makeUnmakeRestoresPosition() {
        val pos = Position()
        pos.setFen(Position.START_FEN)
        val before = pos.fen()
        val hashBefore = pos.hash
        val moves = pos.legalMoves()
        assertTrue(moves.isNotEmpty())
        for (m in moves) {
            pos.makeMove(m)
            pos.unmakeMove()
            assertEquals(before, pos.fen())
            assertEquals(hashBefore, pos.hash)
        }
    }

    @Test
    fun rookTakesOnlyTheFirstPieceItMeets() {
        // Red rook file 4 rank 8, black pawn at rank 6, black rook at rank 4.
        // Unlike a cannon, a rook cannot jump: it must take the pawn and stop.
        val pos = Position()
        pos.setFen("4k4/9/9/9/4r4/9/4p4/9/4R4/4K4 w - - 0")
        val from = Board.sq(4, 8)
        assertTrue(
            "rook should capture the pawn",
            pos.legalMoves().any { Move.from(it) == from && Move.to(it) == Board.sq(4, 6) }
        )
        assertTrue(
            "rook must not reach past the pawn",
            pos.legalMoves().none { Move.from(it) == from && Move.to(it) == Board.sq(4, 4) }
        )
    }

    @Test
    fun cannonNeedsExactlyOneScreen() {
        // Red cannon file 4 rank 8; the black pawn at rank 6 is the screen and the black
        // rook at rank 4 is the target.
        val pos = Position()
        pos.setFen("4k4/9/9/9/4r4/9/4p4/9/4C4/4K4 w - - 0")
        val from = Board.sq(4, 8)
        val target = Board.sq(4, 4)
        assertTrue(
            "cannon should capture over exactly one screen",
            pos.legalMoves().any { Move.from(it) == from && Move.to(it) == target }
        )
    }

    @Test
    fun cannonCannotCaptureWithoutAScreen() {
        // Red cannon on file 4 rank 8 with a black rook at rank 4 and nothing between.
        val pos = Position()
        pos.setFen("4k4/9/9/9/4r4/9/9/9/4C4/4K4 w - - 0")
        val from = Board.sq(4, 8)
        val target = Board.sq(4, 4)
        assertTrue(
            "a cannon must not capture without a screen",
            pos.legalMoves().none { Move.from(it) == from && Move.to(it) == target }
        )
    }

    @Test
    fun cannonQuietMovesStopAtTheScreen() {
        // Red cannon file 4 rank 8, black pawn at rank 6: quiet moves stop there.
        val pos = Position()
        pos.setFen("4k4/9/9/9/9/9/4p4/9/4C4/4K4 w - - 0")
        val from = Board.sq(4, 8)
        val blocked = Board.sq(4, 5)
        assertTrue(
            "cannon cannot slide through an occupied square",
            pos.legalMoves().none { Move.from(it) == from && Move.to(it) == blocked }
        )
    }

    @Test
    fun horseIsBlockedByItsLeg() {
        // Red horse at e0, red pawn at e1 blocks the northward leg.
        val pos = Position()
        pos.setFen("3k5/9/9/9/9/9/9/9/4P4/3KN4 w - - 0")
        val from = Board.sq(4, 9)
        val blocked = pos.legalMoves().none { Move.from(it) == from && Board.rank(Move.to(it)) == 7 }
        assertTrue("horse leg blocked", blocked)
    }

    @Test
    fun elephantCannotCrossRiver() {
        val pos = Position()
        pos.setFen("3k5/9/9/9/9/9/9/9/9/2B1K4 w - - 0")
        val from = Board.sq(2, 9)
        assertTrue(
            "elephant must stay on its own half",
            pos.legalMoves().none { Move.from(it) == from && Board.rank(Move.to(it)) < 5 }
        )
    }

    @Test
    fun kingsMayNotFaceEachOther() {
        // Black king e0, red king e9, clear file: only the two sideways steps are legal,
        // because moving along the file would leave the generals facing.
        val pos = Position()
        pos.setFen("4k4/9/9/9/9/9/9/9/9/4K4 w - - 0")
        val moves = pos.legalMoves()
        assertEquals("only sideways king moves keep the generals apart", 2, moves.size)
        assertTrue(moves.all { Board.rank(Move.to(it)) == 9 })
    }

    @Test
    fun pawnCrossesRiverLaterally() {
        val pos = Position()
        pos.setFen("3k5/9/9/9/9/9/9/9/4P4/4K4 w - - 0")
        val from = Board.sq(4, 8)
        val sideways = pos.legalMoves().filter { Move.from(it) == from && Board.rank(Move.to(it)) == 8 }
        assertEquals("pawn on own half cannot move sideways", 0, sideways.size)

        val pos2 = Position()
        pos2.setFen("3k5/9/9/9/4P4/9/9/9/9/4K4 w - - 0")
        val from2 = Board.sq(4, 4)
        val side2 = pos2.legalMoves().filter { Move.from(it) == from2 && Board.rank(Move.to(it)) == 4 }
        assertEquals("pawn past the river gains sideways moves", 2, side2.size)
    }

    @Test
    fun kingStaysInPalace() {
        val pos = Position()
        pos.setFen("3k5/9/9/9/9/9/9/9/9/3K5 w - - 0")
        for (m in pos.legalMoves()) {
            assertTrue("king left the palace", Board.inPalaceOf(Move.to(m), true))
        }
    }
}
