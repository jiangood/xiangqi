package verify

import com.happy.xiangqi.vision.BoardGeometry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.BeforeClass
import org.junit.Test
import org.opencv.core.Mat
import org.opencv.imgproc.Imgproc

/**
 * Android hands the recogniser a 4-channel Mat whose bytes are RGBA: the capture is an
 * ARGB_8888 Bitmap and `Utils.bitmapToMat` copies it out in memory order. The templates are
 * decoded with `Imgcodecs.imdecode`, which yields BGR. The desktop tests only ever pass BGR,
 * so they cannot see a channel-order bug.
 *
 * This reproduces the device input exactly and requires the reading to be identical.
 */
class ChannelOrderTest {

    /** The same frame Android would pass: ARGB_8888 -> 4-channel RGBA. */
    private fun androidFrame(bgr: Mat): Mat {
        val rgba = Mat()
        Imgproc.cvtColor(bgr, rgba, Imgproc.COLOR_BGR2RGBA)
        return rgba
    }

    private fun count(m: Mat) = Fixtures.recogniser
        .recognise(m, redSideToMove = true, BoardGeometry.DEFAULT)
        .pieceCount

    @Test
    fun `an rgba frame reads like a bgr one`() {
        for (ref in Fixtures.references) {
            val bgr = Fixtures.decode(ref.file)
            val rgba = try {
                androidFrame(bgr)
            } finally {
                bgr.release()
            }
            try {
                val android = count(rgba)
                println("${ref.name}: desktop=${ref.pieceCount}  android-style-rgba=$android")
                assertEquals(
                    "${ref.name}: the Android channel order must read the same as the desktop one",
                    ref.pieceCount,
                    android
                )
            } finally {
                rgba.release()
            }
        }
    }

    /**
     * The scoring is a masked dot product between the crop and a template, so a wrong channel
     * order changes it. This pins the size of the effect, so the "it's only a permutation, it
     * cannot matter" reasoning is not believed twice.
     *
     * `toBgra` is what puts the frame right, so the two inputs here differ in what it does to
     * them: RGBA is what Android passes and is converted correctly; BGRA is already right for
     * the templates and gets swapped, standing in for the bug.
     */
    @Test
    fun `a frame in the wrong channel order scores far worse`() {
        val ref = Fixtures.references.first()
        val bgr = Fixtures.decode(ref.file)
        val right = Mat()
        val wrong = Mat()
        Imgproc.cvtColor(bgr, right, Imgproc.COLOR_BGR2RGBA)
        Imgproc.cvtColor(bgr, wrong, Imgproc.COLOR_BGR2BGRA)
        bgr.release()
        try {
            val good = Fixtures.recogniser.recognise(right, true, BoardGeometry.DEFAULT)
            val bad = Fixtures.recogniser.recognise(wrong, true, BoardGeometry.DEFAULT)
            println(
                "${ref.name}: correct order %.3f (%d pieces), swapped %.3f (%d pieces)".format(
                    good.confidence, good.pieceCount, bad.confidence, bad.pieceCount
                )
            )
            assertTrue(
                "a mismatched channel order must cost real confidence, got " +
                    "%.3f vs %.3f".format(bad.confidence, good.confidence),
                good.confidence - bad.confidence > 0.1f
            )
        } finally {
            right.release()
            wrong.release()
        }
    }

    companion object {
        @JvmStatic
        @BeforeClass
        fun loadNativeLibrary() = Fixtures.loadNativeLibrary()
    }
}
