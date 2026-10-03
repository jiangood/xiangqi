package com.happy.xiangqi.vision

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The checks that stand between a misread board and a confidently wrong recommendation.
 *
 * Each case here corresponds to a failure the 195 real captures actually produced: a missed
 * general, and captures taken with the board the other way round.
 */
class BoardValidatorTest {

    private fun reading(
        codes: Map<Pair<Int, Int>, String>,
        flipped: Boolean = false,
        ambiguous: List<CellReading> = emptyList()
    ): BoardReading {
        val cells = (0 until 10).flatMap { rank ->
            (0 until 9).map { file ->
                CellReading(file, rank, codes[file to rank], 0.9f, 0.9f, 0f, 0f, 0f, 0f)
            }
        }
        return BoardReading(cells, BoardGeometry.DEFAULT, true, 0.9f, ambiguous, flipped)
    }

    private val startPosition: Map<Pair<Int, Int>, String> = mapOf(
        (0 to 0) to "b_ju", (1 to 0) to "b_ma", (2 to 0) to "b_xiang",
        (3 to 0) to "b_shi", (4 to 0) to "b_jiang", (5 to 0) to "b_shi",
        (6 to 0) to "b_xiang", (7 to 0) to "b_ma", (8 to 0) to "b_ju",
        (1 to 2) to "b_pao", (7 to 2) to "b_pao",
        (0 to 3) to "b_zu", (2 to 3) to "b_zu", (4 to 3) to "b_zu",
        (6 to 3) to "b_zu", (8 to 3) to "b_zu",
        (0 to 6) to "r_bing", (2 to 6) to "r_bing", (4 to 6) to "r_bing",
        (6 to 6) to "r_bing", (8 to 6) to "r_bing",
        (1 to 7) to "r_pao", (7 to 7) to "r_pao",
        (0 to 9) to "r_ju", (1 to 9) to "r_ma", (2 to 9) to "r_xiang",
        (3 to 9) to "r_shi", (4 to 9) to "r_jiang", (5 to 9) to "r_shi",
        (6 to 9) to "r_xiang", (7 to 9) to "r_ma", (8 to 9) to "r_ju"
    )

    @Test
    fun `the start position passes`() {
        assertEquals(emptyList<String>(), BoardValidator.validate(reading(startPosition)))
    }

    @Test
    fun `a missing general is reported`() {
        val missed = startPosition - (4 to 0)
        val problems = BoardValidator.validate(reading(missed))
        assertTrue("expected the black general to be reported missing: $problems",
            problems.any { it.contains("黑将") })
    }

    @Test
    fun `generals facing each other are reported`() {
        // Black general walks up the e-file, and the red pawn that stood in the way is gone,
        // leaving the two generals looking down the file at each other.
        val facing = startPosition - (4 to 0) - (4 to 6) + ((4 to 5) to "b_jiang")
        val problems = BoardValidator.validate(reading(facing))
        assertTrue("expected the facing generals to be reported: $problems",
            problems.any { it.contains("同一列") })
    }

    @Test
    fun `a piece between the generals clears the facing report`() {
        // Same as above but the red pawn is back on e6, which blocks the file.
        val blocked = startPosition - (4 to 0) + ((4 to 5) to "b_jiang")
        val problems = BoardValidator.validate(reading(blocked))
        assertFalse("a pawn on e6 between them makes this legal: $problems",
            problems.any { it.contains("同一列") })
    }

    @Test
    fun `more than 32 pieces is reported`() {
        val crowded = startPosition + ((1 to 5) to "r_pao") + ((2 to 5) to "r_pao")
        val problems = BoardValidator.validate(reading(crowded))
        assertTrue("expected a piece-count complaint: $problems",
            problems.any { it.contains("32") })
    }

    @Test
    fun `a board read upside down is reported as a flipped orientation`() {
        // Same pieces, but the capture put red's back rank at the top, so the squares hold
        // red where black belongs. Reading it without saying so produces a legal-looking FEN.
        val mirrored: Map<Pair<Int, Int>, String> =
            startPosition.entries.associate { (k, v) -> (k.first to (9 - k.second)) to v }
        val asRead = BoardValidator.validate(reading(mirrored))
        assertTrue("expected an orientation complaint: $asRead",
            asRead.any { it.contains("朝向") })

        // Reading it the way it should be leaves nothing to report.
        assertEquals(
            emptyList<String>(),
            BoardValidator.validate(reading(mirrored, flipped = true))
        )
    }

    @Test
    fun `low confidence squares are reported`() {
        val cell = CellReading(4, 0, "b_jiang", 0.5f, 0.05f, 0f, 0f, 0f, 0f)
        val problems = BoardValidator.validate(reading(startPosition, ambiguous = listOf(cell)))
        assertTrue("expected a confidence complaint: $problems",
            problems.any { it.contains("置信度") })
    }

