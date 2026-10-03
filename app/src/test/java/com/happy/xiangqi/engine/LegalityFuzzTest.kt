package com.happy.xiangqi.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

/**
 * Randomised differential test.
 *
 * `leavesFacingKings` skips the expensive scan when the move cannot possibly change whether
 * the two generals face each other. This checks that shortcut against an unconditional scan,
 * and also verifies the incremental king square / piece list bookkeeping after make+unmake.
 */
class LegalityFuzzTest {

    /** Reference legality: always make the move and scan for facing generals. */
    private fun slowLegal(pos: Position): List<Int> {
        val buf = IntArray(160)
        val n = pos.generatePseudo(buf)
        val out = ArrayList<Int>()
        for (i in 0 until n) {
            val m = buf[i]
            pos.makeMove(m)
            val bad = pos.kingsFacing()
            pos.unmakeMove()
            if (!bad) out.add(m)
        }
        return out
    }

    private fun assertConsistent(pos: Position, where: String) {
        // king squares must match a fresh scan of the board
        for (p in intArrayOf(Piece.R_KING, Piece.B_KING)) {
            val expected = pos.board.indexOfFirst { it == p }
            assertEquals("$where: kingSq for piece $p", expected, pos.kingSq[Piece.color(p)])
        }
        // piece lists must match the board exactly
        for (sq in 0 until 90) {
            val piece = pos.board[sq]
            if (piece == Piece.EMPTY) continue
            val list = pos.squaresOf(piece)
            val n = pos.countOf(piece)
            assertTrue("$where: piece count for $piece", n > 0)
            var found = false
            for (i in 0 until n) if (list[i] == sq) found = true
            assertTrue("$where: piece $piece missing from list at sq $sq", found)
        }
    }

    @Test
    fun shortcutMatchesFullScanOverRandomGames() {
        val rnd = Random(20260926)
        var positions = 0
        repeat(40) { game ->
            val pos = Position()
            assertTrue(pos.setFen(Position.START_FEN))
            repeat(60) {
                val fast = pos.legalMoves().toSet()
                val slow = slowLegal(pos).toSet()
                assertEquals(
                    "fast/slow mismatch after ${pos.fen()}\n  extra=${fast - slow}\n  missing=${slow - fast}",
                    slow, fast
                )
                assertConsistent(pos, "at ${pos.fen()}")
                positions++
                if (fast.isEmpty()) return@repeat
                pos.makeMove(fast.random(rnd))
            }
        }
        assertTrue("expected many positions, got $positions", positions > 1500)
    }

    @Test
    fun makeUnmakeIsInvertible() {
        val rnd = Random(4242)
        repeat(20) {
            val pos = Position()
            pos.setFen(Position.START_FEN)
            repeat(40) {
                val fenBefore = pos.fen()
                val hashBefore = pos.hash
                val kingRed = pos.kingSq[Piece.RED]
                val kingBlack = pos.kingSq[Piece.BLACK]
                val moves = pos.legalMoves()
                if (moves.isEmpty()) return@repeat
                for (m in moves) {
                    pos.makeMove(m)
                    pos.unmakeMove()
                    assertEquals("fen after unmake", fenBefore, pos.fen())
                    assertEquals("hash after unmake", hashBefore, pos.hash)
                    assertEquals("red king square", kingRed, pos.kingSq[Piece.RED])
                    assertEquals("black king square", kingBlack, pos.kingSq[Piece.BLACK])
                }
                pos.makeMove(moves.random(rnd))
            }
        }
    }

    @Test
    fun fenRoundTripsThroughRandomPlay() {
        val rnd = Random(99)
        repeat(20) {
            val pos = Position()
            pos.setFen(Position.START_FEN)
            repeat(50) {
                val fen = pos.fen()
                val copy = Position()
                assertTrue("failed to parse $fen", copy.setFen(fen))
                assertEquals("fen round trip: $fen", fen, copy.fen())
                assertEquals("hash after fen round trip: $fen", pos.hash, copy.hash)
                assertTrue(copy.legalMoves().isNotEmpty())
                pos.applyUci(pos.toUci(pos.legalMoves().random(rnd)))
            }
        }
    }
}
