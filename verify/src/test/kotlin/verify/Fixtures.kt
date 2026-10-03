package verify

import com.happy.xiangqi.vision.BoardGeometry
import com.happy.xiangqi.vision.BoardReading
import com.happy.xiangqi.vision.BoardRecogniser
import com.happy.xiangqi.vision.TemplateSource
import org.opencv.core.Mat
import org.opencv.core.MatOfByte
import org.opencv.imgcodecs.Imgcodecs
import java.io.File

/**
 * Shared plumbing for the tests that run the app's real recognition code on a desktop JVM.
 *
 * Everything here used to be copy-pasted into each test class: the disk-backed
 * [TemplateSource], the JPEG decoder, the orientation fallback, the legality invariants and
 * the ASCII grid renderer. They drifted — two copies of the confinement rule, two of the
 * piece-count limits — so the rules live here once and every test reads the same ones.
 *
 * The corpus
 * ----------
 * Two captures are checked into the repository root: the opening position and an endgame.
 * A larger corpus of real game screenshots was measured once (195 captures, see README) and
 * then removed, so anything that claims to sweep a corpus has to say where it got one.
 */
object Fixtures {

    /** Repository root. The Gradle test task sets the working directory there. */
    val root: File get() = File(System.getProperty("user.dir"))

    /**
     * The reference captures the recognition tests run against: the opening position and an
     * endgame. Checked into the repository; the annotated copies [Overlay] writes land in
     * [annotatedDir] beside them.
     */
    val referencesDir: File get() = File(root, "references")

    /** Where the annotated PNGs go. */
    val annotatedDir: File get() = File(referencesDir, "annotated")

    /**
     * Optional bulk capture corpus. Not part of the repository; its absence is reported as a
     * skip rather than passed over silently.
     */
    val imagesDir: File get() = File(root, "images")

    /** The only position here with exact ground truth: rnbakabnr/9/..., rank 0 black first. */
    const val START_BOARD = "rnbakabnr/9/1c5c1/p1p1p1p1p/9/9/P1P1P1P1P/1C5C1/9/RNBAKABNR"

    /**
     * The desktop OpenCV artifact ships its native library inside the jar; it has to be
     * unpacked and loaded before any Mat is touched. Call from a `@BeforeClass`.
     */
    fun loadNativeLibrary() = nu.pattern.OpenCV.loadLocally()

    /** Templates straight off disk, driven by the same manifest the app bundles. */
    class DiskTemplates : TemplateSource {
        private val dir = File(root, "app/src/main/assets/templates")
        private val text = File(dir, "templates.json").readText()

        override fun manifest(): Map<String, List<String>> {
            val block = Regex(""""codes"\s*:\s*\{(.*?)\n\s*\}""", RegexOption.DOT_MATCHES_ALL)
                .find(text)?.groupValues?.get(1)
                ?: error("cannot find the \"codes\" object in ${dir.name}")
            val out = LinkedHashMap<String, List<String>>()
            for (m in Regex(""""([a-z]_[a-z]+)"\s*:\s*\[([^]]*)]""").findAll(block)) {
                out[m.groupValues[1]] =
                    Regex(""""([^"]+)"""").findAll(m.groupValues[2]).map { it.groupValues[1] }.toList()
            }
            return out
        }

        override fun read(name: String): ByteArray = File(dir, "$name.png").readBytes()
    }

    /**
     * One loaded recogniser per JVM.
     *
     * Templates are decoded, mean-centred and normalised at load time, and [BoardRecogniser]
     * keeps a scratch window and pixel buffer for the duration of a read, so building a fresh
     * one per test class re-does that work for nothing. JUnit runs test methods sequentially,
     * so the mutable scratch state is never shared concurrently.
     */
    val recogniser: BoardRecogniser by lazy { BoardRecogniser(DiskTemplates()).apply { load() } }

