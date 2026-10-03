package verify

import com.happy.xiangqi.vision.BoardGeometry
import com.happy.xiangqi.vision.BoardReading
import com.happy.xiangqi.vision.BoardRecogniser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.BeforeClass
import org.junit.Test
import org.opencv.core.Core
import org.opencv.core.CvType
import org.opencv.core.Mat
import org.opencv.core.MatOfByte
import org.opencv.core.MatOfInt
import org.opencv.core.Point
import org.opencv.core.Scalar
import org.opencv.core.Size
import org.opencv.imgcodecs.Imgcodecs
import org.opencv.imgproc.Imgproc
import kotlin.math.max
import kotlin.math.min
import kotlin.random.Random

/**
 * Runs the recognition code that ships in the app, on a desktop JVM, against the real template
 * assets and the opening-position capture in the repository root.
 *
 * The app module cannot do this itself: its OpenCV dependency is the Android AAR, whose native
 * library is an Android `.so`. The Java API is the same, so the algorithm exercised here is the
 * same source the phone runs.
 *
 * Every test perturbs the *same* capture, so they all use the dense start position: at 32
 * pieces there is nowhere for a misread to hide. The sparse endgame is checked separately in
 * [OpeningsAndEndgamesTest], where the opposite failure — an invented piece — is the risk.
 */
class RealRecognitionTest {

    private val rec: BoardRecogniser get() = Fixtures.recogniser

    /**
     * The opening capture, identified by reading it rather than by picking the largest JPEG:
     * a heuristic on file size silently redirects every assertion below if a bigger screenshot
     * is ever added to the root.
     */
    private val opening get() = Fixtures.opening

    private fun loadFrame(): Mat = Fixtures.decode(opening.file)

    /** The board only: the FEN without side-to-move and clock fields. */
    private fun board(r: BoardReading) = r.toFen().substringBefore(' ')

    private fun assertIsStartPosition(r: BoardReading, label: String) {
        assertEquals("$label: piece count", 32, r.pieceCount)
        assertEquals("$label: FEN", Fixtures.START_BOARD, board(r))
        assertEquals("$label: every square visited", 90, r.cells.size)
        assertEquals("$label: no low-confidence squares", 0, r.ambiguous.size)
        assertNotNull("$label: red general", r.cells.firstOrNull { it.code == "r_jiang" })
        assertNotNull("$label: black general", r.cells.firstOrNull { it.code == "b_jiang" })
        val weak = r.cells.filter { it.code != null && it.margin < 0.12f }
        assertTrue("$label: weak pieces ${weak.map { "${it.file},${it.rank}" }}", weak.isEmpty())
    }

    // -------------------------------------------------------------------- tests

    @Test
    fun `reference screenshot reads as the start position`() {
        assertEquals("template count from manifest", 32, rec.templateCount)

        val frame = loadFrame()
        println("screenshot ${opening.name}  ${frame.cols()}x${frame.rows()}")
        try {
            val r = rec.recognise(frame, redSideToMove = true, BoardGeometry.DEFAULT)
            println("geometry  originX=%.2f originY=%.2f stepX=%.2f stepY=%.2f".format(
                r.geometry.originX, r.geometry.originY, r.geometry.stepX, r.geometry.stepY
            ))
            println("read ${r.pieceCount} pieces, mean confidence %.3f".format(r.confidence))
            println("FEN ${r.toFen()}")
            assertIsStartPosition(r, "start position")
        } finally {
            frame.release()
        }
    }

    /**
     * The built-in layout is calibrated for the reference capture, but a different phone or a
     * slightly different app version shifts the board by a few pixels. The lattice refit is
     * what absorbs that.
     *
     * Measured tolerance: the origin may be wrong by up to 6px horizontally but only 3px
     * vertically, and the step by up to 1%, after which the coarse search can no longer find
     * the pieces and the refit has nothing to work from. CalibrationActivity exists for
     * anything beyond that. In practice none of it is needed: every capture read off the
     * built-in layout so far has landed inside that.
     */
    @Test
    fun `lattice refit absorbs a small geometry error`() {
        val frame = loadFrame()
        try {
            val d = BoardGeometry.DEFAULT
            val nudged = BoardGeometry(
                d.originX + 4 / 1080.0, d.originY + 2 / 2362.0, d.stepX * 1.002, d.stepY * 1.002
            )
            val r = rec.recognise(frame, redSideToMove = true, nudged)
            assertIsStartPosition(r, "refit")
            println("refit -> ${r.pieceCount} pieces, geometry originX=%.2f originY=%.2f".format(
                r.geometry.originX, r.geometry.originY
            ))
        } finally {
            frame.release()
        }
    }

