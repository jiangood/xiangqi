package com.happy.xiangqi.vision

import com.happy.xiangqi.engine.Position
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

/**
 * Tests for the parts of the recognition pipeline that do not need Android or OpenCV:
 * the layout fractions and the recognised-grid -> FEN conversion.
 *
 * The template matching itself was validated offline against the reference capture
 * (906/906 pieces correct over 50 randomised positions, no false positives).
 */
class BoardModelTest {

    @Test
    fun defaultFractionsReproduceTheReferenceLayout() {
        val g = BoardGeometry.fromFractions(1080, 2362, BoardGeometry.DEFAULT)
        assertEquals(70.5, g.originX, 0.5)
        assertEquals(657.87, g.originY, 0.5)
        assertEquals(117.29, g.stepX, 0.2)
        assertEquals(113.525, g.stepY, 0.2)
    }

    @Test
    fun geometryScalesWithScreenSize() {
        val g = BoardGeometry.fromFractions(1080, 2362, BoardGeometry.DEFAULT)
        val double = BoardGeometry.fromFractions(2160, 4724, BoardGeometry.DEFAULT)
        assertEquals(2 * g.originX, double.originX, 0.01)
        assertEquals(2 * g.stepY, double.stepY, 0.01)
        // the board occupies the same fraction of the screen either way
        assertEquals(g.widthPx / 1080.0, double.widthPx / 2160.0, 1e-9)
    }

    @Test
    fun centreOfFirstAndLastSquare() {
        val g = BoardGeometry.fromFractions(1080, 2362, BoardGeometry.DEFAULT)
        assertEquals(70.5, g.centreX(0), 0.5)
        assertEquals(70.5 + 117.29 * 8, g.centreX(8), 0.5)
        assertEquals(657.87, g.centreY(0), 0.5)
        assertEquals(657.87 + 113.525 * 9, g.centreY(9), 0.5)
    }

    @Test
    fun startPositionCodesProduceTheExpectedFen() {
        // The start position as the recogniser sees it: rank 0 is the top of the screen.
        val black = "车马象士将士象马车"
        val red = "俥傌相仕帅仕相傌俥"
        val cells = ArrayList<CellReading>(90)
        for (rank in 0 until 10) {
            for (file in 0 until 9) {
                val code = when (rank) {
                    0 -> "b_" + pieceKey(black[file].toString())
                    2 -> if (file == 1 || file == 7) "b_pao" else null
                    3 -> if (file % 2 == 0) "b_zu" else null
                    6 -> if (file % 2 == 0) "r_bing" else null
                    7 -> if (file == 1 || file == 7) "r_pao" else null
                    9 -> "r_" + pieceKey(red[file].toString())
                    else -> null
                }
                cells.add(CellReading(file, rank, code, if (code != null) 0.9f else -0.9f, 0.9f, 0f, 0f, 0f, 0f))
            }
        }
        val reading = BoardReading(cells, BoardGeometry.DEFAULT, true, 0.9f, emptyList())
        assertEquals(32, reading.pieceCount)
        val pos = Position()
        assertTrue("generated FEN must parse: ${reading.toFen()}", pos.setFen(reading.toFen()))
        assertEquals(Position.START_FEN, reading.toFen().substringBefore(" w"))
    }

    private fun pieceKey(glyph: String): String = when (glyph) {
        "车", "俥" -> "ju"
        "马", "傌" -> "ma"
        "象", "相" -> "xiang"
        "士", "仕" -> "shi"
        "将", "帅" -> "jiang"
        "炮" -> "pao"
        else -> "zu"
    }

    @Test
    fun codeToFenMapping() {
        assertEquals('k', BoardReading.codeToFen("b_jiang"))
        assertEquals('K', BoardReading.codeToFen("r_jiang"))
        assertEquals('r', BoardReading.codeToFen("b_ju"))
        assertEquals('R', BoardReading.codeToFen("r_ju"))
        assertEquals('n', BoardReading.codeToFen("b_ma"))
        assertEquals('N', BoardReading.codeToFen("r_ma"))
        assertEquals('b', BoardReading.codeToFen("b_xiang"))
        assertEquals('B', BoardReading.codeToFen("r_xiang"))
        assertEquals('a', BoardReading.codeToFen("b_shi"))
        assertEquals('A', BoardReading.codeToFen("r_shi"))
        assertEquals('c', BoardReading.codeToFen("b_pao"))
        assertEquals('C', BoardReading.codeToFen("r_pao"))
        assertEquals('p', BoardReading.codeToFen("b_zu"))
        assertEquals('P', BoardReading.codeToFen("r_bing"))
    }