    fun decode(bytes: ByteArray): Mat {
        val buf = MatOfByte(*bytes)
        val img = Imgcodecs.imdecode(buf, Imgcodecs.IMREAD_COLOR)
        buf.release()
        check(!img.empty()) { "image decode failed" }
        return img
    }

    fun decode(file: File): Mat = decode(file.readBytes())

    /** A capture read off disk: where it came from, how big it is, and what was found. */
    class Reference(
        val file: File,
        val width: Int,
        val height: Int,
        val reading: BoardReading
    ) {
        val name: String get() = file.name
        val board: String get() = reading.toFen().substringBefore(' ')
        val pieceCount: Int get() = reading.pieceCount
        val isStartPosition: Boolean get() = board == START_BOARD
        /** Smallest winning-vs-runner-up gap among the pieces that were found. */
        val narrowestMargin: Float
            get() = reading.cells.filter { it.code != null }.minOfOrNull { it.margin } ?: 1f

        override fun toString() = "$name  $pieceCount pieces  ${width}x$height"
    }

    /**
     * Decode, recognise, release.
     *
     * [flipped] says the capture shows red's back rank at the top of the screen. It changes
     * the FEN order, not which squares are found, so it can be applied to the finished
     * reading rather than costing a second pass over the image.
     */
    fun readCapture(
        file: File,
        rec: BoardRecogniser = recogniser,
        flipped: Boolean = false,
        geometry: BoardGeometry = BoardGeometry.DEFAULT
    ): Reference {
        val frame = decode(file)
        // Read the size before releasing: a released Mat reports 0x0.
        val w = frame.cols()
        val h = frame.rows()
        val raw = try {
            rec.recognise(frame, redSideToMove = true, geometry, flipped = flipped)
        } finally {
            frame.release()
        }
        return Reference(file, w, h, if (flipped) raw.copy(flipped = true) else raw)
    }

    /**
     * Read a capture, and if that reading breaks the confinement rule, read it the other way
     * up.
     *
     * This is the only reliable way to tell the two orientations apart: a mirrored position
     * is usually still rule-legal, so nothing else gives it away.
     */
    fun readEitherOrientation(file: File, rec: BoardRecogniser = recogniser): Reference =
        readCapture(file, rec, flipped = false).let {
            if (homeRanksValid(it.reading.toFen())) it
            else Reference(it.file, it.width, it.height, it.reading.copy(flipped = true))
        }

    /** Every JPEG in [referencesDir], read once and cached. */
    val references: List<Reference> by lazy {
        val files = referencesDir.listFiles { f -> f.isFile && f.name.endsWith(".jpg") }
            ?.sortedBy { it.name }.orEmpty()
        check(files.isNotEmpty()) { "no reference screenshots in $referencesDir" }
        files.map { readEitherOrientation(it) }
    }

    /**
     * The opening capture: whichever one reads as the standard start position. Decided by the
     * reading rather than by filename or file size, so adding a screenshot cannot silently
     * redirect the start-position assertions at a different picture.
     */
    val opening: Reference
        get() = references.firstOrNull { it.isStartPosition } ?: references.first()

    /** The captures that are not the start position — sparse, late-game positions. */
    val endgames: List<Reference> get() = references.filter { !it.isStartPosition }

    /** Legal maximum for each piece type, per side. */
    val maxPerType = mapOf(
        "ju" to 2, "ma" to 2, "xiang" to 2, "shi" to 2, "jiang" to 1,
        "pao" to 2, "bing" to 5, "zu" to 5
    )