    /**
     * A real screenshot differs with the user's screen brightness and is often re-encoded by
     * whatever app they shared it through. Neither may change the reading.
     */
    @Test
    fun `survives brightness changes and jpeg re-encoding`() {
        val original = loadFrame()
        try {
            for (gain in doubleArrayOf(0.70, 0.85, 1.15, 1.30)) {
                val f = original.clone()
                Core.multiply(f, Scalar(gain, gain, gain, 1.0), f)
                val r = rec.recognise(f, redSideToMove = true, BoardGeometry.DEFAULT)
                f.release()
                assertIsStartPosition(r, "brightness x$gain")
                println("brightness x$gain  -> ${r.pieceCount} pieces, confidence %.3f".format(r.confidence))
            }

            for (q in intArrayOf(50, 75, 90)) {
                val buf = MatOfByte()
                Imgcodecs.imencode(".jpg", original, buf, MatOfInt(Imgcodecs.IMWRITE_JPEG_QUALITY.toInt(), q))
                val bytes = ByteArray(buf.total().toInt())
                buf.get(0, 0, bytes)
                buf.release()
                val f = Fixtures.decode(bytes)
                val r = rec.recognise(f, redSideToMove = true, BoardGeometry.DEFAULT)
                f.release()
                assertIsStartPosition(r, "jpeg q$q")
                println("jpeg quality $q  -> ${r.pieceCount} pieces, confidence %.3f".format(r.confidence))
            }
        } finally {
            original.release()
        }
    }

    /**
     * The game rings the piece that is currently selected. The central-disc mask is meant to
     * make that invisible, so paint a ring in and require the reading to be unchanged.
     */
    @Test
    fun `selection ring on a piece does not change the reading`() {
        val original = loadFrame()
        try {
            val g = BoardGeometry.fromFractions(original.cols(), original.rows(), BoardGeometry.DEFAULT)
            val marked = original.clone()
            val cx = g.centreX(4).toInt()
            val cy = g.centreY(7).toInt()          // red cannon
            val radius = (min(g.stepX, g.stepY) * 0.46).toInt()
            val thickness = max(4.0, min(g.stepX, g.stepY) * 0.06)
            Imgproc.circle(
                marked, Point(cx.toDouble(), cy.toDouble()), radius,
                Scalar(255.0, 200.0, 0.0), thickness.toInt()
            )
            val r = rec.recognise(marked, redSideToMove = true, BoardGeometry.DEFAULT)
            marked.release()
            assertIsStartPosition(r, "selection ring")
        } finally {
            original.release()
        }
    }

    /** Sensor noise must not turn bare intersections into phantom pieces. */
    @Test
    fun `noise does not invent pieces on empty squares`() {
        val original = loadFrame()
        try {
            val rnd = Random(20260927)
            val mono = Mat(original.rows(), original.cols(), CvType.CV_8UC1)
            val noise = ByteArray((original.rows() * original.cols()).toInt())
            for (i in noise.indices) noise[i] = rnd.nextInt(256).toByte()
            mono.put(0, 0, noise)
            val rgb = Mat()
            Imgproc.cvtColor(mono, rgb, Imgproc.COLOR_GRAY2BGR)
            mono.release()

            val grainy = Mat()
            Core.addWeighted(original, 1.0, rgb, 0.10, 0.0, grainy)
            rgb.release()

            val r = rec.recognise(grainy, redSideToMove = true, BoardGeometry.DEFAULT)
            grainy.release()
            assertIsStartPosition(r, "noisy")
            println("10%% uniform noise -> ${r.pieceCount} pieces, confidence %.3f".format(r.confidence))
        } finally {
            original.release()
        }
    }

    /** Blur from a downscaled screenshot must not break classification either. */
    @Test
    fun `mild blur does not change the reading`() {
        val original = loadFrame()
        try {
            val blurred = Mat()
            Imgproc.GaussianBlur(original, blurred, Size(0.0, 0.0), 1.1, 1.1, Core.BORDER_DEFAULT)
            val r = rec.recognise(blurred, redSideToMove = true, BoardGeometry.DEFAULT)
            blurred.release()
            assertIsStartPosition(r, "blurred")
        } finally {
            original.release()
        }
    }

    companion object {
        @JvmStatic
        @BeforeClass
        fun loadNativeLibrary() = Fixtures.loadNativeLibrary()
    }
}
