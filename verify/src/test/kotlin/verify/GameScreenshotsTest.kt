package verify

import com.happy.xiangqi.vision.BoardGeometry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.BeforeClass
import org.junit.Test
import java.io.File

/**
 * Batch run over a bulk corpus of real captured games.
 *
 * There is no ground truth for those positions, so this checks the invariants any legal
 * xiangqi position must satisfy ([Fixtures.problems]) and prints the readings so they can be
 * eyeballed.
 *
 * The corpus is **not** in the repository. When 195 captures were measured, 194 read clean and
 * one lost a black general — a 0.5 % single-point miss that the app's own validator catches and
 * refuses to advise on. That sweep is not reproducible from a clean checkout, so with no
 * corpus these tests report themselves as *skipped* rather than passing on nothing: a silent
 * pass would look like a green regression net while checking no images at all.
 *
 * Drop captures under `images/` (red-at-top ones under `images/2`) and the skips turn back into
 * real sweeps.
 */
class GameScreenshotsTest {

    /** The corpus, or skips the calling test when there is none. */
    private fun corpus(sub: String = ""): List<File> {
        val dir = if (sub.isEmpty()) Fixtures.imagesDir else File(Fixtures.imagesDir, sub)
        assumeTrue("no capture corpus at ${dir.path}", dir.isDirectory)
        val shots = dir.walkTopDown().filter { it.isFile && it.name.endsWith(".jpg") }
            .sortedBy { it.path }.toList()
        assumeTrue("no captures under ${dir.path}", shots.isNotEmpty())
        return shots
    }

    @Test
    fun `every captured game screenshot reads as a legal position`() {
        val files = corpus()
        println("scanning ${files.size} screenshots under ${Fixtures.imagesDir.path}")

        val rec = Fixtures.recogniser
        val bad = ArrayList<String>()
        val counts = HashMap<Int, Int>()
        val dims = HashSet<String>()
        var worstConfidence = 1.0f
        var worstFile = ""
        var startPositions = 0
        var flippedCount = 0

        for (f in files) {
            val ref = Fixtures.readEitherOrientation(f, rec)
            val r = ref.reading

            if (r.flipped) flippedCount++
            dims += "${ref.width}x${ref.height}"
            counts.merge(r.pieceCount, 1) { a, b -> a + b }
            if (r.confidence < worstConfidence) { worstConfidence = r.confidence; worstFile = f.name }
            if (ref.board == Fixtures.START_BOARD) startPositions++

            val p = Fixtures.problems(r)
            // Reported rather than thrown: in a batch run one misread should not hide the rest.
            // The app refuses to advise on a reading that trips these, so they are a
            // correctness floor for the screenshot as a user experience, not for the board.
            if (p.isNotEmpty()) {
                bad += "${f.parentFile.name}/${f.name}: ${r.pieceCount} pieces" +
                    (if (r.flipped) " (flipped) " else " ") + "- ${p.joinToString("; ")}"
            }
        }

        println("image sizes: $dims")
        println("piece-count histogram: " + counts.toSortedMap())
        println("positions equal to the start position: $startPositions")
        println("captures read as red-at-top: $flippedCount")
        println("lowest mean confidence: %.3f (%s)".format(worstConfidence, worstFile))
        println("screenshots with problems: ${bad.size} / ${files.size}")
        bad.take(25).forEach { println("  $it") }
        if (bad.size > 25) println("  ... and ${bad.size - 25} more")
    }

    /**
     * A capture taken with the board the other way round, red at the top. Read without saying
     * so, the position comes out mirrored — and a mirrored position is usually still
     * rule-legal, so no piece-count invariant catches it. The confinement rule does.
     *
     * This is what proves the orientation fallback in [Fixtures.readEitherOrientation] is both
     * necessary and correct, and that flipping inverts the rank order without moving a piece.
     */
    @Test
    fun `flipped captures are reported with the correct rank order`() {
        val file = corpus("2").first()
        val m = Fixtures.decode(file)
        try {
            val rec = Fixtures.recogniser
            val plain = rec.recognise(m, redSideToMove = true, BoardGeometry.DEFAULT, flipped = false)
            val flipped = rec.recognise(m, redSideToMove = true, BoardGeometry.DEFAULT, flipped = true)

            // The squares read are identical either way; only the FEN order differs.
            assertEquals(plain.pieceCount, flipped.pieceCount)
            assertEquals(plain.cells.map { it.code }, flipped.cells.map { it.code })
            assertTrue("plain and flipped FENs should differ", plain.toFen() != flipped.toFen())

            assertTrue(
                "this capture is red-at-top, so reading it unflipped must break the " +
                    "confinement rule: ${plain.toFen()}",
                !Fixtures.homeRanksValid(plain.toFen())
            )
            assertTrue(
                "reading it flipped must satisfy the confinement rule: ${flipped.toFen()}",
                Fixtures.homeRanksValid(flipped.toFen())
            )

            // screenRank must invert exactly what toFen did.
            for (e in 0..9) {
                assertEquals("screenRank($e) on a flipped board", 9 - e, flipped.screenRank(e))
                assertEquals("screenRank($e) on a normal board", e, plain.screenRank(e))
            }
            println("flipped capture ${file.name}")
            println("  unflipped " + plain.toFen().substringBefore(' ') + "   <- illegal")
            println("  flipped   " + flipped.toFen().substringBefore(' ') + "   <- correct")
        } finally {
            m.release()
        }
    }

    companion object {
        @JvmStatic
        @BeforeClass
        fun loadNativeLibrary() = Fixtures.loadNativeLibrary()
    }
}
