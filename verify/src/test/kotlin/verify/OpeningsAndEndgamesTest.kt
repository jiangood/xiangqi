package verify

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.BeforeClass
import org.junit.Test
import java.io.File
import javax.imageio.ImageIO

/**
 * The two ends of a game, and nothing in between: the start position and a bare-board endgame.
 *
 * The corpus is the pair of captures under `references/`. Which one is the opening is decided by
 * reading it, not by filename or file size, so the assertions below cannot be quietly
 * redirected at the wrong picture.
 *
 * The two positions fail in opposite ways, which is why they are worth testing apart:
 *
 *  - The start position is piece-dense and is the only position here with exact ground truth.
 *    The failure mode is a *dropped* piece, and a piece dropped from the back rank leaves the
 *    FEN wrong too, so the piece count alone is not enough to call it clean.
 *  - The endgame is piece-sparse. The failure mode is the mirror image: a *phantom* piece
 *    invented on a bare intersection, or a lone survivor classified as the wrong glyph.
 *
 * Each capture also gets an annotated copy under `references/annotated/`: the screenshot with
 * every reading ringed and labelled, which is what a person actually looks at to decide whether
 * the recogniser is still right. It is rewritten on every run, so it always shows the current
 * reading rather than a stale one.
 */
class OpeningsAndEndgamesTest {

    /**
     * The start position is the one position with exact ground truth, so it gets an exact
     * assertion rather than an invariant sweep: 32 pieces, the standard FEN, every one of the
     * 90 intersections visited, and no classification that was close.
     */
    @Test
    fun `start position reads exactly`() {
        val refs = Fixtures.references
        println("references: ${refs.size}, of which the start position: ${refs.count { it.isStartPosition }}")
        refs.forEach { println("  " + Fixtures.summary(it)) }

        val start = refs.filter { it.isStartPosition }
        assertEquals(
            "expected exactly one reference to read as the start position, got " +
                refs.map { "${it.name}=${it.pieceCount}" },
            1, start.size
        )

        val s = start.single()
        val r = s.reading
        assertEquals("${s.name}: piece count", 32, s.pieceCount)
        assertEquals("${s.name}: FEN", Fixtures.START_BOARD, s.board)
        assertEquals("${s.name}: every square visited", 90, r.cells.size)
        assertEquals("${s.name}: no low-confidence squares", 0, r.ambiguous.size)
        assertTrue("${s.name}: red general missing", r.cells.any { it.code == "r_jiang" })
        assertTrue("${s.name}: black general missing", r.cells.any { it.code == "b_jiang" })
        val weak = r.cells.filter { it.code != null && it.margin < 0.12f }
        assertTrue("${s.name}: ambiguous pieces ${weak.map { "${it.file},${it.rank}" }}", weak.isEmpty())
        assertTrue("${s.name}: ${Fixtures.problems(r).joinToString("; ")}", Fixtures.problems(r).isEmpty())
    }

    /**
     * The endgame. Sparse, so the risk is an invented piece or a lone survivor read as the
     * wrong glyph rather than a dropped one.
     */
    @Test
    fun `endgame reads as a legal position`() {
        val endgames = Fixtures.endgames
        assertTrue(
            "no endgame reference found; references were " + Fixtures.references.map { "${it.name}=${it.pieceCount}" },
            endgames.isNotEmpty()
        )

        for (e in endgames) {
            val p = Fixtures.problems(e.reading)
            println(Fixtures.summary(e))
            if (p.isNotEmpty()) println("  PROBLEMS: ${p.joinToString("; ")}")
            assertTrue("${e.name}: ${p.joinToString("; ")}", p.isEmpty())

            // Home confinement: generals and advisors never leave their palace and elephants
            // never cross the river. Nothing else is confined — a rook or cannon on the
            // opponent's back rank is ordinary play. This is also the rule that proves the
            // board was not read the wrong way up.
            assertTrue(
                "${e.name}: a confined piece is outside its own territory: ${e.board}",
                Fixtures.homeRanksValid(e.board)
            )

            // A sparse board is where a phantom would show up, so print the classifications
            // that came closest to being misread.
            val close = e.reading.cells.filter { it.code != null }.sortedBy { it.margin }.take(3)
            for (c in close) {
                println(
                    "  closest call: %-8s file %d rank %d  score %.3f  margin %.3f".format(
                        c.code, c.file, c.rank, c.score, c.margin
                    )
                )
            }
        }
    }

    /**
     * Write the annotated copy of every capture, and check it is actually usable as a picture:
     * the right size to sit on the screenshot, and every ring inside the frame.
     *
     * The overlay is drawn from the reading, so a geometry that went wrong (a ring off the edge
     * of the screen, or all of them bunched in a corner) would still produce a valid PNG. These
     * assertions are what make the picture trustworthy enough to eyeball instead of reading a
     * FEN by hand.
     */
    @Test
    fun `reference captures get an annotated copy`() {
        for (ref in Fixtures.references) {
            val target = Fixtures.annotatedFile(ref)
            Overlay.write(ref.file, ref.reading, target)
            assertTrue("${target.name} was not written", target.isFile)

            val image = ImageIO.read(target)
            assertEquals("${target.name}: width", ref.width, image.width)
            assertEquals("${target.name}: height", ref.height, image.height)

            for (cell in ref.reading.cells) {
                assertTrue(
                    "${target.name}: ring for ${cell.file},${cell.rank} at " +
                        "(${cell.centreX}, ${cell.centreY}) falls outside ${ref.width}x${ref.height}",
                    cell.centreX - 8 >= 0 && cell.centreX + 8 <= ref.width &&
                        cell.centreY - 8 >= 0 && cell.centreY + 8 <= ref.height
                )
            }
            assertTrue("${target.name}: nothing drawn", target.length() > 10_000)
            println("wrote ${target.relativeTo(Fixtures.root)}  (${target.length()} bytes)")
        }
    }

    companion object {
        @JvmStatic
        @BeforeClass
        fun loadNativeLibrary() = Fixtures.loadNativeLibrary()
    }
}