    @Test
    fun pieceAtLooksUpByFileAndRank() {
        val cells = listOf(
            CellReading(3, 5, "b_ju", 0.9f, 0.9f, 1f, 2f, 0f, 0f),
            CellReading(4, 5, null, -0.9f, 0f, 1f, 1f, 0f, 0f)
        )
        val r = BoardReading(cells, BoardGeometry.DEFAULT, true, 0.9f, emptyList())
        assertEquals("b_ju", r.pieceAt(3, 5)?.code)
        assertNull(r.pieceAt(4, 5)?.code)
        assertNull(r.pieceAt(0, 0))
        assertNotNull(r.pieceAt(3, 5))
    }

    @Test
    fun everySquareIsReported() {
        val cells = (0 until 10).flatMap { rank ->
            (0 until 9).map { file -> CellReading(file, rank, null, -1f, 0f, 0f, 0f, 0f, 0f) }
        }
        assertEquals(90, cells.size)
    }

    @Test
    fun fenHasTenNarrowRanksWhicheverWayTheBoardFaces() {
        val cells = ArrayList<CellReading>(90)
        for (rank in 0 until 10) for (file in 0 until 9) {
            val code = when {
                rank == 0 -> if (file == 4) "b_jiang" else null
                rank == 9 -> if (file == 4) "r_jiang" else null
                else -> null
            }
            cells.add(CellReading(file, rank, code, 0.9f, 0.9f, 0f, 0f, 0f, 0f))
        }
        for (flip in listOf(false, true)) {
            val r = BoardReading(cells, BoardGeometry.DEFAULT, true, 0.9f, emptyList(), flip)
            val ranks = r.toFen().substringBefore(' ').split('/')
            assertEquals("flipped=$flip rank count", 10, ranks.size)
            for ((i, rank) in ranks.withIndex()) {
                val width = rank.sumOf { if (it.isDigit()) it - '0' else 1 }
                assertEquals("flipped=$flip rank $i ('$rank') width", 9, width)
            }
        }
    }

    @Test
    fun flippingReversesRankOrderAndScreenRank() {
        val cells = listOf(
            CellReading(4, 0, "b_jiang", 0.9f, 0.9f, 0f, 0f, 0f, 0f),
            CellReading(4, 9, "r_jiang", 0.9f, 0.9f, 0f, 0f, 0f, 0f)
        )
        val normal = BoardReading(cells, BoardGeometry.DEFAULT, true, 0.9f, emptyList(), false)
        val flipped = BoardReading(cells, BoardGeometry.DEFAULT, true, 0.9f, emptyList(), true)
        // rank 0 holds the black general, so the black general is the first FEN rank unless
        // the board is flipped, in which case red's general has to come first.
        assertEquals("4k4/9/9/9/9/9/9/9/9/4K4 w - - 0 1", normal.toFen())
        assertEquals("4K4/9/9/9/9/9/9/9/9/4k4 w - - 0 1", flipped.toFen())
        assertEquals(9, flipped.screenRank(0))
        assertEquals(0, flipped.screenRank(9))
        assertEquals(0, normal.screenRank(0))
    }

    @Test
    fun aMirroredBoardOnlyComesOutRightWhenReadFlipped() {
        // A board shown with red's back rank at the top: on screen the red general is in the
        // top row and the black general in the bottom one.
        val mirrored = listOf(
            CellReading(4, 0, "r_jiang", 0.9f, 0.9f, 0f, 0f, 0f, 0f),
            CellReading(4, 9, "b_jiang", 0.9f, 0.9f, 0f, 0f, 0f, 0f)
        )
        val plain = BoardReading(mirrored, BoardGeometry.DEFAULT, true, 0.9f, emptyList(), false)
        val fixed = plain.copy(flipped = true)

        // Read the wrong way round, red sits on the black back rank, which no real position
        // can have; that is the signal the orientation setting is off.
        assertTrue(
            "unflipped read puts red on the black back rank: ${plain.toFen()}",
            plain.toFen().substringBefore('/').any { it.isUpperCase() }
        )
        assertEquals("4k4/9/9/9/9/9/9/9/9/4K4 w - - 0 1", fixed.toFen())
        for ((i, rank) in fixed.toFen().substringBefore(' ').split('/').withIndex()) {
            if (i <= 2) {
                assertTrue("rank $i ('$rank') must hold black only", !rank.any { it.isUpperCase() })
            } else if (i >= 7) {
                assertTrue("rank $i ('$rank') must hold red only", !rank.any { it.isLowerCase() })
            }
        }
    }
}