    /**
     * The invariants any position reachable in a real game must satisfy. An empty list means
     * the reading passed; it is a report, not a throw, so a batch run can list every bad
     * capture instead of stopping at the first.
     */
    fun problems(r: BoardReading): List<String> {
        val out = ArrayList<String>()
        val codes = r.cells.mapNotNull { it.code }
        if (r.pieceCount > 32) out += "more than 32 pieces (${r.pieceCount})"
        if (r.pieceCount < 2) out += "almost nothing found (${r.pieceCount})"
        val red = codes.count { it == "r_jiang" }
        val black = codes.count { it == "b_jiang" }
        if (red == 0) out += "no red general"
        if (black == 0) out += "no black general"
        if (red > 1) out += "$red red generals"
        if (black > 1) out += "$black black generals"
        for ((type, max) in maxPerType) {
            for (side in listOf("r", "b")) {
                val n = codes.count { it == "${side}_$type" }
                if (n > max) out += "$n ${side}_$type (max $max)"
            }
        }
        // Two generals may not face each other along a file: every square strictly between
        // them must be occupied. The start position is not an exception, since the e3/e6
        // pawns already stand between them.
        val rc = r.cells.firstOrNull { it.code == "r_jiang" }
        val bc = r.cells.firstOrNull { it.code == "b_jiang" }
        if (rc != null && bc != null && rc.file == bc.file) {
            val clear = (minOf(rc.rank, bc.rank) + 1 until maxOf(rc.rank, bc.rank))
                .all { rr -> r.cells.firstOrNull { it.file == rc.file && it.rank == rr }?.code == null }
            if (clear) out += "generals face each other on file ${rc.file + 1}"
        }
        return out
    }

    /**
     * The one real rule that catches a board read the wrong way up, and the only
     * orientation-independent legality check available: a general and its advisors never leave
     * their palace, an elephant never crosses the river.
     *
     * Nothing else is confined. A rook or cannon standing on the opponent's back rank is
     * ordinary play and must not be mistaken for a flipped board, so 車馬炮兵 are
     * deliberately absent here.
     *
     * Accepts a FEN or a bare board; anything that is not ten ranks of nine files fails.
     */
    fun homeRanksValid(fenOrBoard: String): Boolean {
        val board = fenOrBoard.substringBefore(' ')
        val ranks = board.split('/')
        if (ranks.size != 10) return false
        for ((i, rank) in ranks.withIndex()) {
            if (rank.sumOf { if (it.isDigit()) it - '0' else 1 } != 9) return false
            for (c in rank) {
                if (!c.isLetter()) continue
                when (c) {
                    'K', 'A' -> if (i < 7) return false      // red palace is ranks 7-9
                    'k', 'a' -> if (i > 2) return false      // black palace is ranks 0-2
                    'B' -> if (i < 5) return false           // red elephants stay south of the river
                    'b' -> if (i > 4) return false
                }
            }
        }
        return true
    }

    /**
     * Render a reading as an ASCII grid, rank 0 first. A piece whose classification was close
     * to the [BoardRecogniser.marginThreshold] is marked with `!`, so a position that only
     * *just* passed is visible rather than silently accepted.
     *
     * ASCII on purpose: this goes into test output and into the `.txt` reports, where a
     * double-width glyph would wreck the columns.
     */
    fun grid(r: BoardReading): String = buildString {
        for (rank in 0 until 10) {
            val row = (0 until 9).map { f ->
                val c = r.cells.firstOrNull { it.file == f && it.rank == rank } ?: return@map "?"
                val g = c.code?.removePrefix("r_")?.removePrefix("b_") ?: "."
                if (c.code != null && c.margin < 0.12f) "$g!" else g
            }
            append("      rank ").append(rank).append("  ").append(row.joinToString(" ")).append('\n')
        }
    }

    /** One line per capture: enough to scan a batch, enough to spot an outlier. */
    fun summary(ref: Reference): String =
        "${ref.name}  ${ref.pieceCount} pieces" +
            (if (ref.reading.flipped) "  red-at-top" else "") +
            "  mean confidence %.3f".format(ref.reading.confidence) +
            "  narrowest margin %.3f".format(ref.narrowestMargin) +
            "  ambiguous ${ref.reading.ambiguous.size}"

    /** Where [Overlay] writes the annotated copy of a capture. */
    fun annotatedFile(ref: Reference): File =
        File(annotatedDir, ref.file.nameWithoutExtension + ".png")
}