    @Test
    fun `home rank rule`() {
        assertTrue(BoardValidator.homeRanksHold(
            "rnbakabnr/9/1c5c1/p1p1p1p1p/9/9/P1P1P1P1P/1C5C1/9/RNBAKABNR w - - 0 1"
        ))
        // a mirrored board drags red's general onto the black back rank
        assertFalse(BoardValidator.homeRanksHold("3K5/9/9/9/9/9/9/9/9/4k4 w - - 0 1"))
        // and black's general onto red's
        assertFalse(BoardValidator.homeRanksHold("4k4/9/9/9/9/9/9/9/9/3k5 w - - 0 1"))
        // not ten ranks
        assertFalse(BoardValidator.homeRanksHold("4k4/9/9 w - - 0 1"))
    }

    /**
     * Only the general, the advisors and the elephants are confined. A rook or a cannon that
     * has crossed into the opponent's camp is ordinary play; treating it as a flipped board
     * is what made a legal endgame position unreadable.
     */
    @Test
    fun `rooks cannons horses and pawns are not confined to their own side`() {
        // Red rook on rank 1, red cannons on ranks 2 and 4, black rook on rank 8, black
        // pawns deep in red's half: every one of these is reachable in a real game.
        val deep = "4k4/2N2R2/1cR6/1C2p4/1C6/9/9/3p5/2r1r4/3AKAB2 w - - 0 1"
        assertTrue(
            "a rook or cannon in the opponent's half is not a flipped board: $deep",
            BoardValidator.homeRanksHold(deep)
        )
    }

    @Test
    fun `advisors and elephants stay on their own side`() {
        // red advisor on rank 6, outside its palace
        assertFalse(BoardValidator.homeRanksHold(
            "4k4/9/9/9/9/9/4A4/9/9/3K1B3 w - - 0 1"
        ))
        // red elephant past the river, on rank 4
        assertFalse(BoardValidator.homeRanksHold(
            "4k4/9/9/9/4B4/9/9/9/9/3K1B3 w - - 0 1"
        ))
        // black elephant across the river, on rank 5
        assertFalse(BoardValidator.homeRanksHold(
            "4k4/9/9/9/9/4b4/9/9/9/3K1B3 w - - 0 1"
        ))
    }

    /**
     * The endgame that motivated the rule: a red rook on black's back rank and red cannons
     * inside black's camp, with the red general still on its own palace. Reading it with the
     * correct orientation must not be reported as flipped, and reading it mirrored must be.
     */
    @Test
    fun `a legal deep-into-the-camp endgame is accepted and its mirror is not`() {
        val endgame = mapOf(
            (4 to 0) to "b_jiang", (5 to 0) to "b_pao",
            (3 to 1) to "b_ju", (7 to 1) to "r_ju",
            (5 to 2) to "b_shi",
            (4 to 3) to "b_zu",
            (8 to 4) to "r_pao", (7 to 5) to "r_pao",
            (3 to 8) to "b_zu", (5 to 8) to "b_zu", (6 to 8) to "b_zu",
            (4 to 9) to "r_jiang"
        )
        assertEquals(
            "red rook on rank 1 and red cannons on ranks 4-5 are legal play",
            emptyList<String>(),
            BoardValidator.validate(reading(endgame))
        )
        val mirrored = endgame.entries.associate { (k, v) -> (k.first to (9 - k.second)) to v }
        assertTrue(
            "the mirror of that position is not a real position",
            BoardValidator.validate(reading(mirrored)).any { it.contains("朝向") }
        )
    }

    @Test
    fun `a position mid game is accepted`() {
        val midGame = mapOf(
            (4 to 0) to "b_jiang", (0 to 0) to "b_ju", (8 to 0) to "b_ju",
            (4 to 2) to "b_pao", (2 to 2) to "b_pao",
            (0 to 3) to "b_zu", (4 to 3) to "b_zu", (8 to 3) to "b_zu",
            (0 to 6) to "r_bing", (2 to 6) to "r_bing", (6 to 6) to "r_bing",
            (1 to 7) to "r_pao", (4 to 9) to "r_jiang", (0 to 9) to "r_ju",
            (2 to 9) to "r_xiang", (3 to 9) to "r_shi", (5 to 9) to "r_shi",
            (6 to 9) to "r_xiang", (7 to 9) to "r_ma", (8 to 9) to "r_ju"
        )
        assertEquals(emptyList<String>(), BoardValidator.validate(reading(midGame)))
    }
}
